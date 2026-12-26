package com.aether.controlcenter.bot

import com.aether.controlcenter.util.ApiException
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Proxy
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

fun sanitizeSecretError(e: Throwable, secrets: List<String>): String {
    var msg = e.message ?: e.javaClass.simpleName
    for (s in secrets) {
        if (s.isNotBlank()) msg = msg.replace(s, "***")
    }
    return msg.take(400)
}

data class TgUpdate(
    val updateId: Long,
    val messageId: Long,
    val chatId: String,
    val chatTitle: String,
    val userId: String,
    val username: String,
    val text: String,
    val dateSec: Long,
    val isChannelPost: Boolean = false,
    val fromIsBot: Boolean = false,
    // Inline-keyboard callback (Approve / Reject buttons) — null for normal messages.
    val callbackQueryId: String? = null,
    val callbackData: String? = null
)

data class TgBotIdentity(val id: Long, val username: String, val firstName: String)

class TelegramApi(private val token: String, proxy: Proxy? = null, baseUrlOverride: String? = null) {
    private val client = HttpClients.proxiedClient(proxy, 20, 40)
    private val baseUrl = run {
        val o = baseUrlOverride?.trim().orEmpty()
        val raw = when {
            o.isBlank() -> "https://api.telegram.org/bot$token/"
            o.contains("/bot") -> o
            else -> o.removeSuffix("/") + "/bot$token"
        }
        if (raw.endsWith("/")) raw else "$raw/"
    }

    private suspend fun call(method: String, payload: JsonObject? = null): JsonElement {
        val builder = Request.Builder().url(baseUrl + method)
        if (method == "getUpdates" && payload == null) {
            builder.get()
        } else {
            builder.post((payload ?: buildJsonObject { }).toString().toRequestBody(JSON_MEDIA))
        }
        val response = try {
            client.newCall(builder.build()).awaitResponse()
        } catch (e: Exception) {
            throw IllegalStateException("Telegram network error: ${sanitizeSecretError(e, listOf(token))}")
        }
        response.use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val err = HttpClients.extractRateLimit(resp, body)
                throw ApiException(resp.code, sanitizeSecretError(err, listOf(token)), err.retryAfterMs)
            }
            val root = appJson.parseToJsonElement(body).jsonObject
            if (root["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                throw IllegalStateException("Telegram API returned ok=false for $method")
            }
            return root["result"] ?: JsonNull
        }
    }

    suspend fun getMe(): TgBotIdentity {
        val r = call("getMe").jsonObject
        return TgBotIdentity(r["id"]!!.jsonPrimitive.long, r["username"]?.jsonPrimitive?.content.orEmpty(), r["first_name"]?.jsonPrimitive?.content.orEmpty())
    }

    suspend fun getUpdates(offset: Long, timeoutSec: Int = 25): List<TgUpdate> {
        val r = call("getUpdates", buildJsonObject {
            put("offset", offset)
            put("limit", 50)
            put("timeout", timeoutSec)
            putJsonArray("allowed_updates") {
                add(JsonPrimitive("message"))
                add(JsonPrimitive("channel_post"))
                add(JsonPrimitive("callback_query"))
            }
        })
        val arr = r.jsonArray
        return arr.mapNotNull { el ->
            val obj = el.jsonObject
            val updateId = obj["update_id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            // Inline keyboard button press (Approve / Reject confirmation)
            val cb = obj["callback_query"]?.jsonObject
            if (cb != null) {
                val cbMsg = cb["message"]?.jsonObject
                val chat = cbMsg?.get("chat")?.jsonObject
                val from = cb["from"]?.jsonObject
                val chatId = chat?.get("id")?.jsonPrimitive?.longOrNull?.toString() ?: ""
                val title = chat?.get("title")?.jsonPrimitive?.content
                    ?: chat?.get("first_name")?.jsonPrimitive?.content
                    ?: chat?.get("username")?.jsonPrimitive?.content.orEmpty()
                return@mapNotNull TgUpdate(
                    updateId = updateId,
                    messageId = cbMsg?.get("message_id")?.jsonPrimitive?.longOrNull ?: 0L,
                    chatId = chatId,
                    chatTitle = title,
                    userId = from?.get("id")?.jsonPrimitive?.longOrNull?.toString().orEmpty(),
                    username = from?.get("username")?.jsonPrimitive?.content ?: from?.get("first_name")?.jsonPrimitive?.content.orEmpty(),
                    text = "",
                    dateSec = cb["date"]?.jsonPrimitive?.longOrNull ?: (cbMsg?.get("date")?.jsonPrimitive?.longOrNull ?: 0L),
                    isChannelPost = chat?.get("type")?.jsonPrimitive?.content == "channel",
                    fromIsBot = from?.get("is_bot")?.jsonPrimitive?.booleanOrNull ?: false,
                    callbackQueryId = cb["id"]?.jsonPrimitive?.content,
                    callbackData = cb["data"]?.jsonPrimitive?.content
                )
            }
            val chanPost = obj["channel_post"]?.jsonObject != null
            val msg = obj["message"]?.jsonObject ?: obj["channel_post"]?.jsonObject ?: obj["edited_message"]?.jsonObject ?: return@mapNotNull null
            val text = msg["text"]?.jsonPrimitive?.content ?: return@mapNotNull null
            if (text.isBlank()) return@mapNotNull null
            val from = msg["from"]?.jsonObject
            val chat = msg["chat"]?.jsonObject
            val chatId = chat?.get("id")?.jsonPrimitive?.longOrNull?.toString() ?: return@mapNotNull null
            val title = chat["title"]?.jsonPrimitive?.content
                ?: chat["first_name"]?.jsonPrimitive?.content
                ?: chat["username"]?.jsonPrimitive?.content.orEmpty()
            TgUpdate(
                updateId = updateId,
                messageId = msg["message_id"]!!.jsonPrimitive.long,
                chatId = chatId,
                chatTitle = title,
                userId = from?.get("id")?.jsonPrimitive?.longOrNull?.toString().orEmpty(),
                username = from?.get("username")?.jsonPrimitive?.content ?: from?.get("first_name")?.jsonPrimitive?.content.orEmpty(),
                text = text.take(8000),
                dateSec = msg["date"]?.jsonPrimitive?.longOrNull ?: 0L,
                isChannelPost = chanPost || chat?.get("type")?.jsonPrimitive?.content == "channel",
                fromIsBot = from?.get("is_bot")?.jsonPrimitive?.booleanOrNull ?: false
            )
        }
    }

    /**
     * Sends a text message. When [replyMarkup] is provided (e.g. an inline_keyboard JSON object)
     * it is attached so the message renders inline buttons (Approve / Reject confirmation).
     */
    suspend fun sendMessage(chatId: String, text: String, replyMarkup: JsonObject? = null): List<Long> {
        val chunks = splitText(text, 4000)
        val ids = mutableListOf<Long>()
        for ((index, chunk) in chunks.withIndex()) {
            val isLast = index == chunks.lastIndex
            val r = call("sendMessage", buildJsonObject {
                val cidLong = chatId.toLongOrNull()
                if (cidLong != null) put("chat_id", cidLong) else put("chat_id", chatId)
                put("text", chunk)
                put("disable_web_page_preview", true)
                if (isLast && replyMarkup != null) put("reply_markup", replyMarkup)
            }).jsonObject
            ids.add(r["message_id"]?.jsonPrimitive?.longOrNull ?: 0L)
        }
        return ids
    }

    /** Edits the text of an already-sent message (used to replace the approval prompt with its outcome). */
    suspend fun editMessageText(chatId: String, messageId: Long, text: String): Boolean = runCatching {
        call("editMessageText", buildJsonObject {
            val cidLong = chatId.toLongOrNull()
            if (cidLong != null) put("chat_id", cidLong) else put("chat_id", chatId)
            put("message_id", messageId)
            put("text", text.take(3900))
            put("disable_web_page_preview", true)
        })
        true
    }.getOrDefault(false)

    /** Acknowledges a callback_query press so the Telegram client stops the loading spinner. */
    suspend fun answerCallbackQuery(callbackQueryId: String, text: String = "", showAlert: Boolean = false): Boolean = runCatching {
        call("answerCallbackQuery", buildJsonObject {
            put("callback_query_id", callbackQueryId)
            if (text.isNotBlank()) put("text", text.take(200))
            put("show_alert", showAlert)
        })
        true
    }.getOrDefault(false)

    suspend fun getChatMemberStatus(chatId: String, userId: Long): String {
        val r = call("getChatMember", buildJsonObject {
            val cidLong = chatId.toLongOrNull()
            if (cidLong != null) put("chat_id", cidLong) else put("chat_id", chatId)
            put("user_id", userId)
        }).jsonObject
        return r["status"]?.jsonPrimitive?.content.orEmpty()
    }

    suspend fun isBotAdminInChat(chatId: String): Boolean {
        val me = getMe()
        val st = getChatMemberStatus(chatId, me.id)
        return st in setOf("creator", "administrator")
    }

    suspend fun getBotUsername(): String = getMe().username

    companion object {
        /**
         * Builds the inline keyboard JSON for a reply awaiting approval.
         * Callback data format: "ap:<taskId>" / "rj:<taskId>" (≤ 64 bytes, short on purpose).
         */
        fun approvalReplyMarkup(taskId: String): JsonObject = buildJsonObject {
            put("inline_keyboard", buildJsonArray {
                add(buildJsonArray {
                    add(buildJsonObject {
                        put("text", "✅ Approve")
                        put("callback_data", "ap:$taskId")
                    })
                    add(buildJsonObject {
                        put("text", "❌ Reject")
                        put("callback_data", "rj:$taskId")
                    })
                })
            })
        }

        fun splitText(text: String, maxLen: Int): List<String> {
            val clean = text.trim()
            if (clean.length <= maxLen) return listOf(clean.ifBlank { "…" })
            val out = mutableListOf<String>()
            var remaining = clean
            while (remaining.length > maxLen) {
                var cut = remaining.lastIndexOf('\n', maxLen)
                if (cut < maxLen / 3) cut = remaining.lastIndexOf(' ', maxLen)
                if (cut < maxLen / 3) cut = maxLen
                out.add(remaining.substring(0, cut).trim())
                remaining = remaining.substring(cut).trim()
            }
            if (remaining.isNotBlank()) out.add(remaining)
            return out
        }
    }
}

data class DiscordChannel(val id: String, val name: String, val guildId: String, val type: Int)
data class DiscordGuild(val id: String, val name: String)
data class DiscordIncomingMessage(val id: String, val channelId: String, val guildId: String, val authorId: String, val authorName: String, val content: String, val isBot: Boolean)

class DiscordApi(private val token: String, proxy: Proxy? = null, baseUrlOverride: String? = null) {
    private val client = HttpClients.proxiedClient(proxy, 20, 30)
    private val base = (baseUrlOverride ?: "https://discord.com/api/v10").removeSuffix("/")

    private suspend fun request(method: String, path: String, body: JsonObject? = null): JsonElement {
        val rb = Request.Builder().url(base + path)
            .header("Authorization", "Bot $token")
            .header("User-Agent", "DiscordBot (https://github.com/AETHER, 1.0)")
        if (method == "GET") rb.get() else rb.method(method, (body ?: buildJsonObject {}).toString().toRequestBody(JSON_MEDIA))
        val response = try {
            client.newCall(rb.build()).awaitResponse()
        } catch (e: Exception) {
            throw IllegalStateException("Discord network error: ${sanitizeSecretError(e, listOf(token))}")
        }
        response.use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val err = HttpClients.extractRateLimit(resp, text)
                throw ApiException(resp.code, sanitizeSecretError(err, listOf(token)), err.retryAfterMs)
            }
            return if (text.isBlank()) JsonNull else appJson.parseToJsonElement(text)
        }
    }

    suspend fun getCurrentUser(): Pair<String, String> {
        val r = request("GET", "/users/@me").jsonObject
        return r["id"]!!.jsonPrimitive.content to (r["username"]?.jsonPrimitive?.content ?: "bot")
    }

    suspend fun listGuilds(): List<DiscordGuild> =
        request("GET", "/users/@me/guilds?limit=100").jsonArray.map {
            val o = it.jsonObject
            DiscordGuild(o["id"]!!.jsonPrimitive.content, o["name"]?.jsonPrimitive?.content.orEmpty())
        }

    suspend fun listGuildChannels(guildId: String): List<DiscordChannel> =
        request("GET", "/guilds/$guildId/channels").jsonArray.mapNotNull {
            val o = it.jsonObject
            val type = o["type"]?.jsonPrimitive?.intOrNull ?: 0
            if (type != 0 && type != 5) return@mapNotNull null // text or announcement channels
            DiscordChannel(
                o["id"]!!.jsonPrimitive.content,
                o["name"]?.jsonPrimitive?.content.orEmpty(),
                o["guild_id"]?.jsonPrimitive?.content ?: guildId,
                type
            )
        }

    suspend fun sendMessage(channelId: String, text: String) {
        for (part in TelegramApi.splitText(text, 1900)) {
            request("POST", "/channels/$channelId/messages", buildJsonObject {
                put("content", part)
                putJsonObject("allowed_mentions") { put("parse", JsonArray(emptyList())) }
            })
        }
    }

    fun openGateway(listener: WebSocketListener): WebSocket =
        client.newWebSocket(
            Request.Builder().url("wss://gateway.discord.gg/?v=10&encoding=json").build(),
            listener
        )
}

class DiscordGateway(
    private val api: DiscordApi,
    private val token: String,
    private val scope: CoroutineScope,
    private val onMessage: suspend (DiscordIncomingMessage) -> Unit,
    private val onStatus: suspend (String, String?) -> Unit
) {
    @Volatile private var sequence: Long? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var heartbeatJob: Job? = null
    private var ws: WebSocket? = null

    fun start() {
        connect()
    }

    private fun connect() {
        heartbeatJob?.cancel()
        ws = api.openGateway(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                scope.launch { onStatus("CONNECTED", null) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val obj = runCatching { appJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                obj["s"]?.jsonPrimitive?.longOrNull?.let { sequence = it }
                when (obj["op"]?.jsonPrimitive?.intOrNull) {
                    10 -> {
                        val interval = obj["d"]!!.jsonObject["heartbeat_interval"]!!.jsonPrimitive.long
                        // Identify or Resume
                        val sid = sessionId
                        val payload = if (sid != null) {
                            buildJsonObject {
                                put("op", 6)
                                putJsonObject("d") {
                                    put("token", token)
                                    put("session_id", sid)
                                    put("seq", sequence ?: 0)
                                }
                            }
                        } else {
                            buildJsonObject {
                                put("op", 2)
                                putJsonObject("d") {
                                    put("token", token)
                                    put("intents", 1 + 4096 + 512 + 32768)
                                    putJsonObject("properties") {
                                        put("os", "android")
                                        put("browser", "aether-control-center")
                                        put("device", "aether-control-center")
                                    }
                                }
                            }
                        }
                        webSocket.send(payload.toString())
                        heartbeatJob?.cancel()
                        heartbeatJob = scope.launch {
                            delay(interval / 2)
                            while (isActive) {
                                val hb = buildJsonObject {
                                    put("op", 1)
                                    put("d", sequence?.let { JsonPrimitive(it) } ?: JsonNull)
                                }
                                if (!webSocket.send(hb.toString())) break
                                delay(interval)
                            }
                        }
                    }
                    0 -> {
                        when (obj["t"]?.jsonPrimitive?.content) {
                            "READY" -> {
                                sessionId = obj["d"]?.jsonObject?.get("session_id")?.jsonPrimitive?.content
                            }
                            "RESUMED" -> scope.launch { onStatus("CONNECTED", null) }
                            "MESSAGE_CREATE" -> {
                                val d = obj["d"]!!.jsonObject
                                val author = d["author"]?.jsonObject
                                val msg = DiscordIncomingMessage(
                                    id = d["id"]?.jsonPrimitive?.content.orEmpty(),
                                    channelId = d["channel_id"]?.jsonPrimitive?.content.orEmpty(),
                                    guildId = d["guild_id"]?.jsonPrimitive?.content.orEmpty(),
                                    authorId = author?.get("id")?.jsonPrimitive?.content.orEmpty(),
                                    authorName = author?.get("username")?.jsonPrimitive?.content.orEmpty(),
                                    content = d["content"]?.jsonPrimitive?.content.orEmpty(),
                                    isBot = author?.get("bot")?.jsonPrimitive?.booleanOrNull ?: false
                                )
                                if (msg.content.isNotBlank()) scope.launch { onMessage(msg) }
                            }
                        }
                    }
                    7 -> { // RECONNECT
                        sessionId = null
                        webSocket.close(1000, "Reconnect requested")
                    }
                    9 -> {
                        sessionId = null
                        webSocket.close(1000, "Invalid session")
                    }
                    11 -> Unit // Heartbeat ACK
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                heartbeatJob?.cancel()
                scope.launch {
                    val fatal = code in listOf(4004, 4010, 4011, 4012, 4013, 4014)
                    if (code == 4014) {
                        onStatus("ERROR", "Discord Gateway 4014: Message Content Intent disabled. Enable 'Message Content Intent' in Discord Developer Portal -> Bot.")
                    } else if (fatal) {
                        onStatus("ERROR", "Discord Gateway closed ($code): $reason")
                    } else {
                        onStatus("PAUSED", "Gateway disconnected ($code), reconnecting")
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                heartbeatJob?.cancel()
                scope.launch { onStatus("ERROR", sanitizeSecretError(t, listOf(token))) }
            }
        })
    }

    fun stop() {
        heartbeatJob?.cancel()
        ws?.close(1000, "Bot paused")
        ws = null
    }
}

@Serializable
data class YouTubeCredentials(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAtEpochMs: Long = 0L
)

data class YouTubeChannel(val id: String, val title: String)
data class YouTubeComment(val commentId: String, val videoId: String, val videoTitle: String, val author: String, val authorChannelId: String, val text: String, val likeCount: Int, val publishedAt: String)

class YouTubeApi(
    private var creds: YouTubeCredentials,
    private val clientId: String?,
    proxy: Proxy? = null,
    private val apiBaseUrl: String = "https://www.googleapis.com/youtube/v3",
    private val tokenUrl: String = "https://oauth2.googleapis.com/token",
    private val onCredentialsUpdated: suspend (YouTubeCredentials) -> Unit
) {
    private val client = HttpClients.proxiedClient(proxy, 20, 30)
    private val tokenClient = HttpClients.proxiedClient(proxy, 20, 30)
    private val refreshMutex = kotlinx.coroutines.sync.Mutex()

    private suspend fun validAccessToken(): String {
        if (creds.expiresAtEpochMs - 60_000 > System.currentTimeMillis() && creds.accessToken.isNotBlank()) return creds.accessToken
        val rt = creds.refreshToken ?: throw ApiException(401, "YouTube session expired and no refresh token is stored. Reconnect YouTube OAuth.")
        return refreshMutex.withLock { refreshTokenBlocking(rt) }
    }

    private suspend fun refreshTokenBlocking(rt: String): String {
        val cid = clientId ?: throw ApiException(401, "OAuth Client ID is missing for token refresh.")
        val form = FormBody.Builder()
            .add("client_id", cid)
            .add("grant_type", "refresh_token")
            .add("refresh_token", rt)
            .build()
        val req = Request.Builder().url(tokenUrl).post(form).build()
        val resp = tokenClient.newCall(req).awaitResponse()
        resp.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw HttpClients.extractRateLimit(it, text)
            val j = appJson.parseToJsonElement(text).jsonObject
            val token = j["access_token"]?.jsonPrimitive?.content ?: throw ApiException(401, "Token refresh returned no access_token")
            val expiresIn = j["expires_in"]?.jsonPrimitive?.longOrNull ?: 3500L
            val updated = creds.copy(accessToken = token, expiresAtEpochMs = System.currentTimeMillis() + expiresIn * 1000)
            creds = updated
            onCredentialsUpdated(updated)
            return token
        }
    }

    private suspend fun execute(method: String, url: String, body: JsonObject? = null): JsonElement {
        val access = validAccessToken()
        val rb = Request.Builder().url(url).header("Authorization", "Bearer $access")
        if (method == "GET") rb.get() else rb.method(method, (body ?: buildJsonObject {}).toString().toRequestBody(JSON_MEDIA))
        val resp = try {
            client.newCall(rb.build()).awaitResponse()
        } catch (e: Exception) {
            throw IllegalStateException("YouTube network error: ${sanitizeSecretError(e, listOf(creds.accessToken, creds.refreshToken.orEmpty()))}")
        }
        resp.use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw HttpClients.extractRateLimit(r, text)
            return if (text.isBlank()) JsonNull else appJson.parseToJsonElement(text)
        }
    }

    suspend fun listMyChannels(): List<YouTubeChannel> {
        val r = execute("GET", "$apiBaseUrl/channels?part=snippet&mine=true&maxResults=50")
        return r.jsonObject["items"]?.jsonArray.orEmpty().map {
            val o = it.jsonObject
            YouTubeChannel(o["id"]!!.jsonPrimitive.content, o["snippet"]?.jsonObject?.get("title")?.jsonPrimitive?.content.orEmpty())
        }
    }

    suspend fun listRecentComments(channelId: String? = null, maxResults: Int = 20): List<YouTubeComment> {
        val q = if (!channelId.isNullOrBlank()) "allThreadsRelatedToChannelId=$channelId" else {
            val channels = listMyChannels()
            val cid = channels.firstOrNull()?.id ?: throw IllegalStateException("No YouTube channels found for this account")
            "allThreadsRelatedToChannelId=$cid"
        }
        val r = execute("GET", "$apiBaseUrl/commentThreads?part=snippet&$q&maxResults=${maxResults.coerceIn(1, 50)}&order=time")
        val out = mutableListOf<YouTubeComment>()
        for (item in r.jsonObject["items"]?.jsonArray.orEmpty()) {
            val o = item.jsonObject
            val videoId = o["snippet"]?.jsonObject?.get("videoId")?.jsonPrimitive?.content.orEmpty()
            val top = o["snippet"]?.jsonObject?.get("topLevelComment")?.jsonObject ?: continue
            val sn = top["snippet"]?.jsonObject ?: continue
            out.add(
                YouTubeComment(
                    commentId = top["id"]!!.jsonPrimitive.content,
                    videoId = videoId,
                    videoTitle = "Video $videoId",
                    author = sn["authorDisplayName"]?.jsonPrimitive?.content.orEmpty(),
                    authorChannelId = sn["authorChannelId"]?.jsonObject?.get("value")?.jsonPrimitive?.content.orEmpty(),
                    text = sn["textDisplay"]?.jsonPrimitive?.content.orEmpty(),
                    likeCount = sn["likeCount"]?.jsonPrimitive?.intOrNull ?: 0,
                    publishedAt = sn["publishedAt"]?.jsonPrimitive?.content.orEmpty()
                )
            )
        }
        return out
    }

    suspend fun replyToComment(parentCommentId: String, text: String) {
        execute(
            "POST",
            "$apiBaseUrl/comments?part=snippet",
            buildJsonObject {
                putJsonObject("snippet") {
                    put("parentId", parentCommentId)
                    put("textOriginal", text.take(9000))
                }
            }
        )
    }

    companion object {
        const val REDIRECT_URI = "aether://oauth/youtube"
        const val SCOPE = "https://www.googleapis.com/auth/youtube.force-ssl"

        fun generateCodeVerifier(): String {
            val bytes = ByteArray(48).also { SecureRandom().nextBytes(it) }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        fun codeChallenge(verifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        fun buildAuthUrl(clientId: String, codeChallenge: String, state: String): String =
            "https://accounts.google.com/o/oauth2/v2/auth?" +
                "client_id=" + java.net.URLEncoder.encode(clientId, "UTF-8") +
                "&redirect_uri=" + java.net.URLEncoder.encode(REDIRECT_URI, "UTF-8") +
                "&response_type=code" +
                "&scope=" + java.net.URLEncoder.encode(SCOPE, "UTF-8") +
                "&code_challenge=$codeChallenge&code_challenge_method=S256" +
                "&access_type=offline&prompt=consent&state=" + java.net.URLEncoder.encode(state, "UTF-8")

        suspend fun exchangeCode(code: String, clientId: String, verifier: String, tokenUrlOverride: String = "https://oauth2.googleapis.com/token"): YouTubeCredentials {
            val client = HttpClients.defaultClient()
            val form = FormBody.Builder()
                .add("code", code)
                .add("client_id", clientId)
                .add("redirect_uri", REDIRECT_URI)
                .add("grant_type", "authorization_code")
                .add("code_verifier", verifier)
                .build()
            val resp = client.newCall(Request.Builder().url(tokenUrlOverride).post(form).build()).awaitResponse()
            return resp.use {
                val text = it.body?.string().orEmpty()
                if (!it.isSuccessful) throw HttpClients.extractRateLimit(it, text)
                val j = appJson.parseToJsonElement(text).jsonObject
                YouTubeCredentials(
                    accessToken = j["access_token"]!!.jsonPrimitive.content,
                    refreshToken = j["refresh_token"]?.jsonPrimitive?.content,
                    expiresAtEpochMs = System.currentTimeMillis() + (j["expires_in"]?.jsonPrimitive?.longOrNull ?: 3500L) * 1000
                )
            }
        }
    }
}

private fun <T> List<T>.orEmptyList() = this
