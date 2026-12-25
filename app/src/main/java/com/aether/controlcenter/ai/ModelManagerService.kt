package com.aether.controlcenter.ai

import android.content.Context
import android.net.Uri
import android.os.StatFs
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.ModelEntity
import com.aether.controlcenter.security.Permission
import com.aether.controlcenter.security.ZeroTrust
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class ModelManagerService(
    private val context: Context,
    private val db: AetherDatabase,
    val engine: AIModelEngine,
    private val zeroTrust: ZeroTrust
) {
    suspend fun importFromUri(uri: Uri, onProgress: (Float) -> Unit = {}): Result<ModelEntity> = withContext(Dispatchers.IO) {
        runCatching {
            zeroTrust.authorize(Permission.MANAGE_KNOWLEDGE, "import GGUF model")
            val resolver = context.contentResolver
            val displayName = resolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
            } ?: "model-${System.currentTimeMillis()}.gguf"
            require(displayName.lowercase().endsWith(".gguf")) { "Selected file must have a .gguf extension ($displayName)" }

            var declaredSize = -1L
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) declaredSize = c.getLong(0)
            }
            val modelDir = File(context.filesDir, "models").apply { mkdirs() }
            val stat = StatFs(modelDir.absolutePath)
            val freeBytes = stat.availableBytes
            if (declaredSize > 0 && freeBytes < declaredSize + 128L * 1024 * 1024) {
                throw IllegalStateException("Insufficient storage space: need ${declaredSize / 1048576} MB plus 128 MB headroom, only ${freeBytes / 1048576} MB free")
            }

            val target = File(modelDir, "${UUID.randomUUID().toString().take(8)}_${displayName.sanitizeFileName()}")
            val tmp = File(modelDir, target.name + ".part")
            try {
                val total = if (declaredSize > 0) declaredSize else -1L
                var copied = 0L
                resolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().buffered(1024 * 256).use { out ->
                        val buf = ByteArray(512 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            out.write(buf, 0, n)
                            copied += n
                            if (copied > 20L * 1024 * 1024 * 1024) throw IllegalStateException("Model exceeds 20 GB size cap")
                            if (total > 0) onProgress((copied.toFloat() / total).coerceIn(0f, 0.99f))
                        }
                    }
                } ?: throw IllegalStateException("Cannot open selected model file")
                onProgress(0.99f)
                val info = GgufParser.validateAndRead(tmp.absolutePath).getOrThrow()
                if (!tmp.renameTo(target)) throw IllegalStateException("Failed to move validated model into model library")
                onProgress(1f)
                val model = ModelEntity(
                    id = UUID.randomUUID().toString(),
                    path = target.absolutePath,
                    displayName = displayName.removeSuffix(".gguf").ifBlank { info.name },
                    sizeBytes = target.length(),
                    quantization = info.quantization,
                    architecture = info.architecture,
                    parameterLabel = info.sizeLabel.ifBlank { "${info.tensorCount} tensors" },
                    tensorCount = info.tensorCount,
                    contextSize = (info.contextLength.toInt().takeIf { it in 512..16384 } ?: 4096).coerceAtMost(8192),
                    threads = defaultThreads()
                )
                db.modelDao().upsert(model)
                zeroTrust.audit("MODEL_IMPORT", "model", true, "${model.displayName} (${info.quantization})")
                model
            } catch (e: Exception) {
                tmp.delete()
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
            val info = GgufParser.validateAndRead(f.absolutePath).getOrThrow()
            db.modelDao().getByPath(f.absolutePath)?.let { return@runCatching it }
            val model = ModelEntity(
                id = UUID.randomUUID().toString(),
                path = f.absolutePath,
                displayName = f.nameWithoutExtension,
                sizeBytes = f.length(),
                quantization = info.quantization,
                architecture = info.architecture,
                parameterLabel = info.sizeLabel.ifBlank { "${info.tensorCount} tensors" },
                tensorCount = info.tensorCount,
                contextSize = (info.contextLength.toInt().takeIf { it in 512..16384 } ?: 4096),
                threads = defaultThreads()
            )
            db.modelDao().upsert(model)
            model
        }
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
        require(contextSize in 512..32768) { "Context size must be 512–32768" }
        require(threads in 1..16) { "Threads must be 1–16" }
        require(maxTokens in 16..8192) { "Max tokens must be 16–8192" }
        db.modelDao().upsert(model.copy(contextSize = contextSize, threads = threads, maxTokens = maxTokens, temperature = temperature.coerceIn(0f, 2f), topP = topP.coerceIn(0.05f, 1f), topK = topK.coerceIn(0, 500), repeatPenalty = repeatPenalty.coerceIn(1f, 2f)))
    }

    /** Ensures a GGUF model is loaded, loading the most recently loaded / first valid model automatically. */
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
            ?: throw IllegalStateException("No GGUF model in library. Import a .gguf model in Model Library or add a Free/Custom API provider in AI Studio.")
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
        // Only delete copied files inside our app model dir; keep external user files intact if imported by path.
        val dirPath = File(context.filesDir, "models").canonicalPath
        val target = File(model.path)
        if (target.canonicalPath.startsWith(dirPath + File.separator)) target.delete()
        db.modelDao().delete(model)
    }

    private fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 8).let { minOf(it, 6) }

    private fun String.sanitizeFileName(): String = replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
}
