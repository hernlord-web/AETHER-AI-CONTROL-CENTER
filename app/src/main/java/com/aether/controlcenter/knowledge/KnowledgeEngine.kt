package com.aether.controlcenter.knowledge

import android.content.Context
import android.net.Uri
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.KnowledgeChunkEntity
import com.aether.controlcenter.data.db.KnowledgeDocEntity
import com.aether.controlcenter.data.db.PersonaEntity
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlin.math.sqrt

enum class MemoryScope(val defaultTtlMs: Long?) {
    SHORT_TERM(24 * 60 * 60 * 1000L),
    LONG_TERM(null),
    CONVERSATION(7 * 24 * 60 * 60 * 1000L),
    PERSONA(null),
    BOT(null),
    ADMIN(null),
    TASK_CONTEXT(2 * 60 * 60 * 1000L)
}

object TextChunker {
    fun chunk(text: String, maxChars: Int = 850, overlap: Int = 120): List<String> {
        val clean = text.replace("\r\n", "\n").replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n").trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= maxChars) return listOf(clean)
        val out = mutableListOf<String>()
        var start = 0
        while (start < clean.length) {
            var end = (start + maxChars).coerceAtMost(clean.length)
            if (end < clean.length) {
                val window = clean.substring(start, end)
                val lastBreak = maxOf(window.lastIndexOf("\n\n"), window.lastIndexOf(". "), window.lastIndexOf("\n"))
                if (lastBreak > maxChars * 0.35) end = start + lastBreak + 1
            }
            val piece = clean.substring(start, end).trim()
            if (piece.isNotEmpty()) out.add(piece)
            if (end >= clean.length) break
            start = (end - overlap).coerceAtLeast(start + 1)
        }
        return out
    }

    fun sha256(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
}

/**
 * Lightweight local vector embeddings via signed feature hashing of unigrams + bigrams.
 * Deterministic, zero native memory overhead, ~128 bytes per chunk. This is lexical-semantic
 * vector similarity (not a neural transformer embedding model).
 */
object FeatureVectorizer {
    const val DIM = 128

    private fun hashToken(token: String, seed: Int): Long {
        var h = (1125899906842597L * seed + 31) xor token.fold(1125899906842597L) { acc, ch ->
            (acc * 1099511628211L) xor ch.code.toLong()
        }
        h = h xor (h ushr 33)
        h *= 0xff51afd7ed558ccdUL.toLong()
        h = h xor (h ushr 33)
        return h
    }

    fun embedVector(text: String, dim: Int = DIM): FloatArray {
        val vec = FloatArray(dim)
        val tokens = Regex("[\\p{L}\\p{N}]{2,}").findAll(text.lowercase()).map { it.value }.take(400).toList()
        val features = tokens + tokens.zipWithNext { a, b -> "$a $b" }
        for (f in features) {
            val h = hashToken(f, 7)
            val idx = (h and Long.MAX_VALUE).mod(dim.toLong()).toInt()
            val sign = if ((h ushr 60) % 2 == 0L) 1f else -1f
            vec[idx] += sign
        }
        var norm = 0.0
        for (v in vec) norm += v * v
        norm = sqrt(norm)
        if (norm > 0) for (i in vec.indices) vec[i] = (vec[i] / norm).toFloat()
        return vec
    }

    fun encodeBase64(text: String): String {
        val vec = embedVector(text)
        val bytes = ByteArray(DIM) { i -> (vec[i] * 127f).toInt().coerceIn(-127, 127).toByte() }
        return java.util.Base64.getEncoder().withoutPadding().encodeToString(bytes)
    }

    fun cosineFromBase64(a: String, b: String): Float {
        val ba = java.util.Base64.getDecoder().decode(a)
        val bb = java.util.Base64.getDecoder().decode(b)
        if (ba.size != bb.size || ba.isEmpty()) return 0f
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in ba.indices) {
            val x = ba[i].toDouble()
            val y = bb[i].toDouble()
            dot += x * y
            na += x * x
            nb += y * y
        }
        return if (na == 0.0 || nb == 0.0) 0f else (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }
}

data class RetrievedChunk(
    val docTitle: String,
    val sourceLabel: String,
    val text: String,
    val score: Float,
    val scope: String
)

object DocumentTextExtractor {
    fun extractPdf(bytes: ByteArray): String {
        return PDDocument.load(bytes).use { doc ->
            PDFTextStripper().apply { sortByPosition = true }.getText(doc)
        }
    }

    fun extractPdfWithContext(context: Context, bytes: ByteArray): String {
        PDFBoxResourceLoader.init(context.applicationContext)
        return PDDocument.load(bytes).use { doc ->
            PDFTextStripper().apply { sortByPosition = true }.getText(doc)
        }
    }

    fun extractDocx(input: InputStream): String {
        ZipInputStream(input.buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val xml = zip.readBytes().toString(Charsets.UTF_8)
                    return parseWordXml(xml)
                }
                entry = zip.nextEntry
            }
        }
        throw IllegalArgumentException("DOCX archive does not contain word/document.xml")
    }

    fun parseWordXml(xml: String): String {
        val paragraphs = Regex("<w:p\\b[^>]*>([\\s\\S]*?)</w:p>").findAll(xml).map { m ->
            Regex("<w:t\\b[^>]*>([\\s\\S]*?)</w:t>").findAll(m.groupValues[1])
                .map { unescapeXml(it.groupValues[1]) }.joinToString("")
        }.filter { it.isNotBlank() }.toList()
        if (paragraphs.isNotEmpty()) return paragraphs.joinToString("\n")
        return unescapeXml(xml.replace(Regex("<[^>]+>"), " "))
    }

    private fun unescapeXml(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            if (s[i] == '&') {
                val semi = s.indexOf(';', i)
                if (semi in (i + 1) until (i + 12)) {
                    val entity = s.substring(i + 1, semi)
                    val decoded = when {
                        entity == "amp" -> "&"
                        entity == "lt" -> "<"
                        entity == "gt" -> ">"
                        entity == "quot" -> "\""
                        entity == "apos" -> "'"
                        entity.startsWith("#x") -> entity.drop(2).toIntOrNull(16)?.toChar()?.toString()
                        entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.toChar()?.toString()
                        else -> null
                    }
                    if (decoded != null) {
                        append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            append(s[i])
            i++
        }
    }
}

class KnowledgeEngine(private val context: Context, private val db: AetherDatabase) {

    suspend fun addText(
        title: String,
        text: String,
        sourceType: String,
        sourceUri: String = "",
        scope: MemoryScope = MemoryScope.LONG_TERM,
        ownerId: String? = null,
        url: String? = null,
        customTtlMs: Long? = null,
        summaryTag: String? = null
    ): Result<KnowledgeDocEntity> = withContext(Dispatchers.IO) {
        runCatching {
            require(text.isNotBlank()) { "Document has no extractable text" }
            require(title.isNotBlank()) { "Title is required" }
            val now = System.currentTimeMillis()
            val hash = TextChunker.sha256(text)
            val existing = if (url != null) db.knowledgeDao().findByUrl(url, scope.name) else null
            val docId = existing?.id ?: UUID.randomUUID().toString()
            val expiresAt = customTtlMs?.let { now + it } ?: scope.defaultTtlMs?.let { now + it }
            val parts = TextChunker.chunk(text)
            val doc = KnowledgeDocEntity(
                id = docId,
                title = title.trim().take(200),
                sourceType = sourceType,
                sourceUri = sourceUri.take(500),
                scope = scope.name,
                scopeOwnerId = ownerId,
                url = url,
                charCount = text.length,
                chunkCount = parts.size,
                expiresAt = expiresAt,
                contentHash = hash,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now
            )
            db.knowledgeDao().deleteChunksForDoc(docId)
            db.knowledgeDao().upsertDoc(doc)
            val chunks = parts.mapIndexed { idx, chunk ->
                KnowledgeChunkEntity(
                    id = UUID.randomUUID().toString(),
                    docId = docId,
                    docTitle = doc.title,
                    scope = scope.name,
                    ownerId = ownerId,
                    ordinal = idx,
                    text = if (summaryTag != null && idx == 0) "[$summaryTag] $chunk" else chunk,
                    sourceLabel = "$sourceType • ${doc.title.take(60)}",
                    expiresAt = expiresAt,
                    vectorB64 = FeatureVectorizer.encodeBase64(chunk)
                )
            }
            db.knowledgeDao().insertChunks(chunks)
            doc
        }
    }

    suspend fun deleteDoc(doc: KnowledgeDocEntity) = withContext(Dispatchers.IO) {
        db.knowledgeDao().deleteChunksForDoc(doc.id)
        db.knowledgeDao().deleteDoc(doc)
    }

    suspend fun purgeExpired(): Int = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val c = db.knowledgeDao().deleteExpiredChunks(now)
        val d = db.knowledgeDao().deleteExpiredDocs(now)
        d + c
    }

    suspend fun importUri(uri: Uri, displayName: String, scope: MemoryScope, ownerId: String? = null): Result<KnowledgeDocEntity> =
        withContext(Dispatchers.IO) {
            runCatching {
                val name = displayName.lowercase()
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalArgumentException("Cannot read selected file")
                require(bytes.size <= 40 * 1024 * 1024) { "File exceeds 40 MB import limit" }
                val text = when {
                    name.endsWith(".pdf") -> DocumentTextExtractor.extractPdfWithContext(context, bytes)
                    name.endsWith(".docx") -> DocumentTextExtractor.extractDocx(ByteArrayInputStream(bytes))
                    name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".markdown") || name.endsWith(".json") || name.endsWith(".csv") ->
                        bytes.toString(Charsets.UTF_8)
                    else -> throw IllegalArgumentException("Unsupported format. Supported: PDF, TXT, DOCX, Markdown.")
                }
                val type = when {
                    name.endsWith(".pdf") -> "PDF"
                    name.endsWith(".docx") -> "DOCX"
                    name.endsWith(".md") || name.endsWith(".markdown") -> "MARKDOWN"
                    else -> "TXT"
                }
                addText(displayName, text, type, uri.toString(), scope, ownerId).getOrThrow()
            }
        }

    /**
     * Scoped retrieval. Admin knowledge is strictly excluded unless [forAdmin] is true AND
     * (for non-admin global queries) persona permissions permit it. Public bot replies always pass forAdmin=false.
     */
    suspend fun retrieve(
        query: String,
        limit: Int = 5,
        persona: PersonaEntity? = null,
        botId: String? = null,
        conversationId: String? = null,
        taskId: String? = null,
        forAdmin: Boolean = false
    ): List<RetrievedChunk> = withContext(Dispatchers.IO) {
        db.knowledgeDao().deleteExpiredChunks(System.currentTimeMillis())
        val queryVec = FeatureVectorizer.embedVector(query)
        val now = System.currentTimeMillis()

        val pools = mutableListOf<List<KnowledgeChunkEntity>>()
        pools += db.knowledgeDao().candidateChunks("LONG_TERM", null, "LONG_TERM")
        pools += db.knowledgeDao().candidateChunks("SHORT_TERM", null, "LONG_TERM")
        botId?.let { pools += db.knowledgeDao().botChunks(it) }
        if (persona?.allowKnowledge != false) {
            persona?.id?.let { pools += db.knowledgeDao().personaChunks(it) }
        }
        if (forAdmin) pools += db.knowledgeDao().adminChunks()
        // Also include scoped owner matches for CONVERSATION and TASK_CONTEXT.
        val candidates = pools.flatten().distinctBy { it.id }.filter { chunk ->
            if (chunk.expiresAt != null && chunk.expiresAt < now) return@filter false
            when (chunk.scope) {
                "ADMIN" -> forAdmin
                "PERSONA" -> persona?.allowKnowledge != false && (chunk.ownerId == null || chunk.ownerId == persona?.id)
                "BOT" -> botId == null || chunk.ownerId == botId
                "CONVERSATION" -> conversationId != null && chunk.ownerId == conversationId
                "TASK_CONTEXT" -> taskId != null && chunk.ownerId == taskId
                else -> true
            }
        }

        val qTokens = Regex("[\\p{L}\\p{N}]{2,}").findAll(query.lowercase()).map { it.value }.toSet()
        if (qTokens.isEmpty() && query.isBlank()) return@withContext emptyList()

        candidates.map { chunk ->
            val textLower = chunk.text.lowercase()
            val matches = qTokens.count { it in textLower }
            val keyword = if (qTokens.isEmpty()) 0f else matches.toFloat() / qTokens.size
            val sim = FeatureVectorizer.cosineFromBase64(
                chunk.vectorB64,
                FeatureVectorizer.encodeVectorB64FromFloat(queryVec)
            )
            val score = 0.45f * keyword + 0.55f * maxOf(0f, sim)
            RetrievedChunk(chunk.docTitle, chunk.sourceLabel, chunk.text, score, chunk.scope)
        }.filter { it.score > 0.08f }
            .sortedByDescending { it.score }
            .take(limit)
    }

    private fun FeatureVectorizer.encodeVectorB64FromFloat(vec: FloatArray): String {
        val bytes = ByteArray(vec.size) { i -> (vec[i] * 127f).toInt().coerceIn(-127, 127).toByte() }
        return java.util.Base64.getEncoder().withoutPadding().encodeToString(bytes)
    }

    fun formatRagContext(chunks: List<RetrievedChunk>, maxChars: Int = 5500): String {
        if (chunks.isEmpty()) return ""
        val sb = StringBuilder("Relevant knowledge retrieved (cite sources when used):\n")
        for ((i, c) in chunks.withIndex()) {
            val entry = "\n[${i + 1}] Source: ${c.sourceLabel} (${c.scope})\n${c.text}\n"
            if (sb.length + entry.length > maxChars) break
            sb.append(entry)
        }
        return sb.toString()
    }
}
