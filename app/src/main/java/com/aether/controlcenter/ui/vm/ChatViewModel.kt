package com.aether.controlcenter.ui.vm

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.aether.controlcenter.AppGraph
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

data class ChatMessageItem(
    val id: String = UUID.randomUUID().toString(),
    val role: String,           // "user" | "assistant"
    val content: String,
    val error: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class ChatSessionHeader(
    val id: String,
    val title: String,
    val updatedAt: Long
)

/**
 * Multi-turn LLM Chat (AI Studio → Chat tab).
 *
 * Conversations are persisted in SharedPreferences as JSON (no DB migration needed) and every
 * turn streams tokens live from whichever backend LlmSettings selects:
 *  - Local GGUF: the whole history is flattened into a conversation prompt (llama.cpp is reset per turn).
 *  - Free/Custom API: the full `system` + `user`/`assistant` message array is sent to the provider.
 */
class ChatViewModel(private val graphRef: AppGraph) : BaseVm(graphRef) {
    private val prefs = graphRef.publicContext.getSharedPreferences("aether_llm_chat", Context.MODE_PRIVATE)
    private val msgStore = graphRef.publicContext.getSharedPreferences("aether_llm_chat_msgs", Context.MODE_PRIVATE)

    private val _messages = MutableStateFlow<List<ChatMessageItem>>(emptyList())
    val messages: StateFlow<List<ChatMessageItem>> = _messages.asStateFlow()

    private val _streaming = MutableStateFlow(false)
    val streaming: StateFlow<Boolean> = _streaming.asStateFlow()

    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    private val _status = MutableStateFlow("Ready")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _sessions = MutableStateFlow<List<ChatSessionHeader>>(emptyList())
    val sessions: StateFlow<List<ChatSessionHeader>> = _sessions.asStateFlow()

    private val _sessionId = MutableStateFlow("")
    val sessionId: StateFlow<String> = _sessionId.asStateFlow()

    private val _personaId = MutableStateFlow<String?>(null)
    val personaId: StateFlow<String?> = _personaId.asStateFlow()

    private var job: Job? = null
    private val history = mutableListOf<ChatMessageItem>()

    /** Id of the queue task currently answering this chat (null when idle). */
    private val _activeTaskId = MutableStateFlow<String?>(null)
    val activeTaskId: StateFlow<String?> = _activeTaskId.asStateFlow()

    init {
        loadSessions()
    }

    private fun loadSessions() {
        val raw = prefs.getString("sessions", "") ?: ""
        val list = parseSessions(raw)
        _sessions.value = list
        if (list.isNotEmpty()) {
            _sessionId.value = list.first().id
            loadMessages(list.first().id)
        } else {
            newSession()
        }
    }

    private fun parseSessions(raw: String): List<ChatSessionHeader> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val el = appJson.parseToJsonElement(raw)
            if (el !is JsonArray) return emptyList()
            el.mapNotNull { o ->
                val obj = o.jsonObject
                val id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val title = obj["title"]?.jsonPrimitive?.content ?: "Chat"
                val updatedAt = obj["updatedAt"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                ChatSessionHeader(id, title, updatedAt)
            }
        }.getOrDefault(emptyList())
    }

    private fun persistSessions() {
        val arr = buildJsonArray {
            _sessions.value.forEach { s ->
                add(buildJsonObject {
                    put("id", JsonPrimitive(s.id))
                    put("title", JsonPrimitive(s.title))
                    put("updatedAt", JsonPrimitive(s.updatedAt.toString()))
                })
            }
        }
        prefs.edit().putString("sessions", arr.toString()).apply()
    }

    private fun persistMessages() {
        val arr = buildJsonArray {
            history.forEach { m ->
                add(buildJsonObject {
                    put("id", JsonPrimitive(m.id))
                    put("role", JsonPrimitive(m.role))
                    put("content", JsonPrimitive(m.content))
                    put("error", JsonPrimitive(m.error))
                    put("createdAt", JsonPrimitive(m.createdAt.toString()))
                })
            }
        }
        msgStore.edit().putString("msgs_${_sessionId.value}", arr.toString()).apply()
    }

    private fun loadMessages(id: String) {
        history.clear()
        val raw = msgStore.getString("msgs_$id", "") ?: ""
        if (raw.isNotBlank()) {
            runCatching {
                val el = appJson.parseToJsonElement(raw)
                if (el !is JsonArray) return@runCatching
                el.forEach { o ->
                    val obj = o.jsonObject
                    history.add(
                        ChatMessageItem(
                            id = obj["id"]?.jsonPrimitive?.content ?: UUID.randomUUID().toString(),
                            role = obj["role"]?.jsonPrimitive?.content ?: "assistant",
                            content = obj["content"]?.jsonPrimitive?.content ?: "",
                            error = obj["error"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
                            createdAt = obj["createdAt"]?.jsonPrimitive?.content?.toLongOrNull() ?: System.currentTimeMillis()
                        )
                    )
                }
            }
        }
        _messages.value = history.toList()
    }

    fun newSession() {
        job?.cancel()
        val id = UUID.randomUUID().toString()
        _sessionId.value = id
        history.clear()
        _messages.value = emptyList()
        _streamingText.value = ""
        _status.value = "New chat"
        _sessions.value = listOf(ChatSessionHeader(id, "New chat", System.currentTimeMillis())) + _sessions.value.filter { it.id != id }
        persistSessions()
    }

    fun selectSession(id: String) {
        if (id == _sessionId.value) return
        job?.cancel()
        _sessionId.value = id
        _streaming.value = false
        _streamingText.value = ""
        loadMessages(id)
        _status.value = "Ready"
    }

    fun deleteSession(id: String) {
        msgStore.edit().remove("msgs_$id").apply()
        val rest = _sessions.value.filter { it.id != id }
        _sessions.value = rest
        persistSessions()
        if (_sessionId.value == id) {
            if (rest.isNotEmpty()) selectSession(rest.first().id) else newSession()
        }
    }

    fun setPersona(id: String?) { _personaId.value = id }

    /**
     * Sends a message and streams the assistant reply into the conversation.
     *
     * LLM questions run through the persistent Room queue with the LLM priority lane
     * (QueueEngine.PRIORITY_LLM_CHAT = 1), so they are answered before any bot chatter waiting in
     * the queue and automatically resume if the process is recreated mid-answer. The chat history,
     * the attached storage files and the persona travel with the task.
     */
    fun send(text: String, systemPrompt: String = "") {
        val prompt = text.trim()
        if (prompt.isBlank()) return
        if (_streaming.value) return
        val pid = _personaId.value
        val historySnapshot = history.toList()
        val userMsg = ChatMessageItem(role = "user", content = prompt)
        history.add(userMsg)
        _messages.value = history.toList()
        _streaming.value = true
        _streamingText.value = ""
        _status.value = "Queued (LLM priority)…"
        persistMessages()
        updateSessionTitle(prompt)

        job = viewModelScope.launch {
            val sb = StringBuilder()
            try {
                val attachments = runCatching { com.aether.controlcenter.ai.PrivateStorageReader.load(graphRef.publicContext) }.getOrDefault(emptyList())
                val conversation = historySnapshot.filter { !it.error }.takeLast(10).map { it.role to it.content }
                val enqueued = graph.queueEngine.enqueueAiPrompt(
                    prompt = prompt,
                    systemPrompt = systemPrompt,
                    personaId = pid,
                    priority = com.aether.controlcenter.queue.QueueEngine.PRIORITY_LLM_CHAT,
                    source = "AI_CHAT",
                    webSearch = false,
                    attachments = attachments,
                    conversation = conversation
                )
                val taskId = enqueued.getOrNull() ?: (enqueued.exceptionOrNull()?.message?.take(200) ?: "Queue unavailable")
                if (enqueued.isFailure) throw IllegalStateException(taskId)
                _activeTaskId.value = taskId
                _status.value = "Queued (LLM priority)…"
                graph.queueEngine.prioritizeLlmOverPending()
                // Keep the process alive with a foreground service while the LLM answers in background.
                runCatching {
                    com.aether.controlcenter.bot.AutomationForegroundService.startForLlmWork(graphRef.publicContext)
                }

                // Live tokens, then the durable task row makes the answer survive a process restart.
                val tokenJob = launch {
                    graph.queueEngine.tokenStream.collect { (tid, token) ->
                        if (tid == taskId) {
                            sb.append(token)
                            _streamingText.value = sb.toString()
                            _status.value = "Streaming…"
                        }
                    }
                }
                try {
                    graph.db.queueDao().observeById(taskId).filterNotNull().first { t -> t.isTerminal() }
                        .let { t -> handleTaskOutcome(t, sb) }
                } finally {
                    tokenJob.cancel()
                }
            } catch (e: CancellationException) {
                val partial = sb.toString().trim()
                if (partial.isNotBlank()) {
                    history.add(ChatMessageItem(role = "assistant", content = partial + " …"))
                    _messages.value = history.toList()
                }
                _status.value = "Stopped"
            } catch (e: Exception) {
                val errText = e.message?.take(300) ?: "Generation failed"
                history.add(ChatMessageItem(role = "assistant", content = "⚠️ $errText", error = true))
                _messages.value = history.toList()
                _status.value = "Error: $errText"
                show(errText)
            } finally {
                _activeTaskId.value = null
                _streaming.value = false
                _streamingText.value = ""
                persistMessages()
            }
        }
    }

    private fun handleTaskOutcome(t: com.aether.controlcenter.data.db.QueueTaskEntity, sb: StringBuilder) {
        when (t.status) {
            "COMPLETED" -> {
                val finalText = t.result?.trim().orEmpty().ifBlank { sb.toString().trim() }.ifBlank { "…" }
                history.add(ChatMessageItem(role = "assistant", content = finalText))
                _messages.value = history.toList()
                _status.value = "Ready"
            }
            "FAILED" -> {
                val errText = t.error?.take(300) ?: "Generation failed"
                history.add(ChatMessageItem(role = "assistant", content = "⚠️ $errText", error = true))
                _messages.value = history.toList()
                _status.value = "Error: $errText"
            }
            "CANCELLED" -> _status.value = "Stopped"
        }
    }

    private fun com.aether.controlcenter.data.db.QueueTaskEntity.isTerminal(): Boolean =
        status in setOf("COMPLETED", "FAILED", "CANCELLED")

    fun stop() {
        job?.cancel()
        _activeTaskId.value?.let { id -> viewModelScope.launch { runCatching { graph.queueEngine.cancelTask(id) } } }
        _activeTaskId.value = null
        _streaming.value = false
        _streamingText.value = ""
        _status.value = "Stopped"
    }

    fun clearCurrent() {
        job?.cancel()
        _activeTaskId.value?.let { id -> viewModelScope.launch { runCatching { graph.queueEngine.cancelTask(id) } } }
        _activeTaskId.value = null
        history.clear()
        _messages.value = emptyList()
        _streaming.value = false
        _streamingText.value = ""
        _status.value = "Ready"
        persistMessages()
        updateSessionTitle("New chat")
    }

    private fun updateSessionTitle(firstPrompt: String) {
        val id = _sessionId.value
        val title = firstPrompt.replace(Regex("\\s+"), " ").take(40).ifBlank { "Chat" }
        _sessions.value = _sessions.value.map { if (it.id == id) it.copy(title = title, updatedAt = System.currentTimeMillis()) else it }
            .sortedByDescending { it.updatedAt }
        persistSessions()
    }

    /**
     * Local GGUF engines reset conversation state per call, so multi-turn context is flattened
     * into a single prompt with explicit User/Assistant turns.
     */
    private fun buildLocalPrompt(historyBefore: List<ChatMessageItem>, latest: String): String {
        if (historyBefore.isEmpty()) return latest
        val sb = StringBuilder()
        sb.append("The following is a conversation between a user and an AI assistant. Continue the conversation naturally and stay consistent with it.\n\n")
        historyBefore.takeLast(12).forEach { m ->
            if (m.error) return@forEach
            sb.append(if (m.role == "user") "User: " else "Assistant: ").append(m.content.take(1200)).append("\n")
        }
        sb.append("\nUser: ").append(latest).append("\nAssistant:")
        return sb.toString()
    }

    override fun onCleared() {
        job?.cancel()
        super.onCleared()
    }
}
