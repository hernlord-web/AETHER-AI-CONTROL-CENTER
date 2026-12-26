package com.aether.controlcenter.queue

import com.aether.controlcenter.ai.AIModelEngine
import com.aether.controlcenter.ai.InferenceConfig
import com.aether.controlcenter.bot.BotManager
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.data.db.QueueTaskEntity
import com.aether.controlcenter.data.db.StatusCount
import com.aether.controlcenter.knowledge.KnowledgeEngine
import com.aether.controlcenter.knowledge.LinkIntelligence
import com.aether.controlcenter.notify.NotifyCategories
import com.aether.controlcenter.notify.NotificationCenter
import com.aether.controlcenter.security.Permission
import com.aether.controlcenter.security.ZeroTrust
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import java.util.UUID

data class QueueRuntimeState(
    val running: Boolean = false,
    val paused: Boolean = false,
    val processingTaskId: String? = null,
    val currentType: String? = null,
    val processedSessionCount: Int = 0
)

class QueueEngine(
    private val db: AetherDatabase,
    private val aiEngine: AIModelEngine,
    private val knowledgeEngine: KnowledgeEngine,
    private val linkIntelligence: LinkIntelligence,
    private val notifications: NotificationCenter,
    private val zeroTrust: ZeroTrust,
    private val llmCompletionProvider: (() -> com.aether.controlcenter.ai.LlmCompletionService)? = null,
    private val botManagerProvider: () -> BotManager,
    private val decisionTriageProvider: (suspend (String) -> com.aether.controlcenter.ai.DecisionResult?)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loopJob: Job? = null
    private val _runtime = MutableStateFlow(QueueRuntimeState())
    val runtime: StateFlow<QueueRuntimeState> = _runtime.asStateFlow()

    val tokenStream = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 256)

    companion object {
        /** Priority scale: LOWER number = processed FIRST. LLM answers always outrank bot replies. */
        const val PRIORITY_LLM_CHAT = 1
        const val PRIORITY_LLM_AI = 2
        const val PRIORITY_LLM_RAG = 3
        const val PRIORITY_LLM_MANUAL = 6

        /**
         * Queue priority rule: when a user-facing LLM task is waiting (pending or processing),
         * anything else that is still only PENDING gets pushed behind it. Bot replies keep their
         * relative order (priority is shifted uniformly), so this never leaves a starvation order.
         */
        fun boostLlmPriority(task: QueueTaskEntity, hasPendingLlm: Boolean): QueueTaskEntity {
            if (!hasPendingLlm) return task
            if (task.type == "AI_PROMPT") return task
            return task.copy(priority = task.priority + 100)
        }
    }

    val tasks: Flow<List<QueueTaskEntity>> = db.queueDao().observeAll()
    val counts: Flow<List<StatusCount>> = db.queueDao().observeCounts()

    suspend fun recoverOnStart() {
        // Order matters: requeue recoverable interrupted tasks first (retryCount < maxRetries),
        // then mark the remaining PROCESSING rows as FAILED.
        db.queueDao().recoverInterrupted()
        db.queueDao().failUnrecoverableInterrupted()
    }

    fun startLoop() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            _runtime.update { it.copy(running = true) }
            runCatching { recoverOnStart() }
            while (isActive) {
                try {
                    if (_runtime.value.paused) {
                        delay(1000)
                        continue
                    }
                    val next = db.queueDao().nextPending(System.currentTimeMillis())
                    if (next == null) {
                        delay(1200)
                        continue
                    }
                    val claimed = db.queueDao().claim(next.id) == 1
                    if (claimed) {
                        _runtime.update { it.copy(processingTaskId = next.id, currentType = next.type) }
                        val fresh = db.queueDao().getById(next.id) ?: next.copy(status = "PROCESSING")
                        processTaskSafely(fresh)
                        _runtime.update { it.copy(processingTaskId = null, currentType = null, processedSessionCount = it.processedSessionCount + 1) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _runtime.update { it.copy(processingTaskId = null, currentType = null) }
                    delay(2000)
                }
            }
        }
    }

    fun stopLoop() {
        loopJob?.cancel()
        loopJob = null
        _runtime.update { it.copy(running = false, processingTaskId = null) }
    }

    suspend fun runUntilIdle(maxTasks: Int = 20): Int {
        recoverOnStart()
        var processed = 0
        while (processed < maxTasks && !_runtime.value.paused) {
            val next = db.queueDao().nextPending(System.currentTimeMillis()) ?: break
            if (db.queueDao().claim(next.id) == 1) {
                _runtime.update { it.copy(processingTaskId = next.id, currentType = next.type) }
                val fresh = db.queueDao().getById(next.id) ?: next
                processTaskSafely(fresh)
                _runtime.update { it.copy(processingTaskId = null, currentType = null, processedSessionCount = it.processedSessionCount + 1) }
                processed++
            } else break
        }
        return processed
    }

    suspend fun enqueueIncoming(task: QueueTaskEntity) {
        val triage = runCatching { decisionTriageProvider?.invoke(task.prompt) }.getOrNull()
        if (triage != null && triage.label == "SPAM" && triage.confidence >= 0.75f) {
            db.queueDao().insertIgnore(task.copy(
                status = "COMPLETED",
                result = "Skipped automatically by JEV decision model (SPAM, confidence ${"%.2f".format(triage.confidence)}).",
                finishedAt = System.currentTimeMillis()
            ))
            return
        }
        val adjusted = if (triage != null) {
            val boost = (triage.label == "REQUEST" || triage.label == "QUESTION")
            val newPri = if (boost) (task.priority - 1).coerceAtLeast(1) else task.priority
            val extra = runCatching {
                val obj = appJson.parseToJsonElement(task.extraJson).jsonObject.toMutableMap()
                obj["decisionLabel"] = JsonPrimitive(triage.label)
                obj["decisionConfidence"] = JsonPrimitive(triage.confidence)
                obj["decisionEngine"] = JsonPrimitive("JEV")
                JsonObject(obj).toString()
            }.getOrDefault(task.extraJson)
            task.copy(priority = newPri, extraJson = extra)
        } else task
        val llmWaiting = db.queueDao().countPendingLlm() > 0
        val prioritized = boostLlmPriority(adjusted, llmWaiting)
        val inserted = db.queueDao().insertIgnore(prioritized)
        if (inserted != -1L) startLoop()
    }

    suspend fun enqueueAiPrompt(
        prompt: String,
        systemPrompt: String = "",
        personaId: String? = null,
        priority: Int = 2,
        source: String = "AI_STUDIO",
        webSearch: Boolean = false,
        attachments: List<com.aether.controlcenter.ai.StorageAttachment> = emptyList(),
        conversation: List<Pair<String, String>> = emptyList()
    ): Result<String> = runCatching {
        require(prompt.isNotBlank()) { "Prompt cannot be empty" }
        zeroTrust.authorize(Permission.RUN_AI, "enqueue AI prompt")
        val extra = buildJsonObject {
            if (webSearch) put("webSearch", true)
            if (attachments.isNotEmpty()) put("attachments", com.aether.controlcenter.ai.PrivateStorageReader.toJson(attachments))
            if (conversation.isNotEmpty()) {
                put("conversation", buildJsonArray {
                    conversation.takeLast(12).forEach { (role, text) ->
                        add(buildJsonObject { put("role", role); put("text", text.take(1500)) })
                    }
                }.toString())
            }
        }
        val task = QueueTaskEntity(
            id = UUID.randomUUID().toString(),
            idempotencyKey = "studio:${UUID.randomUUID()}",
            type = "AI_PROMPT",
            platform = source,
            personaId = personaId,
            prompt = prompt.trim(),
            systemPrompt = systemPrompt,
            priority = priority,
            requireApproval = false,
            extraJson = extra.toString()
        )
        db.queueDao().insertIgnore(task)
        // LLM answers jump ahead of any PENDING bot chatter already waiting in the queue.
        runCatching { db.queueDao().demotePendingNonLlm() }
        startLoop()
        task.id
    }

    /** Pushes PENDING non-LLM tasks behind LLM tasks (used when an LLM task is enqueued). */
    suspend fun prioritizeLlmOverPending() {
        runCatching { db.queueDao().demotePendingNonLlm() }
    }

    suspend fun enqueueLinkSummary(url: String, scope: String = "LONG_TERM"): Result<String> = runCatching {
        require(url.startsWith("http://") || url.startsWith("https://")) { "URL must start with http:// or https://" }
        val task = QueueTaskEntity(
            id = UUID.randomUUID().toString(),
            idempotencyKey = "link-summary:${url.hashCode()}:${System.currentTimeMillis() / 60000}",
            type = "LINK_SUMMARY",
            platform = "LINK",
            prompt = url,
            priority = 8,
            extraJson = buildJsonObject { put("scope", scope) }.toString()
        )
        db.queueDao().insertIgnore(task)
        task.id
    }

    suspend fun pauseQueue() {
        zeroTrust.authorize(Permission.RUN_AI, "pause queue")
        db.queueDao().pausePending()
        _runtime.update { it.copy(paused = true) }
        zeroTrust.audit("QUEUE_PAUSE", "queue", true, "Pending tasks paused")
    }

    suspend fun resumeQueue() {
        zeroTrust.authorize(Permission.RUN_AI, "resume queue")
        db.queueDao().resumePaused()
        _runtime.update { it.copy(paused = false) }
        startLoop()
        zeroTrust.audit("QUEUE_RESUME", "queue", true, "Queue resumed")
    }

    suspend fun retryTask(id: String): Result<Unit> = runCatching {
        val t = db.queueDao().getById(id) ?: throw IllegalArgumentException("Task not found")
        db.queueDao().update(t.copy(status = "PENDING", nextAttemptAt = 0, error = null, finishedAt = null, result = null))
        _runtime.update { it.copy(paused = false) }
        startLoop()
    }

    suspend fun cancelTask(id: String) {
        val t = db.queueDao().getById(id) ?: return
        if (t.status == "PROCESSING" && _runtime.value.processingTaskId == id) {
            aiEngine.cancelGeneration()
        }
        db.queueDao().update(t.copy(status = "CANCELLED", finishedAt = System.currentTimeMillis(), error = "Cancelled by user"))
    }

    suspend fun approveTask(id: String, editedText: String? = null): Result<Unit> = runCatching {
        zeroTrust.authorize(Permission.APPROVE_PUBLISH, "approve queued reply")
        val t = db.queueDao().getById(id) ?: throw IllegalArgumentException("Task not found")
        require(t.status == "WAITING_APPROVAL") { "Only tasks waiting for approval can be approved (current: ${t.status})" }
        val finalText = (editedText ?: t.result).orEmpty().trim()
        require(finalText.isNotBlank()) { "Approved reply cannot be empty" }
        val extra = runCatching { appJson.parseToJsonElement(t.extraJson).jsonObject.toMutableMap() }.getOrDefault(mutableMapOf())
            .apply { put("approved", JsonPrimitive(true)) }
        db.queueDao().update(
            t.copy(
                status = "APPROVED",
                result = finalText,
                extraJson = JsonObject(extra).toString(),
                nextAttemptAt = 0L
            )
        )
        _runtime.update { it.copy(paused = false) }
        startLoop()
        zeroTrust.audit("TASK_APPROVED", "queue", true, id)
    }

    suspend fun rejectTask(id: String): Result<Unit> = runCatching {
        val t = db.queueDao().getById(id) ?: throw IllegalArgumentException("Task not found")
        db.queueDao().update(t.copy(status = "CANCELLED", finishedAt = System.currentTimeMillis(), error = "Rejected by reviewer"))
        zeroTrust.audit("TASK_REJECTED", "queue", true, id)
    }

    private suspend fun processTaskSafely(task: QueueTaskEntity) {
        try {
            withTimeoutOrNull(task.timeoutMs) {
                executeTask(task)
            } ?: throw IllegalStateException("Task timed out after ${task.timeoutMs / 1000}s")
        } catch (e: CancellationException) {
            val current = db.queueDao().getById(task.id)
            if (current?.status == "CANCELLED") {
                aiEngine.cancelGeneration()
                return
            }
            throw e
        } catch (e: Exception) {
            aiEngine.cancelGeneration()
            val current = db.queueDao().getById(task.id)
            if (current?.status == "CANCELLED") return
            val msg = e.message ?: e.javaClass.simpleName
            if (task.retryCount < task.maxRetries && e !is SecurityException && !msg.contains("No GGUF model") && !msg.contains("No GGUF model in library") && !msg.contains("No Free/Custom API profile")) {
                db.queueDao().update(
                    task.copy(
                        status = "PENDING",
                        retryCount = task.retryCount, // already incremented in claim
                        error = "Attempt ${task.retryCount} failed: $msg",
                        nextAttemptAt = System.currentTimeMillis() + (task.retryCount * 10_000L).coerceAtLeast(5_000L)
                    )
                )
            } else {
                db.queueDao().update(
                    task.copy(status = "FAILED", error = msg.take(600), finishedAt = System.currentTimeMillis())
                )
                notifications.notify(NotifyCategories.ERRORS, "Queue task failed (${task.type})", msg.take(200), 1, "qfail:${task.id}")
                zeroTrust.audit("TASK_FAILED", "queue", false, msg)
            }
        }
    }

    private suspend fun executeTask(task: QueueTaskEntity) {
        when (task.type) {
            "TELEGRAM_REPLY", "DISCORD_REPLY", "YOUTUBE_REPLY", "TWITTER_REPLY", "X_POST", "TELEGRAM_POST", "DISCORD_POST" -> {
                val extraObj = runCatching { appJson.parseToJsonElement(task.extraJson).jsonObject }.getOrNull()
                val alreadyApproved = extraObj?.get("approved")?.jsonPrimitive?.booleanOrNull == true
                if (alreadyApproved && !task.result.isNullOrBlank()) {
                    botManagerProvider().publishTaskReply(task.copy(status = "PROCESSING"))
                    db.queueDao().update(task.copy(status = "COMPLETED", finishedAt = System.currentTimeMillis(), error = null))
                    return
                }
                val draft = generateDraft(task)
                val draftSaved = task.copy(result = draft)
                if (task.requireApproval) {
                    db.queueDao().update(draftSaved.copy(status = "WAITING_APPROVAL", finishedAt = null, error = null))
                    notifications.notify(
                        NotifyCategories.QUEUE,
                        "Reply awaiting approval (${task.platform ?: task.type})",
                        draft.take(150),
                        1,
                        "approval:${task.id}",
                        24 * 3600_000
                    )
                    // Telegram confirmation: send the draft with inline Approve / Reject buttons.
                    if ((task.platform ?: "").uppercase() == "TELEGRAM" || task.type.startsWith("TELEGRAM")) {
                        runCatching {
                            botManagerProvider().sendTelegramApprovalPrompt(draftSaved.copy(status = "WAITING_APPROVAL"))
                        }.onFailure { e ->
                            notifications.notify(NotifyCategories.ERRORS, "Telegram approval prompt failed", e.message?.take(160) ?: "unknown error", 1, "tgp:${task.id}")
                        }
                    }
                } else {
                    botManagerProvider().publishTaskReply(draftSaved)
                    db.queueDao().update(draftSaved.copy(status = "COMPLETED", finishedAt = System.currentTimeMillis(), error = null))
                }
            }
            "AI_PROMPT" -> {
                val out = generateDraft(task)
                db.queueDao().update(task.copy(status = "COMPLETED", result = out, finishedAt = System.currentTimeMillis(), error = null))
                notifications.notify(NotifyCategories.AI, "AI task complete", out.take(120), 0, "done:${task.id}")
            }
            "LINK_SUMMARY" -> {
                val scopeName = runCatching {
                    appJson.parseToJsonElement(task.extraJson).jsonObject["scope"]?.jsonPrimitive?.content
                }.getOrNull() ?: "LONG_TERM"
                val scope = com.aether.controlcenter.knowledge.MemoryScope.entries.firstOrNull { it.name == scopeName }
                    ?: com.aether.controlcenter.knowledge.MemoryScope.LONG_TERM
                val (page, summary) = linkIntelligence.summarizeAndSave(task.prompt, scope).getOrThrow()
                db.queueDao().update(task.copy(status = "COMPLETED", result = "Saved: ${page.title}\n\n$summary", finishedAt = System.currentTimeMillis()))
            }
            else -> throw IllegalArgumentException("Unsupported task type: ${task.type}")
        }
    }

    private suspend fun generateDraft(task: QueueTaskEntity): String {
        val persona = task.personaId?.let { db.personaDao().getById(it) } ?: db.personaDao().active()
        val isOutboundBot = task.type in listOf("TELEGRAM_REPLY", "DISCORD_REPLY", "YOUTUBE_REPLY", "TWITTER_REPLY", "X_POST", "TELEGRAM_POST", "DISCORD_POST")
        val retrieved = if (persona?.allowKnowledge != false) {
            knowledgeEngine.retrieve(
                query = task.prompt,
                limit = 4,
                persona = persona,
                botId = if (isOutboundBot) task.botId else null,
                conversationId = task.conversationId,
                taskId = task.id,
                forAdmin = false // Public/standard AI tasks NEVER receive admin knowledge
            )
        } else emptyList()
        val rag = knowledgeEngine.formatRagContext(retrieved)
        val systemBase = buildString {
            append(task.systemPrompt.ifBlank { "" })
            if (persona != null) {
                if (isNotEmpty()) append("\n\n")
                append("Persona: ").append(persona.name).append(". ")
                append(persona.systemPrompt)
                if (persona.tone.isNotBlank()) append("\nTone: ").append(persona.tone)
                if (persona.language.isNotBlank()) append("\nLanguage: ").append(persona.language)
                if (persona.responseStyle.isNotBlank()) append("\nStyle: ").append(persona.responseStyle)
                if (persona.behaviorRules.isNotBlank()) append("\nRules: ").append(persona.behaviorRules)
            }
            if (isOutboundBot) {
                append("\nYou are replying to an incoming message. Write ONLY the reply message text itself, without meta commentary or quotation wrappers.")
                val dl = runCatching { appJson.parseToJsonElement(task.extraJson).jsonObject["decisionLabel"]?.jsonPrimitive?.content }.getOrNull()
                when (dl) {
                    "REQUEST" -> append(" This incoming message was classified by JEV decision engine as an action REQUEST — directly fulfill the request or give concrete steps.")
                    "QUESTION" -> append(" This message is a QUESTION — answer it clearly and concisely first.")
                    "COMMENT" -> append(" This is general feedback/comment — acknowledge warmly and respond naturally.")
                }
            }
            if (rag.isNotBlank()) append("\n\n").append(rag)
        }

        val extra = runCatching { appJson.parseToJsonElement(task.extraJson).jsonObject }.getOrNull()
        // Chat history travels with AI_PROMPT tasks (extraJson.conversation) so the queued answer
        // keeps the conversation context of the LLM QA screen.
        val extraConversation = extra?.get("conversation")?.jsonPrimitive?.content?.let { raw ->
            runCatching {
                appJson.parseToJsonElement(raw).jsonArray.mapNotNull { el ->
                    val o = el.jsonObject
                    val r = o["role"]?.jsonPrimitive?.content ?: return@mapNotNull null
                    val t = o["text"]?.jsonPrimitive?.content ?: return@mapNotNull null
                    r to t
                }
            }.getOrDefault(emptyList())
        }.orEmpty()
        val history = if (task.conversationId != null) {
            db.botDao().messagesFor(task.conversationId, 8)
                .filter { it.role == "USER" || it.role == "ASSISTANT" }
                .takeLast(6)
                .joinToString("\n") { (if (it.role == "USER") "User: " else "Assistant: ") + it.text.take(700) }
        } else if (extraConversation.isNotEmpty()) {
            extraConversation.takeLast(10).joinToString("\n") { (r, t) ->
                (if (r == "user") "User: " else "Assistant: ") + t.take(700)
            }
        } else ""
        val fullPrompt = if (history.isNotBlank() && isOutboundBot) {
            // For bot replies include prior context followed by the latest prompt
            "Conversation context:\n$history\n\nLatest message:\n${task.prompt}"
        } else if (history.isNotBlank()) {
            "Recent conversation:\n$history\n\nUser request:\n${task.prompt}"
        } else task.prompt

        val wantSearch = extra?.get("webSearch")?.jsonPrimitive?.booleanOrNull ?: false
        val useDirect = extra?.get("directUserLanguage")?.jsonPrimitive?.booleanOrNull ?: !isOutboundBot
        val attachments = extra?.get("attachments")?.jsonPrimitive?.content
            ?.let { com.aether.controlcenter.ai.PrivateStorageReader.fromJson(it) }
            ?.takeIf { it.isNotEmpty() }
        val svc = llmCompletionProvider?.invoke()
        if (svc != null) {
            return svc.complete(
                prompt = fullPrompt,
                systemPrompt = systemBase,
                persona = persona,
                useWebSearch = wantSearch,
                maxTokensOverride = if (isOutboundBot) 350 else null,
                preferDirectUserLanguage = useDirect,
                explicitAttachments = attachments
            ) { token ->
                tokenStream.tryEmit(task.id to token)
            }
        }
        val sb = StringBuilder()
        aiEngine.generate(
            fullPrompt,
            systemBase,
            InferenceConfig(
                contextSize = 4096,
                threads = 4,
                maxTokens = if (isOutboundBot) 350 else 700,
                temperature = 0.7f
            )
        ).collect { token ->
            sb.append(token)
            tokenStream.tryEmit(task.id to token)
            if (sb.length > 32_000) throw IllegalStateException("Response exceeded 32k character limit")
        }
        return sb.toString().trim().ifBlank { throw IllegalStateException("Model produced an empty response") }
    }

    fun formatCounts(list: List<StatusCount>): Map<String, Int> = list.associate { it.status to it.count }
}
