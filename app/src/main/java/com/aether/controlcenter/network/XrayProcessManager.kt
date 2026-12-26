package com.aether.controlcenter.network

import android.content.Context
import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

data class CoreStatus(
    val running: Boolean = false,
    val serverName: String = "",
    val serverId: String = "",
    val socksPort: Int = 10808,
    val startedAt: Long = 0L,
    val lastError: String? = null
)

class XrayProcessManager(private val context: Context) {
    private val mutex = kotlinx.coroutines.sync.Mutex()
    @Volatile private var process: Process? = null
    private val logTail = ArrayDeque<String>()
    @Volatile private var status = CoreStatus()

    fun currentStatus(): CoreStatus = status

    private fun log(msg: String, secrets: List<String> = emptyList()) {
        var clean = msg
        for (s in secrets) if (s.length >= 4) clean = clean.replace(s, "***")
        synchronized(logTail) {
            logTail.addLast(clean.take(300))
            while (logTail.size > 40) logTail.removeFirst()
        }
    }

    fun tailLogs(): String = synchronized(logTail) { logTail.joinToString("\n") }

    suspend fun start(server: PlainServer, socksPort: Int = 10808): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            stopLocked()
            try {
                val exe = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
                require(exe.exists()) { "Bundled Xray binary is missing for ABI ${android.os.Build.SUPPORTED_ABIS.joinToString()}" }
                if (!exe.canExecute()) exe.setExecutable(true, false)

                val workDir = File(context.filesDir, "xray-work").apply { mkdirs() }
                val configFile = File(workDir, "xray-config.json")
                val iranOn = VpnPrefs.iranBypassEnabled(context)
                val configJson = XrayConfigBuilder.buildClientConfig(server, socksPort, resolveServerIp = true, iranDirect = iranOn, iranCidrs = if (iranOn) IranBypass.cidrs(context) else emptyList())
                val tmp = File(workDir, "xray-config.json.tmp")
                tmp.writeText(configJson)
                tmp.renameTo(configFile)

                logTail.clear()
                log("Starting Xray core for ${server.name} (${server.protocol}) on 127.0.0.1:$socksPort")
                val pb = ProcessBuilder(exe.absolutePath, "run", "-c", configFile.absolutePath)
                    .directory(workDir)
                    .redirectErrorStream(true)
                val proc = pb.start()
                process = proc
                Thread {
                    try {
                        proc.inputStream.bufferedReader().useLines { lines ->
                            lines.forEach { line -> log(line, listOf(server.uuid, server.password)) }
                        }
                    } catch (_: Exception) {}
                }.apply { isDaemon = true; name = "xray-log-reader" }.start()

                // Wait until local SOCKS5 port accepts connections or process exits
                val deadline = System.currentTimeMillis() + 12_000L
                var portReady = false
                while (System.currentTimeMillis() < deadline) {
                    val p = process ?: throw IllegalStateException("Xray process handle lost")
                    if (!p.isAlive) {
                        val code = runCatching { p.exitValue() }.getOrDefault(-1)
                        throw IllegalStateException("Xray exited early (code $code): ${tailLogs().takeLast(500)}")
                    }
                    val open = runCatching {
                        Socket().use { it.connect(InetSocketAddress("127.0.0.1", socksPort), 400) }
                        true
                    }.getOrDefault(false)
                    if (open) { portReady = true; break }
                    Thread.sleep(300)
                }
                if (!portReady) throw IllegalStateException("Xray local SOCKS5 port $socksPort did not become ready: ${tailLogs().takeLast(400)}")

                // Verify real end-to-end proxy traffic via HTTPS
                val socks = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
                val testClient = HttpClients.proxiedBuilder(socks, 8, 12).build()
                val resp = testClient.newCall(
                    Request.Builder().url("https://www.gstatic.com/generate_204").build()
                ).awaitResponse()
                resp.use {
                    if (!it.isSuccessful) {
                        throw IllegalStateException("Proxy upstream verification failed with HTTP ${it.code}")
                    }
                }
                status = CoreStatus(running = true, serverName = server.name, serverId = server.id, socksPort = socksPort, startedAt = System.currentTimeMillis())
                Result.success(Unit)
            } catch (e: Exception) {
                log("Start failed: ${e.message}")
                stopLocked()
                val msg = e.message ?: "Xray start failed"
                status = CoreStatus(running = false, lastError = msg)
                Result.failure(IllegalStateException(msg))
            }
        }
    }

    suspend fun stop(): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            stopLocked()
            status = CoreStatus(running = false)
            Result.success(Unit)
        }
    }

    private fun stopLocked() {
        val p = process
        process = null
        if (p != null) {
            runCatching {
                p.destroy()
                val exited = p.waitFor(2, TimeUnit.SECONDS)
                if (!exited) p.destroyForcibly()
            }
            runCatching { p.inputStream.close() }
            runCatching { p.errorStream.close() }
        }
    }

    fun isAlive(): Boolean = process?.isAlive == true
}
