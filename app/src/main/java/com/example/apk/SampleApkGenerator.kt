package com.example.apk

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Generates a valid minimal binary `.apk` with genuine `AndroidManifest.xml` (binary XML)
 * and `resources.arsc` (`RES_TABLE_TYPE` + string pool + package + type chunks)
 * so users can test the full English -> Russian APK translation and signing pipeline immediately.
 */
object SampleApkGenerator {

    private val SAMPLE_STRINGS = linkedMapOf(
        "app_name" to "QuickNotes Pro",
        "welcome_headline" to "Capture every idea effortlessly",
        "welcome_subtitle" to "Organize notes, checklists, and voice memos in one fast workspace.",
        "btn_create_note" to "Create Note",
        "btn_save" to "Save Changes",
        "btn_cancel" to "Cancel",
        "btn_delete" to "Delete",
        "search_placeholder" to "Search notes or tags...",
        "empty_notes_hint" to "You have no notes yet. Tap the button below to add your first note.",
        "delete_confirm_message" to "Delete \"%1\$s\" permanently? This action cannot be undone.",
        "items_count" to "%d items selected",
        "settings_title" to "Settings",
        "settings_dark_mode" to "Dark Appearance",
        "settings_auto_backup" to "Automatic Cloud Backup",
        "sync_status_ok" to "All notes synced %1\$s ago",
        "error_network_retry" to "Connection lost. Check your internet and try again.",
        "pro_badge_label" to "Pro Workspace Active",
        "export_markdown_action" to "Export as Markdown"
    )

    fun generateSampleApk(targetFile: File): File {
        targetFile.parentFile?.mkdirs()
        val arscBytes = buildSampleArsc()
        val manifestBytes = buildSampleBinaryManifest()

        ZipOutputStream(FileOutputStream(targetFile)).use { zos ->
            // Store resources.arsc uncompressed
            val arscEntry = ZipEntry("resources.arsc").apply {
                method = ZipEntry.STORED
                size = arscBytes.size.toLong()
                compressedSize = arscBytes.size.toLong()
                crc = CRC32().apply { update(arscBytes) }.value
            }
            zos.putNextEntry(arscEntry)
            zos.write(arscBytes)
            zos.closeEntry()

            val manifestEntry = ZipEntry("AndroidManifest.xml")
            zos.putNextEntry(manifestEntry)
            zos.write(manifestBytes)
            zos.closeEntry()
        }
        return targetFile
    }

    private fun buildSampleArsc(): ByteArray {
        val globalStrings = SAMPLE_STRINGS.values.toList()
        val keys = SAMPLE_STRINGS.keys.toList()

        val globalPool = buildStringPoolChunk(globalStrings, utf8 = true)
        val typeStringsPool = buildStringPoolChunk(listOf("string"), utf8 = true)
        val keyStringsPool = buildStringPoolChunk(keys, utf8 = true)

        // Build RES_TABLE_TYPE_TYPE chunk (typeId = 1 -> "string")
        val typeHeaderSize = 84 // standard ResTable_type header with 64-byte ResTable_config
        val entryCount = keys.size
        val offsetsSize = entryCount * 4
        val entriesStart = typeHeaderSize + offsetsSize

        val entriesOut = ByteArrayOutputStream()
        val entryOffsets = IntArray(entryCount)
        for (i in 0 until entryCount) {
            entryOffsets[i] = entriesOut.size()
            // ResTable_entry (8 bytes): size=8, flags=0, keyIndex=i
            writeShortLE(entriesOut, 8)
            writeShortLE(entriesOut, 0)
            writeIntLE(entriesOut, i)
            // Res_value (8 bytes): size=8, res0=0, dataType=TYPE_STRING(3), data=i
            writeShortLE(entriesOut, 8)
            entriesOut.write(0)
            entriesOut.write(0x03)
            writeIntLE(entriesOut, i)
        }
        val entriesBytes = entriesOut.toByteArray()
        val typeChunkSize = entriesStart + entriesBytes.size

        val typeBuf = ByteBuffer.allocate(typeChunkSize).order(ByteOrder.LITTLE_ENDIAN)
        typeBuf.putShort(0x0201.toShort()) // RES_TABLE_TYPE_TYPE
        typeBuf.putShort(typeHeaderSize.toShort())
        typeBuf.putInt(typeChunkSize)
        typeBuf.put(1.toByte()) // id = 1 ("string")
        typeBuf.put(0.toByte()) // flags = 0
        typeBuf.putShort(0.toShort()) // reserved
        typeBuf.putInt(entryCount)
        typeBuf.putInt(entriesStart)
        // ResTable_config (64 bytes starting at offset 20, first int is size=64)
        typeBuf.putInt(20, 64)
        for (i in 0 until entryCount) {
            typeBuf.putInt(typeHeaderSize + i * 4, entryOffsets[i])
        }
        typeBuf.position(entriesStart)
        typeBuf.put(entriesBytes)
        val typeChunk = typeBuf.array()

        // Package chunk header = 288 bytes
        val pkgHeaderSize = 288
        val typeStringsOffset = pkgHeaderSize
        val keyStringsOffset = typeStringsOffset + typeStringsPool.size
        val pkgSize = pkgHeaderSize + typeStringsPool.size + keyStringsPool.size + typeChunk.size

        val pkgBuf = ByteBuffer.allocate(pkgSize).order(ByteOrder.LITTLE_ENDIAN)
        pkgBuf.putShort(0x0200.toShort()) // RES_TABLE_PACKAGE_TYPE
        pkgBuf.putShort(pkgHeaderSize.toShort())
        pkgBuf.putInt(pkgSize)
        pkgBuf.putInt(0x7F) // packageId
        // package name (128 UTF-16 chars = 256 bytes at offset 12)
        val pkgNameBytes = "com.demo.notespro".toByteArray(StandardCharsets.UTF_16LE)
        pkgBuf.position(12)
        pkgBuf.put(pkgNameBytes.copyOf(minOf(pkgNameBytes.size, 256)))
        pkgBuf.putInt(268, typeStringsOffset)
        pkgBuf.putInt(272, 1) // lastPublicType
        pkgBuf.putInt(276, keyStringsOffset)
        pkgBuf.putInt(280, keys.size) // lastPublicKey
        pkgBuf.position(pkgHeaderSize)
        pkgBuf.put(typeStringsPool)
        pkgBuf.put(keyStringsPool)
        pkgBuf.put(typeChunk)
        val pkgChunk = pkgBuf.array()

        val tableHeaderSize = 12
        val totalSize = tableHeaderSize + globalPool.size + pkgChunk.size
        val tableBuf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        tableBuf.putShort(0x0002.toShort()) // RES_TABLE_TYPE
        tableBuf.putShort(tableHeaderSize.toShort())
        tableBuf.putInt(totalSize)
        tableBuf.putInt(1) // packageCount
        tableBuf.put(globalPool)
        tableBuf.put(pkgChunk)
        return tableBuf.array()
    }

    private fun buildSampleBinaryManifest(): ByteArray {
        val strings = listOf(
            "manifest",
            "package",
            "com.demo.notespro",
            "versionName",
            "2.4.0",
            "versionCode",
            "uses-sdk",
            "minSdkVersion",
            "targetSdkVersion",
            "application",
            "label"
        )
        val poolChunk = buildStringPoolChunk(strings, utf8 = true)

        val bodyOut = ByteArrayOutputStream()
        // <manifest package="com.demo.notespro" versionName="2.4.0" versionCode=24>
        writeStartElement(
            bodyOut,
            nameIdx = 0,
            attrs = listOf(
                AttrSpec(1, 2, 0x03, 2),
                AttrSpec(3, 4, 0x03, 4),
                AttrSpec(5, -1, 0x10, 24)
            )
        )
        // <uses-sdk minSdkVersion=24 targetSdkVersion=35 />
        writeStartElement(
            bodyOut,
            nameIdx = 6,
            attrs = listOf(
                AttrSpec(7, -1, 0x10, 24),
                AttrSpec(8, -1, 0x10, 35)
            )
        )
        writeEndElement(bodyOut, 6)
        // <application label=@string/app_name (0x7f010000)>
        writeStartElement(
            bodyOut,
            nameIdx = 9,
            attrs = listOf(
                AttrSpec(10, -1, 0x01, 0x7F010000)
            )
        )
        writeEndElement(bodyOut, 9)
        writeEndElement(bodyOut, 0)

        val bodyBytes = bodyOut.toByteArray()
        val totalSize = 8 + poolChunk.size + bodyBytes.size
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0x0003.toShort()) // RES_XML_TYPE
        buf.putShort(8.toShort())
        buf.putInt(totalSize)
        buf.put(poolChunk)
        buf.put(bodyBytes)
        return buf.array()
    }

    private data class AttrSpec(
        val nameIdx: Int,
        val rawValueIdx: Int,
        val valueType: Int,
        val valueData: Int
    )

    private fun writeStartElement(out: ByteArrayOutputStream, nameIdx: Int, attrs: List<AttrSpec>) {
        val chunkSize = 36 + attrs.size * 20
        val buf = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0x0102.toShort()) // RES_XML_START_ELEMENT_TYPE
        buf.putShort(16.toShort())
        buf.putInt(chunkSize)
        buf.putInt(1) // lineNumber
        buf.putInt(-1) // comment
        buf.putInt(-1) // ns
        buf.putInt(nameIdx)
        buf.putShort(20.toShort()) // attributeStart
        buf.putShort(20.toShort()) // attributeSize
        buf.putShort(attrs.size.toShort())
        buf.putShort(0.toShort()) // idIndex
        buf.putShort(0.toShort()) // classIndex
        buf.putShort(0.toShort()) // styleIndex
        for (a in attrs) {
            buf.putInt(-1) // ns
            buf.putInt(a.nameIdx)
            buf.putInt(a.rawValueIdx)
            buf.putShort(8.toShort()) // size
            buf.put(0.toByte()) // res0
            buf.put(a.valueType.toByte())
            buf.putInt(a.valueData)
        }
        out.write(buf.array())
    }

    private fun writeEndElement(out: ByteArrayOutputStream, nameIdx: Int) {
        val buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0x0103.toShort()) // RES_XML_END_ELEMENT_TYPE
        buf.putShort(16.toShort())
        buf.putInt(24)
        buf.putInt(1)
        buf.putInt(-1)
        buf.putInt(-1)
        buf.putInt(nameIdx)
        out.write(buf.array())
    }

    private fun buildStringPoolChunk(strings: List<String>, utf8: Boolean): ByteArray {
        val headerSize = 28
        val count = strings.size
        val offsets = IntArray(count)
        val dataOut = ByteArrayOutputStream()
        for (i in 0 until count) {
            offsets[i] = dataOut.size()
            val s = strings[i]
            val bytes = s.toByteArray(StandardCharsets.UTF_8)
            val u16 = s.length
            val u8 = bytes.size
            if (u16 >= 0x80) {
                dataOut.write(((u16 ushr 8) and 0x7F) or 0x80)
                dataOut.write(u16 and 0xFF)
            } else {
                dataOut.write(u16)
            }
            if (u8 >= 0x80) {
                dataOut.write(((u8 ushr 8) and 0x7F) or 0x80)
                dataOut.write(u8 and 0xFF)
            } else {
                dataOut.write(u8)
            }
            dataOut.write(bytes)
            dataOut.write(0)
        }
        while (dataOut.size() % 4 != 0) dataOut.write(0)
        val dataBytes = dataOut.toByteArray()
        val stringsStart = headerSize + count * 4
        val totalSize = stringsStart + dataBytes.size

        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0x0001.toShort())
        buf.putShort(headerSize.toShort())
        buf.putInt(totalSize)
        buf.putInt(count)
        buf.putInt(0) // styleCount
        buf.putInt(if (utf8) (1 shl 8) else 0)
        buf.putInt(stringsStart)
        buf.putInt(0)
        for (off in offsets) buf.putInt(off)
        buf.put(dataBytes)
        return buf.array()
    }

    private fun writeShortLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
