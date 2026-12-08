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
}
