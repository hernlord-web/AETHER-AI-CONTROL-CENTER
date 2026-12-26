package com.aether.controlcenter.network

import android.content.Context
import android.net.VpnService
import android.os.SystemClock
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.aether.controlcenter.data.db.*
import com.aether.controlcenter.notify.NotifyCategories
import com.aether.controlcenter.notify.NotificationCenter
import com.aether.controlcenter.security.KeystoreCipher
import com.aether.controlcenter.security.Permission
import com.aether.controlcenter.security.ZeroTrust
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

private val Context.netPrefs by preferencesDataStore(name = "aether_network_settings")

class VpnPermissionRequiredException : IllegalStateException("Android VPN permission required. Approve the system VPN dialog and tap Connect again.")

enum class ProviderConnectionState { DISCONNECTED, CONNECTING, CONNECTED, ERROR, UNAVAILABLE }
enum class ProviderMode(val label: String) {
    SYSTEM_VPN("System VPN"),
    APP_PROXY("Application proxy"),
    TELEGRAM_PROXY("Telegram proxy"),
    LOCAL_ROUTING("Local routing")
}

data class ProviderStatus(
    val providerId: String,
    val state: ProviderConnectionState = ProviderConnectionState.DISCONNECTED,
    val mode: ProviderMode,
    val detail: String = "",
    val activeCore: String = "",
    val activeServer: String = "None",
    val error: String? = null,
    val testedAt: Long? = null
)

data class TestOutcome(val ok: Boolean, val latencyMs: Long?, val detail: String)

interface NetworkProvider {
    val id: String
    val displayName: String
    val mode: ProviderMode
    val bundledAvailable: Boolean
    suspend fun connect(configurationId: String?): Result<ProviderStatus>
    suspend fun disconnect(): Result<ProviderStatus>
    fun getStatus(): ProviderStatus
    suspend fun getConfiguration(configurationId: String?): String
    suspend fun testConnection(configurationId: String?): Result<TestOutcome>
}

data class NetworkSettings(
    val selectedServerId: String? = null,
    val activeProviderId: String = "xray_app_proxy",
    val dns1: String = "1.1.1.1",
    val dns2: String = "1.0.0.1",
    val connectTimeoutMs: Int = 15000,
    val autoReconnect: Boolean = true,
    val socksPort: Int = 10808,
    val telegramProxyCipher: String = "",
    val masqueEndpoint: String = "127.0.0.1:1088",
    val mtlsEndpointUrl: String = "",
    val mtlsCertUri: String = "",
    val mtlsPasswordCipher: String = ""
)

data class NetworkDashboardState(
    val providers: Map<String, ProviderStatus> = emptyMap(),
    val activeProviderId: String = "xray_app_proxy",
    val selectedServerId: String? = null,
    val appProxyHostPort: String? = null // non-null when app-level OkHttp traffic should route via local SOCKS
)

class NetworkManagerService(
    private val context: Context,
    private val db: AetherDatabase,
    private val zeroTrust: ZeroTrust,
    private val notifications: NotificationCenter,
    val xrayProcess: XrayProcessManager,
    val multiEngine: MultiEngineManager = MultiEngineManager.getInstance(context)
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settingsFlow: Flow<NetworkSettings> = context.netPrefs.data.map { p ->
        NetworkSettings(
            selectedServerId = p[stringPreferencesKey("selected_server_id")],
            activeProviderId = p[stringPreferencesKey("active_provider_id")] ?: "xray_app_proxy",
            dns1 = p[stringPreferencesKey("dns1")] ?: "1.1.1.1",
            dns2 = p[stringPreferencesKey("dns2")] ?: "1.0.0.1",
            connectTimeoutMs = p[intPreferencesKey("connect_timeout_ms")] ?: 15000,
            autoReconnect = p[booleanPreferencesKey("auto_reconnect")] ?: true,
            socksPort = p[intPreferencesKey("socks_port")] ?: 10808,
            telegramProxyCipher = p[stringPreferencesKey("tg_proxy_enc")] ?: "",
            masqueEndpoint = p[stringPreferencesKey("masque_endpoint")] ?: "127.0.0.1:1088",
            mtlsEndpointUrl = p[stringPreferencesKey("mtls_endpoint")] ?: "",
            mtlsCertUri = p[stringPreferencesKey("mtls_cert_uri")] ?: "",
            mtlsPasswordCipher = p[stringPreferencesKey("mtls_pass_enc")] ?: ""
        )
    }

    val providers: List<NetworkProvider>
    private val providerMap = mutableMapOf<String, NetworkProvider>()
    private val _statuses = MutableStateFlow<Map<String, ProviderStatus>>(emptyMap())
    val statuses: StateFlow<Map<String, ProviderStatus>> = _statuses.asStateFlow()

    private val _appProxyHostPort = MutableStateFlow<String?>(null)
    val appProxyHostPort: StateFlow<String?> = _appProxyHostPort.asStateFlow()

    val events: Flow<List<NetworkEventEntity>> = db.networkDao().observeNetworkEvents()

    init {
        multiEngine.onAllStopped = { _appProxyHostPort.value = null }
        val list = listOf(
            XrayAppProxyProvider(),
            AetherSystemVpnProvider(),
            TelegramProxyProvider(),
            MasqueGatewayProvider(),
            ZeroTrustAccessProvider(),
            EngineProvider(EngineId.AETHER, "aether_core", "Aether Engine (WARP MASQUE/WG)"),
            EngineProvider(EngineId.PSIPHON, "psiphon", "Psiphon"),
            EngineProvider(EngineId.LANTERN, "lantern", "Lantern"),
            EngineProvider(EngineId.SHARD, "shard", "SHARD Node Pool"),
            EngineProvider(EngineId.TOR, "tor", "Tor Network (Obfs4 / Meek)"),
            EngineProvider(EngineId.SINGBOX, "singbox", "sing-box Multi-Protocol"),
            EngineProvider(EngineId.ANYTLS, "anytls", "AnyTLS"),
            EngineProvider(EngineId.PNIFOX_CORE, "pnifox_core", "PNIFOX Core (MASQUE/MiM)"),
            EngineProvider(EngineId.OPERA_VPN, "opera_vpn", "Opera VPN")
        )
        providers = list
        list.forEach { providerMap[it.id] = it }
        _statuses.value = list.associate { it.id to it.getStatus() }
        // Track VPN service native state -> provider status
        scope.launch {
            AetherVpnService.state.collect { v ->
                updateStatus("aether_vpn") {
                    it.copy(
                        state = when {
                            v.connected -> ProviderConnectionState.CONNECTED
                            v.connecting -> ProviderConnectionState.CONNECTING
                            v.error != null -> ProviderConnectionState.ERROR
                            else -> ProviderConnectionState.DISCONNECTED
                        },
                        activeServer = v.serverName.ifBlank { "None" },
                        detail = if (v.connected) "TUN + Xray SOCKS verified" else "",
                        error = v.error
                    )
                }
            }
        }
    }

    private fun updateStatus(id: String, transform: (ProviderStatus) -> ProviderStatus) {
        val cur = _statuses.value[id] ?: return
        _statuses.value = _statuses.value + (id to transform(cur))
    }

    private suspend fun recordEvent(providerId: String, action: String, mode: String, detail: String, ok: Boolean) {
        db.networkDao().insertNetworkEvent(
            NetworkEventEntity(UUID.randomUUID().toString(), providerId, action, mode, detail.take(220), ok)
        )
    }

    fun getProvider(id: String): NetworkProvider = providerMap[id] ?: throw IllegalArgumentException("Unknown provider $id")

    fun needsVpnPermission(): Boolean = VpnService.prepare(context) != null

    suspend fun connect(providerId: String, configId: String? = null): Result<ProviderStatus> {
        val result = runCatching {
            zeroTrust.authorize(Permission.MANAGE_NETWORK, "connect $providerId")
            val provider = getProvider(providerId)
            require(provider.bundledAvailable) { provider.getStatus().detail }
            if (provider.mode == ProviderMode.SYSTEM_VPN) {
                val otherVpn = _statuses.value.values.firstOrNull { it.providerId != providerId && it.mode == ProviderMode.SYSTEM_VPN && it.state == ProviderConnectionState.CONNECTED }
                if (otherVpn != null) throw IllegalStateException("Another system VPN (${otherVpn.providerId}) is active. Only one VPN can control traffic at a time.")
            }
            updateStatus(providerId) { it.copy(state = ProviderConnectionState.CONNECTING, error = null, detail = "Connecting…") }
            val r = provider.connect(configId)
            r.onSuccess { st ->
                _statuses.value = _statuses.value + (providerId to st)
                if (provider is EngineProvider) {
                    _appProxyHostPort.value = "127.0.0.1:${multiEngine.stateOf(provider.engine).socksPort}"
                } else if (provider.mode == ProviderMode.APP_PROXY || provider.mode == ProviderMode.SYSTEM_VPN) {
                    // App proxy stays available to Bot API / monitor traffic when local Xray SOCKS is running
                    _appProxyHostPort.value = if (provider.mode == ProviderMode.APP_PROXY) "127.0.0.1:${settingsFlow.first().socksPort}" else null
                }
                context.netPrefs.edit { it[stringPreferencesKey("active_provider_id")] = providerId }
                recordEvent(providerId, "CONNECT", provider.mode.name, st.detail, true)
                notifications.notify(NotifyCategories.NETWORK, "${provider.displayName} connected", st.activeServer, 0, "net-up:$providerId", 60_000)
            }.onFailure { e ->
                updateStatus(providerId) { it.copy(state = if (e is VpnPermissionRequiredException) ProviderConnectionState.DISCONNECTED else ProviderConnectionState.ERROR, error = e.message, detail = e.message ?: "") }
                recordEvent(providerId, "CONNECT", provider.mode.name, e.message ?: "failed", false)
            }
            r.getOrThrow()
        }
        return result
    }

    suspend fun disconnect(providerId: String): Result<ProviderStatus> = runCatching {
        zeroTrust.authorize(Permission.MANAGE_NETWORK, "disconnect $providerId")
        val p = getProvider(providerId)
        val r = p.disconnect()
        r.onSuccess { st ->
            _statuses.value = _statuses.value + (providerId to st)
            if (_appProxyHostPort.value != null && (providerId in setOf("xray_app_proxy", "aether_vpn") || p is EngineProvider)) {
                _appProxyHostPort.value = null
            }
            recordEvent(providerId, "DISCONNECT", p.mode.name, st.detail, true)
        }
        r.getOrThrow()
    }

    suspend fun saveSettings(transform: suspend (NetworkSettings) -> NetworkSettings) {
        // Simple setters below cover UI; retained helper not used for multi-key transactions
    }

    suspend fun updateSettings(
        selectedServerId: String? = null,
        dns1: String? = null,
        dns2: String? = null,
        connectTimeoutMs: Int? = null,
        autoReconnect: Boolean? = null,
        socksPort: Int? = null,
        telegramProxy: String? = null,
        masqueEndpoint: String? = null,
        mtlsEndpointUrl: String? = null,
        mtlsCertUri: String? = null,
        mtlsPassword: String? = null
    ) {
        context.netPrefs.edit { p ->
            if (selectedServerId != null) p[stringPreferencesKey("selected_server_id")] = selectedServerId
            if (dns1 != null) p[stringPreferencesKey("dns1")] = dns1
            if (dns2 != null) p[stringPreferencesKey("dns2")] = dns2
            if (connectTimeoutMs != null) p[intPreferencesKey("connect_timeout_ms")] = connectTimeoutMs
            if (autoReconnect != null) p[booleanPreferencesKey("auto_reconnect")] = autoReconnect
            if (socksPort != null && socksPort in 1024..65535) p[intPreferencesKey("socks_port")] = socksPort
            if (telegramProxy != null) p[stringPreferencesKey("tg_proxy_enc")] = if (telegramProxy.isBlank()) "" else KeystoreCipher.encrypt(telegramProxy)
            if (masqueEndpoint != null) p[stringPreferencesKey("masque_endpoint")] = masqueEndpoint
            if (mtlsEndpointUrl != null) p[stringPreferencesKey("mtls_endpoint")] = mtlsEndpointUrl
            if (mtlsCertUri != null) p[stringPreferencesKey("mtls_cert_uri")] = mtlsCertUri
            if (mtlsPassword != null) p[stringPreferencesKey("mtls_pass_enc")] = if (mtlsPassword.isBlank()) "" else KeystoreCipher.encrypt(mtlsPassword)
        }
    }

    var externalProxyHook: (() -> java.net.Proxy?)? = null

    fun activeProxyForHttp(): java.net.Proxy? {
        externalProxyHook?.let { return it() }
        val hp = _appProxyHostPort.value ?: return null
        val parts = hp.split(':')
        return runCatching { java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress(parts[0], parts[1].toInt())) }.getOrNull()
    }

    suspend fun testServerLatency(serverId: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val e = db.networkDao().getServer(serverId) ?: throw IllegalArgumentException("Server not found")
            val t0 = SystemClock.elapsedRealtime()
            Socket().use { s -> s.connect(InetSocketAddress(e.address, e.port), 4000) }
            val ms = (SystemClock.elapsedRealtime() - t0).toInt()
            db.networkDao().upsertServers(listOf(e.copy(latencyMs = ms, latencyTestedAt = System.currentTimeMillis())))
            ms
        }
    }

    private suspend fun selectedServer(configId: String?): Pair<ProxyServerEntity, PlainServer> {
        val id = configId ?: settingsFlow.first().selectedServerId
        val entity = if (id != null) db.networkDao().getServer(id) else db.networkDao().listServers().firstOrNull { it.favorite } ?: db.networkDao().listServers().firstOrNull()
        entity ?: throw IllegalArgumentException("No proxy server selected. Add a subscription or import a server config first.")
        return entity to PlainServer.fromEntity(entity)
    }

    // ---------------- Providers ----------------

    inner class XrayAppProxyProvider : NetworkProvider {
        override val id = "xray_app_proxy"
        override val displayName = "Xray / V2Ray App Proxy"
        override val mode = ProviderMode.APP_PROXY
        override val bundledAvailable = true

        override suspend fun connect(configurationId: String?): Result<ProviderStatus> {
            val (entity, plain) = selectedServer(configurationId)
            val port = settingsFlow.first().socksPort
            return xrayProcess.start(plain, port).map {
                db.networkDao().upsertServers(listOf(entity.copy(connected = true)))
                ProviderStatus(id, ProviderConnectionState.CONNECTED, mode, "Local SOCKS5 127.0.0.1:$port verified via HTTPS", "Xray-core v26.12.22", plain.name)
            }
        }

        override suspend fun disconnect(): Result<ProviderStatus> =
            xrayProcess.stop().map { ProviderStatus(id, ProviderConnectionState.DISCONNECTED, mode, "Disconnected", "Xray-core") }

        override fun getStatus(): ProviderStatus {
            val cs = xrayProcess.currentStatus()
            return if (cs.running) ProviderStatus(id, ProviderConnectionState.CONNECTED, mode, "SOCKS5 127.0.0.1:${cs.socksPort}", "Xray-core", cs.serverName)
            else ProviderStatus(id, if (cs.lastError != null) ProviderConnectionState.ERROR else ProviderConnectionState.DISCONNECTED, mode, cs.lastError.orEmpty(), "Xray-core", "None", cs.lastError)
        }

        override suspend fun getConfiguration(configurationId: String?): String {
            val (_, plain) = selectedServer(configurationId)
            val iranOn = VpnPrefs.iranBypassEnabled(context)
            return XrayConfigBuilder.buildClientConfig(plain, settingsFlow.first().socksPort, iranDirect = iranOn, iranCidrs = if (iranOn) IranBypass.cidrs(context) else emptyList())
        }

        override suspend fun testConnection(configurationId: String?): Result<TestOutcome> = runCatching {
            val (_, plain) = selectedServer(configurationId)
            val t0 = SystemClock.elapsedRealtime()
            Socket().use { it.connect(InetSocketAddress(plain.address, plain.port), 5000) }
            TestOutcome(true, SystemClock.elapsedRealtime() - t0, "TCP connect to ${plain.address}:${plain.port} succeeded (latency measures TCP handshake, not throughput)")
        }
    }

    inner class AetherSystemVpnProvider : NetworkProvider {
        override val id = "aether_vpn"
        override val displayName = "Aether System VPN (TUN)"
        override val mode = ProviderMode.SYSTEM_VPN
        override val bundledAvailable = true

        override suspend fun connect(configurationId: String?): Result<ProviderStatus> {
            if (VpnService.prepare(context) != null) throw VpnPermissionRequiredException()
            val (entity, plain) = selectedServer(configurationId)
            val s = settingsFlow.first()
            val port = s.socksPort
            xrayProcess.start(plain, port).getOrThrow()
            val resolvedIpv4 = runCatching {
                java.net.InetAddress.getAllByName(plain.address).map { it.hostAddress }.firstOrNull { it.contains('.') }.orEmpty()
            }.getOrDefault("")
            return try {
                AetherVpnService.startService(context, plain.name, resolvedIpv4, s.dns1, s.dns2, port)
                val finalState = withTimeoutOrNull(12_000L) {
                    AetherVpnService.state.first { it.connected || it.error != null }
                } ?: throw IllegalStateException("VPN interface establishment timed out")
                if (!finalState.connected) throw IllegalStateException(finalState.error ?: "VPN failed to establish")
                Result.success(ProviderStatus(id, ProviderConnectionState.CONNECTED, mode, "System-wide TUN routed via hev-socks5-tunnel to Xray SOCKS5", "Xray-core + hev-socks5-tunnel", plain.name))
            } catch (e: Exception) {
                AetherVpnService.stopService(context)
                xrayProcess.stop()
                throw e
            }
        }

        override suspend fun disconnect(): Result<ProviderStatus> {
            AetherVpnService.stopService(context)
            multiEngine.emergencyStopAllSync()
            xrayProcess.stop()
            setManualAppProxyHostPort(null)
            return Result.success(ProviderStatus(id, ProviderConnectionState.DISCONNECTED, mode, "VPN stopped"))
        }

        override fun getStatus(): ProviderStatus {
            val v = AetherVpnService.state.value
            return ProviderStatus(id, if (v.connected) ProviderConnectionState.CONNECTED else ProviderConnectionState.DISCONNECTED, mode, if (v.connected) "TUN active" else "", "Xray + hev", v.serverName.ifBlank { "None" }, v.error)
        }

        override suspend fun getConfiguration(configurationId: String?): String = getConfigurationInner(configurationId)
        private suspend fun getConfigurationInner(configurationId: String?): String {
            val (_, plain) = selectedServer(configurationId)
            val iranOn = VpnPrefs.iranBypassEnabled(context)
            return XrayConfigBuilder.buildClientConfig(plain, settingsFlow.first().socksPort, iranDirect = iranOn, iranCidrs = if (iranOn) IranBypass.cidrs(context) else emptyList())
        }

        override suspend fun testConnection(configurationId: String?): Result<TestOutcome> =
            XrayAppProxyProvider().testConnection(configurationId)
    }

    inner class TelegramProxyProvider : NetworkProvider {
        override val id = "telegram_proxy"
        override val displayName = "Telegram Proxy (SOCKS5 / MTProto)"
        override val mode = ProviderMode.TELEGRAM_PROXY
        override val bundledAvailable = true

        private fun parseProxyInput(raw: String): Triple<String, String, java.net.Proxy?> {
            val p = InsideProxyParser.parse(raw)
            return Triple(p.host, p.label, p.toJavaProxy())
        }

        override suspend fun connect(configurationId: String?): Result<ProviderStatus> = runCatching {
            val raw = configurationId?.takeIf { it.isNotBlank() } ?: run {
                val enc = settingsFlow.first().telegramProxyCipher
                if (enc.isNotBlank()) KeystoreCipher.decrypt(enc) else throw IllegalArgumentException("Configure a Telegram proxy (socks5://host:port or tg://proxy link) first")
            }
            val (server, label, socksProxy) = parseProxyInput(raw)
            val t0 = SystemClock.elapsedRealtime()
            if (socksProxy != null) {
                // Real HTTPS request through SOCKS proxy to Telegram Bot API root (401/404 response proves tunnel works)
                val c = HttpClients.proxiedBuilder(socksProxy, 10, 12).build()
                val resp = c.newCall(okhttp3.Request.Builder().url("https://api.telegram.org").get().build()).awaitResponse()
                resp.use { if (it.code !in listOf(200, 401, 404, 302)) throw IllegalStateException("Proxy test returned HTTP ${it.code}") }
                _appProxyHostPort.value = label // Bot API OkHttp calls route via this SOCKS proxy
                val ms = SystemClock.elapsedRealtime() - t0
                ProviderStatus(id, ProviderConnectionState.CONNECTED, mode, "SOCKS5 verified via HTTPS (${ms}ms); also available as tg://socks deep link", "OkHttp SOCKS5 + tg:// intent", label)
            } else {
                Socket().use { it.connect(InetSocketAddress(server, label.substringAfterLast(':').toInt()), 6000) }
                ProviderStatus(id, ProviderConnectionState.CONNECTED, mode, "MTProto proxy endpoint reachable. Open tg://proxy link to apply inside Telegram app.", "MTProto deep link", label)
            }
        }

        override suspend fun disconnect(): Result<ProviderStatus> {
            _appProxyHostPort.value = null
            return Result.success(ProviderStatus(id, ProviderConnectionState.DISCONNECTED, mode, "Telegram proxy detached from app traffic"))
        }

        override fun getStatus(): ProviderStatus = _statuses.value[id] ?: ProviderStatus(id, ProviderConnectionState.DISCONNECTED, mode, activeCore = "Telegram proxy")

        override suspend fun getConfiguration(configurationId: String?): String {
            val raw = configurationId ?: settingsFlow.first().telegramProxyCipher.let { if (it.isBlank()) "" else KeystoreCipher.decrypt(it) }
            return raw
        }

        override suspend fun testConnection(configurationId: String?): Result<TestOutcome> = runCatching {
            val raw = configurationId ?: throw IllegalArgumentException("Provide proxy config to test")
            val t0 = SystemClock.elapsedRealtime()
            val (server, label, socksProxy) = parseProxyInput(raw)
            val port = InsideProxyParser.parse(raw).port
            Socket().use { it.connect(InetSocketAddress(server, port), 5000) }
            TestOutcome(true, SystemClock.elapsedRealtime() - t0, "TCP endpoint $server:$port reachable")
        }
    }

    inner class MasqueGatewayProvider : NetworkProvider {
        override val id = "masque"
        override val displayName = "MASQUE (External Client Gateway)"
        override val mode = ProviderMode.APP_PROXY
        override val bundledAvailable = true

        override suspend fun connect(configurationId: String?): Result<ProviderStatus> = runCatching {
            val ep = configurationId?.takeIf { it.isNotBlank() } ?: settingsFlow.first().masqueEndpoint
            val parts = ep.split(':')
            val host = parts[0]; val port = parts.getOrNull(1)?.toIntOrNull() ?: 1088
            // Real SOCKS5 greeting handshake to verify an actual SOCKS5 server is listening
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), 5000)
                s.soTimeout = 5000
                s.getOutputStream().write(byteArrayOf(5, 1, 0)) // SOCKS5: ver=5, 1 auth method, no-auth
                val buf = ByteArray(2)
                val read = s.getInputStream().read(buf)
                require(read == 2 && buf[0].toInt() == 5) { "Endpoint is not a SOCKS5 server (MASQUE adapter expects a local MASQUE client's SOCKS5 port)" }
            }
            val socks = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress(host, port))
            val c = HttpClients.proxiedBuilder(socks, 8, 10).build()
            val resp = c.newCall(okhttp3.Request.Builder().url("https://www.gstatic.com/generate_204").build()).awaitResponse()
            resp.use { if (!it.isSuccessful) throw IllegalStateException("MASQUE gateway proxy test HTTP ${it.code}") }
            _appProxyHostPort.value = "$host:$port"
            ProviderStatus(id, ProviderConnectionState.CONNECTED, mode, "External MASQUE client's local SOCKS5 endpoint verified ($host:$port)", "External MASQUE client via SOCKS5", "$host:$port")
        }

        override suspend fun disconnect(): Result<ProviderStatus> {
            if (_appProxyHostPort.value != null) _appProxyHostPort.value = null
            return Result.success(ProviderStatus(id, ProviderConnectionState.DISCONNECTED, mode))
        }

        override fun getStatus(): ProviderStatus = _statuses.value[id] ?: ProviderStatus(id, ProviderConnectionState.DISCONNECTED, mode, "Requires a local MASQUE client exposing SOCKS5", "SOCKS5 bridge")

        override suspend fun getConfiguration(configurationId: String?): String = configurationId ?: settingsFlow.first().masqueEndpoint

        override suspend fun testConnection(configurationId: String?): Result<TestOutcome> = runCatching {
            val ep = configurationId ?: settingsFlow.first().masqueEndpoint
            val parts = ep.split(':')
            val t0 = SystemClock.elapsedRealtime()
            Socket().use { it.connect(InetSocketAddress(parts[0], parts.getOrNull(1)?.toIntOrNull() ?: 1088), 4000) }
            TestOutcome(true, SystemClock.elapsedRealtime() - t0, "Endpoint $ep reachable")
        }
    }

    inner class ZeroTrustAccessProvider : NetworkProvider {
        override val id = "zero_trust"
        override val displayName = "Zero Trust mTLS Access"
        override val mode = ProviderMode.APP_PROXY
        override val bundledAvailable = true

        private suspend fun testMtls(s: NetworkSettings): Pair<Long, String> {
            require(s.mtlsEndpointUrl.startsWith("https://")) { "Zero Trust endpoint must be an https:// URL" }
            require(s.mtlsCertUri.isNotBlank()) { "Import a client PKCS12 (.p12/.pfx) certificate first" }
            val password = if (s.mtlsPasswordCipher.isBlank()) "" else KeystoreCipher.decrypt(s.mtlsPasswordCipher)
            val ks = KeyStore.getInstance("PKCS12")
            context.contentResolver.openInputStream(android.net.Uri.parse(s.mtlsCertUri))?.use { (it as InputStream).let { inp -> ks.load(inp, password.toCharArray()) } }
                ?: throw IllegalStateException("Cannot read client certificate URI (re-import certificate)")
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, password.toCharArray())
            val tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            val sslCtx = SSLContext.getInstance("TLS")
            sslCtx.init(kmf.keyManagers, tmf.trustManagers, java.security.SecureRandom())
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
            val deviceSecure = km?.isDeviceSecure ?: false
            val client = HttpClients.defaultClient().newBuilder().sslSocketFactory(sslCtx.socketFactory, tmf.trustManagers[0] as X509TrustManager).build()
            val t0 = SystemClock.elapsedRealtime()
            val resp = client.newCall(okhttp3.Request.Builder().url(s.mtlsEndpointUrl).build()).awaitResponse()
            val ms = SystemClock.elapsedRealtime() - t0
            resp.use { r ->
                val hs = r.handshake
                val tlsInfo = hs?.let { "${it.tlsVersion} ${it.cipherSuite}" } ?: "no TLS info"
                return ms to "HTTP ${r.code}; TLS $tlsInfo; client cert presented; device lock secure=$deviceSecure"
            }
        }

        override suspend fun connect(configurationId: String?): Result<ProviderStatus> = runCatching {
            val s = settingsFlow.first()
            val (ms, info) = testMtls(s)
            ProviderStatus(id, ProviderConnectionState.CONNECTED, mode, "$info (${ms}ms). mTLS verified access (application layer, not a system VPN).", "TLS mTLS client", URI(s.mtlsEndpointUrl).host ?: "")
        }

        override suspend fun disconnect(): Result<ProviderStatus> = Result.success(ProviderStatus(id, ProviderConnectionState.DISCONNECTED, mode))

        override fun getStatus(): ProviderStatus = _statuses.value[id] ?: ProviderStatus(id, ProviderConnectionState.DISCONNECTED, mode, activeCore = "Android Conscrypt mTLS")

        override suspend fun getConfiguration(configurationId: String?): String {
            val s = settingsFlow.first()
            return "endpoint=${s.mtlsEndpointUrl}\ncert=${s.mtlsCertUri}\nmode=application-mtls"
        }

        override suspend fun testConnection(configurationId: String?): Result<TestOutcome> = runCatching {
            val (ms, info) = testMtls(settingsFlow.first())
            TestOutcome(true, ms, info)
        }
    }

    /** Allow engine screens to route app-level OkHttp traffic (bots, web search, monitor) through a local engine SOCKS port. */
    fun setManualAppProxyHostPort(hp: String?) {
        _appProxyHostPort.value = hp
    }

    fun activeEngineStateFlow() = multiEngine.states

    inner class EngineProvider(
        val engine: EngineId,
        override val id: String,
        override val displayName: String
    ) : NetworkProvider {
        override val mode = ProviderMode.APP_PROXY
        override val bundledAvailable: Boolean
            get() = java.io.File(context.applicationInfo.nativeLibraryDir, engine.binaryName).isFile

        private fun statusFrom(st: com.aether.controlcenter.network.EngineUiState): ProviderStatus {
            val ps = when {
                st.starting -> ProviderConnectionState.CONNECTING
                st.running -> ProviderConnectionState.CONNECTED
                st.error != null -> ProviderConnectionState.ERROR
                else -> ProviderConnectionState.DISCONNECTED
            }
            val loc = if (st.exitCountry.isNotBlank()) " (exit ${st.exitCountry}${if (st.exitIp.isNotBlank()) " · ${st.exitIp}" else ""})" else ""
            return ProviderStatus(id, ps, mode, (st.detail + loc).ifBlank { "Local SOCKS5 127.0.0.1:${st.socksPort}" }, engine.title, if (st.running) "${engine.title}${loc}" else "None", st.error, System.currentTimeMillis())
        }

        override suspend fun connect(configurationId: String?): Result<ProviderStatus> =
            multiEngine.start(engine, EngineOptions()).map { statusFrom(it) }

        override suspend fun disconnect(): Result<ProviderStatus> =
            multiEngine.stop(engine).map { ProviderStatus(id, ProviderConnectionState.DISCONNECTED, mode, "Disconnected", engine.title) }

        override fun getStatus(): ProviderStatus = statusFrom(multiEngine.stateOf(engine))

        override suspend fun getConfiguration(configurationId: String?): String = "Local SOCKS5 127.0.0.1:${engine.defaultSocksPort} (${engine.title})"

        override suspend fun testConnection(configurationId: String?): Result<TestOutcome> = runCatching {
            val t0 = SystemClock.elapsedRealtime()
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", engine.defaultSocksPort), 2000) }
            TestOutcome(true, SystemClock.elapsedRealtime() - t0, "Local SOCKS listener on 127.0.0.1:${engine.defaultSocksPort} reachable")
        }
    }

    inner class UnavailableProvider(
        override val id: String,
        override val displayName: String,
        override val mode: ProviderMode,
        private val reason: String
    ) : NetworkProvider {
        override val bundledAvailable = false
        override suspend fun connect(configurationId: String?): Result<ProviderStatus> =
            Result.failure(UnsupportedOperationException("$displayName is unavailable in this build: $reason"))

        override suspend fun disconnect(): Result<ProviderStatus> =
            Result.success(ProviderStatus(id, ProviderConnectionState.DISCONNECTED, mode))

        override fun getStatus(): ProviderStatus = ProviderStatus(id, ProviderConnectionState.UNAVAILABLE, mode, reason, "Not bundled")

        override suspend fun getConfiguration(configurationId: String?): String = "Provider SDK not bundled. $reason"

        override suspend fun testConnection(configurationId: String?): Result<TestOutcome> =
            Result.failure(UnsupportedOperationException("$displayName SDK not bundled"))
    }
}
