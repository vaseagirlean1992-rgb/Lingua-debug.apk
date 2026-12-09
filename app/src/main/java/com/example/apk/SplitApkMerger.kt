package com.example.apk

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Merges an installed Split App Bundle (`base.apk` + `split_config.*.apk` files)
 * into a single standalone universal APK by:
 * 1. Removing split-required manifest attributes from `AndroidManifest.xml`
 * 2. Merging `resources.arsc` global pools, key pools, type pools, and `ResTable_type` configs
 * 3. Combining native libraries, split resources, and assets into one ZIP.
 */
object SplitApkMerger {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_TABLE_TYPE = 0x0002
    private const val RES_XML_TYPE = 0x0003
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200
    private const val RES_TABLE_TYPE_TYPE = 0x0201
    private const val RES_TABLE_TYPE_SPEC_TYPE = 0x0202

    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_BOOLEAN = 0x12
    private const val TYPE_ENTRY_COMPLEX = 0x0001
    private const val TYPE_ENTRY_COMPACT = 0x0008
    private const val TYPE_FLAG_SPARSE = 0x01
    private const val TYPE_FLAG_OFFSET16 = 0x02

    private val SPLIT_MANIFEST_ATTRS = setOf(
        "isSplitRequired",
        "requiredSplitTypes",
        "splitTypes",
        "isFeatureSplit"
    )

    fun mergeSplitsToUniversalApk(
        baseApk: File,
        splitApks: List<File>,
        outputApk: File,
        includeLanguageSplits: Boolean = false
    ) {
        val validSplits = splitApks.filter { it.exists() && it.canRead() && it.length() > 0L }
        if (validSplits.isEmpty()) {
            baseApk.copyTo(outputApk, overwrite = true)
            return
        }

        val baseZip = ZipFile(baseApk)
        val openedSplits = validSplits.map { ZipFile(it) }
        try {
            val manifestEntry = baseZip.getEntry("AndroidManifest.xml")
                ?: error("Lipsește AndroidManifest.xml din base.apk.")
            val patchedManifest = patchManifestForStandalone(
                baseZip.getInputStream(manifestEntry).use { it.readBytes() }
            )

            val baseArscEntry = baseZip.getEntry("resources.arsc")
            val mergedArsc: ByteArray? = if (baseArscEntry != null) {
                val baseArscBytes = baseZip.getInputStream(baseArscEntry).use { it.readBytes() }
                val splitArscList = openedSplits.mapNotNull { z ->
                    z.getEntry("resources.arsc")?.let { e -> z.getInputStream(e).use { it.readBytes() } }
                }
                if (splitArscList.isEmpty()) baseArscBytes
                else mergeArscTables(baseArscBytes, splitArscList, includeLanguageSplits)
            } else {
                null
            }

            val writtenNames = HashSet<String>()
            var currentOffset = 0L

            ZipOutputStream(BufferedOutputStream(FileOutputStream(outputApk))).use { zos ->
                // 1. Write merged resources.arsc first as STORED and 4-byte aligned
                if (mergedArsc != null) {
                    writtenNames.add("resources.arsc")
                    val nameBytesLen = "resources.arsc".toByteArray(StandardCharsets.UTF_8).size
                    val dataStart = currentOffset + 30L + nameBytesLen
                    val pad = ((4L - (dataStart % 4L)) % 4L).toInt()
                    val arscEntry = ZipEntry("resources.arsc").apply {
                        method = ZipEntry.STORED
                        size = mergedArsc.size.toLong()
                        compressedSize = mergedArsc.size.toLong()
                        crc = CRC32().apply { update(mergedArsc) }.value
                        if (pad > 0) extra = ByteArray(pad)
                    }
                    zos.putNextEntry(arscEntry)
                    zos.write(mergedArsc)
                    zos.closeEntry()
                    currentOffset += 30L + nameBytesLen + pad + mergedArsc.size
                }

                // Collect all non-signature entries across base + splits (base takes precedence)
                val storedQueue = ArrayList<Pair<ZipFile, ZipEntry>>()
                val deflatedQueue = ArrayList<Pair<ZipFile, ZipEntry>>()

                fun enqueueZipEntries(zf: ZipFile) {
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name
                        if (name == "resources.arsc" || name == "AndroidManifest.xml") continue
                        if (isSignatureOrStampEntry(name)) continue
                        if (!writtenNames.add(name)) continue
                        if (!entry.isDirectory && entry.method == ZipEntry.STORED) {
                            storedQueue.add(zf to entry)
                        } else {
                            deflatedQueue.add(zf to entry)
                        }
                    }
                }

                enqueueZipEntries(baseZip)
                openedSplits.forEach { enqueueZipEntries(it) }

                // 2. Write all STORED entries (align .so to 16KB, others to 4 bytes)
                for ((zf, srcEntry) in storedQueue) {
                    val name = srcEntry.name
                    val rawBytes = zf.getInputStream(srcEntry).use { it.readBytes() }
                    val nameLen = name.toByteArray(StandardCharsets.UTF_8).size
                    val dataStart = currentOffset + 30L + nameLen
                    val align = if (name.endsWith(".so")) 16384L else 4L
                    val pad = ((align - (dataStart % align)) % align).toInt()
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

                // 3. Write patched AndroidManifest.xml
                writtenNames.add("AndroidManifest.xml")
                zos.putNextEntry(ZipEntry("AndroidManifest.xml").apply { method = ZipEntry.DEFLATED })
                zos.write(patchedManifest)
                zos.closeEntry()

                // 4. Write all DEFLATED entries and directories
                val buffer = ByteArray(64 * 1024)
                for ((zf, srcEntry) in deflatedQueue) {
                    val name = srcEntry.name
                    if (srcEntry.isDirectory) {
                        zos.putNextEntry(ZipEntry(name))
                        zos.closeEntry()
                        continue
                    }
                    zos.putNextEntry(ZipEntry(name).apply { method = ZipEntry.DEFLATED })
                    BufferedInputStream(zf.getInputStream(srcEntry)).use { input ->
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            zos.write(buffer, 0, read)
                        }
                    }
                    zos.closeEntry()
                }
            }
        } finally {
            runCatching { baseZip.close() }
            openedSplits.forEach { runCatching { it.close() } }
        }
    }

    fun patchManifestForStandalone(manifestBytes: ByteArray): ByteArray {
        if (manifestBytes.size < 16) return manifestBytes
        val buf = ByteBuffer.wrap(manifestBytes).order(ByteOrder.LITTLE_ENDIAN)
        val rootType = buf.getShort(0).toInt() and 0xFFFF
        if (rootType != RES_XML_TYPE) return manifestBytes
        val rootHeaderSize = buf.getShort(2).toInt() and 0xFFFF
        val rootSize = minOf(manifestBytes.size, buf.getInt(4))

        val out = ByteArrayOutputStream(manifestBytes.size)
        out.write(manifestBytes, 0, rootHeaderSize)

        var stringPool: ArscBinaryCodec.ParsedStringPool? = null
        var offset = rootHeaderSize

        while (offset + 8 <= rootSize) {
            val chunkType = buf.getShort(offset).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize <= 0 || offset + chunkSize > rootSize) break

            if (chunkType == RES_STRING_POOL_TYPE && stringPool == null) {
                stringPool = ArscBinaryCodec.readStringPool(manifestBytes, offset)
                out.write(manifestBytes, offset, chunkSize)
            } else if (chunkType == RES_XML_START_ELEMENT_TYPE && offset + 36 <= rootSize) {
                val nameIdx = buf.getInt(offset + 20)
                val attrStart = buf.getShort(offset + 24).toInt() and 0xFFFF
                val attrSize = buf.getShort(offset + 26).toInt() and 0xFFFF
                val attrCount = buf.getShort(offset + 28).toInt() and 0xFFFF
                val elementName = stringPool?.strings?.getOrNull(nameIdx).orEmpty()
                val attrsBase = offset + 16 + attrStart

                if (elementName == "manifest" && attrSize >= 20 && attrsBase + attrCount * attrSize <= offset + chunkSize) {
                    val keptIndices = ArrayList<Int>(attrCount)
                    for (a in 0 until attrCount) {
                        val attrOff = attrsBase + a * attrSize
                        val attrNameIdx = buf.getInt(attrOff + 4)
                        val attrName = stringPool?.strings?.getOrNull(attrNameIdx).orEmpty()
                        if (attrName !in SPLIT_MANIFEST_ATTRS) {
                            keptIndices.add(a)
                        }
                    }

                    if (keptIndices.size == attrCount) {
                        out.write(manifestBytes, offset, chunkSize)
                    } else {
                        val newChunkBytes = ByteArray(attrsBase - offset + keptIndices.size * attrSize)
                        System.arraycopy(manifestBytes, offset, newChunkBytes, 0, attrsBase - offset)
                        for ((newIdx, oldIdx) in keptIndices.withIndex()) {
                            System.arraycopy(
                                manifestBytes,
                                attrsBase + oldIdx * attrSize,
                                newChunkBytes,
                                attrsBase - offset + newIdx * attrSize,
                                attrSize
                            )
                        }
                        val chunkBuf = ByteBuffer.wrap(newChunkBytes).order(ByteOrder.LITTLE_ENDIAN)
                        chunkBuf.putInt(4, newChunkBytes.size)
                        chunkBuf.putShort(28, keptIndices.size.toShort())

                        fun remapSpecialIdx(oldOneBased: Int): Short {
                            if (oldOneBased <= 0) return 0
                            val pos = keptIndices.indexOf(oldOneBased - 1)
                            return if (pos >= 0) (pos + 1).toShort() else 0
                        }
                        chunkBuf.putShort(30, remapSpecialIdx(buf.getShort(offset + 30).toInt() and 0xFFFF))
                        chunkBuf.putShort(32, remapSpecialIdx(buf.getShort(offset + 32).toInt() and 0xFFFF))
                        chunkBuf.putShort(34, remapSpecialIdx(buf.getShort(offset + 34).toInt() and 0xFFFF))
                        out.write(newChunkBytes)
                    }
                } else if (elementName == "meta-data" && attrSize >= 20 && attrsBase + attrCount * attrSize <= offset + chunkSize) {
                    val chunkCopy = manifestBytes.copyOfRange(offset, offset + chunkSize)
                    var isSplitsRequiredMeta = false
                    var valueAttrRelOff = -1
                    for (a in 0 until attrCount) {
                        val attrOff = attrsBase + a * attrSize
                        val attrName = stringPool?.strings?.getOrNull(buf.getInt(attrOff + 4)).orEmpty()
                        val rawValIdx = buf.getInt(attrOff + 8)
                        val valType = manifestBytes[attrOff + 15].toInt() and 0xFF
                        if (attrName == "name" && valType == TYPE_STRING && rawValIdx >= 0) {
                            if (stringPool?.strings?.getOrNull(rawValIdx) == "com.android.vending.splits.required") {
                                isSplitsRequiredMeta = true
                            }
                        } else if (attrName == "value" && valType == TYPE_INT_BOOLEAN) {
                            valueAttrRelOff = attrOff - offset
                        }
                    }
                    if (isSplitsRequiredMeta && valueAttrRelOff >= 0) {
                        ByteBuffer.wrap(chunkCopy).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(valueAttrRelOff + 16, 0)
                    }
                    out.write(chunkCopy)
                } else {
                    out.write(manifestBytes, offset, chunkSize)
                }
            } else {
                out.write(manifestBytes, offset, chunkSize)
            }

            offset += chunkSize
        }

        val result = out.toByteArray()
        ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN).putInt(4, result.size)
        return result
    }

    fun mergeArscTables(
        baseArsc: ByteArray,
        splitArscList: List<ByteArray>,
        includeLanguageSplits: Boolean = false
    ): ByteArray {
        val baseBuf = ByteBuffer.wrap(baseArsc).order(ByteOrder.LITTLE_ENDIAN)
        if (baseArsc.size < 12 || (baseBuf.getShort(0).toInt() and 0xFFFF) != RES_TABLE_TYPE) {
            return baseArsc
        }

        val tableHeaderSize = baseBuf.getShort(2).toInt() and 0xFFFF
        val tableSize = minOf(baseArsc.size, baseBuf.getInt(4))
        val baseGlobalPool = ArscBinaryCodec.readStringPool(baseArsc, tableHeaderSize)

        val mergedGlobalStrings = baseGlobalPool.strings.toMutableList()
        val globalStringMap = HashMap<String, Int>(mergedGlobalStrings.size)
        for (i in baseGlobalPool.styleCount until mergedGlobalStrings.size) {
            globalStringMap.putIfAbsent(mergedGlobalStrings[i], i)
        }
        fun internGlobalString(text: String): Int {
            return globalStringMap.getOrPut(text) {
                val idx = mergedGlobalStrings.size
                mergedGlobalStrings.add(text)
                idx
            }
        }

        val basePackageChunks = ArrayList<ByteArray>()
        var offset = tableHeaderSize + baseGlobalPool.chunkSize
        while (offset + 8 <= tableSize) {
            val cType = baseBuf.getShort(offset).toInt() and 0xFFFF
            val cSize = baseBuf.getInt(offset + 4)
            if (cSize <= 0 || offset + cSize > baseArsc.size) break
            if (cType == RES_TABLE_PACKAGE_TYPE) {
                basePackageChunks.add(baseArsc.copyOfRange(offset, offset + cSize))
            }
            offset += cSize
        }
        if (basePackageChunks.isEmpty()) return baseArsc

        val rebuiltPackages = ArrayList<ByteArray>(basePackageChunks.size)
        for ((pkgIdx, pkgBytes) in basePackageChunks.withIndex()) {
            if (pkgIdx == 0) {
                rebuiltPackages.add(
                    mergeSplitsIntoPackage(
                        basePkgBytes = pkgBytes,
                        splitArscList = splitArscList,
                        includeLanguageSplits = includeLanguageSplits,
                        internGlobalString = ::internGlobalString
                    )
                )
            } else {
                rebuiltPackages.add(pkgBytes)
            }
        }

        val newGlobalPoolBytes = ArscBinaryCodec.encodeStringPoolWithList(baseGlobalPool, mergedGlobalStrings)
        val totalPackagesSize = rebuiltPackages.sumOf { it.size }
        val totalSize = tableHeaderSize + newGlobalPoolBytes.size + totalPackagesSize

        val out = ByteArrayOutputStream(totalSize)
        out.write(baseArsc, 0, tableHeaderSize)
        out.write(newGlobalPoolBytes)
        rebuiltPackages.forEach { out.write(it) }

        val finalBytes = out.toByteArray()
        ByteBuffer.wrap(finalBytes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, finalBytes.size)
        return finalBytes
    }

    private fun mergeSplitsIntoPackage(
        basePkgBytes: ByteArray,
        splitArscList: List<ByteArray>,
        includeLanguageSplits: Boolean,
        internGlobalString: (String) -> Int
    ): ByteArray {
        val pkgBuf = ByteBuffer.wrap(basePkgBytes).order(ByteOrder.LITTLE_ENDIAN)
        val pkgHeaderSize = pkgBuf.getShort(2).toInt() and 0xFFFF
        val packageId = pkgBuf.getInt(8)
        val typeStringsRel = pkgBuf.getInt(268)
        val keyStringsRel = pkgBuf.getInt(276)

        if (typeStringsRel <= 0 || keyStringsRel <= 0 ||
            typeStringsRel >= basePkgBytes.size || keyStringsRel >= basePkgBytes.size
        ) {
            return basePkgBytes
        }

        val baseTypePool = ArscBinaryCodec.readStringPool(basePkgBytes, typeStringsRel)
        val baseKeyPool = ArscBinaryCodec.readStringPool(basePkgBytes, keyStringsRel)

        val mergedTypes = baseTypePool.strings.toMutableList()
        val typeNameToId = HashMap<String, Int>(mergedTypes.size)
        mergedTypes.forEachIndexed { idx, name -> typeNameToId.putIfAbsent(name, idx + 1) }

        val mergedKeys = baseKeyPool.strings.toMutableList()
        val keyNameToIdx = HashMap<String, Int>(mergedKeys.size)
        mergedKeys.forEachIndexed { idx, name -> keyNameToIdx.putIfAbsent(name, idx) }

        fun internType(name: String): Int {
            return typeNameToId.getOrPut(name) {
                val id = mergedTypes.size + 1
                mergedTypes.add(name)
                id
            }
        }

        fun internKey(name: String): Int {
            return keyNameToIdx.getOrPut(name) {
                val idx = mergedKeys.size
                mergedKeys.add(name)
                idx
            }
        }

        val existingTypeSpecs = HashSet<Int>()
        val childChunks = ArrayList<ByteArray>()
        var off = pkgHeaderSize
        while (off + 8 <= basePkgBytes.size) {
            val cType = pkgBuf.getShort(off).toInt() and 0xFFFF
            val cSize = pkgBuf.getInt(off + 4)
            if (cSize <= 0 || off + cSize > basePkgBytes.size) break
            if (off != typeStringsRel && off != keyStringsRel) {
                if (cType == RES_TABLE_TYPE_SPEC_TYPE && off + 16 <= basePkgBytes.size) {
                    val tId = basePkgBytes[off + 8].toInt() and 0xFF
                    existingTypeSpecs.add(tId)
                }
                childChunks.add(basePkgBytes.copyOfRange(off, off + cSize))
            }
            off += cSize
        }

        val pendingNewTypeSpecs = LinkedHashMap<Int, ByteArray>()
        val appendedTypeChunks = ArrayList<ByteArray>()

        for (splitArsc in splitArscList) {
            if (splitArsc.size < 12) continue
            val sBuf = ByteBuffer.wrap(splitArsc).order(ByteOrder.LITTLE_ENDIAN)
            if ((sBuf.getShort(0).toInt() and 0xFFFF) != RES_TABLE_TYPE) continue
            val sTableHeader = sBuf.getShort(2).toInt() and 0xFFFF
            val sTableSize = minOf(splitArsc.size, sBuf.getInt(4))
            val splitGlobalPool = ArscBinaryCodec.readStringPool(splitArsc, sTableHeader)

            var sOff = sTableHeader + splitGlobalPool.chunkSize
            while (sOff + 8 <= sTableSize) {
                val cType = sBuf.getShort(sOff).toInt() and 0xFFFF
                val cHeader = sBuf.getShort(sOff + 2).toInt() and 0xFFFF
                val cSize = sBuf.getInt(sOff + 4)
                if (cSize <= 0 || sOff + cSize > splitArsc.size) break

                if (cType == RES_TABLE_PACKAGE_TYPE && sOff + 284 <= splitArsc.size) {
                    val sPkgId = sBuf.getInt(sOff + 8)
                    if (sPkgId == packageId) {
                        val sTypeRel = sBuf.getInt(sOff + 268)
                        val sKeyRel = sBuf.getInt(sOff + 276)
                        val sEnd = sOff + cSize
                        val sTypes = if (sTypeRel > 0 && sOff + sTypeRel + 28 <= sEnd) {
                            ArscBinaryCodec.readStringPool(splitArsc, sOff + sTypeRel).strings
                        } else emptyList()
                        val sKeys = if (sKeyRel > 0 && sOff + sKeyRel + 28 <= sEnd) {
                            ArscBinaryCodec.readStringPool(splitArsc, sOff + sKeyRel).strings
                        } else emptyList()

                        var childOff = sOff + cHeader
                        while (childOff + 8 <= sEnd) {
                            val subType = sBuf.getShort(childOff).toInt() and 0xFFFF
                            val subHeader = sBuf.getShort(childOff + 2).toInt() and 0xFFFF
                            val subSize = sBuf.getInt(childOff + 4)
                            if (subSize <= 0 || childOff + subSize > sEnd) break

                            if (childOff != sOff + sTypeRel && childOff != sOff + sKeyRel) {
                                if (subType == RES_TABLE_TYPE_SPEC_TYPE && subSize >= 16) {
                                    val splitTypeId = splitArsc[childOff + 8].toInt() and 0xFF
                                    val typeName = sTypes.getOrNull(splitTypeId - 1) ?: "type_$splitTypeId"
                                    val targetTypeId = internType(typeName)
                                    if (targetTypeId !in existingTypeSpecs && targetTypeId !in pendingNewTypeSpecs) {
                                        val copy = splitArsc.copyOfRange(childOff, childOff + subSize)
                                        copy[8] = targetTypeId.toByte()
                                        pendingNewTypeSpecs[targetTypeId] = copy
                                    }
                                } else if (subType == RES_TABLE_TYPE_TYPE && subSize >= 24) {
                                    val splitTypeId = splitArsc[childOff + 8].toInt() and 0xFF
                                    val typeName = sTypes.getOrNull(splitTypeId - 1) ?: "type_$splitTypeId"
                                    val hasLocale = childOff + 30 <= sEnd &&
                                        (splitArsc[childOff + 28].toInt() != 0 || splitArsc[childOff + 29].toInt() != 0)
                                    if (!includeLanguageSplits && hasLocale && typeName in setOf("string", "plurals", "array")) {
                                        childOff += subSize
                                        continue
                                    }
                                    val targetTypeId = internType(typeName)
                                    val remapped = remapSplitTypeChunk(
                                        rawChunk = splitArsc.copyOfRange(childOff, childOff + subSize),
                                        headerSize = subHeader,
                                        targetTypeId = targetTypeId,
                                        splitKeyStrings = sKeys,
                                        splitGlobalStrings = splitGlobalPool.strings,
                                        internKey = ::internKey,
                                        internGlobalString = internGlobalString
                                    )
                                    appendedTypeChunks.add(remapped)
                                }
                            }
                            childOff += subSize
                        }
                    }
                }
                sOff += cSize
            }
        }

        val newTypePoolBytes = ArscBinaryCodec.encodeStringPoolWithList(baseTypePool, mergedTypes)
        val newKeyPoolBytes = ArscBinaryCodec.encodeStringPoolWithList(baseKeyPool, mergedKeys)

        val pkgOut = ByteArrayOutputStream(basePkgBytes.size + newKeyPoolBytes.size + appendedTypeChunks.sumOf { it.size })
        val newHeader = basePkgBytes.copyOfRange(0, pkgHeaderSize)
        val hdrBuf = ByteBuffer.wrap(newHeader).order(ByteOrder.LITTLE_ENDIAN)
        val newTypeRel = pkgHeaderSize
        val newKeyRel = pkgHeaderSize + newTypePoolBytes.size

        hdrBuf.putInt(268, newTypeRel)
        hdrBuf.putInt(272, mergedTypes.size)
        hdrBuf.putInt(276, newKeyRel)
        hdrBuf.putInt(280, mergedKeys.size)

        pkgOut.write(newHeader)
        pkgOut.write(newTypePoolBytes)
        pkgOut.write(newKeyPoolBytes)
        childChunks.forEach { pkgOut.write(it) }
        pendingNewTypeSpecs.values.forEach { pkgOut.write(it) }
        appendedTypeChunks.forEach { pkgOut.write(it) }

        val finalPkg = pkgOut.toByteArray()
        ByteBuffer.wrap(finalPkg).order(ByteOrder.LITTLE_ENDIAN).putInt(4, finalPkg.size)
        return finalPkg
    }

    private fun remapSplitTypeChunk(
        rawChunk: ByteArray,
        headerSize: Int,
        targetTypeId: Int,
        splitKeyStrings: List<String>,
        splitGlobalStrings: List<String>,
        internKey: (String) -> Int,
        internGlobalString: (String) -> Int
    ): ByteArray {
        val buf = ByteBuffer.wrap(rawChunk).order(ByteOrder.LITTLE_ENDIAN)
        rawChunk[8] = targetTypeId.toByte()

        val flags = rawChunk[9].toInt() and 0xFF
        val entryCount = buf.getInt(12)
        val entriesStart = buf.getInt(16)
        val isSparse = (flags and TYPE_FLAG_SPARSE) != 0
        val isOffset16 = (flags and TYPE_FLAG_OFFSET16) != 0

        for (i in 0 until entryCount) {
            val relOff = when {
                isSparse -> {
                    val off = headerSize + i * 4
                    if (off + 4 > rawChunk.size) break
                    (buf.getShort(off + 2).toInt() and 0xFFFF) * 4
                }
                isOffset16 -> {
                    val off = headerSize + i * 2
                    if (off + 2 > rawChunk.size) break
                    val raw = buf.getShort(off).toInt() and 0xFFFF
                    if (raw == 0xFFFF) continue
                    raw * 4
                }
                else -> {
                    val off = headerSize + i * 4
                    if (off + 4 > rawChunk.size) break
                    val raw = buf.getInt(off)
                    if (raw == -1) continue
                    raw
                }
            }

            val entryOff = entriesStart + relOff
            if (entryOff + 8 > rawChunk.size) continue

            val entryFlags = buf.getShort(entryOff + 2).toInt() and 0xFFFF

            if ((entryFlags and TYPE_ENTRY_COMPACT) != 0) {
                val oldKeyIdx = buf.getShort(entryOff).toInt() and 0xFFFF
                val keyName = splitKeyStrings.getOrNull(oldKeyIdx)
                if (keyName != null) {
                    val newKeyIdx = internKey(keyName)
                    if (newKeyIdx <= 0xFFFF) {
                        buf.putShort(entryOff, newKeyIdx.toShort())
                    }
                }
                val dataType = rawChunk[entryOff + 3].toInt() and 0xFF
                if (dataType == TYPE_STRING) {
                    val oldStrIdx = buf.getInt(entryOff + 4)
                    val str = splitGlobalStrings.getOrNull(oldStrIdx)
                    if (str != null) {
                        buf.putInt(entryOff + 4, internGlobalString(str))
                    }
                }
            } else {
                val entrySize = buf.getShort(entryOff).toInt() and 0xFFFF
                val oldKeyIdx = buf.getInt(entryOff + 4)
                val keyName = splitKeyStrings.getOrNull(oldKeyIdx)
                if (keyName != null) {
                    buf.putInt(entryOff + 4, internKey(keyName))
                }

                if ((entryFlags and TYPE_ENTRY_COMPLEX) == 0) {
                    val valOff = entryOff + entrySize
                    if (valOff + 8 <= rawChunk.size) {
                        val dataType = rawChunk[valOff + 3].toInt() and 0xFF
                        if (dataType == TYPE_STRING) {
                            val oldStrIdx = buf.getInt(valOff + 4)
                            val str = splitGlobalStrings.getOrNull(oldStrIdx)
                            if (str != null) {
                                buf.putInt(valOff + 4, internGlobalString(str))
                            }
                        }
                    }
                } else if (entrySize >= 16 && entryOff + entrySize <= rawChunk.size) {
                    val count = buf.getInt(entryOff + 12)
                    var mapOff = entryOff + entrySize
                    for (m in 0 until count.coerceAtMost(256)) {
                        if (mapOff + 12 > rawChunk.size) break
                        val dataType = rawChunk[mapOff + 7].toInt() and 0xFF
                        if (dataType == TYPE_STRING) {
                            val oldStrIdx = buf.getInt(mapOff + 8)
                            val str = splitGlobalStrings.getOrNull(oldStrIdx)
                            if (str != null) {
                                buf.putInt(mapOff + 8, internGlobalString(str))
                            }
                        }
                        mapOff += 12
                    }
                }
            }
        }

        return rawChunk
    }

    private fun isSignatureOrStampEntry(name: String): Boolean {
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
}
