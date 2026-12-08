package com.example.apk

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lightweight parser for compiled Android binary XML (`AndroidManifest.xml`)
 * to extract package name, app label, versionName, versionCode, minSdk, and targetSdk.
 */
object BinaryXmlParser {

    private const val RES_XML_TYPE = 0x0003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102

    private const val TYPE_STRING = 0x03
    private const val TYPE_REFERENCE = 0x01
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11

    data class ManifestSummary(
        val packageName: String,
        val appLabel: String,
        val versionName: String,
        val versionCode: String,
        val minSdk: String,
        val targetSdk: String,
        val nonUiReferencedResIds: Set<Int> = emptySet(),
        val isSplitRequired: Boolean = false
    )

    fun parseManifest(
        manifestBytes: ByteArray,
        parsedArsc: ArscBinaryCodec.ParsedArsc?
    ): ManifestSummary {
        if (manifestBytes.size < 16) {
            return ManifestSummary("unknown.package", "APK", "1.0", "1", "-", "-")
        }
        val buf = ByteBuffer.wrap(manifestBytes).order(ByteOrder.LITTLE_ENDIAN)
        val rootType = buf.getShort(0).toInt() and 0xFFFF
        if (rootType != RES_XML_TYPE) {
            return ManifestSummary("unknown.package", "APK", "1.0", "1", "-", "-")
        }
        val rootHeaderSize = buf.getShort(2).toInt() and 0xFFFF
        val rootSize = minOf(manifestBytes.size, buf.getInt(4))

        var stringPool: ArscBinaryCodec.ParsedStringPool? = null
        var packageName = "unknown.package"
        var appLabel = ""
        var versionName = "1.0"
        var versionCode = "1"
        var minSdk = "-"
        var targetSdk = "-"
        val nonUiRefs = HashSet<Int>()
        var isSplitRequired = false

        var offset = rootHeaderSize
        while (offset + 8 <= rootSize) {
            val chunkType = buf.getShort(offset).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize <= 0 || offset + chunkSize > rootSize) break

            if (chunkType == RES_STRING_POOL_TYPE && stringPool == null) {
                stringPool = ArscBinaryCodec.readStringPool(manifestBytes, offset)
            } else if (chunkType == RES_XML_START_ELEMENT_TYPE && offset + 36 <= rootSize) {
                val nameIdx = buf.getInt(offset + 20)
                val attrStart = buf.getShort(offset + 24).toInt() and 0xFFFF
                val attrSize = buf.getShort(offset + 26).toInt() and 0xFFFF
                val attrCount = buf.getShort(offset + 28).toInt() and 0xFFFF
                val elementName = stringPool?.strings?.getOrNull(nameIdx).orEmpty()

                val attrsBase = offset + 16 + attrStart
                for (a in 0 until attrCount) {
                    val attrOff = attrsBase + a * attrSize
                    if (attrOff + 20 > offset + chunkSize) break
                    val attrNameIdx = buf.getInt(attrOff + 4)
                    val rawValIdx = buf.getInt(attrOff + 8)
                    val valueType = manifestBytes[attrOff + 15].toInt() and 0xFF
                    val valueData = buf.getInt(attrOff + 16)
                    val attrName = stringPool?.strings?.getOrNull(attrNameIdx).orEmpty()

                    if (valueType == TYPE_REFERENCE && valueData != 0) {
                        if (attrName != "label" && attrName != "description") {
                            nonUiRefs.add(valueData)
                        }
                    }

                    val stringVal = when {
                        valueType == TYPE_STRING && rawValIdx >= 0 ->
                            stringPool?.strings?.getOrNull(rawValIdx)
                        valueType == TYPE_STRING && valueData >= 0 ->
                            stringPool?.strings?.getOrNull(valueData)
                        valueType == TYPE_REFERENCE -> {
                            val poolIdx = parsedArsc?.idToPoolIndex?.get(valueData)
                            if (poolIdx != null) parsedArsc.globalPool.strings.getOrNull(poolIdx) else null
                        }
                        valueType == TYPE_INT_DEC || valueType == TYPE_INT_HEX -> valueData.toString()
                        else -> null
                    }

                    when (elementName) {
                        "manifest" -> when (attrName) {
                            "package" -> if (!stringVal.isNullOrBlank()) packageName = stringVal
                            "versionName" -> if (!stringVal.isNullOrBlank()) versionName = stringVal
                            "versionCode" -> if (!stringVal.isNullOrBlank()) versionCode = stringVal
                            "isSplitRequired" -> if (valueData != 0) isSplitRequired = true
                            "requiredSplitTypes" -> if (!stringVal.isNullOrBlank()) isSplitRequired = true
                        }
                        "uses-sdk" -> when (attrName) {
                            "minSdkVersion" -> if (!stringVal.isNullOrBlank()) minSdk = stringVal
                            "targetSdkVersion" -> if (!stringVal.isNullOrBlank()) targetSdk = stringVal
                        }
                        "application" -> if (attrName == "label" && !stringVal.isNullOrBlank()) {
                            appLabel = stringVal
                        }
                    }
                }
            }

            offset += chunkSize
        }

        if (appLabel.isBlank()) {
            val appNamePoolIdx = parsedArsc?.keyToPoolIndex?.get("app_name")
            appLabel = if (appNamePoolIdx != null) {
                parsedArsc.globalPool.strings.getOrNull(appNamePoolIdx).orEmpty()
            } else {
                packageName.substringAfterLast('.')
            }
        }

        return ManifestSummary(
            packageName = packageName,
            appLabel = appLabel.ifBlank { "Android App" },
            versionName = versionName,
            versionCode = versionCode,
            minSdk = minSdk,
            targetSdk = targetSdk,
            nonUiReferencedResIds = nonUiRefs,
            isSplitRequired = isSplitRequired
        )
    }
}
