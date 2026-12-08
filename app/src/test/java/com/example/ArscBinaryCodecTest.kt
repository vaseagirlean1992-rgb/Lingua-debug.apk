package com.example

import com.example.apk.ApkPipeline
import com.example.apk.ApkStringEntry
import com.example.apk.ArscBinaryCodec
import com.example.apk.BinaryXmlParser
import com.example.apk.SampleApkGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipFile

class ArscBinaryCodecTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sampleApk_parseRewriteAndReparseRussianStrings_preservesStructure() {
        val apkFile = tempFolder.newFile("demo.apk")
        SampleApkGenerator.generateSampleApk(apkFile)

        val session = ApkPipeline.inspectApkFile(apkFile, "demo.apk", isSample = true)
        assertEquals("com.demo.notespro", session.metadata.packageName)
        assertEquals("QuickNotes Pro", session.metadata.appLabel)
        assertEquals("2.4.0", session.metadata.versionName)
        assertEquals(18, session.strings.size)

        val createNote = session.strings.first { it.keyName == "btn_create_note" }
        val settingsTitle = session.strings.first { it.keyName == "settings_title" }
        val deleteConfirm = session.strings.first { it.keyName == "delete_confirm_message" }

        val replacements = mapOf(
            createNote.poolIndex to "Создать заметку",
            settingsTitle.poolIndex to "Настройки",
            deleteConfirm.poolIndex to "Удалить «%1\$s» навсегда? Это действие нельзя отменить."
        )

        val rewrittenArsc = ArscBinaryCodec.rewriteArsc(session.originalArscBytes, replacements)
        val reparsed = ArscBinaryCodec.parse(rewrittenArsc)

        assertEquals(session.metadata.totalPoolStrings, reparsed.globalPool.stringCount)
        assertEquals("Создать заметку", reparsed.globalPool.strings[createNote.poolIndex])
        assertEquals("Настройки", reparsed.globalPool.strings[settingsTitle.poolIndex])
        assertEquals(
            "Удалить «%1\$s» навсегда? Это действие нельзя отменить.",
            reparsed.globalPool.strings[deleteConfirm.poolIndex]
        )

        ZipFile(apkFile).use { zip ->
            val manifestBytes = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes()
            val manifest = BinaryXmlParser.parseManifest(manifestBytes, reparsed)
            assertEquals("com.demo.notespro", manifest.packageName)
            assertEquals("24", manifest.minSdk)
            assertEquals("35", manifest.targetSdk)
        }
    }

    @Test
    fun placeholderValidation_detectsMismatchedSpecifiers() {
        val valid = ApkStringEntry(
            poolIndex = 0,
            resourceId = 1,
            keyName = "msg",
            typeName = "string",
            localeTag = "default",
            originalText = "Delete %1\$s (%d items)",
            translatedText = "Удалить %1\$s (%d элементов)"
        )
        assertFalse(valid.hasPlaceholderWarning)

        val invalid = valid.copy(translatedText = "Удалить элемент")
        assertTrue(invalid.hasPlaceholderWarning)
    }

    @Test
    fun styledStringPool_rewriteShorterAndLongerPreservesTwoTrailingEndSentinels() {
        val originalBytes = buildMinimalArsc(
            isUtf8 = true,
            strings = listOf("Hello world and friends", "b", "i", "Plain text"),
            styles = listOf(
                listOf(
                    ArscBinaryCodec.StyleSpan(nameIndex = 1, firstChar = 6, lastChar = 10),
                    ArscBinaryCodec.StyleSpan(nameIndex = 2, firstChar = 16, lastChar = 22)
                )
            )
        )

        val parsed = ArscBinaryCodec.parse(originalBytes)
        assertEquals(1, parsed.globalPool.styleCount)
        assertEquals(2, parsed.globalPool.styles[0].size)

        // Shorter translation than original spans
        val shorter = ArscBinaryCodec.rewriteArsc(originalBytes, mapOf(0 to "Привет"))
        val shorterParsed = ArscBinaryCodec.parse(shorter)
        assertEquals("Привет", shorterParsed.globalPool.strings[0])
        assertEquals(1, shorterParsed.globalPool.styleCount)
        assertEquals(5, shorterParsed.globalPool.styles[0][1].lastChar)
        assertEndsWithTwoMinusOnes(shorter, shorterParsed.globalPool)

        // Longer translation with Cyrillic
        val longer = ArscBinaryCodec.rewriteArsc(
            originalBytes,
            mapOf(0 to "Здравствуйте дорогие друзья и товарищи")
        )
        val longerParsed = ArscBinaryCodec.parse(longer)
        assertEquals("Здравствуйте дорогие друзья и товарищи", longerParsed.globalPool.strings[0])
        assertEquals(6, longerParsed.globalPool.styles[0][0].firstChar)
        assertEndsWithTwoMinusOnes(longer, longerParsed.globalPool)
    }

    @Test
    fun utf16StringPool_rewriteRussianPreservesCyrillic() {
        val originalBytes = buildMinimalArsc(
            isUtf8 = false,
            strings = listOf("Download", "Settings"),
            styles = emptyList()
        )
        val parsed = ArscBinaryCodec.parse(originalBytes)
        assertFalse(parsed.globalPool.isUtf8)

        val rewritten = ArscBinaryCodec.rewriteArsc(originalBytes, mapOf(0 to "Скачать"))
        val reparsed = ArscBinaryCodec.parse(rewritten)
        assertFalse(reparsed.globalPool.isUtf8)
        assertEquals("Скачать", reparsed.globalPool.strings[0])
        assertEquals("Settings", reparsed.globalPool.strings[1])
    }

    @Test
    fun extractTranslatableStrings_excludesManifestNonUiResIdsAndStyleTags() {
        val parsed = ArscBinaryCodec.ParsedArsc(
            packageCount = 1,
            globalPool = ArscBinaryCodec.ParsedStringPool(
                offset = 12,
                headerSize = 28,
                chunkSize = 100,
                stringCount = 3,
                styleCount = 1,
                flags = 256,
                strings = listOf("Hello World", "b", "com.example.provider"),
                styles = listOf(listOf(ArscBinaryCodec.StyleSpan(1, 0, 4)))
            ),
            resourceRefs = mapOf(
                0 to ArscBinaryCodec.ResourceRef(0, 0x7f010000, "welcome", "string", "default"),
                1 to ArscBinaryCodec.ResourceRef(1, 0x7f010001, "tag_b", "string", "default"),
                2 to ArscBinaryCodec.ResourceRef(2, 0x7f010002, "provider_auth", "string", "default")
            ),
            keyToPoolIndex = emptyMap(),
            idToPoolIndex = emptyMap(),
            locales = emptyList()
        )

        val extracted = ArscBinaryCodec.extractTranslatableStrings(
            parsed = parsed,
            excludedResIds = setOf(0x7f010002)
        )
        assertEquals(1, extracted.size)
        assertEquals("welcome", extracted[0].keyName)
    }

    private fun assertEndsWithTwoMinusOnes(arsc: ByteArray, pool: ArscBinaryCodec.ParsedStringPool) {
        val poolEnd = pool.offset + pool.chunkSize
        val buf = java.nio.ByteBuffer.wrap(arsc).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(-1, buf.getInt(poolEnd - 4))
        assertEquals(-1, buf.getInt(poolEnd - 8))
    }

    private fun buildMinimalArsc(
        isUtf8: Boolean,
        strings: List<String>,
        styles: List<List<ArscBinaryCodec.StyleSpan>>
    ): ByteArray {
        val headerSize = 28
        val flags = if (isUtf8) 0x100 else 0
        val strOffsets = IntArray(strings.size)
        val strData = java.io.ByteArrayOutputStream()
        for (i in strings.indices) {
            strOffsets[i] = strData.size()
            val s = strings[i]
            if (isUtf8) {
                val b = s.toByteArray(Charsets.UTF_8)
                strData.write(s.length)
                strData.write(b.size)
                strData.write(b)
                strData.write(0)
            } else {
                strData.write(s.length and 0xFF)
                strData.write((s.length ushr 8) and 0xFF)
                strData.write(s.toByteArray(Charsets.UTF_16LE))
                strData.write(0)
                strData.write(0)
            }
        }
        while (strData.size() % 4 != 0) strData.write(0)
        val strBytes = strData.toByteArray()

        val styleOffsets = IntArray(styles.size)
        val styleData = java.io.ByteArrayOutputStream()
        if (styles.isNotEmpty()) {
            for (i in styles.indices) {
                styleOffsets[i] = styleData.size()
                for (span in styles[i]) {
                    writeIntLE(styleData, span.nameIndex)
                    writeIntLE(styleData, span.firstChar)
                    writeIntLE(styleData, span.lastChar)
                }
                writeIntLE(styleData, -1)
            }
            writeIntLE(styleData, -1)
            writeIntLE(styleData, -1)
        }
        val styleBytes = styleData.toByteArray()

        val stringsStart = headerSize + strings.size * 4 + styles.size * 4
        val stylesStart = if (styles.isNotEmpty()) stringsStart + strBytes.size else 0
        val poolSize = stringsStart + strBytes.size + styleBytes.size
        val tableSize = 12 + poolSize

        val buf = java.nio.ByteBuffer.allocate(tableSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0x0002)
        buf.putShort(12)
        buf.putInt(tableSize)
        buf.putInt(1)

        buf.putShort(0x0001)
        buf.putShort(headerSize.toShort())
        buf.putInt(poolSize)
        buf.putInt(strings.size)
        buf.putInt(styles.size)
        buf.putInt(flags)
        buf.putInt(stringsStart)
        buf.putInt(stylesStart)
        strOffsets.forEach { buf.putInt(it) }
        styleOffsets.forEach { buf.putInt(it) }
        buf.put(strBytes)
        buf.put(styleBytes)
        return buf.array()
    }

    private fun writeIntLE(out: java.io.ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    @Test
    fun splitApkMerger_mergesBaseAndSplitResourcesAndLibs() {
        val baseApk = tempFolder.newFile("base.apk")
        val splitLibApk = tempFolder.newFile("split_config.arm64_v8a.apk")
        val splitResApk = tempFolder.newFile("split_config.xxhdpi.apk")
        val mergedApk = tempFolder.newFile("merged_universal.apk")

        // Generate base APK with SampleApkGenerator
        SampleApkGenerator.generateSampleApk(baseApk)

        // Create ABI split with a STORED native library
        java.util.zip.ZipOutputStream(java.io.FileOutputStream(splitLibApk)).use { zos ->
            val soBytes = ByteArray(1024) { 0x7F }
            val soEntry = java.util.zip.ZipEntry("lib/arm64-v8a/libnative.so").apply {
                method = java.util.zip.ZipEntry.STORED
                size = soBytes.size.toLong()
                compressedSize = soBytes.size.toLong()
                crc = java.util.zip.CRC32().apply { update(soBytes) }.value
            }
            zos.putNextEntry(soEntry)
            zos.write(soBytes)
            zos.closeEntry()
        }

        // Create resource split with density-specific asset & arsc table
        val splitArsc = buildMinimalArsc(
            isUtf8 = true,
            strings = listOf("res/drawable-xxhdpi-v4/hero.png"),
            styles = emptyList()
        )
        java.util.zip.ZipOutputStream(java.io.FileOutputStream(splitResApk)).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("res/drawable-xxhdpi-v4/hero.png"))
            zos.write(byteArrayOf(1, 2, 3, 4))
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("resources.arsc").apply {
                method = java.util.zip.ZipEntry.STORED
                size = splitArsc.size.toLong()
                compressedSize = splitArsc.size.toLong()
                crc = java.util.zip.CRC32().apply { update(splitArsc) }.value
            })
            zos.write(splitArsc)
            zos.closeEntry()
        }

        com.example.apk.SplitApkMerger.mergeSplitsToUniversalApk(
            baseApk = baseApk,
            splitApks = listOf(splitLibApk, splitResApk),
            outputApk = mergedApk
        )

        assertTrue(mergedApk.exists() && mergedApk.length() > baseApk.length())
        ZipFile(mergedApk).use { zip ->
            assertTrue(zip.getEntry("lib/arm64-v8a/libnative.so") != null)
            assertTrue(zip.getEntry("res/drawable-xxhdpi-v4/hero.png") != null)
            assertTrue(zip.getEntry("resources.arsc") != null)
            val arsc = zip.getInputStream(zip.getEntry("resources.arsc")).readBytes()
            val parsed = ArscBinaryCodec.parse(arsc)
            assertTrue(parsed.globalPool.stringCount > 0)
        }
    }

    @Test
    fun compactEntriesAndLocaleShadowing_parseAndRewrite_clearsAndRedirectsOverrides() {
        val originalArsc = buildMultiLocaleCompactArsc()
        val parsed = ArscBinaryCodec.parse(originalArsc)
        assertTrue(parsed.locales.contains("ro"))
        assertTrue(parsed.locales.contains("ru"))

        val extracted = ArscBinaryCodec.extractTranslatableStrings(parsed)
        val keys = extracted.map { it.keyName }.toSet()
        assertTrue("compact entry s_home must be extracted", "s_home" in keys)
        assertTrue("compact entry s_settings must be extracted", "s_settings" in keys)

        val homeEntry = extracted.first { it.keyName == "s_home" }
        val settingsEntry = extracted.first { it.keyName == "s_settings" }
        assertEquals("default", homeEntry.localeTag)
        assertEquals("default", settingsEntry.localeTag)

        val rewritten = ArscBinaryCodec.rewriteArsc(
            originalArscBytes = originalArsc,
            replacements = mapOf(
                homeEntry.poolIndex to "Главная",
                settingsEntry.poolIndex to "Настройки"
            )
        )
        val reparsed = ArscBinaryCodec.parse(rewritten)
        assertEquals("Главная", reparsed.globalPool.strings[homeEntry.poolIndex])
        assertEquals("Настройки", reparsed.globalPool.strings[settingsEntry.poolIndex])

        // Non-sparse 'ro' override must no longer shadow 's_home', and sparse 'ru' must point to 's_settings' default poolIndex
        assertFalse(reparsed.resourceRefs.values.any { it.localeTag == "ro" && it.resourceId == homeEntry.resourceId })
        val ruOverride = reparsed.resourceRefs.values.firstOrNull { it.localeTag == "ru" && it.resourceId == settingsEntry.resourceId }
        if (ruOverride != null) {
            assertEquals("Настройки", reparsed.globalPool.strings[ruOverride.poolIndex])
        }
    }

    private fun buildMultiLocaleCompactArsc(): ByteArray {
        // Pool indices: 0="Home", 1="Settings", 2="Acasă" (ro), 3="Settings" duplicate / EN stub in ru
        val globalPoolBytes = buildStringPoolChunk(
            listOf("Home", "Settings", "Acasă", "StubSettings")
        )
        val typePoolBytes = buildStringPoolChunk(listOf("string"))
        val keyPoolBytes = buildStringPoolChunk(listOf("s_home", "s_settings"))

        // TypeSpec chunk: 2 entries
        val typeSpec = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0202)
            putShort(16)
            putInt(24)
            put(1) // typeId=1
            put(0)
            putShort(0)
            putInt(2)
            putInt(0)
            putInt(0)
        }.array()

        // Default compact chunk (OFFSET16 + FLAG_COMPACT=0x0008): 2 entries
        val defaultType = buildTypeChunk(
            headerFlags = 0x02, // OFFSET16
            lang = 0,
            entryCount = 2,
            offsets = shortArrayOf(0, 2),
            entriesData = byteArrayOf(
                // Entry 0: key=0 (uint16), flags=0x0308 (type=string, FLAG_COMPACT), data=0
                0x00, 0x00, 0x08, 0x03, 0x00, 0x00, 0x00, 0x00,
                // Entry 1: key=1 (uint16), flags=0x0308, data=1
                0x01, 0x00, 0x08, 0x03, 0x01, 0x00, 0x00, 0x00
            )
        )

        // 'ro' compact chunk overriding entry 0 ('Acasă', poolIndex 2) and NO_ENTRY (0xFFFF) for entry 1
        val roLang = ('r'.code) or ('o'.code shl 8)
        val roType = buildTypeChunk(
            headerFlags = 0x02, // OFFSET16
            lang = roLang,
            entryCount = 2,
            offsets = shortArrayOf(0, 0xFFFF.toShort()),
            entriesData = byteArrayOf(
                0x00, 0x00, 0x08, 0x03, 0x02, 0x00, 0x00, 0x00
            )
        )

        // 'ru' sparse chunk overriding entry 1 ('StubSettings', poolIndex 3)
        val ruLang = ('r'.code) or ('u'.code shl 8)
        val ruSparseOffsets = byteArrayOf(
            // entryIndex=1 (uint16), relOffset16=0 (uint16)
            0x01, 0x00, 0x00, 0x00
        )
        val ruType = buildSparseTypeChunk(
            lang = ruLang,
            sparseOffsets = ruSparseOffsets,
            entriesData = byteArrayOf(
                0x01, 0x00, 0x08, 0x03, 0x03, 0x00, 0x00, 0x00
            )
        )

        val pkgHeaderSize = 288
        val pkgSize = pkgHeaderSize + typePoolBytes.size + keyPoolBytes.size +
            typeSpec.size + defaultType.size + roType.size + ruType.size
        val pkgBuf = java.nio.ByteBuffer.allocate(pkgSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        pkgBuf.putShort(0x0200)
        pkgBuf.putShort(pkgHeaderSize.toShort())
        pkgBuf.putInt(pkgSize)
        pkgBuf.putInt(0x7F)
        pkgBuf.put(ByteArray(256)) // name
        pkgBuf.putInt(pkgHeaderSize) // typeStrings rel
        pkgBuf.putInt(1)
        pkgBuf.putInt(pkgHeaderSize + typePoolBytes.size) // keyStrings rel
        pkgBuf.putInt(2)
        pkgBuf.putInt(0) // typeIdOffset
        pkgBuf.put(typePoolBytes)
        pkgBuf.put(keyPoolBytes)
        pkgBuf.put(typeSpec)
        pkgBuf.put(defaultType)
        pkgBuf.put(roType)
        pkgBuf.put(ruType)
        val pkgBytes = pkgBuf.array()

        val tableSize = 12 + globalPoolBytes.size + pkgBytes.size
        val tableBuf = java.nio.ByteBuffer.allocate(tableSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        tableBuf.putShort(0x0002)
        tableBuf.putShort(12)
        tableBuf.putInt(tableSize)
        tableBuf.putInt(1)
        tableBuf.put(globalPoolBytes)
        tableBuf.put(pkgBytes)
        return tableBuf.array()
    }

    private fun buildStringPoolChunk(strings: List<String>): ByteArray {
        val headerSize = 28
        val strOffsets = IntArray(strings.size)
        val strData = java.io.ByteArrayOutputStream()
        for (i in strings.indices) {
            strOffsets[i] = strData.size()
            val b = strings[i].toByteArray(Charsets.UTF_8)
            strData.write(strings[i].length)
            strData.write(b.size)
            strData.write(b)
            strData.write(0)
        }
        while (strData.size() % 4 != 0) strData.write(0)
        val strBytes = strData.toByteArray()
        val stringsStart = headerSize + strings.size * 4
        val poolSize = stringsStart + strBytes.size
        return java.nio.ByteBuffer.allocate(poolSize).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0001)
            putShort(headerSize.toShort())
            putInt(poolSize)
            putInt(strings.size)
            putInt(0)
            putInt(0x100) // UTF8
            putInt(stringsStart)
            putInt(0)
            strOffsets.forEach { putInt(it) }
            put(strBytes)
        }.array()
    }

    private fun buildTypeChunk(
        headerFlags: Int,
        lang: Int,
        entryCount: Int,
        offsets: ShortArray,
        entriesData: ByteArray
    ): ByteArray {
        val chunkHeader = 84
        val offsetsPad = ((offsets.size * 2) + 3) and 3.inv()
        val entriesStart = chunkHeader + offsetsPad
        val totalSize = entriesStart + entriesData.size
        return java.nio.ByteBuffer.allocate(totalSize).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0201)
            putShort(chunkHeader.toShort())
            putInt(totalSize)
            put(1) // typeId
            put(headerFlags.toByte())
            putShort(0)
            putInt(entryCount)
            putInt(entriesStart)
            putInt(64) // ResTable_config.size
            putInt(0) // imsi
            putShort(lang.toShort())
            putShort(0) // country
            position(chunkHeader)
            offsets.forEach { putShort(it) }
            position(entriesStart)
            put(entriesData)
        }.array()
    }

    private fun buildSparseTypeChunk(
        lang: Int,
        sparseOffsets: ByteArray,
        entriesData: ByteArray
    ): ByteArray {
        val chunkHeader = 84
        val entriesStart = chunkHeader + sparseOffsets.size
        val totalSize = entriesStart + entriesData.size
        return java.nio.ByteBuffer.allocate(totalSize).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0201)
            putShort(chunkHeader.toShort())
            putInt(totalSize)
            put(1) // typeId
            put(0x01) // TYPE_FLAG_SPARSE
            putShort(0)
            putInt(sparseOffsets.size / 4)
            putInt(entriesStart)
            putInt(64)
            putInt(0)
            putShort(lang.toShort())
            putShort(0)
            position(chunkHeader)
            put(sparseOffsets)
            position(entriesStart)
            put(entriesData)
        }.array()
    }

    @Test
    fun romanianDiacritics_rewriteAndParse_preservesUtf8AndUtf16AndLanguageCodes() {
        val sampleRo = "Descarcă și salvează fișiere în siguranță — ĂÂÎȘȚăâîșț"
        val utf8Bytes = buildMinimalArsc(
            isUtf8 = true,
            strings = listOf("Download and save files safely"),
            styles = emptyList()
        )
        val utf8Parsed = ArscBinaryCodec.parse(ArscBinaryCodec.rewriteArsc(utf8Bytes, mapOf(0 to sampleRo)))
        assertEquals(sampleRo, utf8Parsed.globalPool.strings[0])

        val utf16Bytes = buildMinimalArsc(
            isUtf8 = false,
            strings = listOf("Download and save files safely"),
            styles = emptyList()
        )
        val utf16Parsed = ArscBinaryCodec.parse(ArscBinaryCodec.rewriteArsc(utf16Bytes, mapOf(0 to sampleRo)))
        assertEquals(sampleRo, utf16Parsed.globalPool.strings[0])

        assertEquals("_RO", com.example.apk.TranslationTargetLanguage.ROMANIAN.fileSuffix)
        assertEquals("_RU", com.example.apk.TranslationTargetLanguage.RUSSIAN.fileSuffix)
        assertEquals(
            com.example.apk.TranslationTargetLanguage.ROMANIAN,
            com.example.apk.TranslationTargetLanguage.fromCode("RO")
        )
    }
}
