package com.aether.controlcenter.ai

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

data class GgufInfo(
    val version: Int,
    val tensorCount: Long,
    val kvCount: Long,
    val architecture: String,
    val name: String,
    val sizeLabel: String,
    val quantization: String,
    val fileType: Long,
    val contextLength: Long,
    val blockCount: Long,
    val modelNameFromMetadata: String,
    val fileSizeBytes: Long = 0L,
    val metadataEndOffset: Long = 0L,
    val shardIndex: Int = 1,
    val shardCount: Int = 1,
    val isSplitModel: Boolean = false,
    val splitPrefix: String = ""
)

/**
 * Streaming GGUF v2/v3 metadata parser designed for very large Qwen / Unsloth GGUF files:
 *  - Uses a buffered random-access channel reader (256 KB buffer) instead of a 64 MB mmap window.
 *  - All file offsets and skip distances are 64-bit Long, so files > 4 GB (and > 20 GB) parse safely.
 *  - Large arrays (150k+ tokenizer tokens, merges, chat templates) are skipped with zero heap allocation,
 *    even when metadata exceeds 64 MB or 1 GB.
 *  - Recognizes multi-part split GGUF naming (`*-00001-of-00003.gguf`) used by Unsloth/Qwen shards.
 */
object GgufParser {
    private val magicBytes = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())
    private const val MAX_STRING_READ_BYTES = 8L * 1024L * 1024L

    val fileTypeNames = mapOf(
        0L to "F32", 1L to "F16", 2L to "Q4_0", 3L to "Q4_1", 7L to "Q8_0", 8L to "Q5_0", 9L to "Q5_1",
        10L to "Q2_K", 11L to "Q3_K_S", 12L to "Q3_K_M", 13L to "Q3_K_L", 14L to "Q4_K_S", 15L to "Q4_K_M",
        16L to "Q5_K_S", 17L to "Q5_K_M", 18L to "Q6_K", 19L to "IQ2_XXS", 20L to "IQ2_XS", 21L to "IQ3_XXS",
        22L to "IQ1_S", 23L to "IQ4_NL", 24L to "IQ3_S", 25L to "IQ2_S", 26L to "IQ4_XS", 27L to "I8", 28L to "I16",
        29L to "I32", 30L to "I64", 31L to "F64", 32L to "IQ1_M", 33L to "BF16", 34L to "Q4_0_4_4", 35L to "Q4_0_4_8",
        36L to "Q4_0_8_8", 37L to "TQ1_0", 38L to "TQ2_0", 39L to "MXFP4"
    )

    private val SHARD_REGEX = Regex("""^(.*)-(\d{5})-of-(\d{5})\.gguf$""", RegexOption.IGNORE_CASE)

    fun isSplitShardFileName(name: String): Boolean = SHARD_REGEX.matches(name)

    data class ShardRef(val prefix: String, val index: Int, val count: Int, val fileName: String) {
        fun fileNameFor(index: Int): String = String.format(java.util.Locale.US, "%s-%05d-of-%05d.gguf", prefix, index, count)
    }

    fun parseShardRef(fileName: String): ShardRef? {
        val m = SHARD_REGEX.find(fileName) ?: return null
        val idx = m.groupValues[2].toIntOrNull() ?: return null
        val total = m.groupValues[3].toIntOrNull() ?: return null
        if (idx !in 1..total || total > 10000) return null
        return ShardRef(m.groupValues[1], idx, total, fileName)
    }

    fun resolveEntryShardPath(path: String): String {
        val f = File(path)
        val ref = parseShardRef(f.name) ?: return path
        if (ref.index == 1) return path
        return File(f.parentFile ?: File("."), ref.fileNameFor(1)).absolutePath
    }

    fun missingShardPaths(entryShardPath: String): List<File> {
        val entry = File(resolveEntryShardPath(entryShardPath))
        val ref = parseShardRef(entry.name) ?: return emptyList()
        if (!entry.isFile) return listOf(entry)
        val dir = entry.parentFile ?: return emptyList()
        return (1..ref.count).map { i -> File(dir, ref.fileNameFor(i)) }.filter { !it.isFile || it.length() < 1024L }
    }

    fun validateAndRead(filePath: String): Result<GgufInfo> = runCatching {
        val raf = RandomAccessFile(filePath, "r")
        raf.use { file ->
            val fileLen = file.length()
            if (fileLen < 24L) throw IOException("File too small to be a GGUF model (need at least 24 bytes header)")
            val reader = BufferedChannelReader(file.channel, fileLen)

            val magic = ByteArray(4)
            reader.readFully(magic)
            if (!magic.contentEquals(magicBytes)) throw IOException("Invalid GGUF magic header (not a GGUF file)")
            val version = reader.readInt()
            if (version !in 2..3) throw IOException("Unsupported GGUF version $version (supported: v2, v3)")
            val tensorCount = reader.readLong()
            val kvCount = reader.readLong()
            if (tensorCount < 0L || tensorCount > 50_000_000L) throw IOException("Corrupt GGUF tensor count: $tensorCount")
            if (kvCount < 0L || kvCount > 1_000_000L) throw IOException("Corrupt GGUF metadata count: $kvCount")

            var architecture = ""
            var name = ""
            var sizeLabel = ""
            var fileType = -1L
            var contextLength = 0L
            var blockCount = 0L

            for (i in 0 until kvCount) {
                reader.ensureBytesAvailable(12L)
                val key = reader.readString(MAX_STRING_READ_BYTES)
                val type = reader.readUnsignedIntAsInt()
                val isWanted = key == "general.architecture" || key == "general.name" ||
                    key == "general.size_label" || key == "general.file_type" ||
                    key.endsWith(".context_length") || key.endsWith(".block_count")
                if (isWanted && type != 9) {
                    val v = reader.readValue(type)
                    when {
                        key == "general.architecture" -> architecture = v as? String ?: ""
                        key == "general.name" -> name = v as? String ?: ""
                        key == "general.size_label" -> sizeLabel = v as? String ?: ""
                        key == "general.file_type" -> fileType = (v as? Number)?.toLong() ?: -1L
                        key.endsWith(".context_length") -> contextLength = (v as? Number)?.toLong() ?: contextLength
                        key.endsWith(".block_count") -> blockCount = (v as? Number)?.toLong() ?: blockCount
                    }
                } else {
                    reader.skipValue(type)
                }
            }

            val shardRef = parseShardRef(File(filePath).name)
            val quant = fileTypeNames[fileType] ?: "UNKNOWN"
            val finalName = name.ifBlank { File(filePath).nameWithoutExtension }
            GgufInfo(
                version = version,
                tensorCount = tensorCount,
                kvCount = kvCount,
                architecture = architecture.ifBlank { "unknown" },
                name = finalName,
                sizeLabel = sizeLabel,
                quantization = quant,
                fileType = fileType,
                contextLength = contextLength,
                blockCount = blockCount,
                modelNameFromMetadata = name,
                fileSizeBytes = fileLen,
                metadataEndOffset = reader.position,
                shardIndex = shardRef?.index ?: 1,
                shardCount = shardRef?.count ?: 1,
                isSplitModel = shardRef != null && shardRef.count > 1,
                splitPrefix = shardRef?.prefix.orEmpty()
            )
        }
    }

    private class BufferedChannelReader(
        private val channel: java.nio.channels.FileChannel,
        private val fileLength: Long
    ) {
        private val buf = ByteArray(262144)
        private var bufStart = -1L
        private var bufEnd = -1L
        var position = 0L
            private set

        fun ensureBytesAvailable(n: Long) {
            if (n < 0L || position + n > fileLength) {
                throw IOException("Truncated GGUF metadata: needed $n bytes at offset $position, file size $fileLength")
            }
        }

        private fun refill(atLeast: Int) {
            if (bufStart >= 0L && position >= bufStart && position + atLeast <= bufEnd) return
            bufStart = position
            val toRead = minOf(buf.size.toLong(), fileLength - position).toInt()
            if (toRead <= 0) { bufEnd = position; return }
            val bb = ByteBuffer.wrap(buf, 0, toRead)
            var total = 0
            while (total < toRead) {
                val n = channel.read(bb, bufStart + total)
                if (n < 0) break
                total += n
            }
            bufEnd = position + total
        }

        private fun readByte(): Int {
            ensureBytesAvailable(1L)
            refill(1)
            val v = buf[(position - bufStart).toInt()].toInt() and 0xFF
            position++
            return v
        }

        private fun readLe(valueBytes: Int): Long {
            ensureBytesAvailable(valueBytes.toLong())
            refill(valueBytes)
            val off = (position - bufStart).toInt()
            var r = 0L
            for (i in 0 until valueBytes) r = r or ((buf[off + i].toLong() and 0xFFL) shl (8 * i))
            position += valueBytes.toLong()
            return r
        }

        fun readFully(dst: ByteArray) {
            ensureBytesAvailable(dst.size.toLong())
            var read = 0
            while (read < dst.size) {
                refill(dst.size - read)
                val avail = (bufEnd - position).toInt().coerceAtLeast(1)
                val n = minOf(dst.size - read, avail)
                System.arraycopy(buf, (position - bufStart).toInt(), dst, read, n)
                position += n.toLong()
                read += n
            }
        }

        fun skipBytes(n: Long) {
            ensureBytesAvailable(n)
            position += n
        }

        fun readInt(): Int = readLe(4).toInt()

        fun readUnsignedIntAsInt(): Int {
            val v = readLe(4)
            if (v > Int.MAX_VALUE.toLong()) throw IOException("Unsupported large GGUF metadata type code $v")
            return v.toInt()
        }

        fun readLong(): Long = readLe(8)

        fun readString(maxAlloc: Long): String {
            val len = readLong()
            if (len < 0L || len > fileLength) throw IOException("Invalid GGUF string length: $len")
            if (len > maxAlloc) {
                skipBytes(len)
                return ""
            }
            ensureBytesAvailable(len)
            val out = ByteArray(len.toInt())
            readFully(out)
            return String(out, StandardCharsets.UTF_8)
        }

        fun readValue(type: Int): Any? = when (type) {
            0 -> readLe(1)
            1 -> readByte().toByte()
            2 -> readLe(2)
            3 -> readLe(2).toShort()
            4 -> readLe(4)
            5 -> readInt().toLong()
            6 -> Float.fromBits(readLe(4).toInt()).toDouble()
            7 -> readByte() != 0
            8 -> readString(MAX_STRING_READ_BYTES)
            10 -> readLe(8)
            11 -> readLong()
            12 -> Double.fromBits(readLe(8))
            else -> throw IOException("Unsupported GGUF metadata type $type")
        }

        fun skipValue(type: Int) {
            if (type == 8) { val len = readStringLengthPrefix(); skipBytes(len); return }
            if (type == 9) {
                val elemType = readUnsignedIntAsInt()
                val count = readLong()
                if (count < 0L || count > 2_000_000_000L) throw IOException("Invalid GGUF array count $count")
                if (elemType == 8) {
                    for (i in 0 until count) skipBytes(readStringLengthPrefix())
                } else {
                    val w = scalarWidth(elemType) ?: throw IOException("Unsupported GGUF array element type $elemType")
                    val total = count * w.toLong()
                    if (count != 0L && total / count != w.toLong()) throw IOException("GGUF array byte length overflow")
                    skipBytes(total)
                }
                return
            }
            val w = scalarWidth(type) ?: throw IOException("Unknown GGUF metadata type $type")
            skipBytes(w.toLong())
        }

        private fun readStringLengthPrefix(): Long {
            val len = readLong()
            if (len < 0L || len > fileLength) throw IOException("Invalid GGUF string length in array: $len")
            return len
        }
    }

    private fun scalarWidth(type: Int): Int? = when (type) {
        0, 1, 7 -> 1
        2, 3 -> 2
        4, 5, 6 -> 4
        10, 11, 12 -> 8
        else -> null
    }
}
