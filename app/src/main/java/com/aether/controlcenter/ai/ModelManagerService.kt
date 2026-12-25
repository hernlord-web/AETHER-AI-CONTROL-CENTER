package com.aether.controlcenter.ai

import android.content.Context
import android.net.Uri
import android.os.StatFs
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.ModelEntity
import com.aether.controlcenter.security.Permission
import com.aether.controlcenter.security.ZeroTrust
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class ModelManagerService(
    private val context: Context,
    private val db: AetherDatabase,
    val engine: AIModelEngine,
    private val zeroTrust: ZeroTrust
) {
    suspend fun importFromUri(uri: Uri, onProgress: (Float) -> Unit = {}): Result<ModelEntity> =
        importMultipleFromUris(listOf(uri), onProgress)

    /** Imports a single GGUF or all parts of a multi-shard GGUF (Unsloth / Qwen *-00001-of-0000N.gguf). */
    suspend fun importMultipleFromUris(uris: List<Uri>, onProgress: (Float) -> Unit = {}): Result<ModelEntity> = withContext(Dispatchers.IO) {
        runCatching {
            require(uris.isNotEmpty()) { "No files selected" }
            zeroTrust.authorize(Permission.MANAGE_KNOWLEDGE, "import GGUF model")
            val resolver = context.contentResolver
            val names = uris.map { uri ->
                resolver.query(uri, null, null, null, null)?.use { c ->
                    val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
                } ?: "model-${System.currentTimeMillis()}.gguf"
            }
            val firstIdx = names.indices.maxByOrNull { i ->
                val r = GgufParser.parseShardRef(names[i])
                if (r != null) if (r.index == 1) 0 else 10 else 20
            } ?: 0
            names.forEach { require(it.lowercase().endsWith(".gguf")) { "Selected file must have a .gguf extension ($it)" } }

            var totalDeclared = 0L
            uris.forEach { uri ->
                resolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) totalDeclared += c.getLong(0)
                }
            }
            val baseDir = File(context.filesDir, "models").apply { mkdirs() }
            val freeBytes = StatFs(baseDir.absolutePath).availableBytes
            if (totalDeclared > 0 && freeBytes < totalDeclared + 256L * 1024 * 1024) {
                throw IllegalStateException("Insufficient storage space: need ${totalDeclared / 1048576} MB plus 256 MB headroom, only ${freeBytes / 1048576} MB free")
            }

            val shardRef = GgufParser.parseShardRef(names[firstIdx])
            // Preserve original shard file names inside a dedicated model folder so llama.cpp finds all shards.
            val modelDir = if (shardRef != null || uris.size > 1) File(baseDir, UUID.randomUUID().toString().take(10)).apply { mkdirs() } else baseDir
            val copiedFiles = ArrayList<Pair<File, Long>>()
            val totalWork = if (totalDeclared > 0) totalDeclared.toFloat() else uris.size.toFloat()
            var bytesCopiedTotal = 0L
            var filesDone = 0

            try {
                val sortedUris = uris.mapIndexed { idx, u -> Triple(idx, u, names[idx]) }.sortedWith { a, b ->
                    val ra = GgufParser.parseShardRef(a.third)
                    val rb = GgufParser.parseShardRef(b.third)
                    (ra?.index ?: a.first).compareTo(rb?.index ?: b.first)
                }
                for ((_, uri, name) in sortedUris) {
                    val cleanName = name.sanitizeFileName()
                    val target = if (shardRef != null || uris.size > 1) File(modelDir, cleanName) else File(modelDir, "${UUID.randomUUID().toString().take(8)}_$cleanName")
                    val tmp = File(target.parentFile, target.name + ".part")
                    resolver.openInputStream(uri)?.use { input ->
                        tmp.outputStream().buffered(512 * 1024).use { out ->
                            val buf = ByteArray(1024 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n == -1) break
                                out.write(buf, 0, n)
                                bytesCopiedTotal += n
                                if (bytesCopiedTotal > 64L * 1024 * 1024 * 1024) throw IllegalStateException("Model exceeds 64 GB size cap")
                                val p = if (totalDeclared > 0) (bytesCopiedTotal / totalWork) else ((filesDone + 0.5f) / totalWork)
                                onProgress(p.coerceIn(0f, 0.98f))
                            }
                        }
                    } ?: throw IllegalStateException("Cannot open selected model file")
                    if (!tmp.renameTo(target)) throw IllegalStateException("Failed to move validated model into model library")
                    copiedFiles.add(target to target.length())
                    filesDone++
                }

                val entryFile = if (shardRef != null) {
                    File(modelDir, shardRef.fileNameFor(1))
                } else copiedFiles.first().first
                val info = GgufParser.validateAndRead(entryFile.absolutePath).getOrThrow()
                val missing = GgufParser.missingShardPaths(entryFile.absolutePath)
                if (missing.isNotEmpty()) {
                    throw IllegalStateException("Multi-shard GGUF is incomplete: missing ${missing.size} shard(s) such as ${missing.first().name}. Import all parts (*-00001-of-0000N.gguf …) together or use folder import.")
                }
                val totalBytes = copiedFiles.sumOf { it.second }
                onProgress(1f)
                val model = ModelEntity(
                    id = UUID.randomUUID().toString(),
                    path = entryFile.absolutePath,
                    displayName = entryFile.nameWithoutExtension.removeSuffix("-00001-of-${String.format("%05d", info.shardCount)}").ifBlank { info.name },
                    sizeBytes = totalBytes,
                    quantization = info.quantization,
                    architecture = info.architecture,
                    parameterLabel = info.sizeLabel.ifBlank { "${info.tensorCount} tensors" },
                    tensorCount = info.tensorCount,
                    contextSize = defaultContextFor(info),
                    threads = defaultThreads()
                )
                db.modelDao().upsert(model)
                zeroTrust.audit("MODEL_IMPORT", "model", true, "${model.displayName} (${info.quantization}, shards=${info.shardCount})")
                model
            } catch (e: Exception) {
                if (shardRef != null || uris.size > 1) modelDir.deleteRecursively()
                throw e
            }
        }
    }

    suspend fun importFromFilePath(path: String): Result<ModelEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val f = File(path)
            require(f.exists() && f.isFile) { "File does not exist at path: $path" }
            require(f.canRead()) { "Android scoped storage blocks reading $path directly. Use Import GGUF (SAF file picker) or grant All Files Access in Model Library first." }
            require(f.name.endsWith(".gguf", ignoreCase = true)) { "File must end with .gguf" }
            val entryPath = GgufParser.resolveEntryShardPath(f.absolutePath)
            val entryFile = File(entryPath)
            if (!entryFile.isFile) throw IllegalStateException("Entry shard not found: ${entryFile.absolutePath} (point to *-00001-of-0000N.gguf)")
            db.modelDao().getByPath(entryPath)?.let { return@runCatching it }
            val missing = GgufParser.missingShardPaths(entryPath)
            if (missing.isNotEmpty()) throw IllegalStateException("Missing shard files next to ${entryFile.name}: e.g. ${missing.first().name}")
            val info = GgufParser.validateAndRead(entryPath).getOrThrow()
            val dir = entryFile.parentFile
            val totalBytes = if (info.shardCount > 1 && dir != null) {
                (1..info.shardCount).map { GgufParser.parseShardRef(entryFile.name)!!.fileNameFor(it) }.sumOf { name -> File(dir, name).length() }
            } else entryFile.length()
            val model = ModelEntity(
                id = UUID.randomUUID().toString(),
                path = entryPath,
                displayName = info.name.ifBlank { entryFile.nameWithoutExtension },
                sizeBytes = totalBytes,
                quantization = info.quantization,
                architecture = info.architecture,
                parameterLabel = info.sizeLabel.ifBlank { "${info.tensorCount} tensors" },
                tensorCount = info.tensorCount,
                contextSize = defaultContextFor(info),
                threads = defaultThreads()
            )
            db.modelDao().upsert(model)
            model
        }
    }

    /** Downloads a preset GGUF (including the tiny default SmolLM2-135M) or a custom direct GGUF URL. */
    suspend fun downloadFromUrl(
        url: String,
        preferredFileName: String? = null,
        preset: ModelPreset? = null,
        proxy: java.net.Proxy? = null,
        onProgress: (Float) -> Unit = {}
    ): Result<ModelEntity> = withContext(Dispatchers.IO) {
        runCatching {
            require(url.startsWith("https://") || url.startsWith("http://")) { "Invalid download URL" }
            val mirrors = if (preset != null && url == preset.url) ModelCatalog.downloadMirrors(url) else listOf(url)
            val modelDir = File(context.filesDir, "models").apply { mkdirs() }
            val fileName = ModelCatalog.fileNameFromUrl(url, preferredFileName ?: preset?.fileName ?: "model.gguf").sanitizeFileName()
            val target = File(modelDir, "${UUID.randomUUID().toString().take(8)}_$fileName")
            val tmp = File(modelDir, target.name + ".part")
            val freeBytes = StatFs(modelDir.absolutePath).availableBytes
            val expected = preset?.approxSizeBytes ?: 0L
            if (expected > 0 && freeBytes < expected + 512L * 1024 * 1024) {
                throw IllegalStateException("Not enough free storage (${freeBytes / 1048576} MB free)")
            }

            var lastError: Exception? = null
            for (u in mirrors) {
                try {
                    val model = downloadOnceToModel(u, target, tmp, expected, preset, proxy, onProgress)
                    onProgress(1f)
                    zeroTrust.audit("MODEL_DOWNLOAD", "model", true, "${model.displayName} ${model.sizeBytes / 1048576}MB")
                    return@withContext Result.success(model)
                } catch (e: Exception) {
                    lastError = e
                    runCatching { tmp.delete() }
                }
            }
            throw (lastError ?: IllegalStateException("Model download failed"))
        }
    }

    private suspend fun downloadOnceToModel(
        u: String,
        target: File,
        tmp: File,
        expected: Long,
        preset: ModelPreset?,
        proxy: java.net.Proxy?,
        onProgress: (Float) -> Unit
    ): ModelEntity {
        val client = HttpClients.proxiedBuilder(proxy, 20, 30).callTimeout(0, TimeUnit.SECONDS)
            .followRedirects(true).followSslRedirects(true).build()
        try {
            val model = client.newCall(Request.Builder().url(u).header("User-Agent", "Aether-AI-Control-Center/1.1 (Android)").get().build()).awaitResponse().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Download failed HTTP ${resp.code} from ${u.take(60)}")
                val body = resp.body ?: throw IllegalStateException("Empty download body")
                val total = body.contentLength().takeIf { it > 0 } ?: expected
                body.byteStream().use { input ->
                    tmp.outputStream().buffered(512 * 1024).use { out ->
                        val buf = ByteArray(512 * 1024)
                        var copied = 0L
                        var lastUi = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            out.write(buf, 0, n)
                            copied += n
                            val now = System.currentTimeMillis()
                            if (now - lastUi > 250) {
                                lastUi = now
                                if (total > 0) onProgress((copied.toFloat() / total).coerceIn(0f, 0.98f))
                            }
                        }
                        out.flush()
                    }
                }
                val info = GgufParser.validateAndRead(tmp.absolutePath).getOrThrow()
                if (!tmp.renameTo(target)) throw IllegalStateException("Could not finalize downloaded model file")
                ModelEntity(
                    id = UUID.randomUUID().toString(),
                    path = target.absolutePath,
                    displayName = preset?.title ?: info.name.ifBlank { target.nameWithoutExtension },
                    sizeBytes = target.length(),
                    quantization = info.quantization,
                    architecture = info.architecture,
                    parameterLabel = info.sizeLabel.ifBlank { preset?.title?.substringAfter(' ') ?: "${info.tensorCount} tensors" },
                    tensorCount = info.tensorCount,
                    contextSize = preset?.contextSize ?: defaultContextFor(info),
                    threads = defaultThreads(),
                    maxTokens = if (preset?.isDefault == true) 256 else 512
                )
            }
            db.modelDao().upsert(model)
            return model
        } finally {
            client.dispatcher.cancelAll()
        }
    }

    suspend fun downloadDefaultModel(proxy: java.net.Proxy? = null, onProgress: (Float) -> Unit = {}): Result<ModelEntity> {
        val existing = db.modelDao().listAll().firstOrNull { it.displayName.contains("SmolLM2 135M", ignoreCase = true) && File(it.path).exists() }
        if (existing != null) return Result.success(existing)
        return downloadFromUrl(ModelCatalog.defaultPreset.url, ModelCatalog.defaultPreset.fileName, ModelCatalog.defaultPreset, proxy, onProgress)
    }

    suspend fun updateRuntimeConfig(
        model: ModelEntity,
        contextSize: Int = model.contextSize,
        threads: Int = model.threads,
        maxTokens: Int = model.maxTokens,
        temperature: Float = model.temperature,
        topP: Float = model.topP,
        topK: Int = model.topK,
        repeatPenalty: Float = model.repeatPenalty
    ) {
        require(contextSize in 512..65536) { "Context size must be 512–65536" }
        require(threads in 1..16) { "Threads must be 1–16" }
        require(maxTokens in 16..16384) { "Max tokens must be 16–16384" }
        db.modelDao().upsert(model.copy(contextSize = contextSize, threads = threads, maxTokens = maxTokens, temperature = temperature.coerceIn(0f, 2f), topP = topP.coerceIn(0.05f, 1f), topK = topK.coerceIn(0, 500), repeatPenalty = repeatPenalty.coerceIn(1f, 2f)))
    }

    suspend fun hasImportedModels(): Boolean = db.modelDao().listAll().any { File(it.path).exists() }

    suspend fun startLlamaEngine(): Result<String> = withContext(Dispatchers.IO) {
        engine.initEngine().onFailure { e -> zeroTrust.audit("LLAMA_START", "engine", false, e.message ?: "failed") }
            .onSuccess { info -> zeroTrust.audit("LLAMA_START", "engine", true, info.take(120)) }
    }

    suspend fun ensureLoaded(): ModelEntity {
        val st = engine.state.value
        if (st.isModelLoaded) {
            st.modelId?.let { id -> db.modelDao().getById(id)?.let { return it } }
        }
        val models = db.modelDao().observeAll().first().filter { File(it.path).exists() }
        val candidate = models.firstOrNull { it.status == "LOADED" } ?: models.firstOrNull()
            ?: throw IllegalStateException("No GGUF model in library. Tap 'Install Default Tiny LLM' in Model Library or import your own .gguf model.")
        load(candidate.id).getOrThrow()
        return db.modelDao().getById(candidate.id) ?: candidate
    }

    suspend fun load(modelId: String): Result<Unit> {
        val m = db.modelDao().getById(modelId) ?: return Result.failure(IllegalArgumentException("Model not found"))
        val result = engine.loadModel(m)
        db.modelDao().clearLoadedFlags()
        db.modelDao().updateStatus(modelId, if (result.isSuccess) "LOADED" else "ERROR", result.exceptionOrNull()?.message)
        return result
    }

    suspend fun unload(): Result<Unit> {
        val result = engine.unloadModel()
        db.modelDao().clearLoadedFlags()
        return result
    }

    suspend fun delete(model: ModelEntity) {
        zeroTrust.authorize(Permission.MANAGE_KNOWLEDGE, "delete model")
        if (engine.state.value.modelId == model.id && engine.state.value.isModelLoaded) {
            engine.unloadModel()
        }
        val dirPath = File(context.filesDir, "models").canonicalPath
        val target = File(model.path)
        if (target.parentFile?.canonicalPath?.startsWith(dirPath + File.separator) == true && File(model.path).parentFile != File(context.filesDir, "models")) {
            target.parentFile?.deleteRecursively()
        } else if (target.canonicalPath.startsWith(dirPath + File.separator)) {
            target.delete()
        }
        db.modelDao().delete(model)
    }

    private fun defaultContextFor(info: GgufInfo): Int {
        val meta = info.contextLength.toInt()
        val cap = when {
            meta >= 65536 -> 4096 // Large Qwen context: default to RAM-safe 4K, user can raise to 64K with Q8 KV cache
            meta >= 8192 -> 8192
            meta >= 512 -> meta
            else -> 2048
        }
        return cap.coerceIn(512, 8192)
    }

    private fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 8).let { minOf(it, 6) }

    private fun String.sanitizeFileName(): String = replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
}
