package com.aether.controlcenter.ai

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.ApiProfileEntity
import com.aether.controlcenter.data.db.ModelEntity
import com.aether.controlcenter.data.db.PersonaEntity
import com.aether.controlcenter.security.KeystoreCipher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Context.llmPrefs by preferencesDataStore(name = "aether_llm_prefs")

data class LlmSettings(
    val backendMode: String = "AUTO", // AUTO, GGUF, API
    val webSearchEnabled: Boolean = false
)

/**
 * Single entry point used by Studio, Queue, Bots, Persona preview and AI Browser.
 * Handles automatic GGUF loading, per-model sampling settings, custom/free API providers,
 * and optional live web search grounding with source citations.
 */
class LlmCompletionService(
    private val context: Context,
    private val db: AetherDatabase,
    private val aiEngine: AIModelEngine,
    private val modelManager: ModelManagerService,
    private val webSearch: WebSearchService,
    private val remoteClient: RemoteLlmClient
) {
    private val localMutex = Mutex()
    private val kBackend = stringPreferencesKey("backend_mode")
    private val kWebSearch = booleanPreferencesKey("web_search_enabled")

    val settings: Flow<LlmSettings> = context.llmPrefs.data.map { p ->
        LlmSettings(
            backendMode = p[kBackend] ?: "AUTO",
            webSearchEnabled = p[kWebSearch] ?: false
        )
    }

    suspend fun updateSettings(backendMode: String? = null, webSearchEnabled: Boolean? = null) {
        context.llmPrefs.edit { p ->
            if (backendMode != null) p[kBackend] = backendMode
            if (webSearchEnabled != null) p[kWebSearch] = webSearchEnabled
        }
    }

    suspend fun saveApiProfile(profile: ApiProfileEntity, apiKeyPlain: String? = null): ApiProfileEntity {
        val enc = when {
            apiKeyPlain != null && apiKeyPlain.isNotBlank() -> KeystoreCipher.encrypt(apiKeyPlain.trim())
            else -> profile.apiKeyCipher
        }
        val saved = profile.copy(apiKeyCipher = enc)
        if (saved.isActive) db.apiProfileDao().setActiveOnly(saved.id)
        db.apiProfileDao().upsert(saved)
        if (saved.isActive) db.apiProfileDao().setActiveOnly(saved.id)
        return saved
    }

    suspend fun complete(
        prompt: String,
        systemPrompt: String = "",
        persona: PersonaEntity? = null,
        modelId: String? = null,
        useWebSearch: Boolean? = null,
        searchQuery: String? = null,
        maxTokensOverride: Int? = null,
        preferDirectUserLanguage: Boolean = true,
        forceLocalGguf: Boolean = false,
        explicitAttachments: List<StorageAttachment>? = null,
        onToken: suspend (String) -> Unit = {}
    ): String {
        val st = settings.first()
        var cleanPrompt = prompt.trim()
        var doSearch = useWebSearch ?: st.webSearchEnabled
        if (cleanPrompt.startsWith("/search ", ignoreCase = true)) {
            cleanPrompt = cleanPrompt.removePrefix("/search").trim()
            doSearch = true
        }
        val query = searchQuery?.takeIf { it.isNotBlank() } ?: cleanPrompt

        val sys = StringBuilder(systemPrompt)
        // Private-storage attachments (SAF-picked files from the device): re-read on every turn so
        // answers are grounded in the file contents the user gave the LLM.
        val wantsAttachments = explicitAttachments != null || persona != null || preferDirectUserLanguage
        if (wantsAttachments) {
            val attachLimit = if (explicitAttachments != null) 16_000 else 24_000
            runCatching {
                if (explicitAttachments != null) PrivateStorageReader.buildContext(context, explicitAttachments, maxChars = attachLimit)
                else PrivateStorageReader.buildContext(context, maxChars = attachLimit)
            }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { ctx ->
                    if (sys.isNotEmpty()) sys.append("\n\n")
                    sys.append(ctx)
                    sys.append("\nUse the attached file content above as the authoritative source for this conversation.")
                }
        }
        if (persona != null) {
            appendPersona(sys, persona, preferDirectUserLanguage)
        } else if (preferDirectUserLanguage) {
            sys.append("\nAlways reply in the same language the user writes in (including Persian/Farsi, Arabic, Turkish, Russian, Chinese, etc.).")
        }

        val sourcesFooter = StringBuilder()
        if (doSearch && query.isNotBlank()) {
            runCatching {
                val (ctx, results) = webSearch.buildSearchContext(query, 5, persona?.language.orEmpty())
                sys.append("\n\nUse these live web search results to answer accurately. Cite sources using [1], [2] inline and keep the answer concise.\n\n").append(ctx)
                if (results.isNotEmpty()) {
                    sourcesFooter.append("\n\nSources:\n").apply {
                        results.take(4).forEachIndexed { i, r -> append("[${i + 1}] ${r.title} — ${r.url}\n") }
                    }
                }
            }.onFailure { e ->
                sys.append("\n\n(Web search could not be completed: ${e.message?.take(120)}. Answer from your own knowledge and mention search was unavailable if relevant.)")
            }
        }

        val mode = st.backendMode.uppercase()
        val activeApi = db.apiProfileDao().active()
        val hasGguf = db.modelDao().listAll().any { java.io.File(it.path).exists() }

        val useApi: Boolean = when {
            forceLocalGguf -> false
            mode == "API" -> true
            mode == "GGUF" -> false
            aiEngine.state.value.isModelLoaded -> false
            !hasGguf && activeApi != null -> true
            else -> false
        }

        if (useApi) {
            val prof = activeApi ?: db.apiProfileDao().listAll().firstOrNull()
                ?: throw IllegalStateException("No Free/Custom API profile configured. Add one in AI Studio → API Providers or import a GGUF model.")
            val key = if (prof.apiKeyCipher.isBlank()) "" else KeystoreCipher.decrypt(prof.apiKeyCipher)
            val sysText = sys.toString().take(64_000)
            val msgs = listOf(ChatMessage("system", sysText), ChatMessage("user", cleanPrompt))
            val out = remoteClient.complete(
                profileBase = prof.baseUrl, provider = prof.provider, model = prof.model,
                apiKeyPlain = key, messages = msgs,
                maxTokens = maxTokensOverride ?: prof.maxTokens,
                temperature = prof.temperature, onToken = onToken
            )
            return out + sourcesFooter.toString()
        }

        // Local GGUF with automatic model loading
        val loadedModel: ModelEntity = if (modelId != null) {
            if (aiEngine.state.value.modelId != modelId || !aiEngine.state.value.isModelLoaded) {
                modelManager.load(modelId).getOrThrow()
            }
            db.modelDao().getById(modelId) ?: modelManager.ensureLoaded()
        } else {
            modelManager.ensureLoaded()
        }

        val cfg = InferenceConfig(
            contextSize = loadedModel.contextSize,
            threads = loadedModel.threads,
            maxTokens = maxTokensOverride ?: loadedModel.maxTokens.coerceAtLeast(64),
            temperature = loadedModel.temperature,
            topP = loadedModel.topP,
            topK = loadedModel.topK,
            repeatPenalty = loadedModel.repeatPenalty
        )
        val sb = StringBuilder()
        localMutex.withLock {
            aiEngine.generate(cleanPrompt, sys.toString().take(24_000), cfg).collect { tok ->
                sb.append(tok)
                onToken(tok)
            }
        }
        val result = sb.toString().trim().ifBlank { throw IllegalStateException("Model produced an empty response") }
        return result + sourcesFooter.toString()
    }

    private fun appendPersona(sys: StringBuilder, persona: PersonaEntity, preferDirectUserLanguage: Boolean) {
        if (sys.isNotEmpty()) sys.append("\n\n")
        sys.append("Persona: ").append(persona.name).append(". ").append(persona.systemPrompt)
        if (persona.tone.isNotBlank()) sys.append("\nTone: ").append(persona.tone)
        if (persona.language.isNotBlank() && !preferDirectUserLanguage) sys.append("\nLanguage: ").append(persona.language)
        if (persona.responseStyle.isNotBlank()) sys.append("\nStyle: ").append(persona.responseStyle)
        if (persona.traits.isNotBlank()) sys.append("\nTraits: ").append(persona.traits)
        if (persona.behaviorRules.isNotBlank()) sys.append("\nRules: ").append(persona.behaviorRules)
    }
}
