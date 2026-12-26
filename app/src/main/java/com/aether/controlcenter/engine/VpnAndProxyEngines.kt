package com.aether.controlcenter.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.aether.controlcenter.network.*
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.Locale

/** Dedicated engine classes: one focused responsibility per class. */

class AetherCoreEngine(private val multi: MultiEngineManager) {
    val state get() = multi.states
    suspend fun startProxy(opts: EngineOptions = EngineOptions()): Result<EngineUiState> = multi.start(EngineId.AETHER, opts)
    suspend fun startSystemVpn(opts: EngineOptions = EngineOptions()): Result<EngineUiState> = multi.startWithSystemVpn(EngineId.AETHER, opts)
    suspend fun stop(): Result<Unit> = multi.stopSystemVpn(EngineId.AETHER)
}

class ShardPoolEngine(private val multi: MultiEngineManager) {
    val state get() = multi.states
    suspend fun startProxy(opts: EngineOptions = EngineOptions()): Result<EngineUiState> = multi.start(EngineId.SHARD, opts)
    suspend fun startSystemVpn(opts: EngineOptions = EngineOptions()): Result<EngineUiState> = multi.startWithSystemVpn(EngineId.SHARD, opts)
    suspend fun stop(): Result<Unit> = multi.stopSystemVpn(EngineId.SHARD)
}

class PsiphonTunnelEngine(private val multi: MultiEngineManager) {
    val state get() = multi.states
    suspend fun startProxy(opts: EngineOptions = EngineOptions()): Result<EngineUiState> = multi.start(EngineId.PSIPHON, opts)
    suspend fun startSystemVpn(opts: EngineOptions = EngineOptions()): Result<EngineUiState> = multi.startWithSystemVpn(EngineId.PSIPHON, opts)
    suspend fun stop(): Result<Unit> = multi.stopSystemVpn(EngineId.PSIPHON)
}

class LanternTunnelEngine(private val multi: MultiEngineManager) {
    val state get() = multi.states
    suspend fun startProxy(opts: EngineOptions = EngineOptions()): Result<EngineUiState> = multi.start(EngineId.LANTERN, opts)
    suspend fun startSystemVpn(opts: EngineOptions = EngineOptions()): Result<EngineUiState> = multi.startWithSystemVpn(EngineId.LANTERN, opts)
    suspend fun stop(): Result<Unit> = multi.stopSystemVpn(EngineId.LANTERN)
}

class TorNetworkEngine(private val multi: MultiEngineManager) {
    val state get() = multi.states
    suspend fun startProxy(opts: EngineOptions = EngineOptions()) = multi.start(EngineId.TOR, opts)
    suspend fun startSystemVpn(opts: EngineOptions = EngineOptions()) = multi.startWithSystemVpn(EngineId.TOR, opts)
    suspend fun stop() = multi.stopSystemVpn(EngineId.TOR)
}

class SingBoxMultiEngine(private val multi: MultiEngineManager) {
    val state get() = multi.states
    suspend fun startProxy(opts: EngineOptions = EngineOptions()) = multi.start(EngineId.SINGBOX, opts)
    suspend fun startSystemVpn(opts: EngineOptions = EngineOptions()) = multi.startWithSystemVpn(EngineId.SINGBOX, opts)
    suspend fun stop() = multi.stopSystemVpn(EngineId.SINGBOX)
}

class AnyTlsTunnelEngine(private val multi: MultiEngineManager) {
    val state get() = multi.states
    suspend fun startProxy(opts: EngineOptions = EngineOptions()) = multi.start(EngineId.ANYTLS, opts)
    suspend fun startSystemVpn(opts: EngineOptions = EngineOptions()) = multi.startWithSystemVpn(EngineId.ANYTLS, opts)
    suspend fun stop() = multi.stopSystemVpn(EngineId.ANYTLS)
}

class PnifoxCoreEngine(private val multi: MultiEngineManager) {
    val state get() = multi.states
    suspend fun startProxy(opts: EngineOptions = EngineOptions()) = multi.start(EngineId.PNIFOX_CORE, opts)
    suspend fun startSystemVpn(opts: EngineOptions = EngineOptions()) = multi.startWithSystemVpn(EngineId.PNIFOX_CORE, opts)
    suspend fun stop() = multi.stopSystemVpn(EngineId.PNIFOX_CORE)
}

class OperaVpnEngine(private val multi: MultiEngineManager) {
    val state get() = multi.states
    suspend fun startProxy(opts: EngineOptions = EngineOptions()) = multi.start(EngineId.OPERA_VPN, opts)
    suspend fun startSystemVpn(opts: EngineOptions = EngineOptions()) = multi.startWithSystemVpn(EngineId.OPERA_VPN, opts)
    suspend fun stop() = multi.stopSystemVpn(EngineId.OPERA_VPN)
}

class SystemVpnTunEngine(private val multi: MultiEngineManager) {
    val vpnState get() = AetherVpnService.state
    suspend fun stopAll() { multi.stopAll() }
}

class ProxyLinkParseEngine {
    fun parse(raw: String): ParsedInsideProxy = InsideProxyParser.parse(raw)
    fun isValid(raw: String): Boolean = runCatching { InsideProxyParser.parse(raw) }.isSuccess
}

class TelegramProxyLinkEngine {
    fun deepLink(raw: String): String = InsideProxyParser.parse(raw).telegramDeepLink()
    fun shareText(raw: String): String = InsideProxyParser.parse(raw).telegramDeepLink()
}

class TelegramAppBridgeEngine(private val context: Context) {
    fun open(raw: String): Result<String> = runCatching {
        val uri = Uri.parse(TelegramProxyLinkEngine().deepLink(raw))
        val packages = listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram")
        val intents = mutableListOf<Intent>()
        for (pkg in packages) {
            val i = Intent(Intent.ACTION_VIEW, uri).setPackage(pkg)
            if (context.packageManager.resolveActivity(i, 0) != null) intents.add(i)
        }
        intents.add(Intent(Intent.ACTION_VIEW, uri))
        for (i in intents) {
            runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return@runCatching }
        }
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), "Open proxy in Telegram").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        "Opened Telegram proxy confirmation dialog"
    }
}

class ProxyHealthCheckEngine {
    suspend fun verify(proxy: Proxy?): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = HttpClients.proxiedClient(proxy, 8, 10)
            val t0 = System.currentTimeMillis()
            val resp = client.newCall(okhttp3.Request.Builder().url("https://cloudflare.com/cdn-cgi/trace").build()).awaitResponse()
            resp.use {
                if (!it.isSuccessful) throw IllegalStateException("HTTP ${it.code}")
                val body = it.body?.string().orEmpty()
                val ip = body.lineSequence().firstOrNull { l -> l.startsWith("ip=") }?.substringAfter("=") ?: "?"
                val loc = body.lineSequence().firstOrNull { l -> l.startsWith("loc=") }?.substringAfter("=") ?: "?"
                "OK • ${System.currentTimeMillis() - t0}ms • exit $ip ($loc)"
            }
        }
    }
}

class LoopbackBridgeEngine(private val proxyEngine: ProxyEngine) {
    fun port(): Int = proxyEngine.bridge.port
    fun statusText(): String = if (proxyEngine.bridge.port > 0) "Loopback HTTP bridge on 127.0.0.1:${proxyEngine.bridge.port}" else "Loopback bridge idle (started on demand)"
    fun stop() = proxyEngine.bridge.stop()
}

class WebViewProxyEngine {
    private var applied = false
    suspend fun apply(localHttpPort: Int): Boolean = withContext(Dispatchers.Main) {
        runCatching {
            val supported = androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.PROXY_OVERRIDE)
            if (!supported) return@runCatching false
            val b = androidx.webkit.ProxyConfig.Builder()
            if (localHttpPort > 0) b.addProxyRule("http://127.0.0.1:$localHttpPort")
            val exec = java.util.concurrent.Executor { r -> r.run() }
            if (localHttpPort > 0) androidx.webkit.ProxyController.getInstance().setProxyOverride(b.build(), exec, Runnable {})
            else androidx.webkit.ProxyController.getInstance().clearProxyOverride(exec, Runnable {})
            applied = localHttpPort > 0
            applied
        }.getOrDefault(false)
    }
    suspend fun clear(): Boolean = if (applied) apply(0) else false
}

class AppTotalProxyEngine(private val proxyEngine: ProxyEngine) {
    val state get() = proxyEngine.state
    suspend fun setEnabled(enabled: Boolean): Result<String> = proxyEngine.setAppTotalProxy(enabled)
}

class CountryIpCheckEngine(private val ipIntel: IpIntelEngine, private val multi: MultiEngineManager? = null) {
    val info get() = ipIntel.info
    suspend fun refresh(force: Boolean = true, routeLabel: String = "Direct"): Result<IpCountryInfo> {
        val pair = multi?.activeSocksProxy()
        return if (pair != null) {
            val title = EngineId.fromKey(pair.second.id)?.title ?: pair.second.id
            ipIntel.checkWithProxy(pair.first, force = force, routeLabel = "${title} Exit (SOCKS5)", explicitProxy = true)
        } else ipIntel.check(force, routeLabel)
    }
}

class GlobeGeoMathEngine {
    fun flag(countryCode: String): String = IpIntelEngine.flagEmoji(countryCode)
    fun shortestYawTo(currentYaw: Float, targetLon: Double): Float {
        var target = (-targetLon).toFloat()
        while (target - currentYaw > 180f) target -= 360f
        while (target - currentYaw < -180f) target += 360f
        return target
    }
    fun clampPitch(lat: Double): Float = lat.coerceIn(-55.0, 55.0).toFloat()
}

class VpnCoreHealthEngine(private val context: Context) {
    fun nativeBinariesStatus(): List<String> {
        val dir = File(context.applicationInfo.nativeLibraryDir)
        return listOf(
            "libaether_core.so" to "Aether", "libxray.so" to "SHARD", "libpsiphon_core.so" to "Psiphon",
            "liblantern_core.so" to "Lantern", "libtor.so" to "Tor", "liblyrebird.so" to "Lyrebird PT",
            "libpnisingbox.so" to "sing-box / AnyTLS / Bridge", "libpnifoxcore.so" to "PNIFOX Core",
            "liboperaproxy.so" to "Opera VPN"
        ).map { (f, label) ->
            val file = java.io.File(dir, f)
            "$label: ${if (file.exists()) "${file.length() / (1024 * 1024)} MB present" else "MISSING"}"
        }
    }
}
