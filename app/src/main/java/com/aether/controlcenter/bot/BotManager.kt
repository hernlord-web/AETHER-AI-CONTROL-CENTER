package com.aether.controlcenter.bot

import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.notify.NotifyCategories
import com.aether.controlcenter.notify.NotificationCenter
import com.aether.controlcenter.security.KeystoreCipher
import com.aether.controlcenter.security.Permission
import com.aether.controlcenter.security.ZeroTrust
import com.aether.controlcenter.util.ApiException
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import java.net.Proxy
import java.util.UUID

data class BotDraft(
    val id: String? = null,
    val platform: String,
    val name: String,
    val secret: String = "",
    val clientId: String? = null,
    val defaultTargetId: String? = null,
    val guildId: String? = null,
    val personaId: String? = null,
    val autoReply: Boolean = true,
    val requireApproval: Boolean = true,
    val allowedChats: String = "",
    val blockedUsers: String = "",
    val notificationsEnabled: Boolean = true,
    val apiBaseUrl: String = "",
    val pollIntervalMinutes: Int = 3
)

data class AutomationRuntimeState(
    val serviceRunning: Boolean = false,
    val runningLoops: Int = 0,
    val lastActivity: String = "Idle"
)

class BotManager(
    private val context: android.content.Context,
    private val db: AetherDatabase,
    private val zeroTrust: ZeroTrust,
    private val notifications: NotificationCenter,
    private val proxyProvider: () -> Proxy?,
    private val onEnqueue: suspend (QueueTaskEntity) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loops = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val discordGateways = java.util.concurrent.ConcurrentHashMap<String, DiscordGateway>()
    private val _runtime = MutableStateFlow(AutomationRuntimeState())
    val runtime: StateFlow<AutomationRuntimeState> = _runtime

    fun botSecretPlain(bot: BotEntity): String = KeystoreCipher.decrypt(bot.secretCipher)

    suspend fun saveBot(draft: BotDraft): Result<BotEntity> = runCatching {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "save ${draft.platform} bot")
        require(draft.name.isNotBlank()) { "Bot name is required" }
        require(draft.platform in listOf("TELEGRAM", "DISCORD", "YOUTUBE", "TWITTER")) { "Unsupported bot platform" }
        val existing = draft.id?.let { db.botDao().getById(it) }
        val secretCipher: String = when {
            draft.platform == "YOUTUBE" -> {
                if (draft.secret.isNotBlank()) {
                    // Accept either a raw access token or a full credentials JSON.
                    val creds = if (draft.secret.trim().startsWith("{")) {
                        appJson.decodeFromString<YouTubeCredentials>(draft.secret.trim())
                    } else {
                        YouTubeCredentials(accessToken = draft.secret.trim(), refreshToken = existing?.let { extractRefresh(it) }, expiresAtEpochMs = System.currentTimeMillis() + 3500_000)
                    }
                    KeystoreCipher.encrypt(appJson.encodeToString(YouTubeCredentials.serializer(), creds))
                } else if (existing != null) existing.secretCipher
                else throw IllegalArgumentException("YouTube OAuth access token or authorization flow is required")
            }
            draft.platform == "TWITTER" -> {
                if (draft.secret.isNotBlank()) {
                    val raw = draft.secret.trim()
                    val creds = if (raw.startsWith("{")) appJson.decodeFromString(TwitterCredentials.serializer(), raw)
                        else TwitterCredentials(bearerToken = raw)
                    KeystoreCipher.encrypt(appJson.encodeToString(TwitterCredentials.serializer(), creds))
                } else if (existing != null) existing.secretCipher
                else throw IllegalArgumentException("Twitter/X Bearer token or OAuth1 credentials JSON is required")
            }
            draft.secret.isNotBlank() -> KeystoreCipher.encrypt(draft.secret.trim())
            existing != null -> existing.secretCipher
            else -> throw IllegalArgumentException("Bot token is required")
        }
        val bot = BotEntity(
            id = existing?.id ?: UUID.randomUUID().toString(),
            platform = draft.platform,
            name = draft.name.trim().take(80),
            secretCipher = secretCipher,
            clientId = draft.clientId?.takeIf { it.isNotBlank() } ?: existing?.clientId,
            defaultTargetId = draft.defaultTargetId?.takeIf { it.isNotBlank() } ?: existing?.defaultTargetId,
            guildId = draft.guildId?.takeIf { it.isNotBlank() } ?: existing?.guildId,
            personaId = draft.personaId ?: existing?.personaId,
            autoReply = draft.autoReply,
            requireApproval = draft.requireApproval,
            active = existing?.active ?: false,
            allowedChats = draft.allowedChats,
            blockedUsers = draft.blockedUsers,
            notificationsEnabled = draft.notificationsEnabled,
            status = existing?.status ?: "DISCONNECTED",
            lastError = existing?.lastError,
            lastUpdateId = existing?.lastUpdateId ?: 0L,
            lastSyncAt = existing?.lastSyncAt,
            pollIntervalMinutes = draft.pollIntervalMinutes.coerceIn(1, 1440),
            apiBaseUrl = draft.apiBaseUrl.trim(),
            createdAt = existing?.createdAt ?: System.currentTimeMillis()
        )
        db.botDao().upsert(bot)
        zeroTrust.audit("BOT_SAVE", "bot:${bot.platform}", true, bot.name)
        bot
    }

    private fun extractRefresh(bot: BotEntity): String? = runCatching {
        val j = appJson.parseToJsonElement(botSecretPlain(bot)).jsonObject
        j["refreshToken"]?.jsonPrimitive?.content
    }.getOrNull()

    suspend fun deleteBot(bot: BotEntity) {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "delete bot")
        stopLoop(bot.id)
        db.botDao().delete(bot)
        zeroTrust.audit("BOT_DELETE", "bot:${bot.platform}", true, bot.name)
    }

    suspend fun updateBotConfig(bot: BotEntity) {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "update bot settings")
        db.botDao().upsert(bot)
        syncRuntimeLoops()
    }

    /** Validates a Telegram token before/while saving (getMe against the draft token + base URL). */
    suspend fun probeTelegramToken(token: String, apiBaseUrl: String = ""): Result<String> = runCatching {
        val t = token.trim()
        require(t.matches(Regex("^\\d{5,}:[A-Za-z0-9_-]{20,}$"))) { "That does not look like a Telegram bot token (expected 123456:ABC-DEF…)" }
        val me = TelegramApi(t, proxyProvider(), apiBaseUrl.ifBlank { null }).getMe()
        "@${me.username} (${me.firstName}, id=${me.id})"
    }

    suspend fun testConnection(botId: String): Result<String> = runCatching {
        val bot = db.botDao().getById(botId) ?: throw IllegalArgumentException("Bot not found")
        val info: String = when (bot.platform) {
            "TELEGRAM" -> {
                // Use the bot's own API base URL (custom proxy/mirror) just like the polling loop — before
                // this, testing a Telegram bot with a custom base URL hit api.telegram.org directly.
                val api = TelegramApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null })
                val me = api.getMe()
                "@${me.username} (${me.firstName}, id=${me.id})"
            }
            "DISCORD" -> {
                val api = DiscordApi(botSecretPlain(bot), proxyProvider())
                val (id, username) = api.getCurrentUser()
                "$username (id=$id); gateway intents include Message Content"
            }
            "YOUTUBE" -> {
                val channels = youtubeApi(bot).listMyChannels()
                channels.joinToString(", ") { "${it.title} (${it.id})" }.ifBlank { "Authorized, no channels returned" }
            }
            "TWITTER" -> {
                val tapi = twitterApiFor(bot)
                val creds = twitterCredsFor(bot)
                if (creds.hasOAuth1 || creds.oauth2AccessToken.isNotBlank()) {
                    val me = tapi.getMe()
                    "@${me.username} (id=${me.id}) — user context verified (posting & mentions enabled)"
                } else {
                    tapi.searchRecent("news", 10)
                    "Bearer token verified for search/reads. Add OAuth 1.0a keys to enable posting."
                }
            }
            else -> throw IllegalArgumentException("Unknown platform")
        }
        db.botDao().upsert(bot.copy(status = "CONNECTED", lastError = null, lastSyncAt = System.currentTimeMillis()))
        zeroTrust.audit("BOT_TEST", bot.platform, true, bot.name)
        info
    }.onFailure { e ->
        val id = botId
        runCatching { db.botDao().updateRuntime(id, db.botDao().getById(id)?.active ?: false, "ERROR", e.message) }
        e.printStackTrace()
    }

    suspend fun setBotActive(botId: String, active: Boolean): Result<Unit> = runCatching {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "start/pause bot")
        val bot = db.botDao().getById(botId) ?: throw IllegalArgumentException("Bot not found")
        db.botDao().updateRuntime(botId, active, if (active) "STARTING" else "PAUSED", null)
        syncRuntimeLoops()
        zeroTrust.audit(if (active) "BOT_START" else "BOT_PAUSE", bot.platform, true, bot.name)
    }

    suspend fun syncRuntimeLoops() {
        val bots = db.botDao().listAll()
        val activeIds = bots.filter { it.active }.map { it.id }.toSet()
        for ((id, job) in loops) {
            if (id !in activeIds) stopLoop(id)
        }
        for (bot in bots) {
            if (bot.active && !loops.containsKey(bot.id)) startLoop(bot)
        }
        _runtime.value = _runtime.value.copy(runningLoops = loops.size)
    }

    suspend fun startAllActive() {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "start automation")
        db.botDao().listAll().filter { it.active }.forEach { db.botDao().updateRuntime(it.id, true, "STARTING") }
        syncRuntimeLoops()
    }

    suspend fun pauseAll() {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "pause automation")
        db.botDao().listAll().filter { it.active }.forEach {
            stopLoop(it.id)
            db.botDao().updateRuntime(it.id, false, "PAUSED")
        }
        _runtime.value = AutomationRuntimeState(serviceRunning = _runtime.value.serviceRunning, runningLoops = 0, lastActivity = "Automation paused")
    }

    fun setServiceRunning(running: Boolean) {
        _runtime.value = _runtime.value.copy(serviceRunning = running)
    }

    private fun stopLoop(botId: String) {
        loops.remove(botId)?.cancel()
        discordGateways.remove(botId)?.stop()
    }

    private fun startLoop(bot: BotEntity) {
        when (bot.platform) {
            "TELEGRAM" -> loops[bot.id] = scope.launch { runTelegramLoop(bot.id) }
            "DISCORD" -> loops[bot.id] = scope.launch { runDiscordLoop(bot.id) }
            "YOUTUBE" -> loops[bot.id] = scope.launch { runYouTubeLoop(bot.id) }
            "TWITTER" -> loops[bot.id] = scope.launch { runTwitterLoop(bot.id) }
        }
    }

    private suspend fun runTelegramLoop(botId: String) {
        var backoff = 2000L
        while (currentCoroutineContext().isActive) {
            val bot = db.botDao().getById(botId) ?: break
            if (!bot.active) break
            try {
                val api = TelegramApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null })
                db.botDao().updateRuntime(botId, true, "CONNECTED", null)
                val updates = api.getUpdates(bot.lastUpdateId + 1, timeoutSec = 25)
                for (u in updates) {
                    db.botDao().updateSyncOffset(botId, u.updateId)
                    handleTelegramUpdate(bot, u)
                }
                backoff = 2000L
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = sanitizeSecretError(e, listOf(botSecretPlainSafe(bot)))
                db.botDao().updateRuntime(botId, true, if (e is ApiException && e.httpCode == 401) "ERROR" else "DEGRADED", msg)
                if (e is ApiException && e.retryAfterMs != null) delay(e.retryAfterMs)
                else delay(backoff.coerceAtMost(60_000L))
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun botSecretPlainSafe(bot: BotEntity): String = runCatching { botSecretPlain(bot) }.getOrDefault("")

    // ---------------------------------------------------------------------
    // Telegram confirmation flow (approve / reject a reply waiting for review)
    // ---------------------------------------------------------------------

    /** Approves a queued task from Telegram. Returns a human-readable result line. */
    private suspend fun approveTelegramTask(taskId: String): String {
        val qe = runCatching { (context.applicationContext as? com.aether.controlcenter.AetherApplication)?.graph?.queueEngine }.getOrNull()
            ?: return "⚠️ Approve failed: queue engine is not available"
        val t = db.queueDao().getById(taskId)
        if (t == null) {
            val prev = db.queueDao().listByStatus("COMPLETED", 50).firstOrNull { it.id == taskId }
            return if (prev != null) "⚠️ Task is ${prev.status} — nothing to approve" else "⚠️ Task not found (it may have expired)"
        }
        if (t.status == "APPROVED" || t.status == "COMPLETED") return "✅ Already approved"
        if (t.status != "WAITING_APPROVAL") return "⚠️ Task status is ${t.status}; only tasks waiting for approval can be approved"
        return qe.approveTask(taskId).fold(
            onSuccess = {
                _runtime.value = _runtime.value.copy(lastActivity = "Approved task ${taskId.take(8)} from Telegram")
                "✅ Approved — reply is being published"
            },
            onFailure = { e -> "⚠️ Approve failed: ${e.message?.take(160)}" }
        )
    }

    /** Rejects a queued task from Telegram. Returns a human-readable result line. */
    private suspend fun rejectTelegramTask(taskId: String): String {
        val qe = runCatching { (context.applicationContext as? com.aether.controlcenter.AetherApplication)?.graph?.queueEngine }.getOrNull()
            ?: return "⚠️ Reject failed: queue engine is not available"
        val t = db.queueDao().getById(taskId)
        if (t == null) return "⚠️ Task not found (it may have expired)"
        if (t.status == "CANCELLED") return "🚫 Already rejected"
        if (t.status != "WAITING_APPROVAL") return "⚠️ Task status is ${t.status}; only tasks waiting for approval can be rejected"
        return qe.rejectTask(taskId).fold(
            onSuccess = {
                _runtime.value = _runtime.value.copy(lastActivity = "Rejected task ${taskId.take(8)} from Telegram")
                "🚫 Rejected — reply will not be sent"
            },
            onFailure = { e -> "⚠️ Reject failed: ${e.message?.take(160)}" }
        )
    }

    /** Handles an inline keyboard button press (ap:<taskId> / rj:<taskId>). */
    private suspend fun handleTelegramCallback(bot: BotEntity, u: TgUpdate, tgApi: TelegramApi) {
        val cbId = u.callbackQueryId ?: return
        val data = u.callbackData.orEmpty().trim()
        val (verb, taskId) = when {
            data.startsWith("ap:") -> "approve" to data.removePrefix("ap:").trim()
            data.startsWith("approve:") -> "approve" to data.removePrefix("approve:").trim()
            data.startsWith("rj:") -> "reject" to data.removePrefix("rj:").trim()
            data.startsWith("reject:") -> "reject" to data.removePrefix("reject:").trim()
            else -> "" to ""
        }
        if (verb.isBlank() || taskId.isBlank()) {
            runCatching { tgApi.answerCallbackQuery(cbId, "Unknown action") }
            return
        }
        // Restrict confirmations to the chat the approval prompt was sent to (or bot owners in private chat).
        val task = db.queueDao().getById(taskId)
        val taskChat = task?.targetExternalId.orEmpty()
        if (taskChat.isNotBlank() && u.chatId.isNotBlank() && taskChat != u.chatId) {
            runCatching { tgApi.answerCallbackQuery(cbId, "This approval belongs to another chat", showAlert = true) }
            return
        }
        val resultText = if (verb == "approve") approveTelegramTask(taskId) else rejectTelegramTask(taskId)
        runCatching { tgApi.answerCallbackQuery(cbId, resultText.take(180), showAlert = resultText.startsWith("⚠️")) }
        val ok = resultText.startsWith("✅") || resultText.startsWith("🚫")
        if (ok && u.chatId.isNotBlank() && u.messageId > 0) {
            val orig = task?.result?.take(1500).orEmpty()
            val newText = (if (verb == "approve") "✅ Approved" else "🚫 Rejected") + (if (orig.isNotBlank()) "\n\n$orig" else "")
            runCatching { tgApi.editMessageText(u.chatId, u.messageId, newText) }
        }
        _runtime.value = _runtime.value.copy(lastActivity = "$verb task ${taskId.take(8)} via Telegram button")
        zeroTrust.audit(if (verb == "approve") "TG_APPROVE_CALLBACK" else "TG_REJECT_CALLBACK", "telegram", ok, taskId)
    }

    /**
     * Sends the Approve / Reject inline keyboard prompt to Telegram for a reply waiting for approval.
     * Called by the queue engine when a TELEGRAM task enters WAITING_APPROVAL. Returns true when delivered.
     */
    suspend fun sendTelegramApprovalPrompt(task: QueueTaskEntity): Boolean {
        val bot = task.botId?.let { db.botDao().getById(it) } ?: return false
        if (bot.platform != "TELEGRAM") return false
        val chatId = task.targetExternalId?.takeIf { it.isNotBlank() } ?: bot.defaultTargetId?.takeIf { it.isNotBlank() } ?: return false
        val draft = task.result?.trim().orEmpty()
        if (draft.isBlank()) return false
        val api = TelegramApi(botSecretPlainSafe(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null })
        val label = when (task.type) {
            "TELEGRAM_POST" -> "Channel post"
            else -> "Reply"
        }
        val prompt = "🔔 $label awaiting approval\n\n${draft.take(3500)}\n\nTask: ${task.id.take(12)}"
        return runCatching {
            api.sendMessage(chatId, prompt, replyMarkup = TelegramApi.approvalReplyMarkup(task.id))
            true
        }.getOrElse { e ->
            _runtime.value = _runtime.value.copy(lastActivity = "Approval prompt failed: ${e.message?.take(60)}")
            false
        }
    }

    private suspend fun handleTelegramUpdate(bot: BotEntity, u: TgUpdate) {
        if (u.fromIsBot) return
        if (isBlockedOrDisallowed(bot, u.chatId, u.userId, u.username)) return
        val tgApi = TelegramApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null })
        // ---- Inline keyboard button press: approve / reject a queued reply ----
        if (u.callbackQueryId != null) {
            handleTelegramCallback(bot, u, tgApi)
            return
        }
        val rawText = u.text.trim()
        when {
            rawText.startsWith("/approve", ignoreCase = true) -> {
                val taskId = rawText.removePrefix("/approve").trim()
                if (taskId.isBlank()) {
                    runCatching { tgApi.sendMessage(u.chatId, "Usage: /approve <task id> — or tap the ✅ Approve button on the approval prompt") }
                } else {
                    val res = approveTelegramTask(taskId)
                    runCatching { tgApi.sendMessage(u.chatId, res) }
                }
                return
            }
            rawText.startsWith("/reject", ignoreCase = true) -> {
                val taskId = rawText.removePrefix("/reject").trim()
                if (taskId.isBlank()) {
                    runCatching { tgApi.sendMessage(u.chatId, "Usage: /reject <task id> — or tap the ❌ Reject button on the approval prompt") }
                } else {
                    val res = rejectTelegramTask(taskId)
                    runCatching { tgApi.sendMessage(u.chatId, res) }
                }
                return
            }
            rawText.startsWith("/start") -> {
                runCatching { tgApi.sendMessage(u.chatId, "AETHER AI bot is online. Send me any message to chat with the LLM. Commands: /search <query>, /approve <id>, /reject <id>, /status, /id, /help") }
                return
            }
            rawText.startsWith("/id") -> {
                runCatching { tgApi.sendMessage(u.chatId, "Chat ID: ${u.chatId}\nYour user ID: ${u.userId}\nUse Chat ID (e.g. @channelname or -100...) as the target ID to post to your channel.") }
                return
            }
            rawText.startsWith("/help") -> {
                runCatching { tgApi.sendMessage(u.chatId, "Commands:\n/search <topic> — answer using live web search\n/approve <id> — approve a pending reply\n/reject <id> — reject a pending reply\n/status — show bot status\n/id — show chat and user IDs\nOr just write any question in any language.") }
                return
            }
            rawText.startsWith("/status") -> {
                runCatching { tgApi.sendMessage(u.chatId, "Bot '${bot.name}' is active. LLM engine ready; persona=${bot.personaId != null}. Reply mode: ${if (bot.requireApproval) "approval required" else "auto-send"}.") }
                return
            }
        }
        val convoId = upsertConversation(bot, u.chatId, u.userId, u.chatTitle.ifBlank { u.chatId })
        db.botDao().insertMessage(
            MessageEntity(UUID.randomUUID().toString(), convoId, u.messageId.toString(), "USER", u.text, "TELEGRAM", "RECEIVED")
        )
        _runtime.value = _runtime.value.copy(lastActivity = "Telegram: ${u.username.take(20)}")
        if (bot.notificationsEnabled) {
            notifications.notify(NotifyCategories.BOTS, "Telegram: ${bot.name}", u.text.take(180), 0, "tg:${bot.id}:${u.updateId}", 6 * 3600_000)
        }
        if (bot.autoReply) {
            var cleanPrompt = rawText
            val me = runCatching { tgApi.getBotUsername() }.getOrDefault("")
            if (me.isNotBlank()) cleanPrompt = cleanPrompt.replace("@$me", "", ignoreCase = true).trim()
            val wantSearch = cleanPrompt.startsWith("/search", ignoreCase = true)
            if (wantSearch) cleanPrompt = cleanPrompt.removePrefix("/search").trim()
            if (cleanPrompt.isBlank()) cleanPrompt = rawText
            val prio = defaultPriorityForPlatform("TELEGRAM")
            onEnqueue(
                QueueTaskEntity(
                    id = UUID.randomUUID().toString(),
                    idempotencyKey = "tg-reply:${bot.id}:${u.updateId}",
                    type = "TELEGRAM_REPLY",
                    platform = "TELEGRAM",
                    botId = bot.id,
                    conversationId = convoId,
                    personaId = bot.personaId,
                    targetExternalId = u.chatId,
                    prompt = cleanPrompt,
                    priority = prio,
                    requireApproval = if (u.isChannelPost) true else bot.requireApproval,
                    extraJson = buildJsonObject { put("externalMessageId", u.messageId.toString()); if (wantSearch) put("webSearch", true); if (!u.isChannelPost) put("directUserLanguage", true) }.toString()
                )
            )
        }
    }

    private suspend fun runDiscordLoop(botId: String) {
        var backoff = 2000L
        while (currentCoroutineContext().isActive) {
            val bot = db.botDao().getById(botId) ?: break
            if (!bot.active) break
            val api = DiscordApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null })
            val errorOrStop = runCatching {
                val token = botSecretPlain(bot)
                var fatal = false
                val gateway = DiscordGateway(
                    api = api,
                    token = token,
                    scope = scope,
                    onMessage = { msg -> handleDiscordMessage(botId, msg) },
                    onStatus = { status, err ->
                        db.botDao().updateRuntime(botId, true, status, err)
                        if (status == "ERROR" && err != null && (err.contains("4014") || err.contains("4013"))) {
                            fatal = true
                            discordGateways[botId]?.stop()
                            db.botDao().updateRuntime(botId, false, "ERROR", err)
                        }
                    }
                )
                discordGateways[botId] = gateway
                gateway.start()
                while (currentCoroutineContext().isActive && bot.active) {
                    val fresh = db.botDao().getById(botId)
                    if (fresh == null || !fresh.active || fatal) break
                    val current = discordGateways[botId]
                    if (current == null) break
                    delay(5000)
                    // Reconnect after transient close/failure when status paused/error network
                    if (fresh.status == "PAUSED" || (fresh.status == "ERROR" && !fresh.lastError.orEmpty().contains("4014"))) {
                        discordGateways.remove(botId)?.stop()
                        break
                    }
                }
                discordGateways.remove(botId)?.stop()
                fatal
            }.getOrElse { false }
            if (!currentCoroutineContext().isActive) throw CancellationException()
            val fresh = db.botDao().getById(botId) ?: break
            if (!fresh.active || errorOrStop) break
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(60_000L)
        }
    }

    private suspend fun handleDiscordMessage(botId: String, msg: DiscordIncomingMessage) {
        val bot = db.botDao().getById(botId) ?: return
        if (!bot.active || msg.isBot || msg.content.isBlank()) return
        if (isBlockedOrDisallowed(bot, msg.channelId, msg.authorId, msg.authorName)) return
        val convoId = upsertConversation(bot, msg.channelId, msg.authorId, msg.authorName)
        db.botDao().insertMessage(MessageEntity(UUID.randomUUID().toString(), convoId, msg.id, "USER", msg.content, "DISCORD", "RECEIVED"))
        _runtime.value = _runtime.value.copy(lastActivity = "Discord: ${msg.authorName.take(20)}")
        if (bot.autoReply) {
            onEnqueue(
                QueueTaskEntity(
                    id = UUID.randomUUID().toString(),
                    idempotencyKey = "dc-reply:${bot.id}:${msg.id}",
                    type = "DISCORD_REPLY",
                    platform = "DISCORD",
                    botId = bot.id,
                    conversationId = convoId,
                    personaId = bot.personaId,
                    targetExternalId = msg.channelId,
                    prompt = msg.content,
                    priority = defaultPriorityForPlatform("DISCORD"),
                    requireApproval = bot.requireApproval,
                    extraJson = buildJsonObject { put("externalMessageId", msg.id) }.toString()
                )
            )
        }
    }

    private suspend fun runYouTubeLoop(botId: String) {
        while (currentCoroutineContext().isActive) {
            val bot = db.botDao().getById(botId) ?: break
            if (!bot.active) break
            runCatching { syncYouTubeNow(botId) }
                .onFailure { e ->
                    db.botDao().updateRuntime(botId, true, "ERROR", e.message)
                }
            val mins = (db.botDao().getById(botId)?.pollIntervalMinutes ?: 5).coerceIn(1, 120)
            delay(mins * 60_000L)
        }
    }

    private suspend fun runTwitterLoop(botId: String) {
        while (currentCoroutineContext().isActive) {
            val bot = db.botDao().getById(botId) ?: break
            if (!bot.active) break
            runCatching {
                val api = twitterApiFor(bot)
                val me = api.getMe()
                val since = bot.lastUpdateId.takeIf { it > 0L }?.toString()
                val mentions = api.listMentions(me.id, sinceId = since, maxResults = 20)
                if (bot.lastUpdateId == 0L) {
                    val maxId = mentions.mapNotNull { it.id.toLongOrNull() }.maxOrNull() ?: 0L
                    if (maxId > 0L) db.botDao().updateSyncOffset(botId, maxId)
                } else {
                    var maxId = bot.lastUpdateId
                    for (m in mentions.sortedBy { it.id.toLongOrNull() ?: 0L }) {
                        val mid = m.id.toLongOrNull() ?: continue
                        if (mid > maxId) maxId = mid
                        db.botDao().updateSyncOffset(botId, mid)
                        if (m.authorId == me.id) continue
                        val convoId = upsertConversation(bot, m.id, m.authorId, "@${m.authorUsername.ifBlank { m.authorId }}")
                        db.botDao().insertMessage(MessageEntity(UUID.randomUUID().toString(), convoId, m.id, "USER", m.text, "TWITTER", "RECEIVED"))
                        _runtime.value = _runtime.value.copy(lastActivity = "X mention: @${m.authorUsername.take(20)}")
                        if (bot.autoReply && !isBlockedOrDisallowed(bot, m.authorUsername.ifBlank { m.id }, m.authorId, m.authorUsername)) {
                            onEnqueue(QueueTaskEntity(
                                id = UUID.randomUUID().toString(),
                                idempotencyKey = "tw-reply:${bot.id}:${m.id}",
                                type = "TWITTER_REPLY",
                                platform = "TWITTER",
                                botId = bot.id,
                                conversationId = convoId,
                                personaId = bot.personaId,
                                targetExternalId = m.id,
                                prompt = m.text,
                                systemPrompt = "You are replying to a mention on X (Twitter) from @${m.authorUsername}. Write a concise, natural reply tweet under 275 characters without hashtag spam.",
                                priority = defaultPriorityForPlatform("TWITTER"),
                                requireApproval = bot.requireApproval,
                                extraJson = buildJsonObject { put("tweetId", m.id) }.toString()
                            ))
                        }
                    }
                    if (maxId != bot.lastUpdateId) db.botDao().updateSyncOffset(botId, maxId)
                }
                db.botDao().updateRuntime(botId, true, "CONNECTED", null)
            }.onFailure { e ->
                db.botDao().updateRuntime(botId, true, "DEGRADED", e.message)
            }
            delay(bot.pollIntervalMinutes.coerceIn(1, 120) * 60_000L)
        }
    }

    suspend fun syncYouTubeNow(botId: String): Result<Int> = runCatching {
        val bot = db.botDao().getById(botId) ?: throw IllegalArgumentException("Bot not found")
        require(bot.platform == "YOUTUBE") { "Not a YouTube bot" }
        val api = youtubeApi(bot)
        val channels = api.listMyChannels()
        val myChannelIds = channels.map { it.id }.toSet()
        val channelId = bot.defaultTargetId?.takeIf { it.isNotBlank() }
        val comments = api.listRecentComments(channelId, maxResults = 20)
        var newCount = 0
        for (c in comments) {
            if (c.authorChannelId in myChannelIds) continue
            val convoId = upsertConversation(bot, c.commentId, c.authorChannelId, "${c.author} • video ${c.videoId}")
            val existingMsgs = db.botDao().messagesFor(convoId, 5)
            if (existingMsgs.any { it.externalMessageId == c.commentId }) continue
            db.botDao().insertMessage(MessageEntity(UUID.randomUUID().toString(), convoId, c.commentId, "USER", c.text, "YOUTUBE", "RECEIVED"))
            newCount++
            if (bot.notificationsEnabled) {
                notifications.notify(NotifyCategories.BOTS, "YouTube comment • ${bot.name}", "${c.author}: ${c.text}".take(180), 0, "yt:${c.commentId}")
            }
            if (bot.autoReply) {
                onEnqueue(
                    QueueTaskEntity(
                        id = UUID.randomUUID().toString(),
                        idempotencyKey = "yt-reply:${bot.id}:${c.commentId}",
                        type = "YOUTUBE_REPLY",
                        platform = "YOUTUBE",
                        botId = bot.id,
                        conversationId = convoId,
                        personaId = bot.personaId,
                        targetExternalId = c.commentId,
                        prompt = c.text,
                        priority = defaultPriorityForPlatform("YOUTUBE"),
                        requireApproval = true, // YouTube publishing always defaults to explicit human approval
                        extraJson = buildJsonObject {
                            put("commentId", c.commentId)
                            put("videoId", c.videoId)
                            put("author", c.author)
                        }.toString()
                    )
                )
            }
        }
        db.botDao().updateRuntime(botId, bot.active, "CONNECTED", null)
        db.botDao().updateSyncOffset(botId, System.currentTimeMillis(), System.currentTimeMillis())
        newCount
    }

    private suspend fun youtubeApi(bot: BotEntity): YouTubeApi {
        val creds = appJson.decodeFromString(YouTubeCredentials.serializer(), botSecretPlain(bot))
        return YouTubeApi(creds, bot.clientId, proxyProvider()) { updated ->
            val fresh = db.botDao().getById(bot.id)
            if (fresh != null) {
                db.botDao().upsert(fresh.copy(secretCipher = KeystoreCipher.encrypt(appJson.encodeToString(YouTubeCredentials.serializer(), updated))))
            }
        }
    }

    fun buildYouTubeOAuthUrl(clientId: String): Pair<String, String> {
        val verifier = YouTubeApi.generateCodeVerifier()
        val challenge = YouTubeApi.codeChallenge(verifier)
        val state = UUID.randomUUID().toString()
        val url = YouTubeApi.buildAuthUrl(clientId, challenge, state)
        // verifier is stored by caller in memory until redirect returns
        return url to verifier
    }

    suspend fun completeYouTubeOAuth(draftId: String?, clientId: String, code: String, verifier: String): Result<BotEntity> = runCatching {
        zeroTrust.authorize(Permission.MANAGE_BOTS, "authorize YouTube OAuth")
        val creds = YouTubeApi.exchangeCode(code, clientId, verifier)
        val existing = draftId?.let { db.botDao().getById(it) }
        val json = appJson.encodeToString(YouTubeCredentials.serializer(), creds)
        val bot = BotEntity(
            id = existing?.id ?: UUID.randomUUID().toString(),
            platform = "YOUTUBE",
            name = existing?.name ?: "YouTube Channel Bot",
            secretCipher = KeystoreCipher.encrypt(json),
            clientId = clientId,
            personaId = existing?.personaId,
            autoReply = existing?.autoReply ?: true,
            requireApproval = true,
            status = "CONNECTED"
        )
        db.botDao().upsert(bot)
        bot
    }

    suspend fun listDiscordChannels(botId: String, guildId: String? = null): Result<List<DiscordChannel>> = runCatching {
        val bot = db.botDao().getById(botId) ?: throw IllegalArgumentException("Bot not found")
        val api = DiscordApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null })
        val gid = guildId ?: bot.guildId ?: api.listGuilds().firstOrNull()?.id ?: throw IllegalArgumentException("Bot is not a member of any guild")
        api.listGuildChannels(gid)
    }

    private fun isBlockedOrDisallowed(bot: BotEntity, chatOrChannel: String, userId: String, username: String): Boolean {
        val allowed = bot.allowedChats.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (allowed.isNotEmpty() && chatOrChannel !in allowed) return true
        val blocked = bot.blockedUsers.lines().map { it.trim().removePrefix("@") }.filter { it.isNotEmpty() }
        if (userId in blocked || username.removePrefix("@") in blocked) return true
        return false
    }

    private fun defaultPriorityForPlatform(platform: String): Int = when (platform) {
        "TELEGRAM" -> 5
        "DISCORD" -> 10
        "YOUTUBE" -> 20
        "TWITTER" -> 12
        else -> 8
    }

    private suspend fun upsertConversation(bot: BotEntity, externalChatId: String, userId: String, title: String): String {
        val existing = db.botDao().findConversation(bot.id, externalChatId)
        val id = existing?.id ?: UUID.randomUUID().toString()
        db.botDao().upsertConversation(
            ConversationEntity(
                id = id,
                botId = bot.id,
                platform = bot.platform,
                externalChatId = externalChatId,
                externalUserId = userId,
                title = title,
                personaId = bot.personaId,
                updatedAt = System.currentTimeMillis()
            )
        )
        return id
    }

    /** Called by the sequential QueueEngine for an approved task; publishes real outbound message. */
    suspend fun publishTaskReply(task: QueueTaskEntity): String {
        val bot = task.botId?.let { db.botDao().getById(it) } ?: throw IllegalStateException("Bot no longer exists")
        val text = task.result?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("Approved task has empty draft result")
        when (task.type) {
            "TELEGRAM_REPLY", "TELEGRAM_POST" -> {
                TelegramApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null }).sendMessage(task.targetExternalId ?: bot.defaultTargetId ?: throw IllegalArgumentException("Missing chat ID"), text)
            }
            "DISCORD_REPLY", "DISCORD_POST" -> {
                DiscordApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null }).sendMessage(task.targetExternalId ?: bot.defaultTargetId ?: throw IllegalArgumentException("Missing channel ID"), text)
            }
            "YOUTUBE_REPLY" -> {
                youtubeApi(bot).replyToComment(task.targetExternalId ?: throw IllegalArgumentException("Missing comment ID"), text)
            }
            "TWITTER_REPLY" -> {
                twitterApiFor(bot).postTweet(text.take(4000), task.targetExternalId)
            }
            "X_POST" -> {
                twitterApiFor(bot).postTweet(text.take(4000), null)
            }
            else -> throw IllegalArgumentException("Not an outbound publish task: ${task.type}")
        }
        task.conversationId?.let { cid ->
            db.botDao().insertMessage(MessageEntity(UUID.randomUUID().toString(), cid, "", "ASSISTANT", text, task.platform ?: bot.platform, "SENT"))
        }
        if (bot.notificationsEnabled) {
            notifications.notify(NotifyCategories.QUEUE, "Reply published", text.take(140), 0, "pub:${task.id}", 24 * 3600_000)
        }
        zeroTrust.audit("REPLY_PUBLISHED", task.platform ?: bot.platform, true, task.id)
        return text
    }

    suspend fun sendManualMessage(botId: String, targetId: String, text: String): Result<String> = runCatching {
        zeroTrust.authorize(Permission.APPROVE_PUBLISH, "send manual reply")
        require(text.isNotBlank()) { "Message cannot be empty" }
        val bot = db.botDao().getById(botId) ?: throw IllegalArgumentException("Bot not found")
        when (bot.platform) {
            "TELEGRAM" -> TelegramApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null }).sendMessage(targetId, text)
            "DISCORD" -> DiscordApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null }).sendMessage(targetId, text)
            "YOUTUBE" -> youtubeApi(bot).replyToComment(targetId, text)
            "TWITTER" -> if (targetId.isNotBlank()) twitterApiFor(bot).postTweet(text, targetId) else twitterApiFor(bot).postTweet(text, null)
        }
        val convoId = upsertConversation(bot, targetId, "", targetId)
        db.botDao().insertMessage(MessageEntity(UUID.randomUUID().toString(), convoId, "", "ASSISTANT", text, bot.platform, "SENT"))
        zeroTrust.audit("MANUAL_REPLY", bot.platform, true, "sent ${text.length} chars")
        text
    }

    fun twitterCredsFor(bot: BotEntity): TwitterCredentials {
        val raw = botSecretPlain(bot)
        return if (raw.trim().startsWith("{")) appJson.decodeFromString(TwitterCredentials.serializer(), raw)
            else TwitterCredentials(bearerToken = raw)
    }

    fun twitterApiFor(bot: BotEntity): TwitterApi =
        TwitterApi(twitterCredsFor(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { "https://api.x.com" })

    suspend fun publishDirect(botId: String, targetId: String, text: String, kind: String): Result<String> = runCatching {
        val bot = db.botDao().getById(botId) ?: throw IllegalArgumentException("Bot not found")
        when (kind) {
            "X_POST", "TWITTER" -> twitterApiFor(bot).postTweet(text, null)
            "TELEGRAM_POST", "TELEGRAM_REPLY" -> TelegramApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null }).sendMessage(targetId.ifBlank { bot.defaultTargetId.orEmpty() }, text)
            "DISCORD_POST", "DISCORD_REPLY" -> DiscordApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null }).sendMessage(targetId.ifBlank { bot.defaultTargetId.orEmpty() }, text)
            else -> throw IllegalArgumentException("Unsupported publish kind: $kind")
        }
        zeroTrust.audit("DIRECT_POST_PUBLISHED", bot.platform, true, "len=${text.length}")
        text
    }

    suspend fun isBotAdminOfChannel(botId: String, channelId: String): Result<Boolean> = runCatching {
        val bot = db.botDao().getById(botId) ?: throw IllegalArgumentException("Bot not found")
        when (bot.platform) {
            "TELEGRAM" -> TelegramApi(botSecretPlain(bot), proxyProvider(), bot.apiBaseUrl.ifBlank { null }).isBotAdminInChat(channelId)
            else -> true
        }
    }
}
