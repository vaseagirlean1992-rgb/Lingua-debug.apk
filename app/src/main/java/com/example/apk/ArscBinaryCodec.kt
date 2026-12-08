package com.example.apk

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin binary codec for Android's compiled `resources.arsc` table.
 *
 * Parses the global `RES_STRING_POOL_TYPE` and `RES_TABLE_PACKAGE_TYPE` chunks
 * to map string pool indices to resource keys, types (`string`, `plurals`, `array`),
 * and locale configs, and rebuilds `resources.arsc` with translated Russian strings
 * while preserving every pool index and 4-byte chunk alignment.
 */
object ArscBinaryCodec {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_TABLE_TYPE = 0x0002
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200
    private const val RES_TABLE_TYPE_TYPE = 0x0201

    private const val FLAG_SORTED = 1 shl 0
    private const val FLAG_UTF8 = 1 shl 8

    private const val TYPE_ENTRY_COMPLEX = 0x0001
    private const val TYPE_ENTRY_COMPACT = 0x0008
    private const val TYPE_FLAG_SPARSE = 0x01
    private const val TYPE_FLAG_OFFSET16 = 0x02
    private const val RES_VALUE_TYPE_STRING = 0x03

    data class StyleSpan(
        val nameIndex: Int,
        val firstChar: Int,
        val lastChar: Int
    )

    data class ParsedStringPool(
        val offset: Int,
        val headerSize: Int,
        val chunkSize: Int,
        val stringCount: Int,
        val styleCount: Int,
        val flags: Int,
        val strings: List<String>,
        val styles: List<List<StyleSpan>>
    ) {
        val isUtf8: Boolean get() = (flags and FLAG_UTF8) != 0
    }

    data class ResourceRef(
        val poolIndex: Int,
        val resourceId: Int,
        val keyName: String,
        val typeName: String,
        val localeTag: String
    )

    data class ParsedArsc(
        val packageCount: Int,
        val globalPool: ParsedStringPool,
        val resourceRefs: Map<Int, ResourceRef>,
        val keyToPoolIndex: Map<String, Int>,
        val idToPoolIndex: Map<Int, Int>,
        val locales: List<String>
    )

    fun parse(arscBytes: ByteArray): ParsedArsc {
        require(arscBytes.size >= 12) { "resources.arsc este prea mic (${arscBytes.size} octeți)." }
        val buf = ByteBuffer.wrap(arscBytes).order(ByteOrder.LITTLE_ENDIAN)

        val tableType = buf.getShort(0).toInt() and 0xFFFF
        require(tableType == RES_TABLE_TYPE) {
            "Antet resources.arsc invalid: 0x${tableType.toString(16)}"
        }
        val tableHeaderSize = buf.getShort(2).toInt() and 0xFFFF
        val tableSize = buf.getInt(4)
        val packageCount = buf.getInt(8)

        val globalPool = readStringPool(arscBytes, tableHeaderSize)

        val resourceRefs = LinkedHashMap<Int, ResourceRef>()
        val keyToPoolIndex = LinkedHashMap<String, Int>()
        val idToPoolIndex = LinkedHashMap<Int, Int>()
        val localeSet = LinkedHashSet<String>()

        var offset = tableHeaderSize + globalPool.chunkSize
        val limit = minOf(arscBytes.size, tableSize)

        while (offset + 8 <= limit) {
            val chunkType = buf.getShort(offset).toInt() and 0xFFFF
            val chunkHeaderSize = buf.getShort(offset + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize <= 0 || offset + chunkSize > arscBytes.size) break

            if (chunkType == RES_TABLE_PACKAGE_TYPE && offset + 284 <= arscBytes.size) {
                parsePackageChunk(
                    bytes = arscBytes,
                    buf = buf,
                    pkgOffset = offset,
                    pkgHeaderSize = chunkHeaderSize,
                    pkgEnd = offset + chunkSize,
                    globalPool = globalPool,
                    outRefs = resourceRefs,
                    outKeyToPool = keyToPoolIndex,
                    outIdToPool = idToPoolIndex,
                    outLocales = localeSet
                )
            }
            offset += chunkSize
        }

        return ParsedArsc(
            packageCount = packageCount,
            globalPool = globalPool,
            resourceRefs = resourceRefs,
            keyToPoolIndex = keyToPoolIndex,
            idToPoolIndex = idToPoolIndex,
            locales = localeSet.toList()
        )
    }

    fun extractTranslatableStrings(
        parsed: ParsedArsc,
        excludedResIds: Set<Int> = emptySet()
    ): List<ApkStringEntry> {
        val entries = ArrayList<ApkStringEntry>()
        val seenIndices = HashSet<Int>()
        val styleTagIndices = parsed.globalPool.styles
            .asSequence()
            .flatten()
            .map { it.nameIndex }
            .toHashSet()

        if (parsed.resourceRefs.isNotEmpty()) {
            for ((poolIndex, ref) in parsed.resourceRefs) {
                if (poolIndex !in parsed.globalPool.strings.indices) continue
                if (poolIndex in styleTagIndices) continue
                if (ref.resourceId in excludedResIds) continue
                if (!seenIndices.add(poolIndex)) continue
                val text = parsed.globalPool.strings[poolIndex]
                if (!isTranslatableCandidate(text, ref.keyName, ref.typeName, ref.localeTag)) continue
                entries.add(
                    ApkStringEntry(
                        poolIndex = poolIndex,
                        resourceId = ref.resourceId,
                        keyName = ref.keyName,
                        typeName = ref.typeName,
                        localeTag = ref.localeTag,
                        originalText = text
                    )
                )
            }
        }

        // Fallback if package chunks were sparse/obfuscated and yielded nothing
        if (entries.isEmpty()) {
            parsed.globalPool.strings.forEachIndexed { idx, text ->
                if (idx in styleTagIndices) return@forEachIndexed
                val key = "str_$idx"
                if (isTranslatableCandidate(text, key, "string", "default")) {
                    entries.add(
                        ApkStringEntry(
                            poolIndex = idx,
                            resourceId = 0x7F000000 or idx,
                            keyName = key,
                            typeName = "string",
                            localeTag = "default",
                            originalText = text
                        )
                    )
                }
            }
        }

        return entries
    }

    fun rewriteArsc(
        originalArscBytes: ByteArray,
        replacements: Map<Int, String>
    ): ByteArray {
        if (replacements.isEmpty()) return originalArscBytes

        val buf = ByteBuffer.wrap(originalArscBytes).order(ByteOrder.LITTLE_ENDIAN)
        val tableType = buf.getShort(0).toInt() and 0xFFFF
        require(tableType == RES_TABLE_TYPE) { "Antet resources.arsc invalid" }

        val tableHeaderSize = buf.getShort(2).toInt() and 0xFFFF
        val globalPool = readStringPool(originalArscBytes, tableHeaderSize)

        val newPoolBytes = encodeStringPool(globalPool, replacements)
        val tailOffset = tableHeaderSize + globalPool.chunkSize
        val tailLength = (originalArscBytes.size - tailOffset).coerceAtLeast(0)
        val newTotalSize = tableHeaderSize + newPoolBytes.size + tailLength

        val out = ByteArray(newTotalSize)
        // Copy ResTable_header
        System.arraycopy(originalArscBytes, 0, out, 0, tableHeaderSize)
        // Copy rebuilt global string pool
        System.arraycopy(newPoolBytes, 0, out, tableHeaderSize, newPoolBytes.size)
        // Copy package chunks verbatim (all pool indices remain identical)
        if (tailLength > 0) {
            System.arraycopy(originalArscBytes, tailOffset, out, tableHeaderSize + newPoolBytes.size, tailLength)
        }

        // Update ResTable_header.size
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        outBuf.putInt(4, newTotalSize)

        // Prevent locale shadowing (e.g. values-ro, values-en-rGB, partial values-ru)
        // for any resource whose default entry was translated into Russian.
        suppressShadowingLocales(
            arsc = out,
            buf = outBuf,
            packagesStartOffset = tableHeaderSize + newPoolBytes.size,
            replacements = replacements
        )

        return out
    }

    private fun suppressShadowingLocales(
        arsc: ByteArray,
        buf: ByteBuffer,
        packagesStartOffset: Int,
        replacements: Map<Int, String>
    ) {
        var offset = packagesStartOffset
        val limit = arsc.size

        while (offset + 8 <= limit) {
            val chunkType = buf.getShort(offset).toInt() and 0xFFFF
            val chunkHeaderSize = buf.getShort(offset + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize <= 0 || offset + chunkSize > limit) break

            if (chunkType == RES_TABLE_PACKAGE_TYPE && offset + 284 <= limit) {
                suppressShadowingInPackage(
                    arsc = arsc,
                    buf = buf,
                    pkgOffset = offset,
                    pkgHeaderSize = chunkHeaderSize,
                    pkgEnd = offset + chunkSize,
                    replacements = replacements
                )
            }
            offset += chunkSize
        }
    }

    private data class TypeChunkMeta(
        val offset: Int,
        val headerSize: Int,
        val end: Int,
        val typeId: Int,
        val flags: Int,
        val entryCount: Int,
        val entriesStart: Int,
        val localeTag: String
    )

    private fun suppressShadowingInPackage(
        arsc: ByteArray,
        buf: ByteBuffer,
        pkgOffset: Int,
        pkgHeaderSize: Int,
        pkgEnd: Int,
        replacements: Map<Int, String>
    ) {
        val packageId = buf.getInt(pkgOffset + 8)
        val typeStringsRel = buf.getInt(pkgOffset + 268)
        val typeStrings = if (typeStringsRel > 0 && pkgOffset + typeStringsRel + 28 <= pkgEnd) {
            readStringPool(arsc, pkgOffset + typeStringsRel).strings
        } else emptyList()

        val stringTypeChunks = ArrayList<TypeChunkMeta>()
        var offset = pkgOffset + pkgHeaderSize
        while (offset + 8 <= pkgEnd) {
            val chunkType = buf.getShort(offset).toInt() and 0xFFFF
            val chunkHeaderSize = buf.getShort(offset + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize <= 0 || offset + chunkSize > pkgEnd) break

            if (chunkType == RES_TABLE_TYPE_TYPE && offset + 24 <= pkgEnd) {
                val typeId = arsc[offset + 8].toInt() and 0xFF
                val typeName = typeStrings.getOrNull(typeId - 1) ?: "type_$typeId"
                if (typeName == "string" || typeName == "plurals" || typeName == "array") {
                    stringTypeChunks.add(
                        TypeChunkMeta(
                            offset = offset,
                            headerSize = chunkHeaderSize,
                            end = offset + chunkSize,
                            typeId = typeId,
                            flags = arsc[offset + 9].toInt() and 0xFF,
                            entryCount = buf.getInt(offset + 12),
                            entriesStart = buf.getInt(offset + 16),
                            localeTag = readConfigLocale(arsc, buf, offset + 20)
                        )
                    )
                }
            }
            offset += chunkSize
        }

        if (stringTypeChunks.isEmpty()) return

        // Pass 1: collect all resource IDs whose default locale entries were translated
        val defaultSimplePoolByResId = HashMap<Int, Int>()
        val defaultComplexItemsByResId = HashMap<Int, List<Pair<Int, Int>>>()

        for (chunk in stringTypeChunks) {
            if (chunk.localeTag != "default") continue
            val isSparse = (chunk.flags and TYPE_FLAG_SPARSE) != 0
            val isOffset16 = (chunk.flags and TYPE_FLAG_OFFSET16) != 0
            val offsetsArrayStart = chunk.offset + chunk.headerSize
            val dataStart = chunk.offset + chunk.entriesStart

            for (i in 0 until chunk.entryCount) {
                val entryIdxAndRel = readTypeEntrySlot(buf, chunk.end, offsetsArrayStart, i, isSparse, isOffset16)
                    ?: continue
                val entryIndex = entryIdxAndRel.first
                val entryOff = dataStart + entryIdxAndRel.second
                if (entryOff + 8 > chunk.end) continue

                val resId = (packageId shl 24) or (chunk.typeId shl 16) or (entryIndex and 0xFFFF)
                val entryFlags = buf.getShort(entryOff + 2).toInt() and 0xFFFF

                if ((entryFlags and TYPE_ENTRY_COMPACT) != 0) {
                    val dataType = arsc[entryOff + 3].toInt() and 0xFF
                    val data = buf.getInt(entryOff + 4)
                    if (dataType == RES_VALUE_TYPE_STRING && data in replacements) {
                        defaultSimplePoolByResId[resId] = data
                    }
                } else if ((entryFlags and TYPE_ENTRY_COMPLEX) == 0) {
                    val entrySize = buf.getShort(entryOff).toInt() and 0xFFFF
                    val valOff = entryOff + entrySize
                    if (valOff + 8 <= chunk.end) {
                        val dataType = arsc[valOff + 3].toInt() and 0xFF
                        val data = buf.getInt(valOff + 4)
                        if (dataType == RES_VALUE_TYPE_STRING && data in replacements) {
                            defaultSimplePoolByResId[resId] = data
                        }
                    }
                } else {
                    val entrySize = buf.getShort(entryOff).toInt() and 0xFFFF
                    if (entrySize >= 16 && entryOff + entrySize <= chunk.end) {
                        val count = buf.getInt(entryOff + 12)
                        val items = ArrayList<Pair<Int, Int>>()
                        var anyTranslated = false
                        var mapOff = entryOff + entrySize
                        for (m in 0 until count.coerceAtMost(256)) {
                            if (mapOff + 12 > chunk.end) break
                            val mapName = buf.getInt(mapOff)
                            val dataType = arsc[mapOff + 7].toInt() and 0xFF
                            val data = buf.getInt(mapOff + 8)
                            if (dataType == RES_VALUE_TYPE_STRING) {
                                items.add(mapName to data)
                                if (data in replacements) anyTranslated = true
                            }
                            mapOff += 12
                        }
                        if (anyTranslated && items.isNotEmpty()) {
                            defaultComplexItemsByResId[resId] = items
                        }
                    }
                }
            }
        }

        if (defaultSimplePoolByResId.isEmpty() && defaultComplexItemsByResId.isEmpty()) return

        // Pass 2: clear or redirect non-default locale overrides so Android resolves to default Russian strings
        for (chunk in stringTypeChunks) {
            if (chunk.localeTag == "default") continue
            val isSparse = (chunk.flags and TYPE_FLAG_SPARSE) != 0
            val isOffset16 = (chunk.flags and TYPE_FLAG_OFFSET16) != 0
            val offsetsArrayStart = chunk.offset + chunk.headerSize
            val dataStart = chunk.offset + chunk.entriesStart

            for (i in 0 until chunk.entryCount) {
                val entryIdxAndRel = readTypeEntrySlot(buf, chunk.end, offsetsArrayStart, i, isSparse, isOffset16)
                    ?: continue
                val entryIndex = entryIdxAndRel.first
                val resId = (packageId shl 24) or (chunk.typeId shl 16) or (entryIndex and 0xFFFF)

                val isTranslatedSimple = resId in defaultSimplePoolByResId
                val isTranslatedComplex = resId in defaultComplexItemsByResId
                if (!isTranslatedSimple && !isTranslatedComplex) continue

                if (!isSparse) {
                    if (isOffset16) {
                        buf.putShort(offsetsArrayStart + i * 2, 0xFFFF.toShort())
                    } else {
                        buf.putInt(offsetsArrayStart + i * 4, -1)
                    }
                } else {
                    // Sparse tables cannot use NO_ENTRY offsets; redirect pool indices directly to the translated default string
                    val entryOff = dataStart + entryIdxAndRel.second
                    if (entryOff + 8 > chunk.end) continue
                    val entryFlags = buf.getShort(entryOff + 2).toInt() and 0xFFFF

                    if ((entryFlags and TYPE_ENTRY_COMPACT) != 0) {
                        val dataType = arsc[entryOff + 3].toInt() and 0xFF
                        val targetPoolIdx = defaultSimplePoolByResId[resId]
                        if (dataType == RES_VALUE_TYPE_STRING && targetPoolIdx != null) {
                            buf.putInt(entryOff + 4, targetPoolIdx)
                        }
                    } else if ((entryFlags and TYPE_ENTRY_COMPLEX) == 0) {
                        val entrySize = buf.getShort(entryOff).toInt() and 0xFFFF
                        val valOff = entryOff + entrySize
                        val targetPoolIdx = defaultSimplePoolByResId[resId]
                        if (valOff + 8 <= chunk.end && targetPoolIdx != null) {
                            val dataType = arsc[valOff + 3].toInt() and 0xFF
                            if (dataType == RES_VALUE_TYPE_STRING) {
                                buf.putInt(valOff + 4, targetPoolIdx)
                            }
                        }
                    } else {
                        val entrySize = buf.getShort(entryOff).toInt() and 0xFFFF
                        val defaultItems = defaultComplexItemsByResId[resId]
                        if (entrySize >= 16 && entryOff + entrySize <= chunk.end && !defaultItems.isNullOrEmpty()) {
                            val fallbackPoolIdx = defaultItems.firstOrNull { it.second in replacements }?.second
                                ?: defaultItems.first().second
                            val count = buf.getInt(entryOff + 12)
                            var mapOff = entryOff + entrySize
                            for (m in 0 until count.coerceAtMost(256)) {
                                if (mapOff + 12 > chunk.end) break
                                val mapName = buf.getInt(mapOff)
                                val dataType = arsc[mapOff + 7].toInt() and 0xFF
                                if (dataType == RES_VALUE_TYPE_STRING) {
                                    val targetPoolIdx = defaultItems.firstOrNull { it.first == mapName }?.second
                                        ?: fallbackPoolIdx
                                    buf.putInt(mapOff + 8, targetPoolIdx)
                                }
                                mapOff += 12
                            }
                        }
                    }
                }
            }
        }
    }

    private fun readTypeEntrySlot(
        buf: ByteBuffer,
        typeEnd: Int,
        offsetsArrayStart: Int,
        slotIndex: Int,
        isSparse: Boolean,
        isOffset16: Boolean
    ): Pair<Int, Int>? {
        return when {
            isSparse -> {
                val itemOff = offsetsArrayStart + slotIndex * 4
                if (itemOff + 4 > typeEnd) return null
                val entryIndex = buf.getShort(itemOff).toInt() and 0xFFFF
                val relOffset = (buf.getShort(itemOff + 2).toInt() and 0xFFFF) * 4
                entryIndex to relOffset
            }
            isOffset16 -> {
                val itemOff = offsetsArrayStart + slotIndex * 2
                if (itemOff + 2 > typeEnd) return null
                val raw = buf.getShort(itemOff).toInt() and 0xFFFF
                if (raw == 0xFFFF) return null
                slotIndex to (raw * 4)
            }
            else -> {
                val itemOff = offsetsArrayStart + slotIndex * 4
                if (itemOff + 4 > typeEnd) return null
                val raw = buf.getInt(itemOff)
                if (raw == -1) return null
                slotIndex to raw
            }
        }
    }

    private fun parsePackageChunk(
        bytes: ByteArray,
        buf: ByteBuffer,
        pkgOffset: Int,
        pkgHeaderSize: Int,
        pkgEnd: Int,
        globalPool: ParsedStringPool,
        outRefs: MutableMap<Int, ResourceRef>,
        outKeyToPool: MutableMap<String, Int>,
        outIdToPool: MutableMap<Int, Int>,
        outLocales: MutableSet<String>
    ) {
        val packageId = buf.getInt(pkgOffset + 8)
        val typeStringsRel = buf.getInt(pkgOffset + 268)
        val keyStringsRel = buf.getInt(pkgOffset + 276)

        val typeStrings = if (typeStringsRel > 0 && pkgOffset + typeStringsRel + 28 <= pkgEnd) {
            readStringPool(bytes, pkgOffset + typeStringsRel).strings
        } else emptyList()

        val keyStrings = if (keyStringsRel > 0 && pkgOffset + keyStringsRel + 28 <= pkgEnd) {
            readStringPool(bytes, pkgOffset + keyStringsRel).strings
        } else emptyList()

        var offset = pkgOffset + pkgHeaderSize
        while (offset + 8 <= pkgEnd) {
            val chunkType = buf.getShort(offset).toInt() and 0xFFFF
            val chunkHeaderSize = buf.getShort(offset + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize <= 0 || offset + chunkSize > pkgEnd) break

            if (chunkType == RES_TABLE_TYPE_TYPE && offset + 24 <= pkgEnd) {
                parseTypeChunk(
                    bytes = bytes,
                    buf = buf,
                    typeOffset = offset,
                    typeHeaderSize = chunkHeaderSize,
                    typeEnd = offset + chunkSize,
                    packageId = packageId,
                    typeStrings = typeStrings,
                    keyStrings = keyStrings,
                    globalPool = globalPool,
                    outRefs = outRefs,
                    outKeyToPool = outKeyToPool,
                    outIdToPool = outIdToPool,
                    outLocales = outLocales
                )
            }

            offset += chunkSize
        }
    }

    private fun parseTypeChunk(
        bytes: ByteArray,
        buf: ByteBuffer,
        typeOffset: Int,
        typeHeaderSize: Int,
        typeEnd: Int,
        packageId: Int,
        typeStrings: List<String>,
        keyStrings: List<String>,
        globalPool: ParsedStringPool,
        outRefs: MutableMap<Int, ResourceRef>,
        outKeyToPool: MutableMap<String, Int>,
        outIdToPool: MutableMap<Int, Int>,
        outLocales: MutableSet<String>
    ) {
        val typeId = bytes[typeOffset + 8].toInt() and 0xFF
        val flags = bytes[typeOffset + 9].toInt() and 0xFF
        val entryCount = buf.getInt(typeOffset + 12)
        val entriesStart = buf.getInt(typeOffset + 16)

        val typeName = typeStrings.getOrNull(typeId - 1) ?: "type_$typeId"
        val localeTag = readConfigLocale(bytes, buf, typeOffset + 20)
        if (localeTag != "default") {
            outLocales.add(localeTag)
        }

        if (typeName != "string" && typeName != "plurals" && typeName != "array") {
            return
        }

        val isSparse = (flags and TYPE_FLAG_SPARSE) != 0
        val isOffset16 = (flags and TYPE_FLAG_OFFSET16) != 0
        val offsetsArrayStart = typeOffset + typeHeaderSize
        val dataStart = typeOffset + entriesStart

        fun recordRef(poolIdx: Int, ref: ResourceRef) {
            val existing = outRefs[poolIdx]
            if (existing == null) {
                outRefs[poolIdx] = ref
            } else if (ref.localeTag == "default" && existing.localeTag != "default") {
                outRefs[poolIdx] = ref
            } else if (ref.localeTag.startsWith("en") &&
                existing.localeTag != "default" && !existing.localeTag.startsWith("en")
            ) {
                outRefs[poolIdx] = ref
            }
        }

        for (i in 0 until entryCount) {
            val entryIdxAndRel = readTypeEntrySlot(buf, typeEnd, offsetsArrayStart, i, isSparse, isOffset16)
                ?: continue
            val entryIndex = entryIdxAndRel.first
            val entryOff = dataStart + entryIdxAndRel.second
            if (entryOff + 8 > typeEnd) continue

            val entryFlags = buf.getShort(entryOff + 2).toInt() and 0xFFFF
            val resId = (packageId shl 24) or (typeId shl 16) or (entryIndex and 0xFFFF)

            if ((entryFlags and TYPE_ENTRY_COMPACT) != 0) {
                val keyIndex = buf.getShort(entryOff).toInt() and 0xFFFF
                val keyName = keyStrings.getOrNull(keyIndex) ?: "res_$entryIndex"
                val dataType = bytes[entryOff + 3].toInt() and 0xFF
                val data = buf.getInt(entryOff + 4)
                if (dataType == RES_VALUE_TYPE_STRING && data in globalPool.strings.indices) {
                    outIdToPool.putIfAbsent(resId, data)
                    if (localeTag == "default" || localeTag.startsWith("en")) {
                        outKeyToPool.putIfAbsent(keyName, data)
                    }
                    recordRef(
                        data,
                        ResourceRef(
                            poolIndex = data,
                            resourceId = resId,
                            keyName = keyName,
                            typeName = typeName,
                            localeTag = localeTag
                        )
                    )
                }
            } else {
                val entrySize = buf.getShort(entryOff).toInt() and 0xFFFF
                val keyIndex = buf.getInt(entryOff + 4)
                val keyName = keyStrings.getOrNull(keyIndex) ?: "res_${entryIndex}"

                if ((entryFlags and TYPE_ENTRY_COMPLEX) == 0) {
                    val valOff = entryOff + entrySize
                    if (valOff + 8 <= typeEnd) {
                        val dataType = bytes[valOff + 3].toInt() and 0xFF
                        val data = buf.getInt(valOff + 4)
                        if (dataType == RES_VALUE_TYPE_STRING && data in globalPool.strings.indices) {
                            outIdToPool.putIfAbsent(resId, data)
                            if (localeTag == "default" || localeTag.startsWith("en")) {
                                outKeyToPool.putIfAbsent(keyName, data)
                            }
                            recordRef(
                                data,
                                ResourceRef(
                                    poolIndex = data,
                                    resourceId = resId,
                                    keyName = keyName,
                                    typeName = typeName,
                                    localeTag = localeTag
                                )
                            )
                        }
                    }
                } else {
                    // Complex entry (plurals / array): ResTable_map_entry is 16 bytes (parent at +8, count at +12)
                    if (entrySize >= 16 && entryOff + entrySize <= typeEnd) {
                        val count = buf.getInt(entryOff + 12)
                        var mapOff = entryOff + entrySize
                        for (m in 0 until count.coerceAtMost(256)) {
                            if (mapOff + 12 > typeEnd) break
                            val dataType = bytes[mapOff + 7].toInt() and 0xFF
                            val data = buf.getInt(mapOff + 8)
                            if (dataType == RES_VALUE_TYPE_STRING && data in globalPool.strings.indices) {
                                recordRef(
                                    data,
                                    ResourceRef(
                                        poolIndex = data,
                                        resourceId = resId,
                                        keyName = "${keyName}[$m]",
                                        typeName = typeName,
                                        localeTag = localeTag
                                    )
                                )
                            }
                            mapOff += 12
                        }
                    }
                }
            }
        }
    }

    private fun readConfigLocale(bytes: ByteArray, buf: ByteBuffer, configOffset: Int): String {
        if (configOffset + 12 > bytes.size) return "default"
        val configSize = buf.getInt(configOffset)
        if (configSize < 12) return "default"
        val l0 = bytes[configOffset + 8].toInt() and 0xFF
        val l1 = bytes[configOffset + 9].toInt() and 0xFF
        val lang = decodePackedCode(l0, l1)
        val c0 = bytes[configOffset + 10].toInt() and 0xFF
        val c1 = bytes[configOffset + 11].toInt() and 0xFF
        val country = decodePackedCode(c0, c1)
        return when {
            lang.isEmpty() && country.isEmpty() -> "default"
            country.isEmpty() -> lang
            lang.isEmpty() -> country
            else -> "$lang-$country"
        }
    }

    private fun decodePackedCode(b0: Int, b1: Int): String {
        if (b0 == 0 && b1 == 0) return ""
        return if ((b0 and 0x80) == 0) {
            // Standard 2-char ASCII
            buildString {
                if (b0 in 0x20..0x7E) append(b0.toChar())
                if (b1 in 0x20..0x7E) append(b1.toChar())
            }
        } else {
            // Packed 3-char ISO 639-2
            val c1 = ((b1 and 0x1F) + 'a'.code).toChar()
            val c2 = ((((b0 and 0x03) shl 3) or ((b1 and 0xE0) ushr 5)) + 'a'.code).toChar()
            val c3 = (((b0 and 0x7C) ushr 2) + 'a'.code).toChar()
            "$c1$c2$c3"
        }
    }

    fun readStringPool(bytes: ByteArray, poolOffset: Int): ParsedStringPool {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val chunkType = buf.getShort(poolOffset).toInt() and 0xFFFF
        require(chunkType == RES_STRING_POOL_TYPE) {
            "Expected RES_STRING_POOL_TYPE at $poolOffset, got 0x${chunkType.toString(16)}"
        }

        val headerSize = buf.getShort(poolOffset + 2).toInt() and 0xFFFF
        val chunkSize = buf.getInt(poolOffset + 4)
        val stringCount = buf.getInt(poolOffset + 8)
        val styleCount = buf.getInt(poolOffset + 12)
        val flags = buf.getInt(poolOffset + 16)
        val stringsStart = buf.getInt(poolOffset + 20)
        val stylesStart = buf.getInt(poolOffset + 24)
        val isUtf8 = (flags and FLAG_UTF8) != 0

        val offsetsBase = poolOffset + headerSize
        val stringDataBase = poolOffset + stringsStart
        val strings = ArrayList<String>(stringCount)

        for (i in 0 until stringCount) {
            val relOff = buf.getInt(offsetsBase + i * 4)
            val strOff = stringDataBase + relOff
            if (strOff >= bytes.size) {
                strings.add("")
                continue
            }
            if (isUtf8) {
                var pos = strOff
                // Read UTF-16 char length (1 or 2 bytes)
                val u16First = bytes[pos++].toInt() and 0xFF
                if ((u16First and 0x80) != 0 && pos < bytes.size) {
                    pos++
                }
                // Read UTF-8 byte length (1 or 2 bytes)
                val u8First = bytes[pos++].toInt() and 0xFF
                val u8Len = if ((u8First and 0x80) != 0 && pos < bytes.size) {
                    val u8Second = bytes[pos++].toInt() and 0xFF
                    ((u8First and 0x7F) shl 8) or u8Second
                } else {
                    u8First
                }
                val safeLen = u8Len.coerceIn(0, (bytes.size - pos).coerceAtLeast(0))
                strings.add(String(bytes, pos, safeLen, StandardCharsets.UTF_8))
            } else {
                var pos = strOff
                val u16First = buf.getShort(pos).toInt() and 0xFFFF
                pos += 2
                val u16Len = if ((u16First and 0x8000) != 0 && pos + 2 <= bytes.size) {
                    val u16Second = buf.getShort(pos).toInt() and 0xFFFF
                    pos += 2
                    ((u16First and 0x7FFF) shl 16) or u16Second
                } else {
                    u16First
                }
                val byteLen = (u16Len * 2).coerceIn(0, (bytes.size - pos).coerceAtLeast(0))
                strings.add(String(bytes, pos, byteLen, StandardCharsets.UTF_16LE))
            }
        }

        val styles = ArrayList<List<StyleSpan>>(styleCount)
        if (styleCount > 0 && stylesStart > 0) {
            val styleOffsetsBase = offsetsBase + stringCount * 4
            val styleDataBase = poolOffset + stylesStart
            val poolEnd = poolOffset + chunkSize
            for (i in 0 until styleCount) {
                val relOff = buf.getInt(styleOffsetsBase + i * 4)
                if (relOff < 0) {
                    styles.add(emptyList())
                    continue
                }
                var pos = styleDataBase + relOff
                val spans = ArrayList<StyleSpan>()
                while (pos + 4 <= poolEnd) {
                    val nameIdx = buf.getInt(pos)
                    if (nameIdx == -1) break
                    if (pos + 12 > poolEnd) break
                    val firstChar = buf.getInt(pos + 4)
                    val lastChar = buf.getInt(pos + 8)
                    spans.add(StyleSpan(nameIdx, firstChar, lastChar))
                    pos += 12
                }
                styles.add(spans)
            }
        }

        return ParsedStringPool(
            offset = poolOffset,
            headerSize = headerSize,
            chunkSize = chunkSize,
            stringCount = stringCount,
            styleCount = styleCount,
            flags = flags,
            strings = strings,
            styles = styles
        )
    }

    private fun encodeStringPool(
        pool: ParsedStringPool,
        replacements: Map<Int, String>
    ): ByteArray {
        val finalStrings = List(pool.stringCount) { i -> replacements[i] ?: pool.strings[i] }
        return encodeStringPoolWithList(pool, finalStrings)
    }

    internal fun encodeStringPoolWithList(
        pool: ParsedStringPool,
        finalStrings: List<String>
    ): ByteArray {
        val headerSize = 28
        val stringCount = finalStrings.size
        val styleCount = pool.styleCount
        // Clear SORTED_FLAG if strings are modified, keep UTF8_FLAG
        val newFlags = pool.flags and FLAG_SORTED.inv()
        val isUtf8 = (newFlags and FLAG_UTF8) != 0

        val stringOffsets = IntArray(stringCount)
        val stringDataOut = ByteArrayOutputStream()

        for (i in 0 until stringCount) {
            val s = finalStrings[i]
            stringOffsets[i] = stringDataOut.size()
            if (isUtf8) {
                writeUtf8String(stringDataOut, s)
            } else {
                writeUtf16String(stringDataOut, s)
            }
        }

        // Pad string data to 4-byte alignment
        while (stringDataOut.size() % 4 != 0) {
            stringDataOut.write(0)
        }
        val stringDataBytes = stringDataOut.toByteArray()

        val styleOffsets = IntArray(styleCount)
        val styleDataOut = ByteArrayOutputStream()
        if (styleCount > 0) {
            for (i in 0 until styleCount) {
                styleOffsets[i] = styleDataOut.size()
                val strLen = finalStrings.getOrNull(i)?.length ?: 0
                val spans = pool.styles.getOrNull(i).orEmpty()
                for (span in spans) {
                    if (strLen > 0 && span.nameIndex in finalStrings.indices) {
                        val first = span.firstChar.coerceIn(0, strLen - 1)
                        val last = span.lastChar.coerceIn(first, strLen - 1)
                        writeIntLE(styleDataOut, span.nameIndex)
                        writeIntLE(styleDataOut, first)
                        writeIntLE(styleDataOut, last)
                    }
                }
                // End-of-spans marker 0xFFFFFFFF
                writeIntLE(styleDataOut, -1)
            }
            // AOSP ResStringPool requires two trailing END (-1) sentinels at the end of the style pool.
            writeIntLE(styleDataOut, -1)
            writeIntLE(styleDataOut, -1)
            while (styleDataOut.size() % 4 != 0) {
                styleDataOut.write(0)
            }
        }
        val styleDataBytes = styleDataOut.toByteArray()

        val stringsStart = headerSize + stringCount * 4 + styleCount * 4
        val stylesStart = if (styleCount > 0) stringsStart + stringDataBytes.size else 0
        val totalSize = stringsStart + stringDataBytes.size + styleDataBytes.size

        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(RES_STRING_POOL_TYPE.toShort())
        buf.putShort(headerSize.toShort())
        buf.putInt(totalSize)
        buf.putInt(stringCount)
        buf.putInt(styleCount)
        buf.putInt(newFlags)
        buf.putInt(stringsStart)
        buf.putInt(stylesStart)

        for (off in stringOffsets) buf.putInt(off)
        for (off in styleOffsets) buf.putInt(off)
        buf.put(stringDataBytes)
        buf.put(styleDataBytes)

        return buf.array()
    }

    private fun writeUtf8String(out: ByteArrayOutputStream, text: String) {
        val utf8Bytes = text.toByteArray(StandardCharsets.UTF_8)
        val safeBytes = if (utf8Bytes.size > 32767) utf8Bytes.copyOf(32767) else utf8Bytes
        val utf16Len = text.length.coerceAtMost(32767)
        val utf8Len = safeBytes.size

        if (utf16Len >= 0x80) {
            out.write(((utf16Len ushr 8) and 0x7F) or 0x80)
            out.write(utf16Len and 0xFF)
        } else {
            out.write(utf16Len)
        }

        if (utf8Len >= 0x80) {
            out.write(((utf8Len ushr 8) and 0x7F) or 0x80)
            out.write(utf8Len and 0xFF)
        } else {
            out.write(utf8Len)
        }

        out.write(safeBytes)
        out.write(0)
    }

    private fun writeUtf16String(out: ByteArrayOutputStream, text: String) {
        val utf16Len = text.length
        if (utf16Len >= 0x8000) {
            writeShortLE(out, ((utf16Len ushr 16) and 0x7FFF) or 0x8000)
            writeShortLE(out, utf16Len and 0xFFFF)
        } else {
            writeShortLE(out, utf16Len)
        }
        out.write(text.toByteArray(StandardCharsets.UTF_16LE))
        out.write(0)
        out.write(0)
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

    private val NON_TRANSLATABLE_KEYS = setOf(
        "firebase_database_url",
        "gcm_defaultSenderId",
        "google_api_key",
        "google_app_id",
        "google_crash_reporting_api_key",
        "google_storage_bucket",
        "project_id",
        "default_web_client_id",
        "recaptcha_site_key",
        "androidx_startup",
        "character_counter_pattern",
        "path_password_eye",
        "path_password_eye_mask_strike_through",
        "path_password_eye_mask_visible",
        "path_password_strike_through",
        "path_password_toggle",
        "bottom_sheet_behavior",
        "appbar_scrolling_view_behavior",
        "fab_transformation_scrim_behavior",
        "fab_transformation_sheet_behavior",
        "hide_bottom_view_on_scroll_behavior",
        "password_toggle_content_description"
    )

    private val FORMAT_TOKEN_REGEX = Regex("%(?:\\d+\\$)?[-+# 0,(]*(?:\\d+)?(?:\\.\\d+)?[a-zA-Z%]|\\{\\d+\\}|\\\\[nt]")

    private fun isTranslatableCandidate(
        text: String,
        keyName: String,
        typeName: String,
        localeTag: String
    ): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (localeTag != "default" && !localeTag.startsWith("en")) return false
        if (typeName !in setOf("string", "plurals", "array")) return false
        if (keyName in NON_TRANSLATABLE_KEYS || keyName.startsWith("m3_sys_motion_")) return false

        // Skip file paths, package identifiers, URLs, MIME types, and pure numbers/punctuation
        if (trimmed.startsWith("res/") || trimmed.startsWith("assets/") ||
            trimmed.startsWith("META-INF/") || trimmed.startsWith("classes")
        ) return false
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://") ||
            trimmed.startsWith("content://") || trimmed.startsWith("market://")
        ) return false
        if (trimmed.endsWith(".xml") || trimmed.endsWith(".png") ||
            trimmed.endsWith(".webp") || trimmed.endsWith(".ttf") || trimmed.endsWith(".so")
        ) return false
        if (trimmed.matches(Regex("^(application|video|audio|image|text)/[a-zA-Z0-9.+_-]+$"))) return false
        if (!trimmed.contains(' ') && trimmed.contains('.') && trimmed.matches(Regex("^[a-zA-Z0-9_.]+$"))) return false

        // Ensure there are actual words beyond format placeholders like %1$d/%2$d
        val withoutTokens = FORMAT_TOKEN_REGEX.replace(trimmed, " ")
        val latinLetterCount = withoutTokens.count { it in 'a'..'z' || it in 'A'..'Z' }
        if (latinLetterCount < 2) return false

        return true
    }
}
