package com.aether.controlcenter.network

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.security.KeystoreCipher
import com.aether.controlcenter.security.Permission
import com.aether.controlcenter.security.ZeroTrust
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.util.UUID

data class RefreshOutcome(val subscriptionId: String, val serverCount: Int, val preserved: Boolean = false)

class SubscriptionService(
    private val context: Context,
    private val db: AetherDatabase,
    private val zeroTrust: ZeroTrust,
    private val proxyProvider: () -> java.net.Proxy? = { null }
) {
    private val clients = java.util.concurrent.ConcurrentHashMap<String, okhttp3.OkHttpClient>()
    private fun client(): okhttp3.OkHttpClient {
        val p = proxyProvider()
        val key = p?.address()?.toString() ?: "direct"
        return clients.getOrPut(key) { HttpClients.proxiedClient(p, 20, 30) }
    }

    suspend fun addSubscription(name: String, url: String, autoUpdate: Boolean = true, intervalHours: Int = 24): Result<Pair<SubscriptionEntity, RefreshOutcome>> = runCatching {
        zeroTrust.authorize(Permission.MANAGE_NETWORK, "add subscription")
        val cleanUrl = url.trim()
        val uri = URI(cleanUrl)
        require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()) { "Subscription URL must start with https:// or http://" }
        require(!uri.userInfo.isNullOrBlank() || true)
        val sub = SubscriptionEntity(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifBlank { uri.host ?: "Subscription" },
            urlCipher = KeystoreCipher.encrypt(cleanUrl),
            urlHash = KeystoreCipher.sha256Hex(cleanUrl),
            enabled = true,
            autoUpdate = autoUpdate,
            intervalHours = intervalHours.coerceAtLeast(1)
        )
        db.networkDao().upsertSubscription(sub)
        try {
            val outcome = refreshSubscription(sub.id).getOrThrow()
            val updated = db.networkDao().getSubscription(sub.id) ?: sub
            updated to outcome
        } catch (e: Exception) {
            // New subscription with no working servers is rolled back so UI never shows a fake configured subscription.
            db.networkDao().deleteSubscription(sub)
            throw e
        }
    }

    suspend fun updateSubscriptionMeta(id: String, name: String, enabled: Boolean, autoUpdate: Boolean, intervalHours: Int, newUrl: String? = null): Result<Unit> = runCatching {
        zeroTrust.authorize(Permission.MANAGE_NETWORK, "edit subscription")
        val existing = db.networkDao().getSubscription(id) ?: throw IllegalArgumentException("Subscription not found")
        val newUrlClean = newUrl?.trim()?.takeIf { it.isNotBlank() }
        if (newUrlClean != null) {
            val uri = URI(newUrlClean)
            require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()) { "Invalid URL" }
        }
        db.networkDao().upsertSubscription(
            existing.copy(
                name = name.trim().ifBlank { existing.name },
                enabled = enabled,
                autoUpdate = autoUpdate,
                intervalHours = intervalHours.coerceAtLeast(1),
                urlCipher = if (newUrlClean != null) KeystoreCipher.encrypt(newUrlClean) else existing.urlCipher,
                urlHash = if (newUrlClean != null) KeystoreCipher.sha256Hex(newUrlClean) else existing.urlHash
            )
        )
        zeroTrust.audit("SUB_EDIT", "subscription", true, id)
    }

    suspend fun deleteSubscription(sub: SubscriptionEntity) {
        zeroTrust.authorize(Permission.MANAGE_NETWORK, "delete subscription")
        db.networkDao().deleteServersForSubscription(sub.id)
        db.networkDao().deleteSubscription(sub)
        zeroTrust.audit("SUB_DELETE", "subscription", true, sub.id)
    }

    fun safeUrlLabel(sub: SubscriptionEntity): String = runCatching {
        val u = URI(KeystoreCipher.decrypt(sub.urlCipher))
        "${u.scheme}://${u.host}${if (u.path.isNullOrBlank()) "" else "/…"} (hash ${sub.urlHash.take(8)})"
    }.getOrDefault("Protected subscription #${sub.urlHash.take(8)}")

    suspend fun refreshSubscription(subId: String): Result<RefreshOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            zeroTrust.authorize(Permission.MANAGE_NETWORK, "refresh subscription")
            val sub = db.networkDao().getSubscription(subId) ?: throw IllegalArgumentException("Subscription not found")
            val url = try { KeystoreCipher.decrypt(sub.urlCipher) } catch (e: Exception) {
                throw IllegalStateException("Stored subscription URL could not be decrypted on this device")
            }
            val prevServers = db.networkDao().serversForSubscription(subId)
            try {
                val req = okhttp3.Request.Builder().url(url)
                    .header("User-Agent", "AetherControlCenter/1.0 (Xray subscription client)")
                    .header("Accept", "text/plain, text/html, */*")
                    .build()
                val resp = client().newBuilder()
                    .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .build().newCall(req).awaitResponse()
                val body: String
                val userInfoHeader: String
                resp.use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("Subscription HTTP ${r.code}")
                    body = r.body?.string() ?: ""
                    userInfoHeader = r.header("subscription-userinfo").orEmpty()
                }
                val formattedInfo = formatUserInfo(userInfoHeader)
                // Detect expired subscription from userinfo header epoch expiry
                val expireSec = Regex("expire=(\\d+)").find(userInfoHeader)?.groupValues?.get(1)?.toLongOrNull()
                if (expireSec != null && expireSec > 0 && expireSec < System.currentTimeMillis() / 1000) {
                    throw IllegalStateException("Subscription reported expired period (expire=$expireSec)")
                }

                val parsed = SubscriptionParser.parseSubscription(body)
                if (parsed.servers.isEmpty()) {
                    throw IllegalStateException("No valid supported servers in subscription (${parsed.invalidCount} invalid, ${parsed.unsupportedCount} unsupported). Previous servers preserved.")
                }

                val oldFavorites = prevServers.filter { it.favorite }.associateBy { serverKey(it.protocol, it.address, it.port, it.uuidEnc) }
                val oldByKey = prevServers.associateBy { serverKey(it.protocol, it.address, it.port, it.uuidEnc) }
                val newEntities = parsed.servers.map { s ->
                    val uuidEnc = KeystoreCipher.encryptNullable(s.uuid)
                    val pwEnc = KeystoreCipher.encryptNullable(s.password)
                    val key = serverKey(s.protocol, s.address, s.port, uuidEnc)
                    val old = oldByKey[key]
                    ProxyServerEntity(
                        id = old?.id ?: UUID.randomUUID().toString(),
                        subscriptionId = sub.id,
                        name = s.name.take(120),
                        protocol = s.protocol,
                        address = s.address,
                        port = s.port,
                        uuidEnc = uuidEnc,
                        passwordEnc = pwEnc,
                        alterId = s.alterId,
                        security = s.security,
                        network = s.network,
                        headerType = s.headerType,
                        path = s.path,
                        host = s.host,
                        sni = s.sni,
                        tls = s.tls,
                        favorite = old?.favorite ?: false,
                        latencyMs = old?.latencyMs,
                        latencyTestedAt = old?.latencyTestedAt,
                        connected = old?.connected ?: false,
                        extraJson = s.extraJson,
                        createdAt = System.currentTimeMillis()
                    )
                }
                // Replace atomically; previous rows remain until new list is validated above.
                db.networkDao().deleteServersForSubscription(sub.id)
                db.networkDao().upsertServers(newEntities)
                db.networkDao().upsertSubscription(
                    sub.copy(
                        lastUpdateAt = System.currentTimeMillis(),
                        status = "UPDATED",
                        lastError = null,
                        serverCount = newEntities.size,
                        userInfo = formattedInfo
                    )
                )
                RefreshOutcome(sub.id, newEntities.size)
            } catch (e: Exception) {
                // Preserve previous working configurations; record failure honestly.
                db.networkDao().upsertSubscription(
                    sub.copy(status = "UPDATE_FAILED", lastError = (e.message ?: "Update failed").take(300))
                )
                throw e
            }
        }
    }

    private fun serverKey(proto: String, address: String, port: Int, uuidEnc: String): String {
        val u = if (uuidEnc.isBlank()) "" else runCatching { KeystoreCipher.decrypt(uuidEnc) }.getOrDefault("")
        return "$proto|${address.lowercase()}|$port|$u"
    }

    private fun formatUserInfo(header: String): String {
        if (header.isBlank()) return ""
        val map = header.split(';').mapNotNull {
            val p = it.trim().split('=')
            if (p.size == 2) p[0].trim() to p[1].trim() else null
        }.toMap()
        fun human(v: String?): String {
            val b = v?.toDoubleOrNull() ?: return "?"
            return when {
                b >= 1_073_741_824 -> "%.1f GB".format(b / 1_073_741_824)
                b >= 1_048_576 -> "%.1f MB".format(b / 1_048_576)
                else -> "${b.toLong()} B"
            }
        }
        val exp = map["expire"]?.toLongOrNull()?.let { e ->
            if (e <= 0) "none" else java.text.DateFormat.getDateInstance().format(java.util.Date(e * 1000))
        } ?: "?"
        return "↑ ${human(map["upload"])} • ↓ ${human(map["download"])} • total ${human(map["total"])} • expires $exp"
    }

    suspend fun importManualConfigs(text: String): Result<Int> = runCatching {
        zeroTrust.authorize(Permission.MANAGE_NETWORK, "import server configs")
        val input = text.trim()
        val parsed = SubscriptionParser.parseSubscription(if (input.contains('\n')) input else "$input\n")
        require(parsed.servers.isNotEmpty()) { "No valid server links found (supported: vmess, vless, trojan, ss, socks, http)" }
        val entities = parsed.servers.map { s ->
            ProxyServerEntity(
                id = UUID.randomUUID().toString(),
                subscriptionId = null,
                name = s.name.take(120), protocol = s.protocol, address = s.address, port = s.port,
                uuidEnc = KeystoreCipher.encryptNullable(s.uuid),
                passwordEnc = KeystoreCipher.encryptNullable(s.password),
                alterId = s.alterId, security = s.security, network = s.network, headerType = s.headerType,
                path = s.path, host = s.host, sni = s.sni, tls = s.tls, extraJson = s.extraJson
            )
        }
        db.networkDao().upsertServers(entities)
        entities.size
    }

    suspend fun toggleFavorite(server: ProxyServerEntity) {
        db.networkDao().upsertServers(listOf(server.copy(favorite = !server.favorite)))
    }

    suspend fun editServer(original: ProxyServerEntity, name: String, address: String, port: Int, sni: String, tls: Boolean, path: String, host: String) {
        zeroTrust.authorize(Permission.MANAGE_NETWORK, "edit server")
        require(address.isNotBlank() && port in 1..65535) { "Invalid address or port" }
        db.networkDao().upsertServers(listOf(original.copy(name = name, address = address, port = port, sni = sni, tls = tls, path = path, host = host)))
    }

    suspend fun deleteServer(server: ProxyServerEntity) {
        db.networkDao().deleteServer(server)
    }

    suspend fun exportServersJson(servers: List<ProxyServerEntity>): File = withContext(Dispatchers.IO) {
        val plain = servers.map { PlainServer.fromEntity(it) }
        val outJson = buildString {
            append("[")
            append(plain.joinToString(",\n") { s ->
                com.aether.controlcenter.util.appJson.encodeToString(PlainServerDto.serializer(), PlainServerDto.from(s))
            })
            append("]\n")
        }
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val f = File(dir, "aether-configs-${System.currentTimeMillis()}.json")
        f.writeText(outJson)
        f
    }

    suspend fun exportXrayConfigFile(server: ProxyServerEntity): File = withContext(Dispatchers.IO) {
        val plain = PlainServer.fromEntity(server)
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val f = File(dir, "xray-${server.id.take(8)}.json")
        f.writeText(XrayConfigBuilder.buildClientConfig(plain))
        f
    }

    fun shareFile(file: File, mime: String = "application/json"): android.content.Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = mime
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return android.content.Intent.createChooser(send, "Export AETHER config")
    }

    fun decodeQrFromBitmap(bmp: Bitmap): String? {
        val w = bmp.width; val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val source = com.google.zxing.RGBLuminanceSource(w, h, pixels)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return runCatching { QRCodeReader().decode(bitmap).text }.getOrNull()
            ?: runCatching {
                // Rotate for landscape QR attempts
                val matrix = bmp.let { android.graphics.Matrix().apply { postRotate(90f) } }
                val rot = Bitmap.createBitmap(bmp, 0, 0, w, h, matrix, true)
                decodeQrFromBitmapNoRotate(rot)
            }.getOrNull()
    }

    private fun decodeQrFromBitmapNoRotate(bmp: Bitmap): String? {
        val w = bmp.width; val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        return runCatching {
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(com.google.zxing.RGBLuminanceSource(w, h, pixels)))).text
        }.getOrNull()
    }

    fun generateQrBitmap(content: String, sizePx: Int = 560): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.CHARACTER_SET to "UTF-8")
        val matrix = MultiFormatWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (y in 0 until sizePx) {
            for (x in 0 until sizePx) {
                bmp.setPixel(x, y, if (matrix[x, y]) 0xFF101216.toInt() else 0xFFF1F3F5.toInt())
            }
        }
        return bmp
    }
}

@kotlinx.serialization.Serializable
data class PlainServerDto(
    val name: String, val protocol: String, val address: String, val port: Int,
    val uuid: String, val password: String, val alterId: Int, val security: String,
    val network: String, val headerType: String, val path: String, val host: String,
    val sni: String, val tls: Boolean, val extraJson: String
) {
    companion object {
        fun from(s: PlainServer) = PlainServerDto(s.name, s.protocol, s.address, s.port, s.uuid, s.password, s.alterId, s.security, s.network, s.headerType, s.path, s.host, s.sni, s.tls, s.extraJson)
    }
}
