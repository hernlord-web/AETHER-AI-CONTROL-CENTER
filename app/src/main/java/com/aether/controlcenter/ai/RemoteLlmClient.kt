package com.aether.controlcenter.ai

import com.aether.controlcenter.security.KeystoreCipher
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Proxy
import java.util.concurrent.TimeUnit

data class ChatMessage(val role: String, val content: String)

/**
 * OpenAI-compatible (/v1/chat/completions) and Ollama native (/api/chat) client with streaming support.
 * Works with OpenRouter free models, Groq free tier, Gemini OpenAI endpoint, Ollama LAN, and custom APIs.
 */
class RemoteLlmClient(private val proxyProvider: () -> Proxy? = { null }) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun client(isOllama: Boolean) =
        HttpClients.proxiedClient(proxyProvider(), 25, if (isOllama) 180 else 120)

    private fun normalizeBase(profileBase: String, provider: String): String {
        val b = profileBase.trim().removeSuffix("/")
        require(b.startsWith("http://") || b.startsWith("https://")) { "API Base URL must start with http:// or https://" }
        return b
    }

    private fun apiKey(profile: ApiProfileEntityLike): String =
        if (profile.apiKeyCipher.isBlank()) "" else runCatching { KeystoreCipher.decrypt(profile.apiKeyCipher) }.getOrDefault("")

    suspend fun complete(
        profileBase: String,
        provider: String,
        model: String,
        apiKeyPlain: String,
        messages: List<ChatMessage>,
        maxTokens: Int = 1024,
        temperature: Float = 0.7f,
        onToken: suspend (String) -> Unit = {}
    ): String = withContext(Dispatchers.IO) {
        val base = normalizeBase(profileBase, provider)
        val isOllamaNative = provider.equals("OLLAMA", ignoreCase = true) || base.endsWith("/api")
        val url = when {
            isOllamaNative && base.endsWith("/api/chat") -> base
            isOllamaNative -> "$base/api/chat"
            base.endsWith("/chat/completions") -> base
            else -> "$base/chat/completions"
        }
        val cb = HttpClients.proxiedClient(proxyProvider(), 25, if (isOllamaNative) 180 else 120)
        val reqBody = if (isOllamaNative) buildJsonObject {
            put("model", model)
            put("stream", true)
            put("options", buildJsonObject {
                put("temperature", temperature.coerceIn(0f, 2f))
                put("num_predict", maxTokens)
            })
            putJsonArray("messages") {
                messages.forEach { m -> addJsonObject { put("role", m.role); put("content", m.content) } }
            }
        } else buildJsonObject {
            put("model", model)
            put("stream", true)
            put("max_tokens", maxTokens)
            put("temperature", temperature.coerceIn(0f, 2f))
            putJsonArray("messages") {
                messages.forEach { m -> addJsonObject { put("role", m.role); put("content", m.content) } }
            }
        }
        val rb = Request.Builder().url(url)
            .post(reqBody.toString().toRequestBody(jsonMedia))
            .header("Accept", if (isOllamaNative) "application/x-ndjson" else "text/event-stream")
        if (apiKeyPlain.isNotBlank()) rb.header("Authorization", "Bearer $apiKeyPlain")

        val resp = cb.newCall(rb.build()).execute()
        resp.use { r ->
            if (!r.isSuccessful) {
                val errBody = r.body?.string().orEmpty().take(500)
                throw IllegalStateException("API HTTP ${r.code}: ${errBody}")
            }
            val src = r.body?.source() ?: throw IllegalStateException("Empty API response stream")
            val full = StringBuilder()
            var line: String?
            while (src.readUtf8Line().also { line = it } != null) {
                val l = line!!.trim()
                if (l.isEmpty()) continue
                val payload = if (l.startsWith("data:")) l.removePrefix("data:").trim() else l
                if (payload == "[DONE]") break
                val el = runCatching { appJson.parseToJsonElement(payload) }.getOrNull() ?: continue
                val obj = el.jsonObject ?: continue
                val piece = if (isOllamaNative) {
                    obj["message"]?.jsonObject?.get("content")?.jsonPrimitive?.content.orEmpty()
                } else {
                    val choice = obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    choice?.get("delta")?.jsonObject?.get("content")?.jsonPrimitive?.content
                        ?: choice?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.content
                        ?: obj["response"]?.jsonPrimitive?.content.orEmpty()
                }
                if (piece.isNotEmpty()) {
                    full.append(piece)
                    onToken(piece)
                }
                // Non-stream fallback if server ignores stream=true and returns a single JSON object
                val done = if (isOllamaNative) obj["done"]?.jsonPrimitive?.booleanOrNull == true else obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("finish_reason")?.jsonPrimitive?.contentOrNull != null
                if (done && full.isNotEmpty()) {
                    // Ollama may still flush trailing summary line; keep reading only until done.
                    if (isOllamaNative) break
                }
            }
            full.toString().trim().ifBlank { throw IllegalStateException("API returned an empty completion") }
        }
    }

    suspend fun testProfile(profileBase: String, provider: String, model: String, apiKeyPlain: String): Pair<Long, String> {
        val t0 = System.currentTimeMillis()
        val out = complete(
            profileBase, provider, model, apiKeyPlain,
            listOf(ChatMessage("user", "Reply with exactly: OK")),
            maxTokens = 16, temperature = 0.0f
        )
        return (System.currentTimeMillis() - t0) to out.take(80)
    }
}

interface ApiProfileEntityLike {
    val apiKeyCipher: String
}
