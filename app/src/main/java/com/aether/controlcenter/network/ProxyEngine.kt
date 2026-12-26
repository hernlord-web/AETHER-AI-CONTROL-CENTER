package com.aether.controlcenter.network

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aether.controlcenter.security.KeystoreCipher
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

private val Context.proxyEnginePrefs by preferencesDataStore(name = "aether_proxy_engine")

enum class ProxySourceMode(val label: String) {
    ENGINE("Active VPN Engine"),
    INSIDE("Inside Proxy (Telegram / SOCKS5)"),
    OFF("Direct (No App Proxy)")
}

data class ParsedInsideProxy(
    val kind: String, // SOCKS5, HTTP, MTPROTO
    val host: String,
    val port: Int,
    val user: String = "",
    val password: String = "",
    val secret: String = "",
    val raw: String
) {
    val label: String get() = "$host:$port"
    fun toJavaProxy(): Proxy? = when (kind) {
        "SOCKS5" -> Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))
        "HTTP" -> Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
        else -> null
    }

    fun telegramDeepLink(): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return if (kind == "MTPROTO") {
            buildString {
                append("tg://proxy?server=").append(enc(host)).append("&port=").append(port)
                if (secret.isNotBlank()) append("&secret=").append(enc(secret))
            }
        } else {
            buildString {
                append("tg://socks?server=").append(enc(host)).append("&port=").append(port)
                if (user.isNotBlank()) append("&user=").append(enc(user))
                if (password.isNotBlank()) append("&pass=").append(enc(password))
            }
        }
    }
}

object InsideProxyParser {
    fun parse(rawInput: String): ParsedInsideProxy {
        val raw = rawInput.trim()
        require(raw.isNotEmpty()) { "Enter socks5://host:port, host:port, or a Telegram proxy link" }
        if (raw.startsWith("tg://proxy", true) || raw.contains("t.me/proxy", true) || raw.startsWith("tg://socks", true)) {
            val uri = URI(if (raw.contains("://")) raw else "https://$raw")
            val params = (uri.rawQuery.orEmpty().split('&').mapNotNull {
                val i = it.indexOf('=')
                if (i > 0) URLDecoder.decode(it.substring(0, i), "UTF-8") to URLDecoder.decode(it.substring(i + 1), "UTF-8") else null
            }).toMap()
            val host = params["server"] ?: throw IllegalArgumentException("Missing server parameter in Telegram proxy link")
            val port = params["port"]?.toIntOrNull() ?: throw IllegalArgumentException("Missing port in Telegram proxy link")
            return if (raw.startsWith("tg://socks", true) || params["type"] == "socks") {
                ParsedInsideProxy("SOCKS5", host, port, params["user"].orEmpty(), params["pass"].orEmpty(), raw = raw)
            } else {
                ParsedInsideProxy("MTPROTO", host, port, secret = params["secret"].orEmpty(), raw = raw)
            }
        }
        val normalized = when {
            raw.startsWith("socks5://", true) -> raw.replaceFirst("socks5://", "socks5://", ignoreCase = true)
            raw.startsWith("socks://", true) -> "socks5://" + raw.substring(8)
            raw.startsWith("http://", true) || raw.startsWith("https://", true) -> raw
            else -> "socks5://$raw"
        }
        val u = URI(normalized)
        val host = u.host ?: throw IllegalArgumentException("Invalid proxy host in '$raw'")
        val port = if (u.port > 0) u.port else if (u.scheme.startsWith("http")) 8080 else 1080
        require(port in 1..65535) { "Invalid proxy port $port" }
        val isHttp = u.scheme.startsWith("http")
        val ui = u.userInfo.orEmpty()
        val user = ui.substringBefore(':', "")
        val pass = if (':' in ui) ui.substringAfter(':', "") else ""
        return ParsedInsideProxy(if (isHttp) "HTTP" else "SOCKS5", host, port, user, pass, raw = raw)
    }
}

/**
 * Minimal loopback HTTP proxy (CONNECT + absolute-URI forwarding) bound to 127.0.0.1 only.
 * Lets Android WebView use upstream SOCKS5 VPN engines through ProxyController (WebView accepts
 * HTTP proxy endpoints reliably on all OEM WebView builds). No data leaves device except via chosen upstream.
 */
class LocalHttpBridge(private val upstreamProvider: () -> Proxy?) {
    private var server: ServerSocket? = null
    @Volatile var port: Int = 0
        private set
    @Volatile private var running = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val liveSockets = java.util.Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    @Synchronized
    fun ensureStarted(): Int {
        if (running && server?.isClosed == false) return port
        val ss = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
        server = ss
        port = ss.localPort
        running = true
        scope.launch {
            while (isActive && running) {
                try {
                    val client = ss.accept()
                    launch { handleClient(client) }
                } catch (_: Exception) {
                    if (!running) break
                    delay(120)
                }
            }
        }
        return port
    }

    private suspend fun handleClient(client: Socket) {
        client.tcpNoDelay = true
        liveSockets.add(client)
        val upstream = java.util.Collections.synchronizedList(mutableListOf<Socket>())
        try {
            client.soTimeout = 12_000
            val input = java.io.BufferedInputStream(client.getInputStream(), 8192)
            val headers = StringBuilder()
            var b: Int
            var state = 0
            while (state < 4) {
                b = input.read()
                if (b == -1) return
                headers.append(b.toChar())
                state = when {
                    state == 0 && b == '\r'.code -> 1
                    state == 1 && b == '\n'.code -> 2
                    state == 2 && b == '\r'.code -> 3
                    state == 3 && b == '\n'.code -> 4
                    else -> if (b == '\r'.code) 1 else 0
                }
                if (headers.length > 32768) return
            }
            val headerText = headers.toString()
            val firstLine = headerText.lineSequence().firstOrNull().orEmpty()
            val parts = firstLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val target = parts[1]
            val out: OutputStream = client.getOutputStream()

            val targetHostPort: String
            val connectTarget: String
            val connectPort: Int
            if (method == "CONNECT") {
                targetHostPort = target
                connectHostPort(targetHostPort).let { (h, p) -> connectTarget = h; connectPort = p }
                val up = openUpstream(connectTarget, connectPort)
                upstream.add(up)
                client.soTimeout = 0
                up.soTimeout = 0
                out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                out.flush()
                tunnel(client, up, input)
            } else {
                val uri = runCatching { URI(target) }.getOrNull()
                val h = uri?.host ?: throw IllegalArgumentException("Absolute URI required for $method")
                val p = if (uri.port > 0) uri.port else 80
                connectTarget = h; connectPort = p
                val up = openUpstream(h, p)
                upstream.add(up)
                client.soTimeout = 0
                up.soTimeout = 0
                up.getOutputStream().write(headerText.toByteArray(Charsets.ISO_8859_1))
                up.getOutputStream().flush()
                tunnel(client, up, input)
            }
        } catch (_: Exception) {
            runCatching { client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray()) }
        } finally {
            upstream.forEach { runCatching { it.close() } }
            runCatching { client.close() }
            liveSockets.remove(client)
        }
    }

    private fun connectHostPort(hp: String): Pair<String, Int> {
        val idx = hp.lastIndexOf(':')
        return if (idx > 0) hp.substring(0, idx) to hp.substring(idx + 1).toInt() else hp to 443
    }

    private fun openUpstream(host: String, port: Int): Socket {
        val p = upstreamProvider()
        val s = if (p != null) Socket(p) else Socket()
        s.connect(InetSocketAddress(host, port), 15_000)
        return s
    }

    private suspend fun tunnel(client: Socket, up: Socket, clientIn: java.io.InputStream) = coroutineScope {
        val a = async(Dispatchers.IO) {
            runCatching { clientIn.copyTo(up.getOutputStream()) }
            runCatching { up.shutdownOutput() }
        }
        val b = async(Dispatchers.IO) {
            runCatching { up.getInputStream().copyTo(client.getOutputStream()) }
            runCatching { client.shutdownOutput() }
        }
        a.await(); b.await()
    }

    @Synchronized
    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        liveSockets.forEach { runCatching { it.close() } }
        liveSockets.clear()
    }
}

data class ProxyEngineState(
    val mode: String = ProxySourceMode.ENGINE.name,
    val insideInput: String = "",
    val insideLabel: String = "",
    val insideKind: String = "",
    val appTotalProxy: Boolean = false,
    val activeSocksPort: Int = 0,
    val activeSourceName: String = "Direct",
    val webviewProxyApplied: Boolean = false,
    val vpnTunConnected: Boolean = false,
    val checking: Boolean = false,
    val verified: Boolean? = null,
    val latencyMs: Long? = null,
    val exitIp: String = "",
    val exitCountry: String = "",
    val statusText: String = "App proxy follows active VPN engine"
)

class ProxyEngine(
    private val context: Context,
    private val multiEngine: MultiEngineManager,
    private val xrayProcess: XrayProcessManager
) {
    private val kMode = stringPreferencesKey("proxy_mode")
    private val kInside = stringPreferencesKey("inside_proxy_enc")
    private val kTotal = booleanPreferencesKey("app_total_proxy")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(ProxyEngineState())
    val state: StateFlow<ProxyEngineState> = _state.asStateFlow()
    private val clientCache = ConcurrentHashMap<String, okhttp3.OkHttpClient>()

    val bridge = LocalHttpBridge { currentUpstreamJavaProxy() }

    init {
        scope.launch {
            context.proxyEnginePrefs.data.collect { p ->
                val mode = p[kMode] ?: ProxySourceMode.ENGINE.name
                val enc = p[kInside].orEmpty()
                val input = if (enc.isBlank()) "" else runCatching { KeystoreCipher.decrypt(enc) }.getOrDefault("")
                _state.value = _state.value.copy(
                    mode = mode,
                    insideInput = input,
                    appTotalProxy = p[kTotal] ?: false
                )
                updateDerivedState()
                applyWebViewProxyIfNeeded()
            }
        }
        scope.launch {
            combine(multiEngine.states, AetherVpnService.state) { states, vpn ->
                (states.values.firstOrNull { it.running && it.isPrimaryExit } ?: states.values.firstOrNull { it.running }) to vpn.connected
            }.collect { (eng, vpnConn) ->
                val port = eng?.socksPort ?: if (xrayProcess.currentStatus().running) xrayProcess.currentStatus().socksPort else 0
                _state.value = _state.value.copy(activeSocksPort = port, vpnTunConnected = vpnConn)
                updateDerivedState()
                applyWebViewProxyIfNeeded()
            }
        }
        scope.launch {
            while (isActive) {
                delay(3000)
                updateDerivedState()
            }
        }
    }

    private fun runningPrimaryEngine(): com.aether.controlcenter.network.EngineUiState? =
        multiEngine.states.value.values.firstOrNull { it.running && it.isPrimaryExit }
            ?: multiEngine.states.value.values.firstOrNull { it.running }

    private fun updateDerivedState() {
        val st = _state.value
        val parsed = runCatching { InsideProxyParser.parse(st.insideInput) }.getOrNull()
        val port: Int
        val sourceName: String
        when (st.mode) {
            ProxySourceMode.INSIDE.name -> {
                port = parsed?.takeIf { it.kind != "MTPROTO" }?.port ?: 0
                sourceName = if (parsed != null) "Inside ${parsed.kind} ${parsed.label}" else "Inside Proxy (not configured)"
            }
            ProxySourceMode.ENGINE.name -> {
                val running = runningPrimaryEngine()
                port = running?.socksPort ?: if (xrayProcess.currentStatus().running) xrayProcess.currentStatus().socksPort else 0
                sourceName = running?.let { "${EngineId.fromKey(it.id)?.title ?: it.id} SOCKS5 :${it.socksPort}" }
                    ?: if (port > 0) "Xray SOCKS5 :$port" else "No VPN engine running"
            }
            else -> { port = 0; sourceName = "Direct" }
        }
        _state.value = st.copy(
            insideLabel = parsed?.label.orEmpty(),
            insideKind = parsed?.kind.orEmpty(),
            activeSocksPort = port,
            activeSourceName = sourceName,
            vpnTunConnected = AetherVpnService.state.value.connected
        )
    }

    private fun currentUpstreamJavaProxy(): Proxy? {
        val st = _state.value
        return when (st.mode) {
            ProxySourceMode.OFF.name -> null
            ProxySourceMode.INSIDE.name -> runCatching { InsideProxyParser.parse(st.insideInput).toJavaProxy() }.getOrNull()
            else -> {
                val running = runningPrimaryEngine()
                val port = running?.socksPort ?: if (xrayProcess.currentStatus().running) xrayProcess.currentStatus().socksPort else 0
                if (port > 0) Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)) else null
            }
        }
    }

    /** Dynamic OkHttp Proxy — always reflects latest mode & engine state. */
    fun effectiveProxy(): Proxy? = currentUpstreamJavaProxy()

    fun clientFor(tag: String, connectTimeoutSec: Long = 20, readTimeoutSec: Long = 30): okhttp3.OkHttpClient {
        val p = currentUpstreamJavaProxy()
        val key = "$tag|${p?.type()}|${p?.address()?.toString() ?: "direct"}|$connectTimeoutSec|$readTimeoutSec"
        return clientCache.getOrPut(key) { HttpClients.proxiedClient(p, connectTimeoutSec, readTimeoutSec) }
    }

    suspend fun setMode(mode: ProxySourceMode) {
        if (mode == ProxySourceMode.INSIDE) {
            val parsed = runCatching { InsideProxyParser.parse(_state.value.insideInput) }.getOrNull()
            require(parsed != null && parsed.kind != "MTPROTO") { "Configure and Apply a SOCKS5 or HTTP Inside Proxy first (MTProto links open inside Telegram app)." }
        }
        context.proxyEnginePrefs.edit { it[kMode] = mode.name }
        _state.value = _state.value.copy(mode = mode.name)
        updateDerivedState()
        applyWebViewProxyIfNeeded()
        if (mode == ProxySourceMode.INSIDE) verifyCurrent()
    }

    suspend fun saveInsideProxy(raw: String): Result<String> = runCatching {
        val parsed = InsideProxyParser.parse(raw) // throws with clear message if invalid
        val enc = KeystoreCipher.encrypt(raw.trim())
        context.proxyEnginePrefs.edit {
            it[kInside] = enc
            it[kMode] = ProxySourceMode.INSIDE.name
        }
        _state.value = _state.value.copy(mode = ProxySourceMode.INSIDE.name, insideInput = raw.trim())
        updateDerivedState()
        applyWebViewProxyIfNeeded()
        if (parsed.kind == "MTPROTO") {
            "Saved MTProto endpoint ${parsed.label}. Tap 'Open in Telegram' to activate it inside Telegram app (MTProto cannot carry OkHttp directly)."
        } else {
            verifyCurrent().getOrThrow()
        }
    }

    suspend fun setAppTotalProxy(enabled: Boolean): Result<String> = runCatching {
        if (enabled) {
            val p = currentUpstreamJavaProxy()
            require(p != null) { "Start a VPN engine first, or set a working SOCKS5 Inside Proxy (App Total Proxy needs a tunnel)." }
        }
        context.proxyEnginePrefs.edit { it[kTotal] = enabled }
        _state.value = _state.value.copy(appTotalProxy = enabled)
        applyWebViewProxyIfNeeded()
        val msg = if (enabled) {
            "App Total Proxy ACTIVE: OkHttp (bots, monitor, search) + WebView browser routed via ${_state.value.activeSourceName} (TUN ${if (state.value.vpnTunConnected) "ON" else "OFF"})."
        } else "App Total Proxy disabled for WebView; app HTTP mode: ${_state.value.mode}"
        _state.value = _state.value.copy(statusText = msg, webviewProxyApplied = enabled)
        msg
    }

    suspend fun verifyCurrent(): Result<String> = withContext(Dispatchers.IO) {
        updateDerivedState()
        _state.value = _state.value.copy(checking = true, verified = null, statusText = "Verifying proxy route via HTTPS…")
        val p = currentUpstreamJavaProxy()
        val label = when (_state.value.mode) {
            ProxySourceMode.OFF.name -> "Direct connection"
            else -> _state.value.activeSourceName
        }
        val t0 = System.currentTimeMillis()
        val r = runCatching {
            val client = HttpClients.proxiedBuilder(p, 10, 15).callTimeout(22, java.util.concurrent.TimeUnit.SECONDS).build()
            val resp = client.newCall(okhttp3.Request.Builder().url("https://cloudflare.com/cdn-cgi/trace").header("User-Agent", "AetherProxyEngine/1.0").build()).awaitResponse()
            resp.use {
                if (!it.isSuccessful) throw IllegalStateException("Proxy check HTTP ${it.code}")
                val body = it.body?.string().orEmpty()
                val ip = Regex("(?m)^ip=([^\r\n]+)").find(body)?.groupValues?.get(1)?.trim().orEmpty()
                val loc = Regex("(?m)^loc=([^\r\n]+)").find(body)?.groupValues?.get(1)?.trim().orEmpty()
                val ms = System.currentTimeMillis() - t0
                _state.value = _state.value.copy(
                    checking = false, verified = true, latencyMs = ms, exitIp = ip, exitCountry = loc,
                    statusText = "Verified • $label • ${ms}ms • IP ${ip.ifBlank { "?" }} (${loc.ifBlank { "?" }})"
                )
                "Proxy verified in ${ms}ms • exit IP $ip ($loc)"
            }
        }
        r.onFailure { e ->
            _state.value = _state.value.copy(
                checking = false, verified = false, latencyMs = System.currentTimeMillis() - t0,
                statusText = "Proxy test failed ($label): ${e.message?.take(120)}"
            )
        }
        return@withContext r.map { _state.value.statusText }
    }

    fun openInTelegram(input: String? = null): Result<String> = runCatching {
        val raw = input?.takeIf { it.isNotBlank() } ?: _state.value.insideInput
        val parsed = InsideProxyParser.parse(raw)
        val deepLink = parsed.telegramDeepLink()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage("org.telegram.messenger")
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            // Try Telegram beta / generic handler if official package absent
            val generic = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(generic)
        }
        "Opened ${if (parsed.kind == "MTPROTO") "MTProto" else "SOCKS5"} proxy inside Telegram"
    }

    fun telegramShareUrl(input: String): String {
        val parsed = InsideProxyParser.parse(input)
        if (parsed.kind == "MTPROTO") return "https://t.me/proxy?server=${URLEncoder.encode(parsed.host, "UTF-8")}&port=${parsed.port}&secret=${URLEncoder.encode(parsed.secret, "UTF-8")}"
        return "https://t.me/socks?server=${URLEncoder.encode(parsed.host, "UTF-8")}&port=${parsed.port}"
    }

    @Volatile private var webViewOverrideActive = false

    private suspend fun applyWebViewProxyIfNeeded() {
        val wantWebView = _state.value.appTotalProxy || (_state.value.mode == ProxySourceMode.INSIDE.name && currentUpstreamJavaProxy() != null)
        val port = if (wantWebView && currentUpstreamJavaProxy() != null) runCatching { bridge.ensureStarted() }.getOrDefault(0) else 0
        // Never initialize WebView provider at startup just to clear an override that was never set.
        if (port == 0 && !webViewOverrideActive) {
            _state.value = _state.value.copy(webviewProxyApplied = false)
            return
        }
        val supported = runCatching { androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.PROXY_OVERRIDE) }.getOrDefault(false)
        if (supported) {
            withContext(Dispatchers.Main) {
                runCatching {
                    val builder = androidx.webkit.ProxyConfig.Builder()
                    if (port > 0) builder.addProxyRule("http://127.0.0.1:$port")
                    val config = builder.build()
                    val exec = java.util.concurrent.Executor { r -> r.run() }
                    if (port > 0) {
                        androidx.webkit.ProxyController.getInstance().setProxyOverride(config, exec, Runnable {})
                        webViewOverrideActive = true
                    } else {
                        androidx.webkit.ProxyController.getInstance().clearProxyOverride(exec, Runnable {})
                        webViewOverrideActive = false
                    }
                    _state.value = _state.value.copy(webviewProxyApplied = port > 0)
                }.onFailure { e ->
                    _state.value = _state.value.copy(webviewProxyApplied = false, statusText = "WebView proxy unavailable: ${e.message?.take(100)}")
                }
            }
        } else {
            _state.value = _state.value.copy(webviewProxyApplied = false)
        }
    }
}
