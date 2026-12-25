package com.aether.controlcenter.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import com.aether.controlcenter.data.db.ModelEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

data class InferenceConfig(
    val contextSize: Int = 4096,
    val threads: Int = 4,
    val maxTokens: Int = 512,
    val temperature: Float = 0.7f,
    val topP: Float = 0.95f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.1f
)

enum class EngineStatus { UNINITIALIZED, INITIALIZING, READY, LOADING, MODEL_READY, GENERATING, UNLOADING, ERROR }

data class EngineState(
    val status: EngineStatus = EngineStatus.UNINITIALIZED,
    val modelId: String? = null,
    val modelName: String = "None",
    val ramBytes: Long = 0L,
    val systemInfo: String = "CPU backend (llama.cpp)",
    val lastError: String? = null,
    val tokensGenerated: Int = 0,
    val generationElapsedMs: Long = 0L
) {
    val isModelLoaded: Boolean get() = status == EngineStatus.MODEL_READY || status == EngineStatus.GENERATING
    val isBusy: Boolean get() = status in setOf(EngineStatus.INITIALIZING, EngineStatus.LOADING, EngineStatus.GENERATING, EngineStatus.UNLOADING)
}

interface AIModelEngine {
    val state: StateFlow<EngineState>
    suspend fun loadModel(model: ModelEntity): Result<Unit>
    suspend fun unloadModel(): Result<Unit>
    suspend fun initEngine(): Result<String> = Result.success("Engine initialized")
    fun generate(prompt: String, systemPrompt: String = "", config: InferenceConfig = InferenceConfig()): Flow<String>
    fun cancelGeneration()

    /** JEV-style constrained next-token logit scoring over candidate decision labels. */
    suspend fun scoreChoices(systemPrompt: String, prompt: String, choices: List<String>, biases: FloatArray? = null): FloatArray? = null
}

/**
 * Local llama.cpp runtime wrapper. A single model instance exists process-wide, isolated on a
 * single-thread dispatcher; KV conversation state is reset per independent prompt so separate
 * users/bots never leak context into each other.
 */
class LlamaCppModelEngine(private val context: Context) : AIModelEngine {
    private val _state = MutableStateFlow(EngineState())
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    @Volatile private var cancelFlag = false
    @Volatile private var nativeReady = false

    @OptIn(ExperimentalCoroutinesApi::class)
    private val inferenceDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val loadMutex = Mutex()

    private suspend fun ensureInitialized() = withContext(inferenceDispatcher) {
        if (nativeReady) return@withContext
        _state.value = _state.value.copy(status = EngineStatus.INITIALIZING)
        try {
            LlamaNativeBridge.initNative(context.applicationInfo.nativeLibraryDir)
            nativeReady = true
            _state.value = _state.value.copy(
                status = EngineStatus.READY,
                systemInfo = LlamaNativeBridge.systemInfoNative()
            )
        } catch (e: Throwable) {
            _state.value = _state.value.copy(status = EngineStatus.ERROR, lastError = e.message ?: "Native runtime unavailable")
            throw e
        }
    }

    override suspend fun loadModel(model: ModelEntity): Result<Unit> = loadMutex.withLock {
        withContext(inferenceDispatcher) {
            runCatching {
                val file = File(model.path)
                require(file.exists() && file.isFile && file.canRead()) { "Model file not found or unreadable: ${file.name}" }
                val entryPath = GgufParser.resolveEntryShardPath(file.absolutePath)
                val missing = GgufParser.missingShardPaths(entryPath)
                require(missing.isEmpty()) { "Missing GGUF shard(s): ${missing.take(2).joinToString { it.name }}. Import all shards together." }
                val gguf = GgufParser.validateAndRead(entryPath).getOrThrow()
                ensureInitialized()
                if (_state.value.isModelLoaded) {
                    _state.value = _state.value.copy(status = EngineStatus.UNLOADING)
                    runCatching { LlamaNativeBridge.unloadNative() }
                }
                _state.value = _state.value.copy(
                    status = EngineStatus.LOADING,
                    modelId = model.id,
                    modelName = model.displayName,
                    lastError = null,
                    ramBytes = measureRssBytes()
                )
                val rc = LlamaNativeBridge.loadNative(entryPath)
                if (rc != 0) throw IllegalStateException("llama.cpp rejected model architecture/format (code $rc). Architecture: ${gguf.architecture}")
                val p = LlamaNativeBridge.prepareNative(
                    model.contextSize.coerceIn(512, 65536),
                    model.threads.coerceIn(1, 16)
                )
                if (p != 0) throw IllegalStateException("Failed to allocate llama context ($p). Reduce context size or close background apps.")
                _state.value = _state.value.copy(status = EngineStatus.MODEL_READY, ramBytes = measureRssBytes())
                Unit
            }.onFailure { e ->
                _state.value = _state.value.copy(status = EngineStatus.ERROR, lastError = e.message ?: "Model load failed")
            }
        }
    }

    override suspend fun initEngine(): Result<String> = withContext(inferenceDispatcher) {
        runCatching {
            ensureInitialized()
            LlamaNativeBridge.systemInfoNative()
        }
    }

    override suspend fun unloadModel(): Result<Unit> = loadMutex.withLock {
        withContext(inferenceDispatcher) {
            runCatching {
                cancelFlag = true
                if (nativeReady) {
                    _state.value = _state.value.copy(status = EngineStatus.UNLOADING)
                    runCatching { LlamaNativeBridge.unloadNative() }
                }
                _state.value = EngineState(
                    status = if (nativeReady) EngineStatus.READY else EngineStatus.UNINITIALIZED,
                    ramBytes = measureRssBytes(),
                    systemInfo = _state.value.systemInfo
                )
            }
        }
    }

    override fun generate(prompt: String, systemPrompt: String, config: InferenceConfig): Flow<String> = callbackFlow {
        require(prompt.isNotBlank()) { "Prompt cannot be blank" }
        if (!_state.value.isModelLoaded) throw IllegalStateException("No GGUF model is loaded. Load a model in AI Studio or Model Library first.")
        cancelFlag = false
        try {
            withContext(inferenceDispatcher) {
                _state.value = _state.value.copy(status = EngineStatus.GENERATING, tokensGenerated = 0)
                val start = System.currentTimeMillis()
                LlamaNativeBridge.resetConversationNative()
                LlamaNativeBridge.setSamplingNative(
                    config.temperature.coerceIn(0.0f, 2.0f),
                    config.topP.coerceIn(0.05f, 1.0f),
                    config.topK.coerceIn(0, 500),
                    config.repeatPenalty.coerceIn(1.0f, 2.0f)
                )
                if (systemPrompt.isNotBlank()) {
                    val s = LlamaNativeBridge.processSystemPromptNative(systemPrompt)
                    if (s != 0) throw IllegalStateException("Failed to process system prompt ($s). It may exceed context size.")
                }
                val u = LlamaNativeBridge.processUserPromptNative(prompt, config.maxTokens)
                if (u != 0) throw IllegalStateException("Failed to decode prompt tokens ($u).")
                var tokens = 0
                while (!cancelFlag) {
                    val token = LlamaNativeBridge.nextTokenNative() ?: break
                    tokens++
                    trySend(token)
                    _state.value = _state.value.copy(
                        tokensGenerated = tokens,
                        generationElapsedMs = System.currentTimeMillis() - start,
                        ramBytes = if (tokens % 32 == 0) measureRssBytes() else _state.value.ramBytes
                    )
                }
                _state.value = _state.value.copy(
                    status = EngineStatus.MODEL_READY,
                    ramBytes = measureRssBytes(),
                    generationElapsedMs = System.currentTimeMillis() - start
                )
            }
            close()
        } catch (e: CancellationException) {
            cancelFlag = true
            withContext(inferenceDispatcher) {
                LlamaNativeBridge.resetConversationNative()
                _state.value = _state.value.copy(status = EngineStatus.MODEL_READY, ramBytes = measureRssBytes())
            }
            close(e)
        } catch (e: Throwable) {
            _state.value = _state.value.copy(status = EngineStatus.MODEL_READY, lastError = e.message)
            close(e)
        }
    }.flowOn(Dispatchers.Default)

    override fun cancelGeneration() {
        cancelFlag = true
    }

    override suspend fun scoreChoices(systemPrompt: String, prompt: String, choices: List<String>, biases: FloatArray?): FloatArray? =
        withContext(inferenceDispatcher) {
            if (!_state.value.isModelLoaded || choices.isEmpty()) return@withContext null
            runCatching {
                LlamaNativeBridge.scoreChoicesNative(systemPrompt, prompt, choices.toTypedArray(), biases)
            }.getOrNull().also {
                _state.value = _state.value.copy(status = EngineStatus.MODEL_READY)
            }
        }

    private fun measureRssBytes(): Long = runCatching {
        RandomAccessFile("/proc/self/status", "r").use { raf ->
            var line: String? = raf.readLine()
            while (line != null) {
                if (line.startsWith("VmRSS:")) {
                    val kb = line.removePrefix("VmRSS:").trim().split(Regex("\\s+")).first().toLong()
                    return kb * 1024L
                }
                line = raf.readLine()
            }
        }
        Debug.getPss().toLong() * 1024L
    }.getOrDefault(0L)

    fun deviceRamInfo(): Triple<Long, Long, Long> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return Triple(mem.availMem, mem.totalMem, measureRssBytes())
    }
}
