package com.aether.controlcenter.ai

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    val modelNameFromMetadata: String
)

/**
 * Pure JVM GGUF v2/v3 metadata parser. Reads only header and metadata key-value pairs;
 * large arrays (e.g. tokenizer vocab) are skipped without allocation.
 */
object GgufParser {
    private val magicBytes = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())

    val fileTypeNames = mapOf(
        0L to "F32", 1L to "F16", 2L to "Q4_0", 3L to "Q4_1", 7L to "Q8_0", 8L to "Q5_0", 9L to "Q5_1",
        10L to "Q2_K", 11L to "Q3_K_S", 12L to "Q3_K_M", 13L to "Q3_K_L", 14L to "Q4_K_S", 15L to "Q4_K_M",
        16L to "Q5_K_S", 17L to "Q5_K_M", 18L to "Q6_K", 19L to "IQ2_XXS", 20L to "IQ2_XS", 21L to "IQ3_XXS",
        22L to "IQ1_S", 23L to "IQ4_NL", 24L to "IQ3_S", 25L to "IQ2_S", 26L to "IQ4_XS", 27L to "I8", 28L to "I16",
        29L to "I32", 30L to "I64", 31L to "F64", 32L to "IQ1_M", 33L to "BF16", 34L to "Q4_0_4_4", 35L to "Q4_0_4_8",
        36L to "Q4_0_8_8", 37L to "TQ1_0", 38L to "TQ2_0", 39L to "MXFP4"
    )

    fun validateAndRead(filePath: String): Result<GgufInfo> = runCatching {
        val raf = java.io.RandomAccessFile(filePath, "r")
        raf.use { file ->
            require(file.length() >= 24) { "File too small to be a GGUF model" }
            val magic = ByteArray(4).also { file.readFully(it) }
            if (!magic.contentEquals(magicBytes)) throw IOException("Invalid GGUF magic header (not a GGUF file)")
            val headerBuf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            file.readFully(headerBuf.array())
            headerBuf.position(0)
            val version = headerBuf.int
            if (version !in 2..3) throw IOException("Unsupported GGUF version $version (supported: v2, v3)")
            val tensorCount = headerBuf.long
            val kvCount = headerBuf.long
            if (tensorCount < 0 || kvCount < 0 || kvCount > 100_000) throw IOException("Corrupt GGUF header counts")

            var architecture = ""
            var name = ""
            var sizeLabel = ""
            var fileType = -1L
            var contextLength = 0L
            var blockCount = 0L
            val mmapChannel = file.channel
            val mapSize = minOf(file.length(), 64L * 1024 * 1024) // metadata area typically <64MB
            val mapped = mmapChannel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, mapSize)
                .order(ByteOrder.LITTLE_ENDIAN)
            mapped.position(24)

            for (i in 0 until kvCount.toInt()) {
                val key = readString(mapped)
                val type = readU32(mapped)
                val shouldRead = key == "general.architecture" || key == "general.name" ||
                    key == "general.size_label" || key == "general.file_type" ||
                    key.endsWith(".context_length") || key.endsWith(".block_count")
                if (shouldRead && type != 9) {
                    val v = readValue(mapped, type)
                    when (key) {
                        "general.architecture" -> architecture = v as? String ?: ""
                        "general.name" -> name = v as? String ?: ""
                        "general.size_label" -> sizeLabel = v as? String ?: ""
                        "general.file_type" -> fileType = (v as? Number)?.toLong() ?: -1L
                        "context_length", "${architecture}.context_length" -> contextLength = (v as? Number)?.toLong() ?: 0L
                    }
                    if (key.endsWith(".context_length")) contextLength = (v as? Number)?.toLong() ?: contextLength
                    if (key.endsWith(".block_count")) blockCount = (v as? Number)?.toLong() ?: 0L
                } else {
                    skipValue(mapped, type)
                }
            }
            val quant = fileTypeNames[fileType] ?: "UNKNOWN"
            val finalName = name.ifBlank { java.io.File(filePath).nameWithoutExtension }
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
                modelNameFromMetadata = name
            )
        }
    }

    private fun ensureRemaining(buf: ByteBuffer, n: Int) {
        if (buf.remaining() < n) throw IOException("Truncated GGUF metadata section (exceeds 64MB metadata window or corrupt file)")
    }

    private fun readU32(buf: ByteBuffer): Int {
        ensureRemaining(buf, 4)
        val v = buf.int
        if (v < 0) throw IOException("Invalid GGUF type code")
        return v
    }

    private fun readString(buf: ByteBuffer): String {
        ensureRemaining(buf, 8)
        val len = buf.long
        if (len < 0 || len > 16L * 1024 * 1024) throw IOException("Invalid GGUF string length: $len")
        ensureRemaining(buf, len.toInt())
        val bytes = ByteArray(len.toInt())
        buf.get(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun readValue(buf: ByteBuffer, type: Int): Any? = when (type) {
        0 -> { ensureRemaining(buf, 1); buf.get().toInt() and 0xFF }
        1 -> { ensureRemaining(buf, 1); buf.get().toInt() }
        2 -> { ensureRemaining(buf, 2); buf.short.toInt() and 0xFFFF }
        3 -> { ensureRemaining(buf, 2); buf.short.toInt() }
        4 -> { ensureRemaining(buf, 4); buf.int.toLong() and 0xFFFFFFFFL }
        5 -> { ensureRemaining(buf, 4); buf.int.toLong() }
        6 -> { ensureRemaining(buf, 4); buf.float.toDouble() }
        7 -> { ensureRemaining(buf, 1); buf.get() != 0.toByte() }
        8 -> readString(buf)
        10 -> { ensureRemaining(buf, 8); buf.long }
        11 -> { ensureRemaining(buf, 8); buf.long }
        12 -> { ensureRemaining(buf, 8); buf.double.toLong() }
        else -> throw IOException("Unsupported GGUF metadata type $type")
    }

    private fun skipValue(buf: ByteBuffer, type: Int) {
        if (type == 8) { readString(buf); return }
        if (type == 9) {
            val elemType = readU32(buf)
            ensureRemaining(buf, 8)
            val count = buf.long
            if (count < 0 || count > 100_000_000) throw IOException("Invalid GGUF array count $count")
            if (elemType == 8) {
                for (i in 0 until count.toInt()) {
                    val len = buf.long
                    if (len < 0 || len > Int.MAX_VALUE) throw IOException("Invalid string length in array")
                    ensureRemaining(buf, len.toInt())
                    buf.position(buf.position() + len.toInt())
                }
            } else {
                val width = scalarWidth(elemType) ?: throw IOException("Unsupported array element type $elemType")
                val bytes = count * width
                if (bytes > Int.MAX_VALUE) throw IOException("GGUF array exceeds metadata window")
                ensureRemaining(buf, bytes.toInt())
                buf.position(buf.position() + bytes.toInt())
            }
            return
        }
        val w = scalarWidth(type) ?: throw IOException("Unknown GGUF type $type")
        ensureRemaining(buf, w)
        buf.position(buf.position() + w)
    }

    private fun scalarWidth(type: Int): Int? = when (type) {
        0, 1, 7 -> 1
        2, 3 -> 2
        4, 5, 6 -> 4
        10, 11, 12 -> 8
        else -> null
    }
}
