package com.aether.controlcenter.network

import android.content.Context
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import com.aether.controlcenter.network.ShardPoolBuilder.ShardCandidate
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.TimeUnit

enum class EngineId(val key: String, val title: String, val defaultSocksPort: Int, val binaryName: String) {
    AETHER("aether_engine_core", "Aether", 18311, "libaether_core.so"),
    PSIPHON("psiphon", "Psiphon", 18312, "libpsiphon_core.so"),
    SHARD("shard", "SHARD", 18313, "libxray.so"),
    LANTERN("lantern", "Lantern", 18314, "liblantern_core.so"),
    TOR("tor", "Tor", 18315, "libtor.so"),
    SINGBOX("singbox", "sing-box", 18316, "libpnisingbox.so"),
    ANYTLS("anytls", "AnyTLS", 18317, "libpnisingbox.so"),
    PNIFOX_CORE("pnifox_core", "PNIFOX Core", 18318, "libpnifoxcore.so"),
    OPERA_VPN("opera_vpn", "Opera VPN", 18319, "liboperaproxy.so");

    companion object {
        fun fromKey(k: String): EngineId? {
            val n = k.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull {
                it.key.equals(n, true) || it.name.equals(n, true) || it.binaryName.removeSuffix(".so").removePrefix("lib") == n
            } ?: when (n) {
                "singbox_lantern", "sing_box", "sagernet", "pnisingbox" -> SINGBOX
                "pnifoxcore", "pnifox" -> PNIFOX_CORE
                "opera" -> OPERA_VPN
                "aether", "core" -> AETHER
                else -> null
            }
        }

        val ALL_BINARY_NAMES = setOf(
            "libaether_core.so", "libpsiphon_core.so", "libxray.so", "liblantern_core.so",
            "libtor.so", "liblyrebird.so", "libpnisingbox.so", "libpnifoxcore.so", "liboperaproxy.so"
        )
    }
}

@kotlinx.serialization.Serializable
data class EngineOptions(
    val transport: String = "masque",       // Aether: masque, masque_h2, wg, gool, gool_classic, mim
    val peer: String = "",                   // Aether: optional host:port; AnyTLS: optional host:port
    val chainUpstream: String = "",          // explicit upstream proxy URL (socks5://host:port or http://host:port)
    val region: String = "",                 // exit region: Psiphon ISO-2, Opera (EU/AM/AS/US/SG/SE), PNIFOX foreign-ip ISO-2
    val psiphonShape: String = "auto",       // Psiphon: auto, cdn, direct
    val customShardLinks: String = "",       // SHARD: pasted links override pool
    val refreshShardRemote: Boolean = true,  // SHARD: fetch latest MSN-GUARD pool from GitHub
    // Chain underlays: engine keys started BEFORE this engine; this engine is the exit (its egress IP is shown).
    val chainUnderlays: List<String> = emptyList(),
    // Tor: direct, obfs4, meek, snowflake, custom
    val torMode: String = "obfs4",
    val torCustomBridges: String = "",
    val torExitNodes: String = "",           // Tor: exit location, e.g. "{DE}" (empty = any)
    // sing-box / AnyTLS profile: share links or sing-box JSON
    val singBoxLinks: String = "",
    val singBoxProtocol: String = "auto",    // auto, outline, hysteria2, tuic, anytls, vless, trojan, vmess, shadowsocks, ssh, wireguard
    val outlineTransport: String = "split:3|tlsfrag:5",
    val password: String = "",
    // PNIFOX Core mode: native_masque, mim, foreign_ip
    val pnifoxMode: String = "native_masque",
    /** A single "exit location" preference that exists for every engine (maps to each core's own flag). */
    val exitLoc: String = "",

    // ---- Aether per-protocol settings (all map to real native core flags) ----
    // --exit-loc: "DE" allows only DE, "!IR,RU" blocks those, "" = any. Aether refuses tunnels
    // whose exit country does not match, so the exit location really changes.
    val aetherExitLoc: String = "",
    // Key / Zero Trust management: team name for WARP for organizations (empty = consumer WARP).
    val aetherTeam: String = "",
    val aetherAccessId: String = "",
    val aetherAccessSecret: String = "",
    val aetherAccessToken: String = "",
    val aetherAccessEmail: String = "",
    // --dns: resolvers inside the tunnel, "1.1.1.1,1.0.0.1" default.
    val aetherDns: String = "",
    // --masque-sni: server names for MASQUE ClientHello (auto / name list).
    val aetherMasqueSni: String = "",
    // --fragment: fragment ClientHello (helps with Iranian DPI).
    val aetherFragment: Boolean = true,
    // --noize: off | light | firewall | balanced | gfw | aggressive | "" (default).
    val aetherNoize: String = "",
    // --opener: auto | stun | quic-v2 | off.
    val aetherOpener: String = "",
    // --handshake-via: CC (e.g. DE) or socks5://host:port — move H3 handshake abroad.
    val aetherHandshakeVia: String = "",
    // --nat64: auto | country list | /96 prefix | off (gool inner hop location).
    val aetherNat64: String = "",
    // --scan: turbo | balanced | thorough | verified | ironclad.
    val aetherScan: String = "turbo",
    // Manual key file override: when set, --masque-config / --wg-config point at this identity file.
    val aetherIdentityFile: String = ""
)

data class EngineUiState(
    val id: String,
    val running: Boolean = false,
    val starting: Boolean = false,
    val socksPort: Int,
    val detail: String = "",
    val exitIp: String = "",
    val exitCountry: String = "",
    val error: String? = null,
    val startedAt: Long = 0L,
    val logs: List<String> = emptyList(),
    val isPrimaryExit: Boolean = false,
    val chainSummary: String = ""
)

/** Result of the "Auto Best Engine" probe: lowest verified latency + healthiest exit IP. */
data class BestEngineResult(
    val engine: EngineId,
    val latencyMs: Long,
    val exitIp: String,
    val exitCountry: String,
    val healthScore: Int,
    val detail: String = ""
)

/**
 * Supervises all bundled native VPN/proxy cores (existing 4 + pni-vpn and MSN-GUARD cores):
 *  - Aether, Psiphon, SHARD (Xray pool), Lantern (original four)
 *  - Tor + Lyrebird bridges (MSN-GUARD / pni-vpn), sing-box Multi-Protocol & Outline (pni-vpn),
 *    AnyTLS (MSN-GUARD / pni-vpn sing-box), PNIFOX Core Go MASQUE/MiM/Foreign-IP (pni-vpn), Opera VPN (pni-vpn).
 *
 * Mixing model: `chainUnderlays` are started in order (closest to ISP first). Each subsequent hop dials
 * its server THROUGH the previous hop's local SOCKS5 port (Psiphon UpstreamProxyURL, Aether --upstream,
 * Tor Socks5Proxy / TOR_PT_PROXY, Xray proxySettings, sing-box detour, PNIFOX upstream-socks, Opera -proxy).
 * App traffic and TUN attach to the LAST hop (the exit engine).
 */
class MultiEngineManager(private val context: Context) {
    companion object {
        private const val PSIPHON_URL_B64 = "aHR0cHM6Ly9zMy5hbWF6b25hd3MuY29tLy9wc2lwaG9uL3dlYi9tanI0LXAyM3ItcHV3bC9zZXJ2ZXJfbGlzdF9jb21wcmVzc2Vk"
        private const val PSIPHON_SIGN_PUBKEY = "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="
        private const val SHARD_REMOTE_URL = "https://raw.githubusercontent.com/mbm110/MSN-GUARD/master/remote/shard-nodes.txt"

        /** IP-literal DoH/DoT resolvers for Opera's bootstrap (no local DNS needed; same list as the reference core wrapper). */
        const val OPERA_BOOTSTRAP_DNS =
            "https://1.1.1.1/dns-query,https://1.0.0.1/dns-query,https://8.8.8.8/dns-query,https://8.8.4.4/dns-query,https://9.9.9.9/dns-query,tls://1.1.1.1:853,tls://8.8.8.8:853"

        private val PSIPHON_NON_INPROXY = listOf(
            "SSH", "OSSH", "TLS-OSSH", "UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH",
            "UNFRONTED-MEEK-SESSION-TICKET-OSSH", "QUIC-OSSH", "SHADOWSOCKS-OSSH",
            "FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH"
        )
        private val PSIPHON_CDN = listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH")
        private val PSIPHON_CHAINED = listOf(
            "SSH", "OSSH", "TLS-OSSH", "UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH",
            "UNFRONTED-MEEK-SESSION-TICKET-OSSH", "SHADOWSOCKS-OSSH", "FRONTED-MEEK-OSSH",
            "FRONTED-MEEK-HTTP-OSSH"
        )

        @Volatile private var sharedInstance: MultiEngineManager? = null
        fun getInstance(context: Context): MultiEngineManager =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: MultiEngineManager(context.applicationContext).also { sharedInstance = it }
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opMutex = Mutex()

    init {
        runCatching { IranBypass.prepare(context) }
    }

    private fun syncIranRule() {
        val on = VpnPrefs.iranBypassEnabled(context)
        IranBypass.routingEnabled = on
    }
    private val startGeneration = java.util.concurrent.atomic.AtomicInteger(0)
    private val processes = LinkedHashMap<String, MutableList<Process>>()
    private val ptSessions = HashMap<String, MutableList<TorRuntime.PtSession>>()
    private val ports = HashMap<String, Int>().apply { EngineId.entries.forEach { put(it.key, it.defaultSocksPort) } }
    private val upstreamEngineOf = HashMap<String, String>()
    private val stoppingIntentionally = java.util.Collections.synchronizedSet(HashSet<Int>())

    private fun pidOf(p: Process): Int = runCatching {
        (p.javaClass.getMethod("pid").invoke(p) as? Number)?.toInt() ?: -1
    }.getOrDefault(-1)

    private fun markStopping(pid: Int) {
        if (pid > 0) stoppingIntentionally.add(pid)
    }

    @Volatile private var activeChainMembers: List<String> = emptyList()
    @Volatile private var currentVpnChainMembers: List<String> = emptyList()
    @Volatile var onAllStopped: (() -> Unit)? = null

    /**
     * Collapses the single "exit location" preference onto each engine's native option so every
     * protocol honours the same country pick:
     *  - Aether → --exit-loc, Psiphon → region, PNIFOX → -country, Opera → region (EU/AM/AS/SE),
     *    sing-box / AnyTLS → region (node tag filter), Tor → exit nodes list.
     */
    fun applyExitLoc(engine: EngineId, o: EngineOptions): EngineOptions {
        val loc = o.exitLoc.trim().uppercase()
        if (loc.isBlank()) return o
        return when (engine) {
            EngineId.AETHER -> if (o.aetherExitLoc.isBlank()) o.copy(aetherExitLoc = loc) else o
            EngineId.PSIPHON ->
                if (o.region.isBlank()) o.copy(region = loc) else o
            EngineId.PNIFOX_CORE ->
                // PNIFOX requests a country in Foreign-IP mode; other modes cannot pick a country,
                // so promote the mode automatically instead of silently ignoring the pick.
                if (o.region.isBlank()) o.copy(region = loc, pnifoxMode = if (o.pnifoxMode.equals("foreign_ip", true)) o.pnifoxMode else "foreign_ip") else o
            EngineId.SINGBOX, EngineId.ANYTLS ->
                if (o.region.isBlank()) o.copy(region = loc) else o
            EngineId.OPERA_VPN -> if (o.region.isBlank()) o.copy(region = operaRegion(loc)) else o
            EngineId.TOR -> if (o.torExitNodes.isBlank() && loc != "IR") o.copy(torExitNodes = "{$loc}") else o
            else -> o
        }
    }

    /** Opera Surfeasy only has four regions; map a country code to the closest one. */
    fun operaRegion(loc: String): String = when (loc.trim().uppercase()) {
        "US", "CA", "AM", "BR", "MX", "AR", "CL", "CO" -> "AM"
        "JP", "SG", "AS", "KR", "HK", "IN", "AU", "CN", "TW", "ID", "MY", "TH", "VN", "PH" -> "AS"
        "SE" -> "SE"
        else -> "EU"
    }

    /**
     * True when this engine can honour an exit-country choice at all (Lantern has no such switch;
     * every other core does, either natively or by promoting a mode).
     */
    fun supportsExitLocation(engine: EngineId): Boolean = engine != EngineId.LANTERN

    private val _states = MutableStateFlow(EngineId.entries.associate { it.key to EngineUiState(it.key, socksPort = it.defaultSocksPort) })
    val states: StateFlow<Map<String, EngineUiState>> = _states.asStateFlow()

    fun stateOf(engine: EngineId): EngineUiState = _states.value[engine.key] ?: EngineUiState(engine.key, socksPort = engine.defaultSocksPort)

    fun isRunning(engine: EngineId): Boolean {
        val procs = synchronized(this) { processes[engine.key]?.toList().orEmpty() }
        return procs.isNotEmpty() && procs.all { it.isAlive } && stateOf(engine).running
    }

    /** Returns a SOCKS5 Proxy for the active exit hop (or currently running engine), or null if none. */
    fun activeSocksProxy(): Pair<Proxy, EngineUiState>? {
        val exit = _states.value.values.firstOrNull { it.running && it.isPrimaryExit }
            ?: _states.value.values.firstOrNull { it.running }
            ?: return null
        return Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", exit.socksPort)) to exit
    }

    private fun update(engine: EngineId, transform: (EngineUiState) -> EngineUiState) {
        synchronized(_states) {
            val cur = _states.value[engine.key] ?: EngineUiState(engine.key, socksPort = engine.defaultSocksPort)
            _states.value = _states.value + (engine.key to transform(cur))
        }
    }

    @Synchronized
    private fun log(engine: EngineId, msg: String) {
        val clean = msg.trim().take(320)
        if (clean.isEmpty()) return
        synchronized(_states) {
            val cur = _states.value[engine.key] ?: EngineUiState(engine.key, socksPort = engine.defaultSocksPort)
            val logs = (cur.logs + clean).takeLast(150)
            _states.value = _states.value + (engine.key to cur.copy(logs = logs))
        }
    }

    private fun nativeExe(binary: String): File {
        val f = File(context.applicationInfo.nativeLibraryDir, binary)
        require(f.isFile) { "$binary is missing for ABI ${android.os.Build.SUPPORTED_ABIS.joinToString()} (nativeLibraryDir=${context.applicationInfo.nativeLibraryDir})" }
        if (!f.canExecute()) f.setExecutable(true, false)
        return f
    }

    /**
     * Kills leftover processes of OUR uid for a specific engine on its port/workDir, without touching
     * sibling instances of the same binary (e.g. libpnisingbox.so for sing-box vs AnyTLS vs Opera bridge).
     */
    private fun killStaleForEngine(engine: EngineId, port: Int) {
        val myUid = android.os.Process.myUid()
        runCatching {
            File("/proc").listFiles { f -> f.name.all { it.isDigit() } }?.forEach { dir ->
                val pid = dir.name.toIntOrNull() ?: return@forEach
                if (pid == android.os.Process.myPid() || stoppingIntentionally.contains(pid)) return@forEach
                val cmd = runCatching { File(dir, "cmdline").readBytes() }.getOrNull() ?: return@forEach
                if (cmd.isEmpty()) return@forEach
                val args = String(cmd, Charsets.UTF_8).split('\u0000').map { it.trim() }.filter { it.isNotEmpty() }
                val first = args.firstOrNull().orEmpty()
                val fullCmd = args.joinToString(" ")
                val binMatch = first.endsWith("/${engine.binaryName}") || first == engine.binaryName ||
                    (engine == EngineId.OPERA_VPN && first.endsWith("/libpnisingbox.so") && fullCmd.contains("opera-socks-bridge"))
                if (!binMatch) return@forEach
                val belongsToEngine = fullCmd.contains("engine-work/${engine.key}") ||
                    fullCmd.contains("127.0.0.1:$port") || fullCmd.contains(":$port ") || fullCmd.contains("port $port") ||
                    (engine == EngineId.TOR && fullCmd.contains("engine-work/tor"))
                if (!belongsToEngine) return@forEach
                if (engine == EngineId.SHARD && fullCmd.contains("xray-work")) return@forEach
                val status = runCatching { File(dir, "status").readText() }.getOrNull() ?: return@forEach
                val uidLine = status.lineSequence().firstOrNull { it.startsWith("Uid:") } ?: return@forEach
                val u = uidLine.removePrefix("Uid:").trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
                if (u == myUid) {
                    stoppingIntentionally.add(pid)
                    runCatching { android.os.Process.killProcess(pid) }
                }
            }
        }
    }

    /** Synchronous, non-suspending teardown of every managed engine and helper process (no ANR, no leaked children). */
    fun emergencyStopAllSync() {
        startGeneration.incrementAndGet()
        vpnEngineJob?.cancel()
        vpnEngineJob = null
        activeChainMembers = emptyList()
        currentVpnChainMembers = emptyList()

        val snapshotProcs: List<Process>
        val snapshotPts: List<TorRuntime.PtSession>
        synchronized(this) {
            snapshotProcs = processes.values.flatten()
            snapshotPts = ptSessions.values.flatten()
            processes.clear()
            ptSessions.clear()
            upstreamEngineOf.clear()
        }
        snapshotPts.forEach { runCatching { it.process.outputStream.close() }; runCatching { it.process.destroy() } }
        snapshotProcs.forEach { p -> markStopping(pidOf(p)); runCatching { p.destroy() } }
        killNativeProcessesByUid(matchAllManaged = true)
        Thread.sleep(120)
        snapshotProcs.forEach { p ->
            if (p.isAlive) runCatching { p.destroyForcibly() }
        }
        _states.value = EngineId.entries.associate {
            val prevLogs = stateOf(it).logs
            it.key to EngineUiState(it.key, socksPort = it.defaultSocksPort, detail = "Stopped", logs = prevLogs)
        }
        runCatching { onAllStopped?.invoke() }
    }

    private fun killNativeProcessesByUid(matchAllManaged: Boolean) {
        val myUid = android.os.Process.myUid()
        runCatching {
            File("/proc").listFiles { f -> f.name.all { it.isDigit() } }?.forEach { dir ->
                val pid = dir.name.toIntOrNull() ?: return@forEach
                if (pid == android.os.Process.myPid()) return@forEach
                val cmd = runCatching { File(dir, "cmdline").readBytes() }.getOrNull() ?: return@forEach
                if (cmd.isEmpty()) return@forEach
                val args = String(cmd, Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }
                val first = args.firstOrNull().orEmpty()
                val base = first.substringAfterLast('/')
                if (base !in EngineId.ALL_BINARY_NAMES) return@forEach
                val full = args.joinToString(" ")
                // Only kill our engine workDir / ports or (for Stop All) any of our UID's managed binaries.
                val isOurs = full.contains("/engine-work/") || full.contains("liblyrebird.so") ||
                    (matchAllManaged && !full.contains("xray-work")) || full.contains("127.0.0.1:183")
                if (!isOurs) return@forEach
                val status = runCatching { File(dir, "status").readText() }.getOrNull() ?: return@forEach
                val uidLine = status.lineSequence().firstOrNull { it.startsWith("Uid:") } ?: return@forEach
                val u = uidLine.removePrefix("Uid:").trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
                if (u == myUid) {
                    stoppingIntentionally.add(pid)
                    runCatching { android.os.Process.killProcess(pid) }
                }
            }
        }
    }

    fun buildPsiphonConfigJson(port: Int, workDir: File, stateDir: File, region: String, shape: String, upstreamProxyUrl: String? = null): String {
        val root = JSONObject()
        root.put("PropagationChannelId", "FFFFFFFFFFFFFFFF")
        root.put("SponsorId", "FFFFFFFFFFFFFFFF")
        root.put("RemoteServerListURLs", JSONArray().put(JSONObject().put("URL", PSIPHON_URL_B64)))
        root.put("RemoteServerListSignaturePublicKey", PSIPHON_SIGN_PUBKEY)
        root.put("InproxyTunnelProtocolPreferProbability", 0.0)
        root.put("InproxyTunnelProtocolSelectionProbability", 0.0)
        if (!upstreamProxyUrl.isNullOrBlank()) {
            root.put("UpstreamProxyURL", upstreamProxyUrl)
            root.put("LimitTunnelProtocols", JSONArray(PSIPHON_CHAINED))
        } else {
            when (shape.lowercase()) {
                "cdn" -> {
                    root.put("LimitTunnelProtocols", JSONArray(PSIPHON_CDN))
                    root.put("DisableTactics", true)
                }
                "direct" -> {
                    root.put("LimitTunnelProtocols", JSONArray(PSIPHON_NON_INPROXY.filter { !it.startsWith("FRONTED") }))
                    root.put("DisableTactics", true)
                }
                else -> root.put("LimitTunnelProtocols", JSONArray(PSIPHON_NON_INPROXY))
            }
        }
        root.put("DataRootDirectory", stateDir.absolutePath)
        root.put("LocalSocksProxyPort", port)
        root.put("DisableLocalHTTPProxy", false)
        root.put("LocalHttpProxyPort", port + 100)
        root.put("EmitDiagnosticNotices", true)
        root.put("EmitDiagnosticNetworkParameters", true)
        root.put("EmitServerAlerts", true)
        root.put("EmitBytesTransferred", false)
        val r = region.trim().uppercase()
        if (r.matches(Regex("^[A-Z]{2}$"))) root.put("EgressRegion", r)
        return root.toString(2)
    }

    private fun resolveUnderlays(engine: EngineId, options: EngineOptions): List<EngineId> {
        val list = mutableListOf<EngineId>()
        // Explicit underlay chips in order (first = closest to ISP)
        for (k in options.chainUnderlays) {
            val e = EngineId.fromKey(k)
            if (e != null && e != engine && e !in list) list.add(e)
        }
        // Legacy chainUpstream pointing to a known local engine port also implies that engine must run.
        val ext = options.chainUpstream.trim()
        if (ext.isNotBlank()) {
            val hp = runCatching { TorRuntime.upstreamHostPort(ext) }.getOrNull()
            val p = hp?.substringAfterLast(':')?.toIntOrNull()
            val localEngine = EngineId.entries.firstOrNull { it.defaultSocksPort == p } ?: ports.entries.firstOrNull { it.value == p }?.key?.let { EngineId.fromKey(it) }
            val isLoopback = hp != null && (hp.startsWith("127.0.0.1:") || hp.startsWith("localhost:"))
            if (localEngine != null && isLoopback && localEngine != engine && localEngine !in list) {
                list.add(0, localEngine)
            }
        }
        return list
    }

    suspend fun start(engine: EngineId, options: EngineOptions = EngineOptions()): Result<EngineUiState> =
        startInternal(engine, options, keepSystemVpn = false)

    private suspend fun startInternal(engine: EngineId, options: EngineOptions, keepSystemVpn: Boolean): Result<EngineUiState> = withContext(Dispatchers.IO) {
        syncIranRule()
        opMutex.withLock {
            try {
                // Stop old TUN before replacing its backend so device traffic never blackholes on a dead port.
                if (!keepSystemVpn && (AetherVpnService.state.value.connected || AetherVpnService.state.value.connecting || AetherVpnService.instanceAlive)) {
                    AetherVpnService.stopService(context)
                    awaitServiceStopped(6000)
                }
                vpnEngineJob?.cancel()
                vpnEngineJob = null

                val myGen = startGeneration.get()
                val underlays = resolveUnderlays(engine, options)
                val sequence = underlays + engine
                val chainSummary = sequence.joinToString(" → ") { it.title }
                log(engine, "Chain plan: $chainSummary (exit IP = ${engine.title})")

                // Clean all previous managed processes before building a fresh chain.
                stopAllManagedLocked()
                emergencyKillUnmanagedOrphans()

                // If chainUpstream pointed to an internal engine port that we already chained natively, drop the redundant external URL.
                val internalPorts = sequence.map { it.defaultSocksPort }.toSet()
                val extUpstream = options.chainUpstream.trim().let { u ->
                    if (u.isBlank()) "" else {
                        val port = runCatching { TorRuntime.upstreamHostPort(u).substringAfterLast(':').toInt() }.getOrDefault(-1)
                        if (port in internalPorts) "" else u
                    }
                }

                var lastState: EngineUiState? = null
                val startedHops = mutableListOf<EngineId>()
                for ((idx, hop) in sequence.withIndex()) {
                    if (startGeneration.get() != myGen) throw IllegalStateException("Stopped by user")
                    val isExit = idx == sequence.lastIndex
                    val hopUpstream = when {
                        idx > 0 -> "socks5://127.0.0.1:${sequence[idx - 1].defaultSocksPort}"
                        else -> extUpstream
                    }
                    if (idx > 0) synchronized(this) { upstreamEngineOf[hop.key] = sequence[idx - 1].key }

                    val hopOpts = if (hop == engine) applyExitLoc(hop, options.copy(chainUpstream = hopUpstream)) else EngineOptions(chainUpstream = hopUpstream)
                    val hopRes = startSingleHop(hop, hopOpts, isExit, chainSummary)
                    if (startGeneration.get() != myGen) throw IllegalStateException("Stopped by user")
                    hopRes.onFailure { e ->
                        log(engine, "Chain hop ${hop.title} failed: ${e.message}")
                        throw IllegalStateException("${hop.title} (chain hop ${idx + 1}/${sequence.size}) failed: ${e.message}")
                    }
                    lastState = hopRes.getOrThrow()
                    startedHops.add(hop)
                }
                activeChainMembers = sequence.map { it.key }
                Result.success(lastState!!)
            } catch (e: Exception) {
                stopAllManagedLocked()
                val msg = e.message ?: "${engine.title} failed to start"
                if (msg == "Stopped by user") {
                    update(engine) { it.copy(running = false, starting = false, isPrimaryExit = false, error = null, detail = "Stopped") }
                } else {
                    update(engine) { it.copy(running = false, starting = false, isPrimaryExit = false, error = msg, detail = msg) }
                }
                Result.failure(e)
            }
        }
    }

    private suspend fun emergencyKillUnmanagedOrphans() {
        killNativeProcessesByUid(matchAllManaged = true)
    }

    private suspend fun startSingleHop(engine: EngineId, options: EngineOptions, isExit: Boolean, chainSummary: String, allowLocMismatch: Boolean = false): Result<EngineUiState> {
        stopLocked(engine)
        killStaleForEngine(engine, engine.defaultSocksPort)
        val port = engine.defaultSocksPort
        ports[engine.key] = port
        _states.value = _states.value + (engine.key to EngineUiState(engine.key, starting = true, socksPort = port,
            detail = "Starting ${engine.title}…", isPrimaryExit = isExit, chainSummary = chainSummary))
        log(engine, "Starting ${engine.title} on 127.0.0.1:$port (role=${if (isExit) "exit" else "underlay"})")

        val workDir = File(context.filesDir, "engine-work/${engine.key}").apply { mkdirs() }
        val extraEnv = hashMapOf(
            "HOME" to workDir.absolutePath,
            "TMPDIR" to workDir.absolutePath,
            "SSL_CERT_DIR" to "/system/etc/security/cacerts:/apex/com.android.conscrypt/cacerts"
        )
        val upstreamUrl = options.chainUpstream.trim().let { if (it.isNotBlank() && !it.contains("://")) "socks5://$it" else it }

        suspend fun runAndVerify(cmd: List<String>, timeoutMs: Long, label: String = engine.title): Pair<Boolean, String> {
            val proc = spawnProcess(engine, cmd, workDir, extraEnv)
            synchronized(this) { processes.getOrPut(engine.key) { mutableListOf() }.add(proc) }
            return waitForSocksAndHttps(engine, proc, port, timeoutMs, label)
        }

        /**
         * Start order and timeouts are tuned so a broken/dead hop does not eat the whole connect
         * window: the fastest engines go first and later fallbacks get shorter budgets.
         */
        fun timeoutFor(e: EngineId): Long = when (e) {
            EngineId.AETHER -> 75_000L
            EngineId.PSIPHON -> 110_000L
            EngineId.SHARD -> 60_000L
            EngineId.LANTERN -> 75_000L
            EngineId.TOR -> 70_000L
            EngineId.SINGBOX, EngineId.ANYTLS -> 60_000L
            EngineId.PNIFOX_CORE -> 70_000L
            EngineId.OPERA_VPN -> 60_000L
        }

        return try {
            when (engine) {
                EngineId.AETHER -> {
                    val exe = nativeExe(engine.binaryName)
                    val iranOn = VpnPrefs.iranBypassEnabled(context)
                    val iranList = if (iranOn) IranBypass.cidrs(context) else emptyList()
                    val args = AetherArgs.build(
                        exe = exe.absolutePath, port = port, workDir = workDir.absolutePath,
                        options = options, iranDirect = iranOn, iranCidrs = iranList, upstreamUrl = upstreamUrl
                    )
                    AetherArgs.normalizeExitLoc(options.aetherExitLoc).takeIf { it.isNotEmpty() }?.let {
                        log(engine, "Aether exit-loc=$it (tunnel refused unless exit matches)")
                    }
                    if (iranOn) log(engine, "Aether base rule Iran: ${iranList.size} CIDRs + .ir routed direct")
                    if (options.aetherIdentityFile.isNotBlank()) log(engine, "Aether manual identity: ${options.aetherIdentityFile.trim()}")
                    if (upstreamUrl.isNotBlank()) log(engine, "Aether dialing upstream through $upstreamUrl")
                    val (ok, info) = runAndVerify(args, timeoutFor(EngineId.AETHER))
                    if (!ok) throw IllegalStateException(info)
                    finishConnected(engine, port, info, exitDetail(engine, isExit, chainSummary), options, isExit, allowLocMismatch)
                }

                EngineId.PSIPHON -> {
                    val exe = nativeExe(engine.binaryName)
                    val dataRoot = File(workDir, "state").apply { mkdirs() }
                    val entriesFile = File(workDir, "server_entries.txt")
                    if (!entriesFile.exists() || entriesFile.length() < 1000) {
                        context.assets.open("psiphon_server_entries.txt").use { input ->
                            entriesFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                    val configFile = File(workDir, "psiphon-config.json")
                    configFile.writeText(buildPsiphonConfigJson(port, workDir, dataRoot, options.region, options.psiphonShape, upstreamUrl.ifBlank { null }))
                    log(engine, "Psiphon shape=${options.psiphonShape} region=${options.region.ifBlank { "auto" }} upstream=${upstreamUrl.ifBlank { "direct" }}")
                    val (ok, info) = runAndVerify(listOf(exe.absolutePath, "-config", configFile.absolutePath,
                        "-dataRootDirectory", dataRoot.absolutePath, "-serverList", entriesFile.absolutePath), timeoutFor(EngineId.PSIPHON))
                    if (!ok) throw IllegalStateException(info)
                    finishConnected(engine, port, info, exitDetail(engine, isExit, chainSummary), options, isExit, allowLocMismatch)
                }

                EngineId.SHARD -> {
                    val exe = nativeExe(engine.binaryName)
                    val upPort = if (upstreamUrl.isNotBlank()) TorRuntime.upstreamHostPort(upstreamUrl).substringAfterLast(':').toIntOrNull() else null
                    val rawLinks = loadShardPoolLinks(engine, options, if (upPort != null) Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", upPort)) else null)
                    val candidates = ShardPoolBuilder.parseLinks(rawLinks)
                    require(candidates.isNotEmpty()) { "SHARD pool had no parseable VLESS/Trojan/VMess/SS links" }
                    // Exit location: keep only nodes whose name carries the requested country code / name.
                    val wantCc = requestedExitCountry(engine, options)
                    val pool = if (wantCc != null) {
                        val matched = ShardPoolBuilder.filterByRegion(candidates, wantCc)
                        log(engine, "SHARD exit filter $wantCc: ${matched.size}/${candidates.size} nodes match")
                        if (matched.isEmpty()) {
                            throw IllegalStateException("No SHARD node in the pool matches exit country $wantCc (${candidates.size} nodes, e.g. ${candidates.take(3).joinToString { it.name }}). Paste links for $wantCc in settings or change exit location.")
                        }
                        matched
                    } else candidates
                    log(engine, "Parsed ${pool.size} SHARD nodes; racing TCP reachability…")
                    val ranked = raceCandidates(pool)
                    require(ranked.isNotEmpty()) { "None of ${pool.size} SHARD nodes answered TCP handshake" }
                    log(engine, "${ranked.size} nodes TCP-reachable; launching Xray SHARD pool on 127.0.0.1:$port (upstreamPort=$upPort)")
                    val cfgFile = File(workDir, "shard-config.json")
                    val batchSize = 8
                    val batches = if (ranked.size <= batchSize) listOf(ranked) else listOf(ranked.take(batchSize)) + ranked.drop(batchSize).chunked(batchSize)
                    var lastErr = ""
                    var verified: String? = null
                    var exitOk = false
                    val maxRounds = maxOf(3, batches.size.coerceAtMost(6))
                    for (round in 0 until maxRounds) {
                        val chosen = batches[round % batches.size]
                        cfgFile.writeText(ShardPoolBuilder.buildClientConfig(chosen, port, upPort))
                        val p = spawnProcess(engine, listOf(exe.absolutePath, "run", "-c", cfgFile.absolutePath), workDir, extraEnv)
                        synchronized(this) { processes.getOrPut(engine.key) { mutableListOf() }.add(p) }
                        val ready = withContext(Dispatchers.IO) { waitForSocksAndHttps(engine, p, port, 30_000L) }
                        val loc = parseTraceLoc(ready.second)
                        val mismatch = ready.first && isExit && !ExitLocCheck.matches(wantCc, loc)
                        if (ready.first && !mismatch) {
                            verified = ready.second
                            exitOk = true
                            break
                        }
                        lastErr = if (mismatch) "exit country $loc does not match requested $wantCc (shard batch ${round + 1})" else ready.second
                        synchronized(this) { processes[engine.key]?.remove(p) }
                        markStopping(pidOf(p))
                        runCatching { p.destroy() }
                        runCatching { p.waitFor(2, TimeUnit.SECONDS) }
                        runCatching { if (p.isAlive) p.destroyForcibly() }
                        log(engine, "SHARD batch ${round + 1} rejected ($lastErr); rotating node subset…")
                    }
                    if (verified == null) {
                        if (wantCc != null && lastErr.contains("does not match requested") && !allowLocMismatch) {
                            throw IllegalStateException("SHARD exit country mismatch: wanted $wantCc, got ${lastErr.substringAfter("exit country ").substringBefore(" does not")}")
                        }
                        throw IllegalStateException("SHARD HTTPS tunnel verification failed: ${lastErr.take(200)}")
                    }
                    finishConnected(engine, port, verified!!, exitDetail(engine, isExit, chainSummary), options, isExit, allowLocMismatch, exitOk)
                }

                EngineId.LANTERN -> {
                    require(upstreamUrl.isBlank()) { "Lantern core has no native upstream-chain flag. Use Lantern as an underlay (chain another engine over Lantern) or choose a different chain order." }
                    val exe = nativeExe(engine.binaryName)
                    val (ok, info) = runAndVerify(listOf(exe.absolutePath, "-socks", "127.0.0.1:$port", "-dir", workDir.absolutePath), timeoutFor(EngineId.LANTERN))
                    if (!ok) throw IllegalStateException(info)
                    finishConnected(engine, port, info, exitDetail(engine, isExit, chainSummary))
                }

                EngineId.TOR -> {
                    val mode = options.torMode.lowercase().ifBlank { "obfs4" }
                    val bridges = TorRuntime.resolveBridgeSet(mode, options.torCustomBridges)
                    var ptListeners: Map<String, String> = emptyMap()
                    if (bridges.isNotEmpty()) {
                        val transports = bridges.map { it.substringBefore(' ') }.distinct()
                        log(engine, "Starting Lyrebird PT for ${transports.joinToString()} (${bridges.size} bridges, upstream=${upstreamUrl.ifBlank { "none" }})")
                        val pt = withContext(Dispatchers.IO) { TorRuntime.startManagedPt(context, workDir, transports, upstreamUrl, { msg -> log(engine, msg) }) }
                        synchronized(this) { ptSessions.getOrPut(engine.key) { mutableListOf() }.add(pt) }
                        ptListeners = pt.listeners
                    }
                    val torrc = TorRuntime.writeTorrc(workDir, port, mode, options.torCustomBridges, ptListeners, upstreamUrl, options.torExitNodes)
                    val exe = nativeExe(engine.binaryName)
                    log(engine, "Launching Tor ${if (bridges.isEmpty()) "direct" else mode} mode (upstream=${upstreamUrl.ifBlank { "none" }})")
                    val (ok, info) = runAndVerify(listOf(exe.absolutePath, "-f", torrc.absolutePath), if (mode == "meek" || mode == "snowflake") 150_000L else timeoutFor(EngineId.TOR))
                    if (!ok) throw IllegalStateException(info)
                    finishConnected(engine, port, info, exitDetail(engine, isExit, chainSummary) + (options.torExitNodes.takeIf { it.isNotBlank() }?.let { " • ExitNodes $it (Strict)" } ?: ""), options, isExit, true)
                }

                EngineId.SINGBOX -> {
                    val exe = nativeExe(engine.binaryName)
                    if (options.singBoxProtocol.lowercase() == "outline") {
                        require(upstreamUrl.isBlank()) { "Outline mobileproxy mode has no generic SOCKS upstream flag. Use Outline as an underlay or choose sing-box mode with detour chaining." }
                        log(engine, "Starting Outline mobileproxy stealth proxy with transport '${options.outlineTransport}'")
                        val (ok, info) = runAndVerify(listOf(exe.absolutePath, "--mode", "outline", "--listen", "127.0.0.1:$port",
                            "--transport", options.outlineTransport.ifBlank { "split:3|tlsfrag:5" }), timeoutFor(EngineId.SINGBOX))
                        if (!ok) throw IllegalStateException(info)
                        finishConnected(engine, port, info, exitDetail(engine, isExit, chainSummary), options, isExit, true)
                    } else {
                        val cfgText = SingBoxProfileBuilder.buildConfig(
                            input = options.singBoxLinks, port = port, defaultProtocol = options.singBoxProtocol,
                            password = options.password, serverAddress = options.peer, chainUpstream = upstreamUrl,
                            region = options.region
                        )
                        val cfgFile = File(workDir, "singbox-config.json").apply { writeText(cfgText) }
                        log(engine, "Launching sing-box (protocol=${options.singBoxProtocol}, chain=${upstreamUrl.ifBlank { "none" }})")
                        val (ok, info) = runAndVerify(listOf(exe.absolutePath, "--mode", "singbox", "--config", cfgFile.absolutePath), timeoutFor(EngineId.SINGBOX))
                        if (!ok) throw IllegalStateException(info)
                        finishConnected(engine, port, info, exitDetail(engine, isExit, chainSummary), options, isExit, allowLocMismatch)
                    }
                }

                EngineId.ANYTLS -> {
                    val exe = nativeExe(engine.binaryName)
                    val links = options.singBoxLinks.ifBlank { options.customShardLinks }
                    val cfgText = SingBoxProfileBuilder.buildConfig(
                        input = links, port = port, defaultProtocol = "anytls",
                        password = options.password, serverAddress = options.peer, chainUpstream = upstreamUrl,
                        region = options.region
                    )
                    val cfgFile = File(workDir, "anytls-singbox.json").apply { writeText(cfgText) }
                    log(engine, "Launching AnyTLS via sing-box core on 127.0.0.1:$port (chain=${upstreamUrl.ifBlank { "none" }})")
                    val (ok, info) = runAndVerify(listOf(exe.absolutePath, "--mode", "singbox", "--config", cfgFile.absolutePath), timeoutFor(EngineId.ANYTLS))
                    if (!ok) throw IllegalStateException(info)
                    finishConnected(engine, port, info, exitDetail(engine, isExit, chainSummary), options, isExit, allowLocMismatch)
                }

                EngineId.PNIFOX_CORE -> {
                    val exe = nativeExe(engine.binaryName)
                    val cc = options.region.trim().uppercase().takeIf { it.matches(Regex("^[A-Z]{2}$")) }
                    val args = PnifoxArgs.build(
                        exePath = exe.absolutePath, port = port, workDir = workDir.absolutePath,
                        mode = options.pnifoxMode, country = cc,
                        bypassIran = VpnPrefs.iranBypassEnabled(context), upstreamUrl = upstreamUrl
                    )
                    log(engine, "Launching PNIFOX Core (${options.pnifoxMode}${cc?.let { ", country=$it" } ?: ""}) on 127.0.0.1:$port" +
                        if (PnifoxArgs.usesGlobalCleanExit(options.pnifoxMode)) " • global-clean-exit=true (all non-Iran traffic exits abroad)" else "")
                    val (ok, info) = runAndVerify(args, timeoutFor(EngineId.PNIFOX_CORE))
                    if (!ok) throw IllegalStateException(info)
                    finishConnected(engine, port, info, exitDetail(engine, isExit, chainSummary), options, isExit, allowLocMismatch)
                }

                EngineId.OPERA_VPN -> {
                    val operaExe = nativeExe(engine.binaryName)
                    val httpPort = port + 100
                    val country = operaRegion(options.region.ifBlank { options.exitLoc })
                    val operaArgs = mutableListOf(
                        operaExe.absolutePath, "-bind-address", "127.0.0.1:$httpPort", "-country", country,
                        "-server-selection", "fastest", "-init-retries", "0", "-timeout", "20s",
                        "-bootstrap-dns", OPERA_BOOTSTRAP_DNS
                    )
                    if (upstreamUrl.isNotBlank()) {
                        val socksUrl = TorRuntime.upstreamUrl(upstreamUrl, "socks5")
                        operaArgs.addAll(listOf("-proxy", socksUrl, "-api-proxy", socksUrl))
                    }
                    log(engine, "Launching Opera VPN Surfeasy HTTP proxy on 127.0.0.1:$httpPort (country=$country, chain=${upstreamUrl.ifBlank { "none" }})")
                    val operaProc = spawnProcess(engine, operaArgs, workDir, extraEnv)
                    synchronized(this) { processes.getOrPut(engine.key) { mutableListOf() }.add(operaProc) }
                    val httpReady = withContext(Dispatchers.IO) { waitForTcpPort(httpPort, operaProc, 35_000L) }
                    if (!httpReady) throw IllegalStateException("Opera VPN HTTP listener did not open on 127.0.0.1:$httpPort (SurfEasy API may be unreachable)")

                    // Bridge Opera's HTTP CONNECT proxy into a local SOCKS5 listener on engine.defaultSocksPort
                    val sbExe = nativeExe("libpnisingbox.so")
                    val bridgeCfg = File(workDir, "opera-socks-bridge.json").apply {
                        writeText(SingBoxProfileBuilder.buildHttpToSocksBridgeConfig(httpPort, port))
                    }
                    val (ok, info) = runAndVerify(listOf(sbExe.absolutePath, "--mode", "singbox", "--config", bridgeCfg.absolutePath), timeoutFor(EngineId.OPERA_VPN))
                    if (!ok) throw IllegalStateException(info)
                    finishConnected(engine, port, info, exitDetail(engine, isExit, chainSummary) + " (SOCKS bridge -> Opera HTTP, region $country)", options, isExit, true)
                }
            }
            Result.success(stateOf(engine))
        } catch (e: Exception) {
            log(engine, "Start failed: ${e.message}")
            stopLocked(engine)
            val msg = e.message ?: "${engine.title} failed to start"
            update(engine) { it.copy(running = false, starting = false, isPrimaryExit = false, error = msg, detail = msg) }
            Result.failure(e)
        }
    }

    /** The exit country to verify against, or null when the preference is not a plain allow-list CC. */
    private fun requestedExitCountry(engine: EngineId, options: EngineOptions): String? {
        val loc = options.exitLoc.ifBlank { if (engine == EngineId.AETHER) options.aetherExitLoc else "" }
        if (loc.isNotBlank()) return ExitLocCheck.requestedCountry(loc)
        return when (engine) {
            EngineId.SHARD, EngineId.SINGBOX, EngineId.ANYTLS, EngineId.PNIFOX_CORE -> ExitLocCheck.requestedCountry(options.region)
            EngineId.TOR -> ExitLocCheck.requestedCountry(options.torExitNodes)
            else -> null
        }
    }

    private fun parseTraceLoc(traceInfo: String): String =
        Regex("(?m)^loc=([^\\r\\n]+)").find(traceInfo)?.groupValues?.get(1)?.trim()?.uppercase().orEmpty()

    private fun exitDetail(engine: EngineId, isExit: Boolean, chainSummary: String): String =
        if (isExit) "Exit active via $chainSummary (SOCKS 127.0.0.1:${engine.defaultSocksPort})"
        else "Chain underlay running on 127.0.0.1:${engine.defaultSocksPort}"

    /**
     * Publishes the verified exit. When the exit hop is reached with a plain country request (e.g. "DE"),
     * the Cloudflare trace `loc=` is compared with it; a mismatch fails the start unless [allowLocMismatch]
     * (engines whose location switch is only approximate, like Opera's 4 regions) or [exitVerified] is set.
     */
    private suspend fun finishConnected(
        engine: EngineId, port: Int, traceInfo: String, detail: String,
        options: EngineOptions = EngineOptions(), isExit: Boolean = false, allowLocMismatch: Boolean = false,
        exitVerified: Boolean = false
    ) {
        var ip = Regex("(?m)^ip=([^\\r\\n]+)").find(traceInfo)?.groupValues?.get(1)?.trim().orEmpty()
        var loc = parseTraceLoc(traceInfo)
        var trusted = exitVerified
        val want = if (isExit) requestedExitCountry(engine, options) else null
        // Engines that cannot report the exit via their own SOCKS port (e.g. Opera's bridged HTTP proxy, the SHARD
        // balancer without observatory data) are verified THROUGH the live TUN: the phone's traffic is the exit.
        if (isExit && loc.isBlank() && AetherVpnService.state.value.connected) {
            val viaTun = runCatching { probeViaTun() }.getOrNull().orEmpty()
            val tunLoc = parseTraceLoc(viaTun)
            if (tunLoc.isNotBlank()) {
                loc = tunLoc
                trusted = false
                ip = ip.ifBlank { Regex("(?m)^ip=([^\\r\\n]+)").find(viaTun)?.groupValues?.get(1)?.trim().orEmpty() }
            }
        }
        var finalDetail = detail
        if (isExit && want != null && !trusted && !ExitLocCheck.matches(want, loc)) {
            val msg = "Exit country mismatch: requested $want but the exit IP is in ${loc.ifBlank { "?" }} (${ip.ifBlank { "?" }})"
            log(engine, "⚠ $msg")
            if (!allowLocMismatch) {
                // Caller turns the exception into a failed state; do not publish running=true.
                update(engine) { it.copy(running = false, starting = false, isPrimaryExit = false, exitIp = ip, exitCountry = loc, error = msg, detail = msg) }
                throw IllegalStateException(msg)
            }
            finalDetail = "$detail • ⚠ $msg"
        }
        update(engine) {
            it.copy(running = true, starting = false, socksPort = port, detail = finalDetail, exitIp = ip, exitCountry = loc,
                error = null, startedAt = System.currentTimeMillis())
        }
        log(engine, "Connected & HTTPS-verified! Exit IP=${ip.ifBlank { "ok" }} country=${loc.ifBlank { "?" }}")
    }

    private fun spawnProcess(engine: EngineId, cmd: List<String>, workDir: File, env: Map<String, String>): Process {
        val pb = ProcessBuilder(cmd).directory(workDir).redirectErrorStream(true)
        pb.environment().putAll(env)
        pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
        val p = pb.start()
        Thread {
            try {
                p.inputStream.bufferedReader().useLines { lines -> lines.forEach { line -> log(engine, line) } }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; name = "${engine.key}-log-${pidOf(p)}" }.start()
        // Watch unexpected process death -> fail-closed so traffic never silently reverts or blackholes.
        Thread {
            val code = runCatching { p.waitFor() }.getOrDefault(-999)
            val stillTracked = synchronized(this@MultiEngineManager) { processes[engine.key]?.contains(p) == true }
            if (stillTracked && !stoppingIntentionally.contains(pidOf(p))) {
                log(engine, "Process exited unexpectedly (code $code); stopping chain/VPN for fail-closed safety")
                scope.launch {
                    opMutex.withLock {
                        val anyOtherTracked = synchronized(this@MultiEngineManager) { processes[engine.key]?.contains(p) == true }
                        if (anyOtherTracked) {
                            stopAllManagedLocked()
                            activeChainMembers = emptyList()
                            if (AetherVpnService.state.value.connected) AetherVpnService.stopService(context)
                            update(engine) { s -> s.copy(running = false, starting = false, isPrimaryExit = false, error = "${engine.title} exited unexpectedly (code $code)", detail = "Stopped after core exit") }
                            runCatching { onAllStopped?.invoke() }
                        }
                    }
                }
            }
        }.apply { isDaemon = true; name = "${engine.key}-watch-${pidOf(p)}" }.start()
        return p
    }

    private fun isSocksTcpOpen(port: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) }
        true
    }.getOrDefault(false)

    private suspend fun waitForTcpPort(port: Int, proc: Process, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            if (runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) }; true }.getOrDefault(false)) return true
            delay(1000)
        }
        return false
    }

    /** Cloudflare trace fetched through the Android System VPN (no explicit proxy): what the phone's traffic really exits as. */
    private suspend fun probeViaTun(): String? {
        val client = HttpClients.proxiedBuilder(null, 6, 8).callTimeout(12, TimeUnit.SECONDS).build()
        return try {
            val u = "https://www.cloudflare.com/cdn-cgi/trace?nocache=${System.currentTimeMillis()}"
            val r = client.newCall(Request.Builder().url(u).header("User-Agent", "Mozilla/5.0").header("Cache-Control", "no-cache").build()).awaitResponse()
            r.use { resp -> if (resp.isSuccessful) runCatching { resp.body?.string().orEmpty() }.getOrDefault("").ifBlank { null } else null }
        } catch (_: Exception) {
            null
        } finally {
            client.dispatcher.cancelAll()
        }
    }

    private suspend fun probeViaSocks(port: Int): String? {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
        val client = HttpClients.proxiedBuilder(proxy, 7, 10).callTimeout(14, TimeUnit.SECONDS).build()
        val urls = listOf("https://www.cloudflare.com/cdn-cgi/trace?nocache=${System.currentTimeMillis()}", "https://www.gstatic.com/generate_204")
        for (u in urls) {
            try {
                val r = client.newCall(Request.Builder().url(u).header("User-Agent", "Mozilla/5.0").header("Cache-Control", "no-cache").build()).awaitResponse()
                r.use { resp ->
                    if (resp.isSuccessful) {
                        val body = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                        return if (body.isNotBlank()) body else "204"
                    }
                }
            } catch (_: Exception) {}
        }
        client.dispatcher.cancelAll()
        return null
    }

    private suspend fun waitForSocksAndHttps(engine: EngineId, proc: Process, port: Int, timeoutMs: Long, label: String = engine.title): Pair<Boolean, String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastMsg = "Timed out after ${timeoutMs / 1000}s waiting for verified SOCKS tunnel"
        var nextProbeLog = 0L
        while (System.currentTimeMillis() < deadline) {
            // The supported stop path cancels this coroutine (startWithSystemVpn is cancelled on stop) — bail out at once.
            currentCoroutineContext().ensureActive()
            if (!proc.isAlive) {
                val code = runCatching { proc.exitValue() }.getOrDefault(-1)
                val tail = stateOf(engine).logs.takeLast(12).joinToString(" | ")
                return false to "$label exited early (code $code). $tail"
            }
            if (isSocksTcpOpen(port)) {
                val trace = try { probeViaSocks(port) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (trace != null) return true to trace
                lastMsg = "Local SOCKS port $port is open, but HTTPS traffic is not passing through upstream yet"
            }
            val now = System.currentTimeMillis()
            if (now >= nextProbeLog) {
                log(engine, if (isSocksTcpOpen(port)) "SOCKS port open — verifying end-to-end HTTPS egress…" else "Waiting for engine local SOCKS listener on port $port…")
                nextProbeLog = now + 20_000L
            }
            delay(2000)
        }
        val tail = stateOf(engine).logs.takeLast(10).joinToString(" | ")
        return false to "$lastMsg. Logs: ${tail.take(350)}"
    }

    private suspend fun loadShardPoolLinks(engine: EngineId, options: EngineOptions, fetchProxy: Proxy? = null): String {
        if (options.customShardLinks.trim().isNotBlank()) return options.customShardLinks
        val workDir = File(context.filesDir, "engine-work/${engine.key}").apply { mkdirs() }
        val cache = File(workDir, "remote-nodes.txt")
        if (options.refreshShardRemote) {
            try {
                val client = HttpClients.proxiedBuilder(fetchProxy, 8, 12).callTimeout(18, TimeUnit.SECONDS).build()
                val body = client.newCall(Request.Builder().url(SHARD_REMOTE_URL).build()).awaitResponse().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
                    r.body?.string().orEmpty()
                }
                if (body.contains("vless://") || body.contains("trojan://")) {
                    cache.writeText(body)
                    log(engine, "Refreshed ${body.length} bytes of SHARD nodes from MSN-GUARD remote pool")
                    return body
                }
            } catch (e: Exception) {
                log(engine, "Remote SHARD refresh failed (${e.message}); falling back to local cache/seed")
            }
        }
        if (cache.exists() && cache.length() > 200) return cache.readText()
        return context.assets.open("shard_seed.txt").bufferedReader().use { it.readText() }
    }

    private suspend fun raceCandidates(candidates: List<ShardCandidate>): List<ShardCandidate> = coroutineScope {
        val sem = Semaphore(40)
        candidates.map { c ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val t0 = System.currentTimeMillis()
                    val ok = runCatching {
                        Socket().use { s -> s.connect(InetSocketAddress(c.host, c.port), 2200) }
                        true
                    }.getOrDefault(false)
                    if (ok) c to (System.currentTimeMillis() - t0) else null
                }
            }
        }.awaitAll().filterNotNull().sortedBy { it.second }.map { it.first }
    }

    suspend fun stop(engine: EngineId): Result<Unit> = withContext(Dispatchers.IO) {
        startGeneration.incrementAndGet()
        // Synchronous process kill immediately (does not wait on start mutex).
        val toStop = mutableSetOf(engine.key)
        val currentUpstreams = synchronized(this) { upstreamEngineOf.toMap() }
        var changed = true
        while (changed) {
            changed = false
            for ((overlay, underlay) in currentUpstreams) {
                if (underlay in toStop && overlay !in toStop) { toStop.add(overlay); changed = true }
            }
        }
        val vpnInvolved = currentVpnChainMembers.any { it in toStop } || (currentVpnChainMembers.isEmpty() && AetherVpnService.state.value.connected)
        if (vpnInvolved) {
            AetherVpnService.stopService(context)
            return@withContext Result.success(Unit)
        }
        for (key in toStop.reversed()) EngineId.fromKey(key)?.let { stopLocked(it) }
        activeChainMembers = activeChainMembers.filter { it !in toStop }
        if (activeChainMembers.isEmpty()) runCatching { onAllStopped?.invoke() }
        Result.success(Unit)
    }

    private fun stopAllManagedLocked() {
        EngineId.entries.forEach { stopLocked(it) }
        activeChainMembers = emptyList()
        synchronized(this) { upstreamEngineOf.clear() }
    }

    suspend fun stopAll() = withContext(Dispatchers.IO) {
        AetherVpnService.stopService(context)
        emergencyStopAllSync()
        Unit
    }

    private fun stopLocked(engine: EngineId) {
        val list: List<Process>
        val pts: List<TorRuntime.PtSession>
        synchronized(this) {
            list = processes.remove(engine.key)?.toList().orEmpty()
            pts = ptSessions.remove(engine.key)?.toList().orEmpty()
            upstreamEngineOf.remove(engine.key)
        }
        pts.forEach { runCatching { it.process.outputStream.close() }; markStopping(pidOf(it.process)); runCatching { it.process.destroy() } }
        list.forEach { p ->
            markStopping(pidOf(p))
            runCatching { p.destroy() }
            if (!p.waitFor(2, TimeUnit.SECONDS)) runCatching { p.destroyForcibly() }
            runCatching { p.inputStream.close() }
            runCatching { p.errorStream.close() }
            runCatching { p.outputStream.close() }
        }
        killStaleForEngine(engine, engine.defaultSocksPort)
        update(engine) { it.copy(running = false, starting = false, isPrimaryExit = false, exitIp = "", exitCountry = "",
            detail = if (it.running || it.starting) "Stopped" else it.detail) }
    }

    private suspend fun awaitServiceStopped(timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (AetherVpnService.instanceAlive && System.currentTimeMillis() < deadline) {
            currentCoroutineContext().ensureActive()
            delay(100)
        }
        delay(150)
    }

    private var vpnEngineJob: Job? = null

    /**
     * Starts a REAL Android System VPN immediately and builds the engine (or chain) behind it.
     * TUN forwards to the final exit engine's SOCKS port. If engine verification fails, VPN TUN is
     * stopped fail-closed so traffic never silently escapes or hangs on a dead proxy.
     */
    suspend fun startWithSystemVpn(engine: EngineId, options: EngineOptions, dns1: String = HevConfig.MAP_DNS_ADDRESS, dns2: String = ""): Result<EngineUiState> = withContext(Dispatchers.IO) {
        val prep = android.net.VpnService.prepare(context)
        if (prep != null) return@withContext Result.failure(VpnPermissionRequiredException())

        // Stop previous service instance and wait until its cleanup finished killing child processes.
        AetherVpnService.stopService(context)
        awaitServiceStopped(8000)
        emergencyStopAllSync()

        val epoch = VpnStopSignal.epoch
        val port = engine.defaultSocksPort
        currentVpnChainMembers = (resolveUnderlays(engine, options) + engine).map { it.key }

        // Engine FIRST, TUN second: the tunnel is only attached once the exit engine is verified to pass
        // HTTPS, so the phone is never parked on a dead local port. A stop tap bumps VpnStopSignal.epoch and
        // cancels this job (startInternal's generation check / ensureActive abort the engine chain immediately).
        val res = try {
            startInternal(engine, options, keepSystemVpn = true)
        } catch (e: CancellationException) {
            // Stopped mid-connect: release the start lock right away and kill whatever hop was launched.
            currentVpnChainMembers = emptyList()
            emergencyStopAllSync()
            log(engine, "VPN start cancelled by user")
            throw e
        }
        val stoppedByUser = VpnStopSignal.epoch != epoch
        if (stoppedByUser || res.isFailure || res.getOrNull()?.running != true) {
            val msg = res.exceptionOrNull()?.message ?: "Engine failed to start"
            log(engine, if (stoppedByUser) "VPN start cancelled by user" else "System VPN chain failed ($msg); tearing down fail-closed")
            emergencyStopAllSync()
            return@withContext Result.failure(IllegalStateException(if (stoppedByUser) "Stopped by user" else msg))
        }

        val mtu = 1500
        AetherVpnService.startService(context, engine.title, "", HevConfig.MAP_DNS_ADDRESS, "", port, mtu)
        // Wait until the TUN is up; abort within ~200 ms of a stop request (VpnStopSignal.epoch changes).
        var vpnState: VpnUiState? = null
        withTimeoutOrNull(25_000L) {
            while (true) {
                val st = AetherVpnService.state.value
                if ((st.connected && st.serverName == engine.title) || st.error != null) { vpnState = st; break }
                if (VpnStopSignal.epoch != epoch) break
                delay(150)
            }
        }
        if (vpnState?.connected != true) {
            val stoppedByUser = VpnStopSignal.epoch != epoch
            AetherVpnService.stopService(context)
            awaitServiceStopped(5000)
            emergencyStopAllSync()
            return@withContext Result.failure(IllegalStateException(if (stoppedByUser) "Stopped by user" else (vpnState?.error ?: "Android VPN interface failed to establish")))
        }

        // A stop tap that raced with the final TUN-up poll must still win: never leave a tunnel up after stop.
        if (VpnStopSignal.epoch != epoch) {
            AetherVpnService.stopService(context)
            awaitServiceStopped(5000)
            emergencyStopAllSync()
            return@withContext Result.failure(IllegalStateException("Stopped by user"))
        }

        update(engine) {
            it.copy(detail = "System VPN (TUN) active → ${chainLabel(options, engine)} • SOCKS 127.0.0.1:$port", isPrimaryExit = true)
        }
        Result.success(stateOf(engine).copy(running = true, socksPort = port))
    }

    private fun chainLabel(options: EngineOptions, exit: EngineId): String {
        val under = resolveUnderlays(exit, options)
        return (under + exit).joinToString(" → ") { it.title }
    }

    /**
     * Automatic Aether key management: runs the bundled Aether core with `--register masque` so the
     * core enrolls a fresh WARP/MASQUE identity and saves it to aether-masque.toml (plus a WG one).
     * Returns the identity path on success.
     */
    suspend fun registerAetherIdentity(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val exe = nativeExe(EngineId.AETHER.binaryName)
            val workDir = File(context.filesDir, "engine-work/${EngineId.AETHER.key}").apply { mkdirs() }
            val masqueCfg = File(workDir, "aether-masque.toml")
            val wgCfg = File(workDir, "aether-wg.toml")
            val args = mutableListOf(
                exe.absolutePath, "--register", "masque", "--config", wgCfg.absolutePath,
                "--masque-config", masqueCfg.absolutePath,
                "--scan", "turbo"
            )
            if (VpnPrefs.iranBypassEnabled(context)) {
                val iranList = (IranBypass.cidrs(context) + listOf("domain:ir", "domain:xn--mgba3a4f16a")).joinToString(",")
                args.addAll(listOf("--route-direct", iranList))
            }
            val env = hashMapOf(
                "HOME" to workDir.absolutePath,
                "TMPDIR" to workDir.absolutePath,
                "SSL_CERT_DIR" to "/system/etc/security/cacerts:/apex/com.android.conscrypt/cacerts"
            )
            val proc = spawnProcess(EngineId.AETHER, args, workDir, env)
            val done = withContext(Dispatchers.IO) { proc.waitFor(60, TimeUnit.SECONDS) }
            if (!done) runCatching { proc.destroyForcibly() }
            check(masqueCfg.exists() && masqueCfg.length() > 0) {
                "Registration did not produce an identity file (exit=${runCatching { proc.exitValue() }.getOrDefault(-1)})"
            }
            masqueCfg.absolutePath
        }
    }

    suspend fun stopSystemVpn(engine: EngineId): Result<Unit> {
        vpnEngineJob?.cancel()
        vpnEngineJob = null
        AetherVpnService.stopService(context)
        emergencyStopAllSync()
        awaitServiceStopped(8000)
        return Result.success(Unit)
    }

    // ------------------------------------------------------------------
    // Best engine / healthiest exit IP selection
    // ------------------------------------------------------------------

    /**
     * "Auto Best Engine": tries the engines that can be probed without extra user input, measures the
     * real HTTPS round-trip latency through each engine's SOCKS5 exit, reads the exit IP/country and
     * scores IP health (latency, verify co-location, Cloudflare trace confirmation). The engine with
     * the highest score — i.e. lowest latency + healthiest exit IP — is returned.
     *
     * Engines with custom/credentials options (AnyTLS password, sing-box links) and Tor (too slow)
     * are skipped. The probe always tears down what it started before returning.
     */
    suspend fun pickBestEngine(optionsByEngine: Map<EngineId, EngineOptions>): BestEngineResult? = withContext(Dispatchers.IO) {
        // Do not disturb a running tunnel: the caller is choosing the next engine to start.
        val candidates = listOf(EngineId.SHARD, EngineId.AETHER, EngineId.PSIPHON, EngineId.LANTERN, EngineId.PNIFOX_CORE, EngineId.OPERA_VPN)
        var best: BestEngineResult? = null
        for (engine in candidates) {
            val opts = optionsByEngine[engine] ?: EngineOptions()
            if (engine == EngineId.SINGBOX && opts.singBoxLinks.isBlank() && opts.singBoxProtocol != "outline") continue
            if (engine == EngineId.ANYTLS && opts.singBoxLinks.isBlank() && opts.peer.isBlank()) continue
            val result = runCatching { probeEngine(engine, opts) }.getOrNull() ?: continue
            if (best == null || result.healthScore > best.healthScore ||
                (result.healthScore == best.healthScore && result.latencyMs < best.latencyMs)) {
                best = result
            }
        }
        runCatching { emergencyStopAllSync() }
        best
    }

    /** Starts one engine as Proxy-Only, probes its exit, then stops it. */
    private suspend fun probeEngine(engine: EngineId, opts: EngineOptions): BestEngineResult? {
        if (evalStatusProbeFailed(engine)) return null
        val r = startInternal(engine, opts.copy(chainUnderlays = emptyList(), chainUpstream = ""), keepSystemVpn = false)
        val st = r.getOrNull() ?: return null
        if (!st.running) return null
        val port = st.socksPort
        val startedAt = System.currentTimeMillis()
        // Measure the HTTPS request latency through the exit SOCKS proxy.
        val probe = probeSocksTiming(port)
        if (probe == null) { runCatching { stopLocked(engine) }; return null }
        val (latencyMs, trace) = probe
        val exitIp = st.exitIp.ifBlank { Regex("(?m)^ip=([^\r\n]+)").find(trace)?.groupValues?.get(1)?.trim().orEmpty() }
        val exitCc = st.exitCountry.ifBlank { Regex("(?m)^loc=([^\r\n]+)").find(trace)?.groupValues?.get(1)?.trim()?.uppercase().orEmpty() }
        val health = ipHealthScore(latencyMs, exitCc, trace)
        runCatching { stopLocked(engine) }
        return BestEngineResult(
            engine = engine, latencyMs = latencyMs, exitIp = exitIp, exitCountry = exitCc, healthScore = health,
            detail = "probe took ${System.currentTimeMillis() - startedAt} ms"
        )
    }

    /** Returns true when the engine cannot be auto-probed (needs credentials/links that are not configured). */
    private fun evalStatusProbeFailed(engine: EngineId): Boolean = when (engine) {
        EngineId.ANYTLS -> true
        EngineId.SINGBOX -> true
        EngineId.TOR -> true
        else -> false
    }

    /** Measures the HTTPS round-trip time through the local SOCKS port and returns (ms, body). */
    private suspend fun probeSocksTiming(port: Int): Pair<Long, String>? {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
        val client = HttpClients.proxiedBuilder(proxy, 5, 6).callTimeout(12, TimeUnit.SECONDS).build()
        val url = "https://www.cloudflare.com/cdn-cgi/trace?nocache=${System.currentTimeMillis()}"
        val t0 = System.currentTimeMillis()
        return try {
            val r = client.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").header("Cache-Control", "no-cache").build()).awaitResponse()
            r.use { resp ->
                if (!resp.isSuccessful) return null
                val body = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                val ms = System.currentTimeMillis() - t0
                if (body.isNotBlank()) ms to body else null
            }
        } catch (_: Exception) { null } finally { client.dispatcher.cancelAll() }
    }

    /**
     * Health score 0..100 from latency + exit co-location consistency. The Cloudflare trace `loc`
     * may differ from the geolocation country due to anycast, so a mismatch only costs a small penalty.
     */
    private fun ipHealthScore(latencyMs: Long, exitCc: String, trace: String): Int {
        var score = 100
        score -= when {
            latencyMs <= 150 -> 0
            latencyMs <= 400 -> 10
            latencyMs <= 800 -> 25
            latencyMs <= 1500 -> 45
            else -> 70
        }
        val traceLoc = Regex("(?m)^loc=([^\r\n]+)").find(trace)?.groupValues?.get(1)?.trim()?.uppercase().orEmpty()
        if (exitCc.isNotBlank() && traceLoc.isNotBlank() && exitCc != traceLoc) score -= 15
        if (trace.contains("h=")) score -= 5 // known proxy/CDN edge hint is worse than a clean trace
        return score.coerceIn(0, 100)
    }
}

/**
 * PNIFOX Core (`libpnifoxcore.so`, pni-vpn) argument builder — verified against the Go core flags:
 *  -mode proxy -bind -http-bind -identity -gateway-cache -psiphon-cache -bypass-iran -allow-direct-fallback
 *  -fragment -stun-preamble -native-masque -masque-transport -mim -foreign-ip -country -global-clean-exit
 *  -psiphon-fallback -upstream-socks
 *
 * `-global-clean-exit=true` is essential: without it only AI/clean-exit domains use the clean
 * foreign-IP / MiM lane and everything else quietly exits through the IR WARP fast lane, so the
 * exit country never changes.
 */
object PnifoxArgs {
    fun usesGlobalCleanExit(mode: String): Boolean = mode.lowercase() in setOf("foreign_ip", "mim")

    private fun pathIn(dir: String, name: String): String =
        if (dir.isBlank()) name else if (dir.endsWith("/")) dir + name else "$dir/$name"

    fun build(
        exePath: String,
        port: Int,
        workDir: String,
        mode: String,
        country: String? = null,
        bypassIran: Boolean = true,
        upstreamUrl: String = ""
    ): List<String> {
        val args = mutableListOf(
            exePath, "-mode", "proxy", "-bind", "127.0.0.1:$port",
            "-http-bind", "127.0.0.1:${port + 100}",
            "-identity", pathIn(workDir, "pnifox-identity.json"),
            "-gateway-cache", pathIn(workDir, "gateway-cache.json"),
            "-psiphon-cache", pathIn(workDir, "psiphon-cache"),
            "-bypass-iran=$bypassIran", "-allow-direct-fallback=false", "-fragment=true", "-stun-preamble=true"
        )
        when (mode.lowercase()) {
            "mim" -> args.addAll(listOf("-native-masque=true", "-mim=true", "-psiphon-fallback=false", "-global-clean-exit=true"))
            "foreign_ip" -> {
                args.addAll(listOf("-native-masque=true", "-foreign-ip=true", "-psiphon-fallback=true", "-global-clean-exit=true"))
                val cc = country?.trim()?.uppercase().orEmpty()
                if (cc.matches(Regex("^[A-Z]{2}$"))) args.addAll(listOf("-country", cc))
            }
            else -> args.addAll(listOf("-native-masque=true", "-masque-transport", "auto", "-psiphon-fallback=true"))
        }
        if (upstreamUrl.isNotBlank()) args.addAll(listOf("-upstream-socks", TorRuntime.upstreamUrl(upstreamUrl, "socks5")))
        return args
    }
}
