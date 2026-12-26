package com.aether.controlcenter.ui.vm

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aether.controlcenter.AppGraph
import com.aether.controlcenter.bot.BotDraft
import com.aether.controlcenter.bot.DiscordChannel
import com.aether.controlcenter.data.db.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID

object DeepLinkBus {
    val oauthRedirect = MutableStateFlow<String?>(null)
}

@OptIn(ExperimentalCoroutinesApi::class)
class BotViewModel(graph: AppGraph, private val app: android.app.Application) : BaseVm(graph) {
    val bots: StateFlow<List<BotEntity>> = graph.db.botDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val personas: StateFlow<List<PersonaEntity>> = graph.db.personaDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val conversations: StateFlow<List<ConversationEntity>> = graph.db.botDao().observeConversations(200)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val automationRuntime = graph.botManager.runtime

    private val _selectedConversationId = MutableStateFlow<String?>(null)
    val selectedConversationId: StateFlow<String?> = _selectedConversationId
    val selectedMessages: StateFlow<List<MessageEntity>> = _selectedConversationId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else graph.db.botDao().observeMessages(id, 200)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _busyBotId = MutableStateFlow<String?>(null)
    val busyBotId: StateFlow<String?> = _busyBotId

    private val _discordChannels = MutableStateFlow<List<DiscordChannel>>(emptyList())
    val discordChannels: StateFlow<List<DiscordChannel>> = _discordChannels.asStateFlow()

    private val _oauthVerifier = MutableStateFlow<String?>(null)
    private val _oauthClientId = MutableStateFlow<String?>(null)
    val oauthAuthUrl = MutableStateFlow<String?>(null)
    val oauthPendingBotName = MutableStateFlow<String>("YouTube Bot")

    fun saveBot(draft: BotDraft, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val r = graph.botManager.saveBot(draft)
            r.onSuccess { show("Saved ${it.platform} bot '${it.name}'"); onDone() }
                .onFailure { reportError("Save bot failed", it) }
        }
    }

    /** Live probe of a Telegram token from the add/edit form (does not save anything). */
    fun probeTelegram(token: String, apiBaseUrl: String = "", onResult: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val r = graph.botManager.probeTelegramToken(token, apiBaseUrl)
            r.onSuccess { onResult(true, "Token OK: $it") }
                .onFailure { onResult(false, it.message ?: "Token check failed") }
        }
    }

    fun testBot(id: String) {
        if (_busyBotId.value != null) return
        viewModelScope.launch {
            _busyBotId.value = id
            val r = graph.botManager.testConnection(id)
            r.onSuccess { show("Connected to $it") }.onFailure { reportError("Connection test failed", it) }
            _busyBotId.value = null
        }
    }

    fun toggleBot(bot: BotEntity) {
        viewModelScope.launch {
            val r = graph.botManager.setBotActive(bot.id, !bot.active)
            presentResult(r, if (!bot.active) "Bot '${bot.name}' started" else "Bot '${bot.name}' paused", "Toggle failed")
        }
    }

    fun deleteBot(bot: BotEntity) {
        viewModelScope.launch {
            presentResult(runCatching { graph.botManager.deleteBot(bot) }, "Bot deleted", "Delete failed")
        }
    }

    fun updateBotFlags(bot: BotEntity, autoReply: Boolean, requireApproval: Boolean, notifications: Boolean, defaultTargetId: String, personaId: String?) {
        viewModelScope.launch {
            presentResult(runCatching { graph.botManager.updateBotConfig(bot.copy(autoReply = autoReply, requireApproval = requireApproval, notificationsEnabled = notifications, defaultTargetId = defaultTargetId.ifBlank { null }, personaId = personaId)) }, "Bot configuration updated", "Update failed")
        }
    }

    fun syncYouTube(id: String) {
        viewModelScope.launch {
            _busyBotId.value = id
            graph.botManager.syncYouTubeNow(id)
                .onSuccess { show("YouTube sync complete: $it new comment(s)") }
                .onFailure { reportError("YouTube sync failed", it) }
            _busyBotId.value = null
        }
    }

    fun startAutomationService() {
        viewModelScope.launch {
            val activeCount = graph.db.botDao().listAll().count { it.active }
            if (activeCount == 0) { show("Activate at least one bot first using its Start/Pause button"); return@launch }
            com.aether.controlcenter.bot.AutomationForegroundService.start(app)
            graph.queueEngine.startLoop()
            graph.botManager.setServiceRunning(true)
            show("Automation foreground service started for $activeCount bot(s)")
        }
    }

    fun stopAutomationService() {
        viewModelScope.launch {
            com.aether.controlcenter.bot.AutomationForegroundService.stop(app)
            graph.botManager.setServiceRunning(false)
            show("Automation service stop requested")
        }
    }

    fun selectConversation(id: String?) {
        _selectedConversationId.value = id
    }

    fun sendManual(botId: String, targetId: String, text: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val r = graph.botManager.sendManualMessage(botId, targetId, text)
            r.onSuccess { show("Message sent (${text.length} chars)"); onDone() }
                .onFailure { reportError("Send failed", it) }
        }
    }

    fun enqueueDraftForConversation(convo: ConversationEntity) {
        viewModelScope.launch {
            val bot = graph.db.botDao().getById(convo.botId) ?: run { show("Bot no longer exists"); return@launch }
            val recent = graph.db.botDao().messagesFor(convo.id, 6)
            val lastUser = recent.lastOrNull { it.role == "USER" }?.text
                ?: run { show("Conversation has no user message to reply to"); return@launch }
            val type = when (bot.platform) {
                "TELEGRAM" -> "TELEGRAM_REPLY"
                "DISCORD" -> "DISCORD_REPLY"
                "YOUTUBE" -> "YOUTUBE_REPLY"
                "TWITTER" -> "TWITTER_REPLY"
                else -> { show("Unsupported platform"); return@launch }
            }
            graph.queueEngine.enqueueIncoming(
                QueueTaskEntity(
                    id = UUID.randomUUID().toString(),
                    idempotencyKey = "manual-draft:${convo.id}:${UUID.randomUUID()}",
                    type = type,
                    platform = bot.platform,
                    botId = bot.id,
                    conversationId = convo.id,
                    personaId = bot.personaId,
                    targetExternalId = convo.externalChatId,
                    prompt = lastUser,
                    priority = 4,
                    requireApproval = bot.requireApproval
                )
            )
            show("Reply task enqueued in sequential queue (check Queue Management)")
        }
    }

    fun loadDiscordChannels(botId: String) {
        viewModelScope.launch {
            _busyBotId.value = botId
            val r = graph.botManager.listDiscordChannels(botId)
            r.onSuccess { _discordChannels.value = it; show("Loaded ${it.size} text channels") }
                .onFailure { reportError("Discord channel load failed", it) }
            _busyBotId.value = null
        }
    }

    fun startYouTubeOAuth(clientId: String, botName: String): String? {
        if (clientId.isBlank()) { show("Enter your Google Cloud OAuth Client ID first"); return null }
        val (url, verifier) = graph.botManager.buildYouTubeOAuthUrl(clientId)
        _oauthVerifier.value = verifier
        _oauthClientId.value = clientId
        oauthAuthUrl.value = url
        oauthPendingBotName.value = botName.ifBlank { "YouTube Bot" }
        return url
    }

    fun completeYouTubeOAuth(codeOrUrl: String) {
        val clientId = _oauthClientId.value ?: run { show("Start YouTube authorization first so PKCE verifier is generated"); return }
        val verifier = _oauthVerifier.value ?: run { show("Start authorization first"); return }
        val code = runCatching {
            Uri.parse(codeOrUrl.trim()).getQueryParameter("code")
        }.getOrNull() ?: codeOrUrl.trim()
        viewModelScope.launch {
            val r = graph.botManager.completeYouTubeOAuth(null, clientId, code, verifier)
            r.onSuccess {
                _oauthVerifier.value = null
                oauthAuthUrl.value = null
                show("YouTube account connected and tokens encrypted in Android Keystore")
            }.onFailure { reportError("OAuth code exchange failed", it) }
        }
    }

    fun handleDeepLink(uriString: String) {
        viewModelScope.launch { graph.zeroTrust.audit("OAUTH_REDIRECT", "oauth", true, "Received OAuth callback") }
        val code = Uri.parse(uriString).getQueryParameter("code")
        if (code != null && _oauthVerifier.value != null) completeYouTubeOAuth(uriString)
        else show("OAuth redirect received (state/verifier not found for automatic exchange). Paste code manually in Bot Manager.")
    }
}

class PersonaViewModel(graph: AppGraph) : BaseVm(graph) {
    val personas: StateFlow<List<PersonaEntity>> = graph.db.personaDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val bots: StateFlow<List<BotEntity>> = graph.db.botDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val models: StateFlow<List<ModelEntity>> = graph.db.modelDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _preview = MutableStateFlow("")
    val preview: StateFlow<String> = _preview
    private val _previewing = MutableStateFlow(false)
    val previewing: StateFlow<Boolean> = _previewing

    fun save(p: PersonaEntity, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            graph.personaService.save(p).onSuccess { show("Persona '${it.name}' saved"); onDone() }
                .onFailure { reportError("Persona save failed", it) }
        }
    }

    fun activate(id: String) {
        viewModelScope.launch { presentResult(runCatching { graph.personaService.activate(id) }, "Persona activated", "Activate failed") }
    }

    fun duplicate(p: PersonaEntity) {
        viewModelScope.launch { presentResult(runCatching { graph.personaService.duplicate(p) }, "Persona duplicated", "Duplicate failed") }
    }

    fun delete(p: PersonaEntity) {
        viewModelScope.launch { presentResult(runCatching { graph.personaService.delete(p) }, "Persona deleted", "Delete failed") }
    }

    fun assign(personaId: String, botId: String) {
        viewModelScope.launch { presentResult(runCatching { graph.personaService.assignToBot(personaId, botId) }, "Persona assigned to bot", "Assign failed") }
    }

    fun preview(p: PersonaEntity, message: String) {
        if (_previewing.value) return
        viewModelScope.launch {
            _previewing.value = true
            _preview.value = ""
            graph.personaService.preview(p, message) { token -> _preview.value += token }
                .onSuccess { _preview.value = it }
                .onFailure { reportError("Preview failed", it); _preview.value = "Preview error: ${it.message}" }
            _previewing.value = false
        }
    }
}

class QueueViewModel(graph: AppGraph) : BaseVm(graph) {
    val allTasks: StateFlow<List<QueueTaskEntity>> = graph.queueEngine.tasks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val runtime = graph.queueEngine.runtime
    val counts = graph.queueEngine.counts

    private val _filter = MutableStateFlow("ALL")
    val filter: StateFlow<String> = _filter

    val tasks: StateFlow<List<QueueTaskEntity>> = combine(allTasks, _filter) { list, f ->
        if (f == "ALL") list else list.filter { it.status == f }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setFilter(f: String) { _filter.value = f }
    fun pause() = viewModelScope.launch { presentResult(runCatching { graph.queueEngine.pauseQueue() }, "Queue paused", "Pause failed") }
    fun resume() = viewModelScope.launch { presentResult(runCatching { graph.queueEngine.resumeQueue() }, "Queue resumed", "Resume failed") }
    fun retry(id: String) = viewModelScope.launch { presentResult(graph.queueEngine.retryTask(id), "Task re-queued", "Retry failed") }
    fun cancel(id: String) = viewModelScope.launch { graph.queueEngine.cancelTask(id); show("Cancel signal sent") }
    fun approve(id: String, editedText: String) = viewModelScope.launch { presentResult(graph.queueEngine.approveTask(id, editedText), "Approved — queued for publication", "Approval failed") }
    fun reject(id: String) = viewModelScope.launch { presentResult(graph.queueEngine.rejectTask(id), "Draft rejected", "Reject failed") }
    fun enqueueTask(prompt: String, priority: Int) = viewModelScope.launch {
        presentResult(graph.queueEngine.enqueueAiPrompt(prompt, source = "MANUAL_QUEUE", priority = com.aether.controlcenter.queue.QueueEngine.PRIORITY_LLM_MANUAL).map { it }, "Task enqueued", "Enqueue failed")
    }
}
