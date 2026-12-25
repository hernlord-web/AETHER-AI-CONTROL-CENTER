package com.aether.controlcenter.bot

import com.aether.controlcenter.util.ApiException
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import com.aether.controlcenter.util.appJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Proxy
import java.net.URLEncoder
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Serializable
data class TwitterCredentials(
    val bearerToken: String = "",
    val consumerKey: String = "",
    val consumerSecret: String = "",
    val accessToken: String = "",
    val accessTokenSecret: String = "",
    val oauth2AccessToken: String = ""
) {
    val hasOAuth1: Boolean get() = consumerKey.isNotBlank() && consumerSecret.isNotBlank() && accessToken.isNotBlank() && accessTokenSecret.isNotBlank()
    val hasBearer: Boolean get() = bearerToken.isNotBlank()
}

data class TwitterUser(val id: String, val username: String, val name: String = "")
data class TwitterPost(val id: String, val authorId: String, val text: String, val conversationId: String = "", val authorUsername: String = "", val createdAt: String = "")

/**
 * X/Twitter API v2 client supporting OAuth 1.0a user-context signing (posting, mentions) and Bearer/OAuth2 tokens.
 */
class TwitterApi(
    private val creds: TwitterCredentials,
    proxy: Proxy? = null,
    private val baseUrl: String = "https://api.x.com"
) {
    private val client = HttpClients.proxiedClient(proxy, 15, 30)
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private suspend fun execute(method: String, path: String, query: Map<String, String> = emptyMap(), body: JsonObject? = null): JsonObject {
        val urlBuilder = StringBuilder(baseUrl.removeSuffix("/")).append(path)
        if (query.isNotEmpty()) {
            urlBuilder.append("?").append(query.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" })
        }
        val rb = Request.Builder().url(urlBuilder.toString()).header("User-Agent", "AETHER-AI/1.0")
        when (method) {
            "GET" -> rb.get()
            else -> rb.method(method, (body ?: buildJsonObject {}).toString().toRequestBody(jsonMedia)).header("Content-Type", "application/json")
        }
        when {
            creds.oauth2AccessToken.isNotBlank() -> rb.header("Authorization", "Bearer ${creds.oauth2AccessToken}")
            creds.hasOAuth1 && (method != "GET" || !creds.bearerToken.isNotBlank()) -> rb.header("Authorization", oauth1Header(method, baseUrl.removeSuffix("/") + path, query))
            creds.bearerToken.isNotBlank() -> rb.header("Authorization", "Bearer ${creds.bearerToken}")
            creds.hasOAuth1 -> rb.header("Authorization", oauth1Header(method, baseUrl.removeSuffix("/") + path, query))
            else -> throw IllegalArgumentException("No Twitter/X credentials provided. Enter Bearer Token or OAuth 1.0a keys.")
        }
        val resp = client.newCall(rb.build()).awaitResponse()
        resp.use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val detail = runCatching {
                    val o = appJson.parseToJsonElement(text).jsonObject
                    o["detail"]?.jsonPrimitive?.content ?: o["title"]?.jsonPrimitive?.content ?: o["error"]?.jsonPrimitive?.content ?: text.take(200)
                }.getOrDefault(text.take(200))
                throw ApiException(r.code, sanitizeSecretError(IllegalStateException("X API HTTP ${r.code}: $detail"), listOf(creds.bearerToken, creds.accessToken)))
            }
            return if (text.isBlank()) buildJsonObject {} else appJson.parseToJsonElement(text).jsonObject
        }
    }

    suspend fun getMe(): TwitterUser {
        val r = execute("GET", "/2/users/me", mapOf("user.fields" to "id,username,name"))
        val d = r["data"]?.jsonObject ?: throw IllegalStateException("X API did not return user data (app-only Bearer tokens cannot call /2/users/me; use OAuth1 keys or OAuth2 user token)")
        return TwitterUser(d["id"]!!.jsonPrimitive.content, d["username"]?.jsonPrimitive?.content.orEmpty(), d["name"]?.jsonPrimitive?.content.orEmpty())
    }

    suspend fun postTweet(text: String, replyToTweetId: String? = null): List<String> {
        require(text.isNotBlank()) { "Tweet text cannot be empty" }
        val parts = splitForTweets(text, 275)
        val ids = mutableListOf<String>()
        var lastId = replyToTweetId
        for (part in parts) {
            val b = buildJsonObject {
                put("text", part)
                if (!lastId.isNullOrBlank()) {
                    putJsonObject("reply") { put("in_reply_to_tweet_id", lastId!!) }
                }
            }
            val r = execute("POST", "/2/tweets", emptyMap(), b)
            val id = r["data"]?.jsonObject?.get("id")?.jsonPrimitive?.content ?: throw IllegalStateException("Tweet response had no id: ${r.toString().take(200)}")
            ids.add(id)
            lastId = id
        }
        return ids
    }

    suspend fun listMentions(userId: String, sinceId: String? = null, maxResults: Int = 20): List<TwitterPost> {
        val q = mutableMapOf("max_results" to maxResults.coerceIn(5, 100).toString(), "tweet.fields" to "author_id,conversation_id,created_at", "expansions" to "author_id", "user.fields" to "username")
        if (!sinceId.isNullOrBlank()) q["since_id"] = sinceId
        val r = execute("GET", "/2/users/$userId/mentions", q)
        return parsePosts(r)
    }

    suspend fun searchRecent(query: String, maxResults: Int = 20): List<TwitterPost> {
        require(query.isNotBlank()) { "Query cannot be blank" }
        val q = mapOf("query" to query, "max_results" to maxResults.coerceIn(10, 100).toString(), "tweet.fields" to "author_id,conversation_id,created_at", "expansions" to "author_id", "user.fields" to "username")
        val r = execute("GET", "/2/tweets/search/recent", q)
        return parsePosts(r)
    }

    suspend fun getUsersByUsername(username: String): TwitterUser? {
        val clean = username.trim().removePrefix("@")
        val r = execute("GET", "/2/users/by/username/$clean")
        val d = r["data"]?.jsonObject ?: return null
        return TwitterUser(d["id"]!!.jsonPrimitive.content, d["username"]?.jsonPrimitive?.content.orEmpty(), d["name"]?.jsonPrimitive?.content.orEmpty())
    }

    suspend fun getUserPosts(userId: String, maxResults: Int = 15): List<TwitterPost> {
        val q = mapOf("max_results" to maxResults.coerceIn(5, 100).toString(), "tweet.fields" to "author_id,conversation_id,created_at", "exclude" to "retweets,replies")
        val r = execute("GET", "/2/users/$userId/tweets", q)
        return parsePosts(r)
    }

    private fun parsePosts(r: JsonObject): List<TwitterPost> {
        val users = mutableMapOf<String, String>()
        r["includes"]?.jsonObject?.get("users")?.jsonArray?.forEach {
            val u = it.jsonObject
            users[u["id"]?.jsonPrimitive?.content.orEmpty()] = u["username"]?.jsonPrimitive?.content.orEmpty()
        }
        return r["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el.jsonObject
            val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val authorId = o["author_id"]?.jsonPrimitive?.content.orEmpty()
            TwitterPost(
                id = id,
                authorId = authorId,
                text = o["text"]?.jsonPrimitive?.content.orEmpty(),
                conversationId = o["conversation_id"]?.jsonPrimitive?.content.orEmpty(),
                authorUsername = users[authorId].orEmpty(),
                createdAt = o["created_at"]?.jsonPrimitive?.content.orEmpty()
            )
        }
    }

    private fun oauth1Header(method: String, baseUrlStr: String, query: Map<String, String>): String {
        val nonce = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val ts = (System.currentTimeMillis() / 1000).toString()
        val oauthParams = linkedMapOf(
            "oauth_consumer_key" to creds.consumerKey,
            "oauth_nonce" to nonce,
            "oauth_signature_method" to "HMAC-SHA1",
            "oauth_timestamp" to ts,
            "oauth_token" to creds.accessToken,
            "oauth_version" to "1.0"
        )
        val allParams = (query.entries.map { it.key to it.value } + oauthParams.entries.map { it.key to it.value })
            .sortedWith(compareBy({ enc(it.first) }, { enc(it.second) }))
        val paramStr = allParams.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }
        val baseString = listOf(method.uppercase(), enc(baseUrlStr), enc(paramStr)).joinToString("&")
        val signingKey = "${enc(creds.consumerSecret)}&${enc(creds.accessTokenSecret)}"
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(signingKey.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        val sig = java.util.Base64.getEncoder().encodeToString(mac.doFinal(baseString.toByteArray(Charsets.UTF_8))).replace("\r", "").replace("\n", "")
        oauthParams["oauth_signature"] = sig
        return "OAuth " + oauthParams.entries.joinToString(", ") { "${enc(it.key)}=\"${enc(it.value)}\"" }
    }

    companion object {
        fun splitForTweets(text: String, maxLen: Int = 275): List<String> {
            val clean = text.trim()
            if (clean.length <= maxLen) return listOf(clean)
            val out = mutableListOf<String>()
            var rem = clean
            while (rem.length > maxLen) {
                var cut = rem.lastIndexOf('\n', maxLen)
                if (cut < maxLen / 3) cut = rem.lastIndexOf(' ', maxLen)
                if (cut < maxLen / 3) cut = maxLen
                out.add(rem.substring(0, cut).trim())
                rem = rem.substring(cut).trim()
            }
            if (rem.isNotBlank()) out.add(rem)
            return out
        }

        fun enc(s: String): String {
            return java.net.URLEncoder.encode(s, "UTF-8")
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~")
        }
    }
}
