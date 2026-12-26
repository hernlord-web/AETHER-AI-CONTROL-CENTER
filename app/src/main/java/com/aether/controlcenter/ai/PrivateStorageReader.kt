package com.aether.controlcenter.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.aether.controlcenter.knowledge.DocumentTextExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.Serializable
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * A user-picked file from the phone's storage (Downloads, Documents, SD card, USB…) that is
 * read through the Android Storage Access Framework and fed to the LLM as context.
 *
 * The permission is persisted (takePersistableUriPermission), so the LLM can keep answering
 * questions from the same file in later chats and in background queue tasks without asking again.
 */
@Serializable
data class StorageAttachment(
    val uri: String,
    val name: String,
    val mime: String,
    val sizeBytes: Long,
    val charCount: Int,
    val preview: String,
    val addedAt: Long = System.currentTimeMillis(),
    val truncated: Boolean = false
)

/** Persistence + text extraction for [StorageAttachment]s. */
object PrivateStorageReader {
    const val PREFS = "aether_private_storage"
    private const val KEY_FILES = "files_json"
    private const val MAX_ATTACHMENTS = 8
    private const val MAX_BYTES_PER_FILE = 4 * 1024 * 1024
    private const val MAX_ATTACHED_CHARS = 24_000
    const val MAX_ATTACHED_CHARS_FOR_QUEUE = 18_000
    private const val PER_FILE_CAP = 8_000
    private const val PREVIEW_CHARS = 280

    /** MIME types offered by the storage picker (text, PDF, Office, JSON/XML/CSV…). */
    val PICKER_MIME_TYPES = arrayOf(
        "text/*", "application/pdf", "application/json", "application/xml", "text/csv",
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/x-markdown", "application/octet-stream"
    )

    // ---- persistence -------------------------------------------------------

    fun load(context: Context): List<StorageAttachment> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_FILES, null)
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            com.aether.controlcenter.util.appJson.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(StorageAttachment.serializer()), raw
            )
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, files: List<StorageAttachment>) {
        val capped = files.takeLast(MAX_ATTACHMENTS)
        val json = runCatching {
            com.aether.controlcenter.util.appJson.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(StorageAttachment.serializer()), capped
            )
        }.getOrNull() ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_FILES, json).apply()
    }

    fun add(context: Context, attachment: StorageAttachment): List<StorageAttachment> {
        val current = load(context).filter { it.uri != attachment.uri } + attachment
        val capped = if (current.size > MAX_ATTACHMENTS) current.takeLast(MAX_ATTACHMENTS) else current
        save(context, capped)
        return capped
    }

    fun remove(context: Context, uri: String): List<StorageAttachment> {
        val next = load(context).filter { it.uri != uri }
        save(context, next)
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(uri), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        return next
    }

    fun clear(context: Context) {
        load(context).forEach { a ->
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(a.uri), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        save(context, emptyList())
    }

    // ---- reading -----------------------------------------------------------

    suspend fun readUri(context: Context, uri: Uri): Result<StorageAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            var size = -1L
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val s = c.getColumnIndex(OpenableColumns.SIZE)
                        if (n >= 0 && !c.isNull(n)) name = c.getString(n)
                        if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                    }
                }
            }
            val mime = resolver.getType(uri) ?: guessMime(name)
            val bytes: ByteArray = resolver.openInputStream(uri)?.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val r = stream.read(buf)
                    if (r <= 0) break
                    val room = MAX_BYTES_PER_FILE - total
                    if (room <= 0) break
                    out.write(buf, 0, minOf(r.toLong(), room).toInt())
                    total += minOf(r.toLong(), room)
                }
                out.toByteArray()
            } ?: throw IllegalStateException("Android storage did not return a read stream for ${name}")
            if (size < 0) size = bytes.size.toLong()
            val (text, truncatedBySize) = extractText(context, bytes, mime, name)
            if (text.isBlank()) throw IllegalStateException("No readable text found in ${name}")
            val cleaned = text.replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim()
            StorageAttachment(
                uri = uri.toString(),
                name = name,
                mime = mime,
                sizeBytes = size,
                charCount = cleaned.length,
                preview = cleaned.take(PREVIEW_CHARS),
                truncated = truncatedBySize || cleaned.length > PER_FILE_CAP
            )
        }
    }

    /** Extract text from file bytes for the common document types. Returns text + whether the input was clipped. */
    fun extractText(context: Context, bytes: ByteArray, mime: String, name: String): Pair<String, Boolean> {
        val ext = name.substringAfterLast('.', "").lowercase()
        val isPdf = mime.contains("pdf", true) || ext == "pdf"
        val isDocx = mime.contains("wordprocessingml", true) || ext == "docx"
        val isXlsx = mime.contains("spreadsheetml", true) || ext == "xlsx"
        val isPptx = mime.contains("presentationml", true) || ext == "pptx"
        val isHtml = mime.contains("html", true) || ext == "html" || ext == "htm"
        val isImage = mime.startsWith("image/", true) || ext in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic")
        return when {
            isImage -> Pair("", false) // vision is not available to the local LLM; handled in UI
            isPdf -> Pair(runCatching { DocumentTextExtractor.extractPdfWithContext(context, bytes) }.getOrElse { "" }, false)
            isDocx -> Pair(runCatching { DocumentTextExtractor.extractDocx(bytes.inputStream()) }.getOrElse { "" }, false)
            isXlsx -> Pair(runCatching { extractXlsx(bytes) }.getOrElse { "" }, false)
            isPptx -> Pair(runCatching { extractPptx(bytes) }.getOrElse { "" }, false)
            isHtml -> Pair(runCatching { org.jsoup.Jsoup.parse(bytes.toString(Charsets.UTF_8)).text() }.getOrElse { bytes.toString(Charsets.UTF_8) }, false)
            else -> Pair(bytes.toString(Charsets.UTF_8), bytes.size >= MAX_BYTES_PER_FILE)
        }
    }

    private fun extractXlsx(bytes: ByteArray): String {
        val out = StringBuilder()
        java.util.zip.ZipInputStream(bytes.inputStream().buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "xl/sharedStrings.xml") {
                    val xml = zip.readBytes().toString(Charsets.UTF_8)
                    Regex("<t[^>]*>([\\s\\S]*?)</t>").findAll(xml).forEach { out.append(it.groupValues[1].unescape()).append('\n') }
                }
                entry = zip.nextEntry
            }
        }
        return out.toString().trim()
    }

    private fun extractPptx(bytes: ByteArray): String {
        val out = StringBuilder()
        java.util.zip.ZipInputStream(bytes.inputStream().buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name.startsWith("ppt/slides/slide") && entry.name.endsWith(".xml")) {
                    val xml = zip.readBytes().toString(Charsets.UTF_8)
                    out.append("\n— slide —\n")
                    Regex("<a:t>([\\s\\S]*?)</a:t>").findAll(xml).forEach { out.append(it.groupValues[1].unescape()).append('\n') }
                }
                entry = zip.nextEntry
            }
        }
        return out.toString().trim()
    }

    private fun String.unescape(): String = replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "txt", "md", "log", "ini", "toml", "yaml", "yml", "json", "csv", "xml" -> "text/plain"
        "pdf" -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "doc" -> "application/msword"
        "html", "htm" -> "text/html"
        else -> "application/octet-stream"
    }

    // ---- prompt context ----------------------------------------------------

    /**
     * Reads the attached files now and builds a compact context block for the LLM. Called on every
     * turn, so edits to the file on disk are picked up. Returns "" when nothing is attached.
     */
    suspend fun buildContext(context: Context, files: List<StorageAttachment>? = null, maxChars: Int = MAX_ATTACHED_CHARS): String = withContext(Dispatchers.IO) {
        val attached = files ?: load(context)
        if (attached.isEmpty()) return@withContext ""
        val budget = maxChars
        val sb = StringBuilder()
        sb.append("The user has attached these files from their device's storage. You can read their contents below. ")
        sb.append("When the user asks about them, answer ONLY from this content; if the answer is not in the files, say so and do not invent details.\n")
        var remaining = budget
        for (a in attached) {
            if (remaining <= 300) break
            val text = readTextNow(context, a)
            val cap = minOf(PER_FILE_CAP, remaining - 160).coerceAtLeast(200)
            val clipped = text.take(cap)
            val wasCut = clipped.length < text.length
            sb.append("\n===== FILE: ").append(a.name).append(" =====\n")
            sb.append(clipped)
            if (wasCut) sb.append("\n…[truncated: ").append(text.length - clipped.length).append(" more characters]")
            sb.append("\n===== END FILE =====\n")
            remaining -= clipped.length + 120
        }
        sb.toString()
    }

    /** Re-reads one attached file in full (or as much as allowed) for the prompt. */
    suspend fun readTextNow(context: Context, a: StorageAttachment): String = withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse(a.uri)
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching ""
            extractText(context, bytes, a.mime, a.name).first
        }.getOrElse { "ERROR: file could not be read (${it.message ?: "permission expired"}). Ask the user to re-attach it." }
            .let { if (it.isBlank()) "ERROR: no readable text in ${a.name}" else it }
    }

    /** Serialize the list stored as JSON (for the queue task's extraJson). */
    fun toJson(files: List<StorageAttachment>): String = runCatching {
        com.aether.controlcenter.util.appJson.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(StorageAttachment.serializer()), files
        )
    }.getOrElse { "[]" }

    fun fromJson(json: String?): List<StorageAttachment> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            com.aether.controlcenter.util.appJson.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(StorageAttachment.serializer()), json
            )
        }.getOrDefault(emptyList())
    }
}
