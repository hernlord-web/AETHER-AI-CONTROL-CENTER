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
    LANTERN("lantern", "Lantern", 18314, "liblantern_core.so");

    companion object {
        fun fromKey(k: String): EngineId? = entries.firstOrNull { it.key == k || it.name.equals(k, true) }
    }
}

data class EngineOptions(
    val transport: String = "masque",       // Aether: masque, masque_h2, wg, gool, gool_classic, mim
    val peer: String = "",                   // Aether: optional host:port
    val chainUpstream: String = "",          // Aether: optional socks5://host:port upstream chain
    val region: String = "",                 // Psiphon: 2-letter egress region (US, DE, NL, ...)
    val psiphonShape: String = "auto",       // Psiphon: auto, cdn, direct
    val customShardLinks: String = "",       // SHARD: pasted links override pool
    val refreshShardRemote: Boolean = true   // SHARD: fetch latest MSN-GUARD pool from GitHub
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
    val logs: List<String> = emptyList()
)

/**
 * Runs the four real native cores bundled in jniLibs:
 *  - Aether (CluvexStudio/aether WARP MASQUE/WireGuard/Gool/MIM)
 *  - Psiphon (psiphon-tunnel-core console client, MSN-GUARD config & server entries)
 *  - SHARD (Xray core pool with fm / cs / fp finalmask & cipher suite parameters)
 *  - Lantern (getlantern/radiance Go core with local SOCKS/HTTP inbound)
 */
class MultiEngineManager(private val context: Context) {
    companion object {
        private const val PSIPHON_URL = "https://s3.amazonaws.com//psiphon/web/mjr4-p23r-puwl/server_list_compressed"
        private val PSIPHON_LIST_URL_B64 = "aHR0cHM6Ly9zMy5hbWF6b25hd3MuY29tLy9wc2lwaG9uL3dlYi9tanI0LXAyM3ItcHV3bC9zZXJ2ZXJfbGlzdF9jb21wcmVzc2Vk"
        private const val PSIPHON_SIGN_PUBKEY = "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="
        private const val SHARD_REMOTE_URL = "https://raw.githubusercontent.com/mbm110/MSN-GUARD/master/remote/shard-nodes.txt"

        private val PSIPHON_NON_INPROXY = listOf(
            "SSH", "OSSH", "TLS-OSSH", "UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH",
            "UNFRONTED-MEEK-SESSION-TICKET-OSSH", "QUIC-OSSH", "SHADOWSOCKS-OSSH",
            "FRONTED-MEEK-OSSH", "FRONTED-MEEK-CDN-OSSH", "FRONTED-MEEK-HTTP-OSSH",
            "FRONTED-MEEK-CDN-HTTP-OSSH", "FRONTED-MEEK-QUIC-OSSH", "FRONTED-MEEK-CDN-QUIC-OSSH"
        )
        private val PSIPHON_CDN = listOf("FRONTED-MEEK-CDN-OSSH", "FRONTED-MEEK-CDN-HTTP-OSSH", "FRONTED-MEEK-CDN-QUIC-OSSH")
        private val PSIPHON_CHAINED = listOf(
            "SSH", "OSSH", "TLS-OSSH", "UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH",
            "UNFRONTED-MEEK-SESSION-TICKET-OSSH", "SHADOWSOCKS-OSSH", "FRONTED-MEEK-OSSH",
            "FRONTED-MEEK-CDN-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-CDN-HTTP-OSSH"
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opMutex = Mutex()
    private val processes = HashMap<String, Process>()
    private val ports = HashMap<String, Int>().apply { EngineId.entries.forEach { put(it.key, it.defaultSocksPort) } }

    private val _states = MutableStateFlow(EngineId.entries.associate { it.key to EngineUiState(it.key, socksPort = it.defaultSocksPort) })
    val states: StateFlow<Map<String, EngineUiState>> = _states.asStateFlow()

    fun stateOf(engine: EngineId): EngineUiState = _states.value[engine.key] ?: EngineUiState(engine.key, socksPort = engine.defaultSocksPort)

    fun isRunning(engine: EngineId): Boolean = processes[engine.key]?.let { it.isAlive } == true && stateOf(engine).running

    private fun update(engine: EngineId, transform: (EngineUiState) -> EngineUiState) {
        _states.value = _states.value + (engine.key to transform(_states.value[engine.key] ?: EngineUiState(engine.key, socksPort = engine.defaultSocksPort)))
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

    /** Kill orphaned engine processes of our own UID left over from a previous app process death. */
    private fun killStaleProcesses(binaryName: String, excludePid: Int = -1) {
        val myUid = android.os.Process.myUid()
        runCatching {
            File("/proc").listFiles { f -> f.name.all { it.isDigit() } }?.forEach { dir ->
                val pid = dir.name.toIntOrNull() ?: return@forEach
                if (pid == android.os.Process.myPid() || pid == excludePid) return@forEach
                val cmd = runCatching { File(dir, "cmdline").readBytes() }.getOrNull() ?: return@forEach
                val first = String(cmd.takeWhile { it != 0.toByte() }.toByteArray(), Charsets.UTF_8)
                if (!first.endsWith("/$binaryName") && first != binaryName) return@forEach
                val status = runCatching { File(dir, "status").readText() }.getOrNull() ?: return@forEach
                val uidLine = status.lineSequence().firstOrNull { it.startsWith("Uid:") } ?: return@forEach
                val u = uidLine.removePrefix("Uid:").trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
                if (u == myUid) {
                    runCatching { android.os.Process.killProcess(pid) }
                }
            }
        }
    }

    fun buildPsiphonConfigJson(port: Int, workDir: File, stateDir: File, region: String, shape: String): String {
        val root = JSONObject()
        root.put("PropagationChannelId", "FFFFFFFFFFFFFFFF")
        root.put("SponsorId", "FFFFFFFFFFFFFFFF")
        root.put("RemoteServerListURLs", JSONArray().put(JSONObject().put("URL", PSIPHON_LIST_URL_B64)))
        root.put("RemoteServerListSignaturePublicKey", PSIPHON_SIGN_PUBKEY)
        root.put("InproxyTunnelProtocolPreferProbability", 0.0)
        root.put("InproxyTunnelProtocolSelectionProbability", 0.0)
        when (shape.lowercase()) {
            "cdn" -> {
                root.put("LimitTunnelProtocols", JSONArray(PSIPHON_CDN))
                root.put("DisableTactics", true)
                root.put("FrontedMeekCDNScanUseBuiltInSpec", true)
            }
            "direct" -> {
                root.put("LimitTunnelProtocols", JSONArray(PSIPHON_NON_INPROXY.filter { !it.startsWith("FRONTED") }))
                root.put("DisableTactics", true)
            }
            else -> root.put("LimitTunnelProtocols", JSONArray(PSIPHON_NON_INPROXY))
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

    suspend fun start(engine: EngineId, options: EngineOptions = EngineOptions()): Result<EngineUiState> = withContext(Dispatchers.IO) {
        opMutex.withLock {
            // One active managed engine at a time unless chaining over another local engine upstream
            if (options.chainUpstream.isBlank()) {
                for (other in EngineId.entries) {
                    if (other != engine) stopLocked(other)
                }
            }
            stopLocked(engine)
            killStaleProcesses(engine.binaryName)

            val port = engine.defaultSocksPort
            ports[engine.key] = port
            _states.value = _states.value + (engine.key to EngineUiState(engine.key, starting = true, socksPort = port, detail = "Starting ${engine.title}…"))
            try {
                val exe = nativeExe(engine.binaryName)
                val workDir = File(context.filesDir, "engine-work/${engine.key}").apply { mkdirs() }
                val args: MutableList<String>
                val extraEnv = hashMapOf(
                    "HOME" to workDir.absolutePath,
                    "TMPDIR" to workDir.absolutePath,
                    "SSL_CERT_DIR" to "/system/etc/security/cacerts:/apex/com.android.conscrypt/cacerts"
                )
                var verifyTimeoutMs = 150_000L

                when (engine) {
                    EngineId.AETHER -> {
                        val t = options.transport.lowercase()
                        args = mutableListOf(exe.absolutePath)
                        when (t) {
                            "wg", "wireguard" -> args.add("--wg")
                            "gool" -> args.add("--gool")
                            "gool_classic" -> args.add("--gool-classic")
                            "mim" -> args.add("--mim")
                            else -> {
                                args.add("--masque")
                                if (t == "masque_h2" || t == "h2") args.add("--h2")
                            }
                        }
                        args.addAll(listOf("--scan", "turbo", "--bind", "127.0.0.1:$port",
                            "--config", File(workDir, "aether-wg.toml").absolutePath,
                            "--masque-config", File(workDir, "aether-masque.toml").absolutePath))
                        if (options.peer.isNotBlank()) args.addAll(listOf("--peer", options.peer.trim()))
                        if (options.chainUpstream.isNotBlank()) {
                            val up = options.chainUpstream.trim().let { if (it.contains("://")) it else "socks5://$it" }
                            args.addAll(listOf("--upstream", up))
                            log(engine, "Chaining Aether upstream via $up")
                        }
                        log(engine, "Starting Aether core transport=$t port=$port (turbo endpoint scan)")
                    }

                    EngineId.PSIPHON -> {
                        val dataRoot = File(workDir, "state").apply { mkdirs() }
                        val entriesFile = File(workDir, "server_entries.txt")
                        if (!entriesFile.exists() || entriesFile.length() < 1000) {
                            context.assets.open("psiphon_server_entries.txt").use { input ->
                                entriesFile.outputStream().use { output -> input.copyTo(output) }
                            }
                        }
                        val configFile = File(workDir, "psiphon-config.json")
                        configFile.writeText(buildPsiphonConfigJson(port, workDir, dataRoot, options.region, options.psiphonShape))
                        args = mutableListOf(
                            exe.absolutePath,
                            "-config", configFile.absolutePath,
                            "-dataRootDirectory", dataRoot.absolutePath,
                            "-serverList", entriesFile.absolutePath
                        )
                        verifyTimeoutMs = 180_000L
                        log(engine, "Starting psiphon-tunnel-core region=${options.region.ifBlank { "auto" }} shape=${options.psiphonShape} port=$port")
                    }

                    EngineId.SHARD -> {
                        val rawLinks = loadShardPoolLinks(engine, options)
                        val candidates = ShardPoolBuilder.parseLinks(rawLinks)
                        require(candidates.isNotEmpty()) { "SHARD pool had no parseable VLESS/Trojan/VMess/SS links" }
                        log(engine, "Parsed ${candidates.size} SHARD nodes; racing TCP reachability…")
                        val ranked = raceCandidates(candidates)
                        require(ranked.isNotEmpty()) { "None of ${candidates.size} SHARD nodes answered TCP handshake" }
                        log(engine, "${ranked.size} nodes TCP-reachable; launching Xray SHARD pool on 127.0.0.1:$port")
                        val cfgFile = File(workDir, "shard-config.json")
                        var chosen: List<ShardPoolBuilder.ShardCandidate> = ranked.take(8)
                        var lastErr = ""
                        var procStarted: Process? = null
                        for (round in 1..3) {
                            cfgFile.writeText(ShardPoolBuilder.buildClientConfig(chosen, port))
                            val p = spawnProcess(engine, listOf(exe.absolutePath, "run", "-c", cfgFile.absolutePath), workDir, extraEnv)
                            procStarted = p
                            val ready = waitForSocksAndHttps(engine, p, port, 30_000L)
                            if (ready.first) {
                                processes[engine.key] = p
                                finishConnected(engine, port, ready.second, "SHARD pool (${chosen.size} active nodes, ${ranked.size} reachable)")
                                return@withContext Result.success(stateOf(engine))
                            } else {
                                lastErr = ready.second
                                runCatching { p.destroy() }
                                runCatching { p.waitFor(2, TimeUnit.SECONDS) }
                                runCatching { if (p.isAlive) p.destroyForcibly() }
                                chosen = ranked.drop(round * 8).take(8).ifEmpty { ranked.take(8) }
                                log(engine, "SHARD batch $round failed HTTPS verification ($lastErr); rotating node subset…")
                            }
                        }
                        procStarted?.let { runCatching { it.destroyForcibly() } }
                        throw IllegalStateException("SHARD HTTPS tunnel verification failed: ${lastErr.take(200)}")
                    }

                    EngineId.LANTERN -> {
                        args = mutableListOf(exe.absolutePath, "-socks", "127.0.0.1:$port", "-dir", workDir.absolutePath)
                        verifyTimeoutMs = 180_000L
                        log(engine, "Starting Lantern radiance core on SOCKS 127.0.0.1:$port")
                    }
                }

                val proc = spawnProcess(engine, args, workDir, extraEnv)
                processes[engine.key] = proc
                val (ok, info) = waitForSocksAndHttps(engine, proc, port, verifyTimeoutMs)
                if (!ok) throw IllegalStateException(info)
                finishConnected(engine, port, info, "${engine.title} SOCKS5 verified on 127.0.0.1:$port")
                Result.success(stateOf(engine))
            } catch (e: Exception) {
                log(engine, "Start failed: ${e.message}")
                stopLocked(engine)
                val msg = e.message ?: "${engine.title} failed to start"
                update(engine) { it.copy(running = false, starting = false, error = msg, detail = msg) }
                Result.failure(e)
            }
        }
    }

    private suspend fun finishConnected(engine: EngineId, port: Int, traceInfo: String, detail: String) {
        val ip = Regex("(?m)^ip=([^\\r\\n]+)").find(traceInfo)?.groupValues?.get(1)?.trim().orEmpty()
        val loc = Regex("(?m)^loc=([^\\r\\n]+)").find(traceInfo)?.groupValues?.get(1)?.trim().orEmpty()
        update(engine) {
            it.copy(running = true, starting = false, socksPort = port, detail = detail, exitIp = ip, exitCountry = loc,
                error = null, startedAt = System.currentTimeMillis())
        }
        log(engine, "Connected! Exit IP=${ip.ifBlank { "ok" }} country=${loc.ifBlank { "?" }}")
    }

    private fun spawnProcess(engine: EngineId, cmd: List<String>, workDir: File, env: Map<String, String>): Process {
        val pb = ProcessBuilder(cmd).directory(workDir).redirectErrorStream(true)
        pb.environment().putAll(env)
        val p = pb.start()
        Thread {
            try {
                p.inputStream.bufferedReader().useLines { lines -> lines.forEach { line -> log(engine, line) } }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; name = "${engine.key}-log-reader" }.start()
        return p
    }

    private fun isSocksTcpOpen(port: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) }
        true
    }.getOrDefault(false)

    private suspend fun probeViaSocks(port: Int): String? {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
        val client = HttpClients.proxiedBuilder(proxy, 7, 10).callTimeout(14, TimeUnit.SECONDS).build()
        // Cloudflare trace gives exit IP + country code; generate_204 as connectivity fallback
        val urls = listOf("https://www.cloudflare.com/cdn-cgi/trace", "https://www.gstatic.com/generate_204")
        for (u in urls) {
            try {
                val r = client.newCall(Request.Builder().url(u).header("User-Agent", "Mozilla/5.0").build()).awaitResponse()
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

    private suspend fun waitForSocksAndHttps(engine: EngineId, proc: Process, port: Int, timeoutMs: Long): Pair<Boolean, String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastMsg = "Timed out after ${timeoutMs / 1000}s waiting for verified SOCKS tunnel"
        var nextProbeLog = 0L
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) {
                val code = runCatching { proc.exitValue() }.getOrDefault(-1)
                val tail = stateOf(engine).logs.takeLast(12).joinToString(" | ")
                return false to "${engine.title} exited early (code $code). $tail"
            }
            if (isSocksTcpOpen(port)) {
                val trace = probeViaSocks(port)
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

    private suspend fun loadShardPoolLinks(engine: EngineId, options: EngineOptions): String {
        if (options.customShardLinks.trim().isNotBlank()) {
            return options.customShardLinks
        }
        val workDir = File(context.filesDir, "engine-work/${engine.key}").apply { mkdirs() }
        val cache = File(workDir, "remote-nodes.txt")
        if (options.refreshShardRemote) {
            try {
                val client = HttpClients.proxiedBuilder(null, 8, 12).callTimeout(18, TimeUnit.SECONDS).build()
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

    private suspend fun raceCandidates(candidates: List<ShardPoolBuilder.ShardCandidate>): List<ShardPoolBuilder.ShardCandidate> = coroutineScope {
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
        opMutex.withLock {
            stopLocked(engine)
            Result.success(Unit)
        }
    }

    @Synchronized
    private fun stopLocked(engine: EngineId) {
        val p = processes.remove(engine.key)
        if (p != null) {
            runCatching { p.destroy() }
            if (!p.waitFor(2, TimeUnit.SECONDS)) runCatching { p.destroyForcibly() }
            runCatching { p.inputStream.close() }
            runCatching { p.errorStream.close() }
        }
        update(engine) { it.copy(running = false, starting = false, detail = if (it.running || it.starting) "Stopped" else it.detail) }
    }

    suspend fun stopAll() = withContext(Dispatchers.IO) {
        opMutex.withLock { EngineId.entries.forEach { stopLocked(it) } }
        Unit
    }

    private var vpnEngineJob: Job? = null

    /**
     * Starts a REAL Android System VPN immediately, then warms up the selected engine in background.
     *
     * Why this was broken before: the old code awaited full HTTPS verification of the native core
     * (up to 150 seconds of WARP endpoint scanning) BEFORE calling builder.establish(), so Android
     * never showed a VPN connection or it timed out. Now the TUN interface and hev-socks5-tunnel
     * start right away; hev-socks5-tunnel forwards to 127.0.0.1:socksPort as soon as the engine's
     * local SOCKS listener binds (turbo scan).
     */
    suspend fun startWithSystemVpn(engine: EngineId, options: EngineOptions, dns1: String = "1.1.1.1", dns2: String = "1.0.0.1"): Result<EngineUiState> = withContext(Dispatchers.IO) {
        val prep = android.net.VpnService.prepare(context)
        if (prep != null) return@withContext Result.failure(VpnPermissionRequiredException())
        AetherVpnService.stopService(context)
        delay(250)
        val port = engine.defaultSocksPort

        vpnEngineJob?.cancel()
        val deferred = scope.async {
            runCatching { start(engine, options) }
        }
        vpnEngineJob = deferred

        AetherVpnService.startService(context, engine.title, "", dns1, dns2, port)
        val vpnState = withTimeoutOrNull(25_000L) {
            AetherVpnService.state.first { it.connected || it.error != null }
        }
        if (vpnState?.connected != true) {
            AetherVpnService.stopService(context)
            deferred.cancel()
            runCatching { stop(engine) }
            return@withContext Result.failure(IllegalStateException(vpnState?.error ?: "Android VPN interface failed to establish"))
        }

        update(engine) { it.copy(detail = "System VPN connected • ${engine.title} tunnel warming up…") }
        // Background observer updates UI detail once engine finishes end-to-end verification.
        scope.launch {
            val res = deferred.await()
            if (AetherVpnService.state.value.connected) {
                res.onSuccess { st -> update(engine) { it.copy(detail = "System VPN (TUN) active via ${engine.title} • ${it.socksPort}") } }
                    .onFailure { e -> log(engine, "VPN is on but ${engine.title} core reported: ${e.message}") }
            }
        }
        Result.success(stateOf(engine).copy(running = true, detail = "System VPN (TUN) active via ${engine.title}"))
    }

    suspend fun stopSystemVpn(engine: EngineId): Result<Unit> {
        AetherVpnService.stopService(context)
        vpnEngineJob?.cancel()
        vpnEngineJob = null
        return stop(engine)
    }
}
