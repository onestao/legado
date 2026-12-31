package io.legado.app.help.readaloud.plugin.file

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Loads declarative `legado.tts/v1` manifests from single `.json` files or `.ltp` ZIP archives.
 *
 * Security invariants:
 * - Reads streams directly in memory with strict byte/entry caps (zero disk extraction).
 * - Strictly validates ZIP container integrity: EOCD, Central Directory, Local File Headers,
 *   data descriptors, exact entry boundaries (no truncation, prepended junk, gaps, or trailing
 *   concatenation), compression methods (STORED/DEFLATED), uncompressed budget, and CRC-32.
 */
class FileTtsPackageLoader(
    private val maxJsonBytes: Int = DEFAULT_MAX_JSON_BYTES,
    private val maxArchiveBytes: Int = DEFAULT_MAX_ARCHIVE_BYTES,
    private val maxUncompressedBytes: Int = DEFAULT_MAX_UNCOMPRESSED_BYTES,
    private val maxArchiveEntries: Int = DEFAULT_MAX_ARCHIVE_ENTRIES
) {

    init {
        require(maxJsonBytes > 0) { "maxJsonBytes must be positive" }
        require(maxArchiveBytes > 0) { "maxArchiveBytes must be positive" }
        require(maxUncompressedBytes > 0) { "maxUncompressedBytes must be positive" }
        require(maxArchiveEntries > 0) { "maxArchiveEntries must be positive" }
    }

    fun loadFromFile(source: FilePluginSource, file: File): LoadedManifestPackage {
        if (!file.isFile) {
            throw FileTtsPluginException("插件文件不存在或不是普通文件：${file.name}")
        }
        val kind = classifyContainer(file.name)
        val fileLimit = if (kind == PackageContainerKind.SINGLE_JSON) maxJsonBytes else maxArchiveBytes
        val fileLen = file.length()
        if (fileLen <= 0L) {
            throw FileTtsPluginException("插件文件为空：${file.name}")
        }
        if (fileLen > fileLimit.toLong()) {
            throw FileTtsPluginException(
                "插件文件 '${file.name}' 大小 ($fileLen bytes) 超过上限 ($fileLimit bytes)"
            )
        }
        return try {
            FileInputStream(file).use { stream ->
                loadFromStream(source, file.name, stream)
            }
        } catch (e: FileTtsPluginException) {
            throw e
        } catch (e: IOException) {
            throw FileTtsPluginException("读取插件文件 '${file.name}' 失败", e)
        } catch (e: IllegalArgumentException) {
            throw FileTtsPluginException("插件文件 '${file.name}' 无效", e)
        }
    }

    fun loadFromBytes(source: FilePluginSource, fileName: String, bytes: ByteArray): LoadedManifestPackage {
        return ByteArrayInputStream(bytes).use { stream ->
            loadFromStream(source, fileName, stream)
        }
    }

    fun loadFromStream(source: FilePluginSource, fileName: String, input: InputStream): LoadedManifestPackage =
        loadFromStreamWithRawBytes(source, fileName, input).loaded

    /**
     * Reads [input] once within container byte limits, validates the complete package in memory,
     * and returns both the parsed manifest package and the exact raw bytes + container SHA-256.
     */
    fun loadFromStreamWithRawBytes(
        source: FilePluginSource,
        fileName: String,
        input: InputStream
    ): LoadedPackageWithRawBytes {
        return when (classifyContainer(fileName)) {
            PackageContainerKind.SINGLE_JSON -> loadSingleJsonWithRawBytes(source, fileName, input)
            PackageContainerKind.LTP_ARCHIVE -> loadLtpArchiveWithRawBytes(source, fileName, input)
        }
    }

    private fun classifyContainer(fileName: String): PackageContainerKind {
        val lower = fileName.trim().lowercase()
        return when {
            lower.endsWith(".json") -> PackageContainerKind.SINGLE_JSON
            lower.endsWith(".ltp") -> PackageContainerKind.LTP_ARCHIVE
            else -> throw FileTtsPluginException(
                "不支持的文件插件扩展名 '$fileName'；首版仅接受 .json 或 .ltp（拒绝脚本/APK/DEX/SO）"
            )
        }
    }

    private fun loadSingleJsonWithRawBytes(
        source: FilePluginSource,
        fileName: String,
        input: InputStream
    ): LoadedPackageWithRawBytes {
        val limited = CountingLimitInputStream(input, maxJsonBytes, "单 JSON 文件 '$fileName'")
        val rawBytes = readAllBytes(limited)
        if (rawBytes.isEmpty()) {
            throw FileTtsPluginException("单 JSON 文件 '$fileName' 为空")
        }
        val loaded = buildPackage(source, PackageContainerKind.SINGLE_JSON, rawBytes)
        return LoadedPackageWithRawBytes(
            loaded = loaded,
            rawBytes = rawBytes,
            packageSha256 = FileTtsIdentity.sha256Hex(rawBytes)
        )
    }

    private fun loadLtpArchiveWithRawBytes(
        source: FilePluginSource,
        fileName: String,
        input: InputStream
    ): LoadedPackageWithRawBytes {
        val boundedArchive = CountingLimitInputStream(input, maxArchiveBytes, "压缩包 '$fileName'")
        val data = readAllBytes(boundedArchive)
        if (data.size < EOCD_MIN_SIZE) {
            throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：文件过短，缺少 EOCD 结束记录")
        }
        if (readUInt32LE(data, 0) != SIG_LOCAL_HEADER) {
            throw FileTtsPluginException("损坏或非法的 .ltp 压缩包 '$fileName'：缺少起始本地文件头")
        }

        val eocdOffset = findEndOfCentralDirectory(data, fileName)
        if (eocdOffset >= 20 && readUInt32LE(data, eocdOffset - 20) == SIG_ZIP64_LOCATOR) {
            throw FileTtsPluginException("首版 .ltp 不支持 ZIP64 格式：'$fileName'")
        }

        val diskNum = readUInt16LE(data, eocdOffset + 4)
        val cdStartDisk = readUInt16LE(data, eocdOffset + 6)
        val entriesOnDisk = readUInt16LE(data, eocdOffset + 8)
        val totalEntries = readUInt16LE(data, eocdOffset + 10)
        val cdSize = readUInt32LE(data, eocdOffset + 12)
        val cdOffset = readUInt32LE(data, eocdOffset + 16)

        if (diskNum != 0 || cdStartDisk != 0 || entriesOnDisk != totalEntries) {
            throw FileTtsPluginException("损坏或不支持的多卷 .ltp 压缩包 '$fileName'")
        }
        if (totalEntries == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
            throw FileTtsPluginException("首版 .ltp 不支持 ZIP64 哨兵值：'$fileName'")
        }
        if (totalEntries <= 0) {
            throw FileTtsPluginException("压缩包 '$fileName' 不包含任何条目")
        }
        if (totalEntries > maxArchiveEntries) {
            throw FileTtsPluginException("压缩包 '$fileName' 条目数超过上限 ($maxArchiveEntries)")
        }
        if (cdOffset < 0L || cdSize < 0L || cdOffset + cdSize != eocdOffset.toLong()) {
            throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：中央目录边界与 EOCD 不一致")
        }

        val cdEntries = parseCentralDirectory(data, cdOffset.toInt(), eocdOffset, totalEntries, fileName)
        val sortedByLocal = cdEntries.sortedBy { it.localHeaderOffset }

        var localOffset = 0L
        var totalUncompressed = 0L
        var manifestBytes: ByteArray? = null
        var firstUnexpectedEntry: String? = null

        for (cd in sortedByLocal) {
            if (localOffset != cd.localHeaderOffset) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：本地条目偏移不连续或存在夹杂数据")
            }
            if (localOffset + 30L > cdOffset) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：本地文件头越界")
            }
            val lOff = localOffset.toInt()
            if (readUInt32LE(data, lOff) != SIG_LOCAL_HEADER) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：本地文件头签名非法")
            }
            val lFlags = readUInt16LE(data, lOff + 6)
            val lMethod = readUInt16LE(data, lOff + 8)
            val lCrc = readUInt32LE(data, lOff + 14)
            val lCompSize = readUInt32LE(data, lOff + 18)
            val lUncompSize = readUInt32LE(data, lOff + 22)
            val lNameLen = readUInt16LE(data, lOff + 26)
            val lExtraLen = readUInt16LE(data, lOff + 28)

            val nameStart = lOff + 30L
            val extraStart = nameStart + lNameLen.toLong()
            val dataStart = extraStart + lExtraLen.toLong()
            if (dataStart > cdOffset) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：本地文件头字段越界")
            }
            val localName = decodeStrictUtf8(data, nameStart.toInt(), lNameLen)
            if (localName != cd.name) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：本地条目名与中央目录不一致")
            }
            if (lFlags != cd.flags || lMethod != cd.method) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：本地条目标志/压缩方式与中央目录不一致")
            }
            rejectZip64Extra(data, extraStart.toInt(), lExtraLen, fileName)

            val dataEnd = dataStart + cd.compSize
            if (dataEnd > cdOffset) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：条目载荷越界或被截断")
            }

            val usesDataDescriptor = (lFlags and FLAG_DATA_DESCRIPTOR) != 0
            val nextOffset: Long
            if (!usesDataDescriptor) {
                if (lCrc != cd.crc32 || lCompSize != cd.compSize || lUncompSize != cd.uncompSize) {
                    throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：本地条目元信息与中央目录不一致")
                }
                nextOffset = dataEnd
            } else {
                if (lCrc != 0L || lCompSize != 0L || lUncompSize != 0L) {
                    throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：data descriptor 模式下本地头字段必须为零")
                }
                nextOffset = verifyDataDescriptor(data, dataEnd, cdOffset, cd, fileName)
            }

            val remainingBudget = (maxUncompressedBytes.toLong() - totalUncompressed)
                .coerceAtLeast(0L)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
            val entryBudget = if (cd.name == ROOT_MANIFEST_NAME) {
                minOf(remainingBudget, maxJsonBytes)
            } else {
                remainingBudget
            }

            val retain = cd.name == ROOT_MANIFEST_NAME
            val result = extractAndVerifyEntry(
                archive = data,
                offset = dataStart.toInt(),
                compSize = cd.compSize.toInt(),
                expectedUncompSize = cd.uncompSize,
                expectedCrc32 = cd.crc32,
                method = cd.method,
                budgetBytes = entryBudget,
                retainBytes = retain,
                entryName = cd.name,
                fileName = fileName
            )
            totalUncompressed += result.actualSize
            if (totalUncompressed > maxUncompressedBytes.toLong()) {
                throw FileTtsPluginException(
                    "压缩包 '$fileName' 解压总大小超过上限 ($maxUncompressedBytes bytes)"
                )
            }
            if (retain) {
                manifestBytes = result.bytes
            } else if (firstUnexpectedEntry == null) {
                firstUnexpectedEntry = cd.name
            }
            localOffset = nextOffset
        }

        if (localOffset != cdOffset) {
            throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：最后本地条目与中央目录之间存在夹杂数据")
        }
        if (firstUnexpectedEntry != null) {
            throw FileTtsPluginException(
                "首版 .ltp 仅允许根级 '$ROOT_MANIFEST_NAME'，拒绝额外条目 '$firstUnexpectedEntry'"
            )
        }

        val foundManifest = manifestBytes
            ?: throw FileTtsPluginException("压缩包 '$fileName' 根目录缺少 '$ROOT_MANIFEST_NAME'")
        if (foundManifest.isEmpty()) {
            throw FileTtsPluginException("压缩包 '$fileName' 中的 '$ROOT_MANIFEST_NAME' 为空")
        }
        val loaded = buildPackage(source, PackageContainerKind.LTP_ARCHIVE, foundManifest)
        return LoadedPackageWithRawBytes(
            loaded = loaded,
            rawBytes = data,
            packageSha256 = FileTtsIdentity.sha256Hex(data)
        )
    }

    private fun findEndOfCentralDirectory(data: ByteArray, fileName: String): Int {
        val minOffset = maxOf(0, data.size - EOCD_MIN_SIZE - MAX_ZIP_COMMENT_LEN)
        for (i in data.size - EOCD_MIN_SIZE downTo minOffset) {
            if (readUInt32LE(data, i) == SIG_EOCD) {
                val commentLen = readUInt16LE(data, i + 20)
                if (i + EOCD_MIN_SIZE + commentLen == data.size) {
                    return i
                }
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：EOCD 尾部存在多余或拼接数据")
            }
        }
        throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：缺少有效的 EOCD 结束记录")
    }

    private fun parseCentralDirectory(
        data: ByteArray,
        cdStart: Int,
        cdEnd: Int,
        expectedCount: Int,
        fileName: String
    ): List<CentralDirEntry> {
        val seenExact = HashSet<String>(expectedCount)
        val seenLower = HashSet<String>(expectedCount)
        val entries = ArrayList<CentralDirEntry>(expectedCount)
        var pos = cdStart

        for (i in 0 until expectedCount) {
            if (pos + 46 > cdEnd) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：中央目录条目被截断")
            }
            if (readUInt32LE(data, pos) != SIG_CENTRAL_DIR) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：中央目录签名非法")
            }
            val flags = readUInt16LE(data, pos + 8)
            val method = readUInt16LE(data, pos + 10)
            val crc32 = readUInt32LE(data, pos + 16)
            val compSize = readUInt32LE(data, pos + 20)
            val uncompSize = readUInt32LE(data, pos + 24)
            val nameLen = readUInt16LE(data, pos + 28)
            val extraLen = readUInt16LE(data, pos + 30)
            val commentLen = readUInt16LE(data, pos + 32)
            val diskStart = readUInt16LE(data, pos + 34)
            val externalAttr = readUInt32LE(data, pos + 38)
            val localHeaderOffset = readUInt32LE(data, pos + 42)

            val nameStart = pos + 46
            val extraStart = nameStart + nameLen
            val commentStart = extraStart + extraLen
            val nextPos = commentStart + commentLen
            if (nextPos > cdEnd) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：中央目录可变字段越界")
            }
            if ((flags and FLAG_ENCRYPTED) != 0 || (flags and FLAG_STRONG_ENCRYPTION) != 0) {
                throw FileTtsPluginException("首版 .ltp 不支持加密条目：'$fileName'")
            }
            if (method != METHOD_STORED && method != METHOD_DEFLATED) {
                throw FileTtsPluginException("首版 .ltp 不支持压缩方式 ($method)：'$fileName'")
            }
            if (diskStart != 0) {
                throw FileTtsPluginException("首版 .ltp 不支持跨卷条目：'$fileName'")
            }
            if (compSize == 0xFFFFFFFFL || uncompSize == 0xFFFFFFFFL || localHeaderOffset == 0xFFFFFFFFL) {
                throw FileTtsPluginException("首版 .ltp 不支持 ZIP64 条目：'$fileName'")
            }
            rejectZip64Extra(data, extraStart, extraLen, fileName)

            val rawName = decodeStrictUtf8(data, nameStart, nameLen)
            val entryName = validateEntryName(rawName, fileName)
            if (!seenExact.add(entryName) || !seenLower.add(entryName.lowercase())) {
                throw FileTtsPluginException("压缩包 '$fileName' 包含重复条目：'$entryName'")
            }
            val isUnixDir = ((externalAttr ushr 16) and 0xF000L) == 0x4000L
            if (entryName.endsWith('/') || isUnixDir) {
                throw FileTtsPluginException("首版 .ltp 仅允许根级 manifest.json，拒绝子目录 '$entryName'")
            }
            rejectForbiddenEntryExtension(entryName, fileName)

            entries.add(
                CentralDirEntry(
                    name = entryName,
                    flags = flags,
                    method = method,
                    crc32 = crc32,
                    compSize = compSize,
                    uncompSize = uncompSize,
                    localHeaderOffset = localHeaderOffset
                )
            )
            pos = nextPos
        }

        if (pos != cdEnd) {
            throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：中央目录尾部存在多余数据")
        }
        return entries
    }

    private fun verifyDataDescriptor(
        data: ByteArray,
        descOffsetLong: Long,
        cdOffset: Long,
        cd: CentralDirEntry,
        fileName: String
    ): Long {
        val descOffset = descOffsetLong.toInt()
        if (descOffsetLong + 12L > cdOffset) {
            throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：data descriptor 被截断")
        }
        val firstWord = readUInt32LE(data, descOffset)
        val hasSignature = firstWord == SIG_DATA_DESCRIPTOR
        val fieldOffset = if (hasSignature) descOffset + 4 else descOffset
        val endOffset = descOffsetLong + if (hasSignature) 16L else 12L
        if (endOffset > cdOffset) {
            throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：data descriptor 越界")
        }
        val ddCrc = readUInt32LE(data, fieldOffset)
        val ddComp = readUInt32LE(data, fieldOffset + 4)
        val ddUncomp = readUInt32LE(data, fieldOffset + 8)
        if (ddCrc != cd.crc32 || ddComp != cd.compSize || ddUncomp != cd.uncompSize) {
            throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：data descriptor 与中央目录不一致")
        }
        return endOffset
    }

    private fun rejectZip64Extra(data: ByteArray, start: Int, len: Int, fileName: String) {
        var pos = start
        val end = start + len
        while (pos < end) {
            if (pos + 4 > end) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：扩展字段头越界")
            }
            val headerId = readUInt16LE(data, pos)
            val dataSize = readUInt16LE(data, pos + 2)
            pos += 4
            if (pos + dataSize > end) {
                throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：扩展字段长度越界")
            }
            if (headerId == 0x0001) {
                throw FileTtsPluginException("首版 .ltp 不支持 ZIP64 扩展字段：'$fileName'")
            }
            pos += dataSize
        }
    }

    private fun extractAndVerifyEntry(
        archive: ByteArray,
        offset: Int,
        compSize: Int,
        expectedUncompSize: Long,
        expectedCrc32: Long,
        method: Int,
        budgetBytes: Int,
        retainBytes: Boolean,
        entryName: String,
        fileName: String
    ): ExtractResult {
        val crc = CRC32()
        val out = if (retainBytes) ByteArrayOutputStream() else null
        var actualSize = 0L

        when (method) {
            METHOD_STORED -> {
                if (compSize.toLong() != expectedUncompSize) {
                    throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：STORED 条目大小不一致")
                }
                if (compSize > budgetBytes) {
                    throw FileTtsPluginException(
                        "压缩包 '$fileName' 条目 '$entryName' 解压后超过上限 ($budgetBytes bytes)"
                    )
                }
                crc.update(archive, offset, compSize)
                out?.write(archive, offset, compSize)
                actualSize = compSize.toLong()
            }
            METHOD_DEFLATED -> {
                val inflater = Inflater(true)
                try {
                    inflater.setInput(archive, offset, compSize)
                    val buffer = ByteArray(8 * 1024)
                    while (!inflater.finished()) {
                        val produced = inflater.inflate(buffer)
                        if (produced > 0) {
                            actualSize += produced.toLong()
                            if (actualSize > budgetBytes.toLong()) {
                                throw FileTtsPluginException(
                                    "压缩包 '$fileName' 条目 '$entryName' 解压后超过上限 ($budgetBytes bytes)"
                                )
                            }
                            crc.update(buffer, 0, produced)
                            out?.write(buffer, 0, produced)
                        } else if (inflater.needsInput() || inflater.needsDictionary()) {
                            throw FileTtsPluginException(
                                "损坏的 .ltp 压缩包 '$fileName'：DEFLATE 数据流不完整"
                            )
                        }
                    }
                    if (inflater.bytesRead != compSize.toLong()) {
                        throw FileTtsPluginException(
                            "损坏的 .ltp 压缩包 '$fileName'：DEFLATE 载荷存在多余或未消费字节"
                        )
                    }
                } catch (e: FileTtsPluginException) {
                    throw e
                } catch (e: DataFormatException) {
                    throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：DEFLATE 解压失败", e)
                } finally {
                    inflater.end()
                }
            }
            else -> throw FileTtsPluginException("不支持的压缩方式 ($method)")
        }

        if (actualSize != expectedUncompSize) {
            throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：条目 '$entryName' 实际解压大小与中央目录不符")
        }
        if (crc.value != expectedCrc32) {
            throw FileTtsPluginException("损坏的 .ltp 压缩包 '$fileName'：条目 '$entryName' CRC-32 校验失败")
        }
        return ExtractResult(actualSize, out?.toByteArray())
    }

    private fun buildPackage(
        source: FilePluginSource,
        kind: PackageContainerKind,
        manifestBytes: ByteArray
    ): LoadedManifestPackage {
        val text = decodeStrictUtf8(manifestBytes, 0, manifestBytes.size)
        if (text.contains('\u0000')) {
            throw FileTtsPluginException("清单文本包含非法 NUL 字节")
        }
        val manifest = FileTtsManifestParser.parse(text)
        val pluginId = FilePluginId(source, manifest.pluginId)
        val engineId = FileEngineId(pluginId, manifest.engine.localId)
        val digest = FileTtsIdentity.sha256Hex(manifestBytes)
        return LoadedManifestPackage(
            source = source,
            containerKind = kind,
            pluginId = pluginId,
            engineId = engineId,
            manifest = manifest,
            contentSha256 = digest
        )
    }

    private fun validateEntryName(rawName: String, fileName: String): String {
        if (rawName.isBlank()) {
            throw FileTtsPluginException("压缩包 '$fileName' 存在空条目名称")
        }
        if (rawName.any { it.code < 0x20 || it.code == 0x7F }) {
            throw FileTtsPluginException("压缩包 '$fileName' 条目名称包含控制字符：'$rawName'")
        }
        if (rawName.contains('\\')) {
            throw FileTtsPluginException("压缩包 '$fileName' 条目名称禁止包含反斜线：'$rawName'")
        }
        if (rawName.startsWith('/') || WINDOWS_DRIVE_REGEX.containsMatchIn(rawName)) {
            throw FileTtsPluginException("压缩包 '$fileName' 条目名称禁止使用绝对路径：'$rawName'")
        }
        val parts = rawName.trimEnd('/').split('/')
        for (segment in parts) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                throw FileTtsPluginException("压缩包 '$fileName' 条目名称包含非法路径段：'$rawName'")
            }
        }
        return rawName
    }

    private fun rejectForbiddenEntryExtension(entryName: String, fileName: String) {
        val lower = entryName.lowercase()
        for (ext in FORBIDDEN_EXTENSIONS) {
            if (lower.endsWith(ext)) {
                throw FileTtsPluginException(
                    "压缩包 '$fileName' 包含禁止的嵌套包或可执行/脚本条目：'$entryName'"
                )
            }
        }
    }

    private fun readAllBytes(input: InputStream): ByteArray {
        val buffer = ByteArray(8 * 1024)
        val out = ByteArrayOutputStream()
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun decodeStrictUtf8(bytes: ByteArray, offset: Int, length: Int): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
        } catch (e: CharacterCodingException) {
            throw FileTtsPluginException("清单或条目名称不是有效的 UTF-8 编码", e)
        }
    }

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private data class CentralDirEntry(
        val name: String,
        val flags: Int,
        val method: Int,
        val crc32: Long,
        val compSize: Long,
        val uncompSize: Long,
        val localHeaderOffset: Long
    )

    private class ExtractResult(
        val actualSize: Long,
        val bytes: ByteArray?
    )

    private class CountingLimitInputStream(
        input: InputStream,
        private val maxBytes: Int,
        private val label: String
    ) : FilterInputStream(input) {
        private var bytesRead = 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) {
                bytesRead++
                checkLimit()
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                bytesRead += count.toLong()
                checkLimit()
            }
            return count
        }

        private fun checkLimit() {
            if (bytesRead > maxBytes.toLong()) {
                throw FileTtsPluginException("$label 实际大小超过上限 ($maxBytes bytes)")
            }
        }
    }

    companion object {
        const val ROOT_MANIFEST_NAME = "manifest.json"
        const val DEFAULT_MAX_JSON_BYTES = 1 * 1024 * 1024
        const val DEFAULT_MAX_ARCHIVE_BYTES = 4 * 1024 * 1024
        const val DEFAULT_MAX_UNCOMPRESSED_BYTES = 8 * 1024 * 1024
        const val DEFAULT_MAX_ARCHIVE_ENTRIES = 32

        private const val EOCD_MIN_SIZE = 22
        private const val MAX_ZIP_COMMENT_LEN = 65_535
        private const val SIG_LOCAL_HEADER = 0x04034B50L
        private const val SIG_CENTRAL_DIR = 0x02014B50L
        private const val SIG_EOCD = 0x06054B50L
        private const val SIG_DATA_DESCRIPTOR = 0x08074B50L
        private const val SIG_ZIP64_LOCATOR = 0x07064B50L
        private const val FLAG_ENCRYPTED = 0x0001
        private const val FLAG_DATA_DESCRIPTOR = 0x0008
        private const val FLAG_STRONG_ENCRYPTION = 0x0040
        private const val METHOD_STORED = 0
        private const val METHOD_DEFLATED = 8

        private val WINDOWS_DRIVE_REGEX = Regex("^[a-zA-Z]:")

        private val FORBIDDEN_EXTENSIONS = listOf(
            ".ltp", ".zip", ".jar", ".apk", ".aar", ".tar", ".gz", ".tgz", ".7z", ".rar", ".bz2", ".xz",
            ".dex", ".so", ".class", ".js", ".mjs", ".cjs", ".sh", ".bat", ".cmd", ".exe", ".dll",
            ".dylib", ".py", ".rb", ".ps1", ".vbs", ".wasm"
        )
    }
}

/**
 * Validated package result retaining an immutable copy of the exact container bytes and its SHA-256.
 */
class LoadedPackageWithRawBytes(
    val loaded: LoadedManifestPackage,
    rawBytes: ByteArray,
    val packageSha256: String
) {
    private val bytes: ByteArray = rawBytes.clone()

    val rawSize: Int
        get() = bytes.size

    fun rawBytesCopy(): ByteArray = bytes.clone()

    override fun toString(): String =
        "LoadedPackageWithRawBytes(pluginId=${loaded.pluginId}, kind=${loaded.containerKind}, size=${bytes.size}, packageSha256=${packageSha256.take(12)})"
}
