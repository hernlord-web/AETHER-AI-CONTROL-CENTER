package com.aether.controlcenter.network

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tor + Lyrebird managed pluggable transport launcher.
 * Implements the exact managed-PT contract verified in mbm110/MSN-GUARD TorManager.kt:
 *  - Bridge rungs run liblyrebird.so in managed mode; upstream chain proxy is passed via TOR_PT_PROXY
 *    (Tor rejects Socks5Proxy in torrc alongside ClientTransportPlugin lines).
 *  - Direct Tor rungs without bridges use Socks5Proxy host:port in torrc.
 */
object TorRuntime {
    val OBFS4_BRIDGES = listOf(
        "obfs4 51.222.13.177:80 5EDAC3B810E12B01F6FD8050D2FD3E277B289A08 cert=2uplIpLQ0q9+0qMFrK5pkaYRDOe460LL9WHBvatgkuRr/SL31wBOEupaMMJ6koRE6Ld0ew iat-mode=0",
        "obfs4 37.218.245.14:38224 D9A82D2F9C2F65A18407B1D2B764F130847F8B5D cert=bjRaMrr1BRiAW8IE9U5z27fQaYgOhX1UCmOpg2pFpoMvo6ZgQMzLsaTzzQNTlm7hNcb+Sg iat-mode=0",
        "obfs4 45.145.95.6:27015 C5B7CD6946FF10C5B3E89691A7D3F2C122D2117C cert=TD7PbUO0/0k6xYHMPW3vJxICfkMZNdkRrb63Zhl5j9dW3iRGiCx0A7mPhe5T2EDzQ35+Zw iat-mode=0",
        "obfs4 209.148.46.65:443 74FAD13168806246602538555B5521A0383A1875 cert=ssH+9rP8dG2NLDN2XuFw63hIO/9MNNinLmxQDpVa+7kTOa9/m+tGWT1SmSYpQ9uTBGa6Hw iat-mode=0",
        "obfs4 212.83.43.95:443 BFE712113A72899AD685764B211FACD30FF52C31 cert=ayq0XzCwhpdysn5o0EyDUbmSOx3X/oTEbzDMvczHOdBJKlvIdHHLJGkZARtT4dcBFArPPg iat-mode=1",
        "obfs4 212.83.43.74:443 39562501228A4D5E27FCA4C0C81A01EE23AE3EE4 cert=PBwr+S8JTVZo6MPdHnkTwXJPILWADLqfMGoVvhZClMq/Urndyd42BwX9YFJHZnBB3H0XCw iat-mode=1",
        "obfs4 198.251.83.173:1443 02B862B5B57963595B0FFAF6FFE2D9F1076BF13B cert=SM3RTqXc7wgwPBMBCd6MzZnC0UOdpL7YqScLxoI/Lz+Hjx5FPmRxhyUeImFbvWnONN5QKg iat-mode=0",
        "obfs4 74.91.98.213:8089 4E3D519DEB6DD95D8E94320553E31D10721DE3A4 cert=ltUx+dFkZa/DHGfJRx56KEAV2GWcpcTQ57bCc7v0oa3hx/7xnNy6kRb/9ghkAAWU4Tr0Yw iat-mode=0"
    )

    val MEEK_BRIDGES = listOf(
        "meek_lite 192.0.2.20:80 url=https://1603026938.rsc.cdn77.org front=www.phpmyadmin.net utls=HelloRandomizedALPN"
    )

    val SNOWFLAKE_BRIDGES = listOf(
        "snowflake 192.0.2.3:80 2B280B23E1107BB62ABFC40DDCC8824814F80A72 fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 url=https://1098762253.rsc.cdn77.org/ front=www.cdn77.com ice=stun:stun.antisip.com:3478,stun:stun.epygi.com:3478,stun:stun.nextcloud.com:3478,stun:stun.voipgate.com:3478 utls-imitate=hellorandomizedalpn"
    )

    fun upstreamHostPort(upstream: String): String {
        val t = upstream.trim()
        if (!t.contains("://")) return t.substringAfterLast('@')
        val uri = Uri.parse(t)
        val port = if (uri.port > 0) uri.port else 1080
        return "${uri.host}:$port"
    }

    fun upstreamUrl(upstream: String, scheme: String = "socks5"): String {
        val hp = upstreamHostPort(upstream)
        return "$scheme://$hp"
    }

    private fun parseBridgeLines(raw: String): List<String> {
        return raw.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.startsWith("obfs4 ") || it.startsWith("meek") || it.startsWith("snowflake ") || it.startsWith("webtunnel ") || it.startsWith("scramblesuit ") }
    }

    data class PtSession(val process: Process, val listeners: Map<String, String>) {
        fun close() {
            runCatching { process.outputStream.close() }
            runCatching { process.destroy() }
        }
    }

    fun resolveBridgeSet(mode: String, customBridges: String): List<String> {
        return when (mode.lowercase()) {
            "direct", "none", "off" -> emptyList()
            "meek", "meek_lite" -> MEEK_BRIDGES
            "snowflake" -> SNOWFLAKE_BRIDGES
            "custom", "manual" -> parseBridgeLines(customBridges).ifEmpty { OBFS4_BRIDGES }
            else -> OBFS4_BRIDGES // "obfs4" default
        }
    }

    fun startManagedPt(
        context: Context,
        workDir: File,
        transports: List<String>,
        upstreamSocks: String,
        onLog: (String) -> Unit
    ): PtSession {
        val lyrebird = File(context.applicationInfo.nativeLibraryDir, "liblyrebird.so")
        require(lyrebird.isFile) { "liblyrebird.so missing in nativeLibraryDir" }
        if (!lyrebird.canExecute()) lyrebird.setExecutable(true, false)
        val stateDir = File(workDir, "pt_state").apply { mkdirs() }

        val pb = ProcessBuilder(lyrebird.absolutePath).directory(workDir).redirectErrorStream(true)
        val env = pb.environment()
        env["TOR_PT_MANAGED_TRANSPORT_VER"] = "1"
        env["TOR_PT_CLIENT_TRANSPORTS"] = transports.joinToString(",")
        env["TOR_PT_STATE_LOCATION"] = stateDir.absolutePath + "/"
        env["TOR_PT_EXIT_ON_STDIN_CLOSE"] = "1"
        env["HOME"] = workDir.absolutePath
        env["TMPDIR"] = workDir.absolutePath
        if (upstreamSocks.isNotBlank()) env["TOR_PT_PROXY"] = upstreamUrl(upstreamSocks, "socks5")

        val p = pb.start()
        val methods = java.util.Collections.synchronizedMap(LinkedHashMap<String, String>())
        val done = CountDownLatch(1)
        val finished = AtomicBoolean(false)
        val tail = ArrayDeque<String>()

        Thread {
            try {
                p.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val t = line.trim()
                        synchronized(tail) {
                            if (tail.size >= 20) tail.removeFirst()
                            tail.addLast(t.take(220))
                        }
                        when {
                            t.startsWith("CMETHOD ") -> {
                                val parts = t.split(Regex("\\s+"))
                                if (parts.size >= 4) methods[parts[1]] = parts[3]
                            }
                            t == "CMETHODS DONE" -> done.countDown()
                            t.startsWith("CMETHOD-ERROR ") || t.startsWith("ENV-ERROR ") || t.startsWith("VERSION-ERROR ") -> {
                                onLog("PT error: $t")
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                finished.set(true)
                done.countDown()
            }
        }.apply { isDaemon = true; name = "tor-lyrebird-stdout" }.start()

        done.await(25, TimeUnit.SECONDS)
        val missing = transports.filter { methods[it] == null }
        if (missing.isNotEmpty() || !p.isAlive) {
            val logTail = synchronized(tail) { tail.joinToString(" | ") }
            runCatching { p.outputStream.close() }
            runCatching { p.destroy() }
            throw IllegalStateException("lyrebird did not register transports ${missing.joinToString()}. Logs: ${logTail.take(400)}")
        }
        onLog("Lyrebird PT ready: " + transports.joinToString { "$it->${methods[it]}" } + if (upstreamSocks.isNotBlank()) " (via $upstreamSocks)" else "")
        return PtSession(p, transports.associateWith { methods[it]!! })
    }

    fun writeTorrc(workDir: File, port: Int, mode: String, customBridges: String, ptListeners: Map<String, String>, upstreamSocks: String, exitNodes: String = ""): File {
        val dataDir = File(workDir, "data").apply { mkdirs() }
        File(dataDir, "lock").deleteRecursively()
        val bridges = resolveBridgeSet(mode, customBridges)
        val ptPort = port + 100
        val torrc = File(workDir, "torrc")
        val text = buildString {
            appendLine("SocksPort 127.0.0.1:$port")
            appendLine("HTTPTunnelPort 127.0.0.1:$ptPort")
            appendLine("DataDirectory ${dataDir.absolutePath}")
            appendLine("ClientOnly 1")
            appendLine("CookieAuthentication 0")
            appendLine("SocksPolicy accept 127.0.0.0/8")
            appendLine("SocksPolicy reject *")
            appendLine("Log notice stdout")
            appendLine("SafeLogging 0")
            appendLine("AvoidDiskWrites 1")
            appendLine("ClientBootstrapConsensusAuthorityDownloadInitialDelay 0")
            appendLine("NumEntryGuards 1")
            appendLine("LearnCircuitBuildTimeout 0")
            appendLine("CircuitBuildTimeout " + if (mode.equals("meek", true) || mode.equals("snowflake", true)) 120 else 60)
            appendLine("KeepalivePeriod 30")
            appendLine("ClientUseIPv4 1")
            appendLine("ClientUseIPv6 1")
            // Exit location: ExitNodes {CC} + StrictNodes 1 — Tor REFUSES circuits whose exit is outside that
            // country (StrictNodes 0 only made it a preference, so the exit country silently stayed random).
            val en = exitNodes.trim()
            if (en.isNotEmpty()) {
                appendLine("ExitNodes $en")
                appendLine("StrictNodes 1")
            }
            if (bridges.isEmpty()) {
                if (upstreamSocks.isNotBlank()) appendLine("Socks5Proxy ${upstreamHostPort(upstreamSocks)}")
            } else {
                appendLine("UseBridges 1")
                for ((transport, listener) in ptListeners) {
                    appendLine("ClientTransportPlugin $transport socks5 $listener")
                }
                bridges.forEach { appendLine("Bridge $it") }
            }
        }
        torrc.writeText(text)
        return torrc
    }
}
