package com.aether.controlcenter

import android.net.VpnService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aether.controlcenter.network.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

@RunWith(AndroidJUnit4::class)
class VpnEngineRuntimeTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<AetherApplication>()
    private val multi get() = ctx.graph.multiEngine

    @After
    fun tearDown() {
        runBlocking { multi.stopAll() }
        Thread.sleep(800)
    }

    private fun childEngineProcesses(): List<String> {
        val uid = android.os.Process.myUid()
        val res = mutableListOf<String>()
        File("/proc").listFiles { f -> f.name.all { it.isDigit() } }?.forEach { d ->
            val status = runCatching { File(d, "status").readText() }.getOrNull() ?: return@forEach
            val u = status.lineSequence().firstOrNull { it.startsWith("Uid:") }
                ?.removePrefix("Uid:")?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toIntOrNull()
            if (u == uid && d.name != android.os.Process.myPid().toString()) {
                val cmd = runCatching { String(File(d, "cmdline").readBytes()).split('\u0000').filter { it.isNotBlank() }.joinToString(" ") }.getOrDefault("")
                if (cmd.contains("engine-work") || EngineId.ALL_BINARY_NAMES.any { cmd.startsWith("/") && cmd.split(' ').first().endsWith("/$it") && !cmd.contains("xray-work") }) {
                    res.add("${d.name}: $cmd")
                }
            }
        }
        return res
    }

    private fun portOpen(port: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) }
        true
    }.getOrDefault(false)

    private suspend fun waitClean(timeoutMs: Long = 10_000L): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (childEngineProcesses().isEmpty() && !AetherVpnService.state.value.connected && !portOpen(EngineId.PSIPHON.defaultSocksPort) && !portOpen(EngineId.AETHER.defaultSocksPort)) {
                return true
            }
            delay(400)
        }
        return childEngineProcesses().isEmpty()
    }

    @Test
    fun bundledNativeCoresAllPresentAndExecutable() {
        val dir = File(ctx.applicationInfo.nativeLibraryDir)
        val expected = listOf(
            "libaether_core.so", "libxray.so", "libpsiphon_core.so", "liblantern_core.so",
            "libtor.so", "liblyrebird.so", "libpnisingbox.so", "libpnifoxcore.so", "liboperaproxy.so"
        )
        val missing = expected.filter { !File(dir, it).let { f -> f.isFile && f.length() > 100_000L } }
        assertTrue("Missing native cores in $dir: $missing", missing.isEmpty())
    }

    @Test
    fun stopWhileStartingKillsImmediatelyAndLeavesNoOrphans() = runBlocking {
        val multi = multi
        // Launch Psiphon start in background; do not await full scan.
        val job = ctx.graph.appScope.launch {
            runCatching { multi.start(EngineId.PSIPHON, EngineOptions(region = "NL")) }
        }
        delay(6000)
        val beforeStopChildren = childEngineProcesses().size
        multi.stopAll()
        val clean = waitClean(12_000L)
        assertTrue("Psiphon children leaked after stopAll (before=$beforeStopChildren): ${childEngineProcesses()}", clean)
        job.cancel()
        Unit
    }

    @Test
    fun chainMixingPsiphonOverAetherRunsTogetherAndStopsAll() = runBlocking {
        val res = multi.start(EngineId.PSIPHON, EngineOptions(chainUnderlays = listOf("aether_engine_core")))
        val states = multi.states.value
        if (res.isSuccess) {
            assertTrue(states[EngineId.AETHER.key]?.running == true)
            assertTrue(states[EngineId.PSIPHON.key]?.running == true)
            assertEquals(false, states[EngineId.AETHER.key]?.isPrimaryExit)
            assertEquals(true, states[EngineId.PSIPHON.key]?.isPrimaryExit)
            assertTrue("Exit IP must be verified", states[EngineId.PSIPHON.key]?.exitIp?.isNotBlank() == true)
        }
        // Regardless of upstream network reachability, after failure or stopAll zero processes must leak.
        multi.stopAll()
        assertTrue("Leaked chain processes: ${childEngineProcesses()}", waitClean(12_000L))
        Unit
    }

    @Test
    fun systemVpnTunConnectsAndDisconnectsFully() = runBlocking {
        val ctx = ctx
        if (VpnService.prepare(ctx) != null) {
            // VPN consent not pre-granted on this run; proxy-only path must still work cleanly.
            val r = multi.start(EngineId.PSIPHON, EngineOptions(psiphonShape = "cdn"))
            multi.stopAll()
            assertTrue(waitClean(12_000L))
            return@runBlocking
        }
        val r = multi.startWithSystemVpn(EngineId.PSIPHON, EngineOptions(psiphonShape = "cdn"))
        if (r.isSuccess) {
            assertTrue(AetherVpnService.state.value.connected)
        } else {
            assertFalse("TUN must be torn down when engine fails", AetherVpnService.state.value.connected)
        }
        multi.stopAll()
        assertTrue(waitClean(12_000L))
        assertFalse(AetherVpnService.state.value.connected)
        Unit
    }
}
