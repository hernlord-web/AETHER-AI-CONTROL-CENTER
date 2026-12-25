package com.aether.controlcenter.util

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.*
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

val appJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
    explicitNulls = false
}

class ApiException(
    val httpCode: Int,
    message: String,
    val retryAfterMs: Long? = null
) : IOException(message)

object HttpClients {
    fun baseBuilder(connectTimeoutSec: Long = 20, readTimeoutSec: Long = 30): OkHttpClient.Builder =
        OkHttpClient.Builder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)

    fun proxiedBuilder(proxy: Proxy?, connectTimeoutSec: Long = 20, readTimeoutSec: Long = 30): OkHttpClient.Builder =
        baseBuilder(connectTimeoutSec, readTimeoutSec).apply {
            if (proxy != null) proxy(proxy)
        }

    fun proxiedClient(proxy: Proxy?, connectTimeoutSec: Long = 20, readTimeoutSec: Long = 30): OkHttpClient =
        proxiedBuilder(proxy, connectTimeoutSec, readTimeoutSec).build()

    fun defaultClient(proxy: Proxy? = null): OkHttpClient = proxiedBuilder(proxy).build()

    suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) cont.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                if (!cont.isActive) response.close() else cont.resume(response)
            }
        })
    }

    fun extractRateLimit(response: Response, body: String): ApiException {
        val code = response.code
        val retryAfterHeader = response.header("Retry-After")?.toDoubleOrNull()
        val retryAfterJson = runCatching {
            appJson.parseToJsonElement(body).jsonObject["retry_after"]?.jsonPrimitive?.content?.toDoubleOrNull()
        }.getOrNull()
        val retrySec = retryAfterJson ?: retryAfterHeader
        val desc = runCatching {
            appJson.parseToJsonElement(body).jsonObject["description"]?.jsonPrimitive?.content
                ?: appJson.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.content
        }.getOrNull()
        val msg = when {
            code == 401 -> "Invalid or revoked API credentials (HTTP 401)"
            code == 403 -> "Permission denied or quota exceeded (HTTP 403): ${desc ?: "check platform permissions/quota"}"
            code == 429 -> "Rate limited by platform (HTTP 429). Retry after ${retrySec ?: 5}s"
            code in 500..599 -> "Platform server error (HTTP $code). Try again shortly"
            else -> "API request failed (HTTP $code): ${desc ?: "unrecognized response"}"
        }
        return ApiException(code, msg, retrySec?.let { (it * 1000).toLong() })
    }
}
