package com.example.apk

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.android.apksig.ApkSigner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class LoadedApkSession(
    val sourceApkFile: File,
    val originalArscBytes: ByteArray,
    val metadata: ApkMetadata,
    val strings: List<ApkStringEntry>
)

object ApkPipeline {

    private const val WORKSPACE_DIR = "apk_workspace"
    private const val EXPORTS_DIR = "exports"
    private const val SIGNER_ASSET = "apk_lingua_signer.p12"
    private const val SIGNER_PASS = "apklingua2026"
    private const val SIGNER_ALIAS = "apklingua"
    private const val HISTORY_FILE = "translation_history.json"

    suspend fun inspectApkFromUri(context: Context, uri: Uri): LoadedApkSession =
        withContext(Dispatchers.IO) {
            val workspace = File(context.cacheDir, WORKSPACE_DIR).apply { mkdirs() }
            val displayName = queryDisplayName(context, uri) ?: "imported_app.apk"
            val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val localFile = File(workspace, "source_${System.currentTimeMillis()}_$safeName")

            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(localFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: error("Nu s-a putut deschide fișierul APK selectat.")

            inspectApkFile(localFile, displayName, isSample = false)
        }

    suspend fun createAndInspectSampleApk(context: Context): LoadedApkSession =
        withContext(Dispatchers.IO) {
            val workspace = File(context.cacheDir, WORKSPACE_DIR).apply { mkdirs() }
            val sampleUnsigned = File(workspace, "sample_unsigned.apk")
            val sampleSigned = File(workspace, "QuickNotesPro_demo.apk")
            SampleApkGenerator.generateSampleApk(sampleUnsigned)
            signApkFile(context, sampleUnsigned, sampleSigned)
            sampleUnsigned.delete()
            inspectApkFile(sampleSigned, "QuickNotesPro_demo.apk", isSample = true)
        }

    suspend fun listInstalledApps(context: Context): List<InstalledAppInfo> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    launcherIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            }

            val seenPackages = HashSet<String>()
            val results = ArrayList<InstalledAppInfo>()

            for (ri in resolveInfos) {
                val appInfo = ri.activityInfo?.applicationInfo ?: continue
                val pkg = appInfo.packageName ?: continue
                if (pkg == context.packageName || !seenPackages.add(pkg)) continue

                val sourcePath = appInfo.publicSourceDir ?: appInfo.sourceDir ?: continue
                val apkFile = File(sourcePath)
                if (!apkFile.exists() || !apkFile.canRead() || apkFile.length() <= 0L) continue

                val pkgInfo = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(pkg, 0)
                    }
                }.getOrNull()

                val label = runCatching { pm.getApplicationLabel(appInfo).toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: pkg.substringAfterLast('.')
                val versionName = pkgInfo?.versionName?.takeIf { it.isNotBlank() } ?: "1.0"
                val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pkgInfo?.longVersionCode ?: 1L
                } else {
                    @Suppress("DEPRECATION")
                    pkgInfo?.versionCode?.toLong() ?: 1L
                }
                val splits = (appInfo.splitPublicSourceDirs ?: appInfo.splitSourceDirs)
                    ?.filter { path -> File(path).let { it.exists() && it.canRead() && it.length() > 0L } }
                    .orEmpty()
                val splitCount = splits.size
                val totalAppBytes = apkFile.length() + splits.sumOf { File(it).length() }
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0

                results.add(
                    InstalledAppInfo(
                        packageName = pkg,
                        appLabel = label,
                        versionName = versionName,
                        versionCode = versionCode,
                        sourceApkPath = sourcePath,
                        fileSizeBytes = totalAppBytes,
                        isSplitApk = splitCount > 0,
                        splitCount = splitCount,
                        isSystemApp = isSystem,
                        splitApkPaths = splits
                    )
                )
            }

            results.sortedWith(
                compareBy<InstalledAppInfo> { it.isSystemApp }
                    .thenBy { it.appLabel.lowercase() }
            )
        }

    suspend fun extractAndInspectInstalledApp(
        context: Context,
        app: InstalledAppInfo
    ): LoadedApkSession = withContext(Dispatchers.IO) {
        val sourceFile = File(app.sourceApkPath)
        require(sourceFile.exists() && sourceFile.canRead() && sourceFile.length() > 0L) {
            "Nu s-a putut accesa fișierul APK pentru ${app.appLabel}."
        }
        val workspace = File(context.cacheDir, WORKSPACE_DIR).apply { mkdirs() }
        val safePkg = app.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val safeVer = app.versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val displayName = "${safePkg}_v${safeVer}.apk"
        val destFile = File(workspace, "extracted_${System.currentTimeMillis()}_$displayName")

        if (app.splitApkPaths.isNotEmpty()) {
            SplitApkMerger.mergeSplitsToUniversalApk(
                baseApk = sourceFile,
                splitApks = app.splitApkPaths.map(::File),
                outputApk = destFile
            )
        } else {
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
        }

        inspectApkFile(destFile, displayName, isSample = false)
    }

    suspend fun saveInstalledAppAsApkToUri(
        context: Context,
        app: InstalledAppInfo,
        targetUri: Uri
    ) = withContext(Dispatchers.IO) {
        val sourceFile = File(app.sourceApkPath)
        require(sourceFile.exists() && sourceFile.canRead()) {
            "Fișierul APK sursă nu este accesibil."
        }
        if (app.splitApkPaths.isEmpty()) {
            copyFileToUri(context, sourceFile, targetUri)
            return@withContext
        }
        val workspace = File(context.cacheDir, WORKSPACE_DIR).apply { mkdirs() }
        val unsignedMerged = File(workspace, "merged_unsigned_${System.currentTimeMillis()}.apk")
        val signedMerged = File(workspace, "merged_signed_${System.currentTimeMillis()}.apk")
        try {
            SplitApkMerger.mergeSplitsToUniversalApk(
                baseApk = sourceFile,
                splitApks = app.splitApkPaths.map(::File),
                outputApk = unsignedMerged,
                includeLanguageSplits = true
            )
            signApkFile(context, unsignedMerged, signedMerged, 24)
            copyFileToUri(context, signedMerged, targetUri)
        } finally {
            unsignedMerged.delete()
            signedMerged.delete()
        }
    }

    fun inspectApkFile(
        apkFile: File,
        displayName: String,
        isSample: Boolean
    ): LoadedApkSession {
        require(apkFile.exists() && apkFile.length() > 0L) { "Fișierul APK este gol sau inexistent." }

        ZipFile(apkFile).use { zip ->
            val arscEntry = zip.getEntry("resources.arsc")
                ?: error("Acest APK nu conține resources.arsc.")
            val arscBytes = zip.getInputStream(arscEntry).use { it.readBytes() }
            val parsedArsc = ArscBinaryCodec.parse(arscBytes)

            val manifestEntry = zip.getEntry("AndroidManifest.xml")
            val manifestBytes = manifestEntry?.let { entry ->
                zip.getInputStream(entry).use { it.readBytes() }
            } ?: ByteArray(0)

            val manifestSummary = BinaryXmlParser.parseManifest(manifestBytes, parsedArsc)
            val entries = ArscBinaryCodec.extractTranslatableStrings(
                parsed = parsedArsc,
                excludedResIds = manifestSummary.nonUiReferencedResIds
            )
            val detectedFramework = detectFramework(zip)

            val metadata = ApkMetadata(
                fileName = displayName,
                fileSizeBytes = apkFile.length(),
                packageName = manifestSummary.packageName,
                appLabel = manifestSummary.appLabel,
                versionName = manifestSummary.versionName,
                versionCode = manifestSummary.versionCode,
                minSdk = manifestSummary.minSdk,
                targetSdk = manifestSummary.targetSdk,
                totalPoolStrings = parsedArsc.globalPool.stringCount,
                translatableCount = entries.size,
                existingLocales = parsedArsc.locales,
                isSampleApk = isSample,
                isSplitBaseApk = manifestSummary.isSplitRequired,
                detectedFramework = detectedFramework
            )

            return LoadedApkSession(
                sourceApkFile = apkFile,
                originalArscBytes = arscBytes,
                metadata = metadata,
                strings = entries
            )
        }
    }

    private fun detectFramework(zip: ZipFile): String? {
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val name = entries.nextElement().name
            when {
                name.endsWith("/libflutter.so") || name.endsWith("/libapp.so") -> return "Flutter"
                name == "assets/index.android.bundle" ||
                    name.endsWith("/libreactnativejni.so") ||
                    name.endsWith("/libhermes.so") -> return "React Native"
                name.endsWith("/libunity.so") || name.startsWith("assets/bin/Data/") -> return "Unity"
            }
        }
        return null
    }

    suspend fun buildAndSignTranslatedApk(
        context: Context,
        session: LoadedApkSession,
        entries: List<ApkStringEntry>,
        targetLanguage: TranslationTargetLanguage = TranslationTargetLanguage.RUSSIAN
    ): BuiltApkInfo = withContext(Dispatchers.IO) {
        val replacements = LinkedHashMap<Int, String>()
        for (entry in entries) {
            val translated = entry.translatedText?.trim()
            if (!translated.isNullOrEmpty() && entry.isSelectedForTranslation) {
                replacements[entry.poolIndex] = translated
            }
        }
        require(replacements.isNotEmpty()) {
            "Nu există șiruri traduse ${targetLanguage.inLanguageRo} pentru a reconstrui APK-ul."
        }

        val rebuiltArsc = ArscBinaryCodec.rewriteArsc(session.originalArscBytes, replacements)

        val workspace = File(context.cacheDir, WORKSPACE_DIR).apply { mkdirs() }
        val exportsDir = File(context.cacheDir, EXPORTS_DIR).apply { mkdirs() }
        val unsignedFile = File(workspace, "rebuilt_unsigned_${System.currentTimeMillis()}.apk")

        val baseName = session.metadata.fileName
            .removeSuffix(".apk")
            .removeSuffix(".APK")
            .removeSuffix("_RU")
            .removeSuffix("_RO")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val outputFileName = "${baseName}${targetLanguage.fileSuffix}.apk"
        val signedOutputFile = File(exportsDir, outputFileName)
        if (signedOutputFile.exists()) signedOutputFile.delete()

        val targetMinSdk = (session.metadata.minSdk.toIntOrNull() ?: 21).coerceIn(1, 36)
        repackageApkWithNewArsc(session.sourceApkFile, unsignedFile, rebuiltArsc)
        signApkFile(context, unsignedFile, signedOutputFile, targetMinSdk)
        unsignedFile.delete()

        val sha256 = computeSha256(signedOutputFile)

        BuiltApkInfo(
            outputFilePath = signedOutputFile.absolutePath,
            outputFileName = outputFileName,
            fileSizeBytes = signedOutputFile.length(),
            translatedCount = replacements.size,
            sha256Hex = sha256,
            signatureSchemes = "APK v1 + v2 + v3",
            targetLanguage = targetLanguage
        )
    }

    private fun repackageApkWithNewArsc(
        sourceApk: File,
        destUnsignedApk: File,
        newArscBytes: ByteArray
    ) {
        var currentOffset = 0L
        ZipFile(sourceApk).use { zip ->
            ZipOutputStream(BufferedOutputStream(FileOutputStream(destUnsignedApk))).use { zos ->
                // Write resources.arsc first as STORED and 4-byte aligned
                val arscName = "resources.arsc"
                val arscDataStart = currentOffset + 30L + arscName.toByteArray(StandardCharsets.UTF_8).size
                val arscPad = ((4 - (arscDataStart % 4)) % 4).toInt()
                val arscEntry = ZipEntry(arscName).apply {
                    method = ZipEntry.STORED
                    size = newArscBytes.size.toLong()
                    compressedSize = newArscBytes.size.toLong()
                    crc = CRC32().apply { update(newArscBytes) }.value
                    if (arscPad > 0) extra = ByteArray(arscPad)
                }
                zos.putNextEntry(arscEntry)
                zos.write(newArscBytes)
                zos.closeEntry()
                currentOffset += 30L + arscName.toByteArray(StandardCharsets.UTF_8).size + arscPad + newArscBytes.size

                val allEntries = zip.entries().toList().filter { entry ->
                    entry.name != "resources.arsc" && !isOldSignatureEntry(entry.name)
                }
                val storedEntries = allEntries.filter { !it.isDirectory && it.method == ZipEntry.STORED }
                val otherEntries = allEntries.filter { it.isDirectory || it.method != ZipEntry.STORED }

                for (srcEntry in storedEntries) {
                    val name = srcEntry.name
                    val rawBytes = zip.getInputStream(srcEntry).use { it.readBytes() }
                    val nameLen = name.toByteArray(StandardCharsets.UTF_8).size
                    val dataStart = currentOffset + 30L + nameLen
                    val alignBytes = if (name.endsWith(".so")) 16384L else 4L
                    val pad = ((alignBytes - (dataStart % alignBytes)) % alignBytes).toInt()
                    val newEntry = ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = rawBytes.size.toLong()
                        compressedSize = rawBytes.size.toLong()
                        crc = CRC32().apply { update(rawBytes) }.value
                        if (pad > 0) extra = ByteArray(pad)
                    }
                    zos.putNextEntry(newEntry)
                    zos.write(rawBytes)
                    zos.closeEntry()
                    currentOffset += 30L + nameLen + pad + rawBytes.size
                }

                val buffer = ByteArray(64 * 1024)
                for (srcEntry in otherEntries) {
                    val name = srcEntry.name
                    if (srcEntry.isDirectory) {
                        zos.putNextEntry(ZipEntry(name))
                        zos.closeEntry()
                        continue
                    }
                    val newEntry = ZipEntry(name).apply {
                        method = ZipEntry.DEFLATED
                    }
                    zos.putNextEntry(newEntry)
                    BufferedInputStream(zip.getInputStream(srcEntry)).use { input ->
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            zos.write(buffer, 0, read)
                        }
                    }
                    zos.closeEntry()
                }
            }
        }
    }

    private fun isOldSignatureEntry(name: String): Boolean {
        if (name == "stamp-cert-sha256") return true
        if (!name.startsWith("META-INF/")) return false
        val upper = name.uppercase()
        return upper == "META-INF/MANIFEST.MF" ||
            upper == "META-INF/STAMP-CERT-SHA256" ||
            upper.endsWith(".SF") ||
            upper.endsWith(".RSA") ||
            upper.endsWith(".DSA") ||
            upper.endsWith(".EC")
    }

    private fun signApkFile(
        context: Context,
        inputUnsigned: File,
        outputSigned: File,
        minSdkVersion: Int = 24
    ) {
        val ks = KeyStore.getInstance("PKCS12")
        context.assets.open(SIGNER_ASSET).use { stream ->
            ks.load(stream, SIGNER_PASS.toCharArray())
        }
        val privateKey = ks.getKey(SIGNER_ALIAS, SIGNER_PASS.toCharArray()) as PrivateKey
        val certChain = ks.getCertificateChain(SIGNER_ALIAS).map { it as X509Certificate }

        val signerConfig = ApkSigner.SignerConfig.Builder(
            SIGNER_ALIAS,
            privateKey,
            certChain
        ).build()

        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(inputUnsigned)
            .setOutputApk(outputSigned)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setMinSdkVersion(minSdkVersion)
            .build()
            .sign()
    }

    suspend fun copyFileToUri(context: Context, sourceFile: File, targetUri: Uri) =
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(targetUri)?.use { output ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: error("Nu s-a putut scrie fișierul APK la destinație.")
        }

    fun loadHistory(context: Context): List<TranslationProjectHistoryItem> {
        val file = File(context.filesDir, HISTORY_FILE)
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                TranslationProjectHistoryItem(
                    id = obj.getString("id"),
                    fileName = obj.getString("fileName"),
                    packageName = obj.getString("packageName"),
                    appLabel = obj.getString("appLabel"),
                    totalStrings = obj.getInt("totalStrings"),
                    translatedStrings = obj.getInt("translatedStrings"),
                    timestampMillis = obj.getLong("timestampMillis"),
                    outputFileName = obj.optString("outputFileName").takeIf { it.isNotBlank() },
                    targetLanguageCode = obj.optString("targetLanguageCode", "RU").ifBlank { "RU" }
                )
            }
        }.getOrDefault(emptyList())
    }

    fun appendHistory(context: Context, item: TranslationProjectHistoryItem) {
        val existing = loadHistory(context).filterNot { it.id == item.id }
        val updated = (listOf(item) + existing).take(20)
        val arr = JSONArray()
        for (entry in updated) {
            arr.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("fileName", entry.fileName)
                    put("packageName", entry.packageName)
                    put("appLabel", entry.appLabel)
                    put("totalStrings", entry.totalStrings)
                    put("translatedStrings", entry.translatedStrings)
                    put("timestampMillis", entry.timestampMillis)
                    put("outputFileName", entry.outputFileName ?: "")
                    put("targetLanguageCode", entry.targetLanguageCode)
                }
            )
        }
        File(context.filesDir, HISTORY_FILE).writeText(arr.toString())
    }

    fun clearHistory(context: Context) {
        File(context.filesDir, HISTORY_FILE).delete()
    }

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(32 * 1024)
            var read: Int
            while (fis.read(buf).also { read = it } != -1) {
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    return cursor.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}
