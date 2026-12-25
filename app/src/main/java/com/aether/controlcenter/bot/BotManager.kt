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
    val notificationsEnabled: Boolean = true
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
        require(draft.platform in listOf("TELEGRAM", "DISCORD", "YOUTUBE")) { "Unsupported bot platform" }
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

    suspend fun testConnection(botId: String): Result<String> = runCatching {
        val bot = db.botDao().getById(botId) ?: throw IllegalArgumentException("Bot not found")
        val info: String = when (bot.platform) {
            "TELEGRAM" -> {
                val api = TelegramApi(botSecretPlain(bot), proxyProvider())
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
        }
    }

    private suspend fun runTelegramLoop(botId: String) {
        var backoff = 2000L
        while (currentCoroutineContext().isActive) {
            val bot = db.botDao().getById(botId) ?: break
            if (!bot.active) break
            try {
                val api = TelegramApi(botSecretPlain(bot), proxyProvider())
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

    private suspend fun handleTelegramUpdate(bot: BotEntity, u: TgUpdate) {
        if (isBlockedOrDisallowed(bot, u.chatId, u.userId, u.username)) return
        val convoId = upsertConversation(bot, u.chatId, u.userId, u.chatTitle.ifBlank { u.chatId })
        db.botDao().insertMessage(
            MessageEntity(UUID.randomUUID().toString(), convoId, u.messageId.toString(), "USER", u.text, "TELEGRAM", "RECEIVED")
        )
        _runtime.value = _runtime.value.copy(lastActivity = "Telegram: ${u.username.take(20)}")
        if (bot.notificationsEnabled) {
            notifications.notify(NotifyCategories.BOTS, "Telegram: ${bot.name}", u.text.take(180), 0, "tg:${bot.id}:${u.updateId}", 6 * 3600_000)
        }
        if (bot.autoReply) {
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
                    prompt = u.text,
                    priority = prio,
                    requireApproval = bot.requireApproval,
                    extraJson = buildJsonObject { put("externalMessageId", u.messageId.toString()) }.toString()
                )
            )
        }
    }

    private suspend fun runDiscordLoop(botId: String) {
        var backoff = 2000L
        while (currentCoroutineContext().isActive) {
            val bot = db.botDao().getById(botId) ?: break
            if (!bot.active) break
            val api = DiscordApi(botSecretPlain(bot), proxyProvider())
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
        if (!bot.active || msg.isBot || msg.authorId == botSecretPlainSafe(bot)) return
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
            delay(5 * 60_000L)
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
        val api = DiscordApi(botSecretPlain(bot), proxyProvider())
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
            "TELEGRAM_REPLY" -> {
                TelegramApi(botSecretPlain(bot), proxyProvider()).sendMessage(task.targetExternalId ?: bot.defaultTargetId ?: throw IllegalArgumentException("Missing chat ID"), text)
            }
            "DISCORD_REPLY" -> {
                DiscordApi(botSecretPlain(bot), proxyProvider()).sendMessage(task.targetExternalId ?: bot.defaultTargetId ?: throw IllegalArgumentException("Missing channel ID"), text)
            }
            "YOUTUBE_REPLY" -> {
                youtubeApi(bot).replyToComment(task.targetExternalId ?: throw IllegalArgumentException("Missing comment ID"), text)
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
            "TELEGRAM" -> TelegramApi(botSecretPlain(bot), proxyProvider()).sendMessage(targetId, text)
            "DISCORD" -> DiscordApi(botSecretPlain(bot), proxyProvider()).sendMessage(targetId, text)
            "YOUTUBE" -> youtubeApi(bot).replyToComment(targetId, text)
        }
        val convoId = upsertConversation(bot, targetId, "", targetId)
        db.botDao().insertMessage(MessageEntity(UUID.randomUUID().toString(), convoId, "", "ASSISTANT", text, bot.platform, "SENT"))
        zeroTrust.audit("MANUAL_REPLY", bot.platform, true, "sent ${text.length} chars")
        text
    }
}
