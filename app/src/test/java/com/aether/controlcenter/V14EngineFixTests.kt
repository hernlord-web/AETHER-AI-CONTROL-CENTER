package com.aether.controlcenter

import com.aether.controlcenter.network.AetherArgs
import com.aether.controlcenter.network.EngineId
import com.aether.controlcenter.network.EngineOptions
import com.aether.controlcenter.network.IranBypass
import com.aether.controlcenter.network.MultiEngineManager
import com.aether.controlcenter.network.VpnPrefs
import com.aether.controlcenter.network.VpnRouteMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aether.controlcenter.ui.vm.VpnFrontViewModel
import com.aether.controlcenter.util.appJson
import kotlinx.serialization.encodeToString
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V14EngineFixTests {

    // ---------- Aether argv ----------

    @Test
    fun normalizeExitLocAcceptsCountrySpecs() {
        assertEquals("DE", AetherArgs.normalizeExitLoc("de"))
        assertEquals("DE,NL", AetherArgs.normalizeExitLoc(" de , nl "))
        assertEquals("!IR,RU", AetherArgs.normalizeExitLoc("!ir,ru"))
        assertEquals("", AetherArgs.normalizeExitLoc("hello world"))
        assertEquals("", AetherArgs.normalizeExitLoc("  "))
    }

    @Test
    fun matchesExitLocHonoursAllowAndBlockLists() {
        assertTrue(AetherArgs.matchesExitLoc("", "IR"))
        assertTrue(AetherArgs.matchesExitLoc("DE", "DE"))
        assertFalse(AetherArgs.matchesExitLoc("DE,NL", "IR"))
        assertTrue(AetherArgs.matchesExitLoc("!IR,RU", "DE"))
        assertFalse(AetherArgs.matchesExitLoc("!IR,RU", "IR"))
        assertTrue(AetherArgs.matchesExitLoc("de", "DE"))
    }

    @Test
    fun buildEmitsMasqueScanBindConfigAndExitLoc() {
        val args = AetherArgs.build(
            exe = "/bin/libaether_core.so", port = 18311, workDir = "/data/work",
            options = EngineOptions(aetherExitLoc = "de", aetherScan = "balanced"),
            iranDirect = false, iranCidrs = emptyList()
        )
        assertTrue(args.contains("--masque"))
        assertTrue(args.contains("--scan"))
        assertEquals("balanced", args[args.indexOf("--scan") + 1])
        assertTrue(args.contains("--bind"))
        assertEquals("127.0.0.1:18311", args[args.indexOf("--bind") + 1])
        assertEquals("DE", args[args.indexOf("--exit-loc") + 1])
        assertFalse(args.contains("--route-direct"))
        assertFalse(args.contains("--upstream"))
    }

    @Test
    fun buildAddsIranRouteDirectAndUpstream() {
        val args = AetherArgs.build(
            exe = "aether", port = 1, workDir = "/w",
            options = EngineOptions(exitLoc = "FR"),
            iranDirect = true, iranCidrs = listOf("2.144.0.0/14", "5.22.0.0/17"),
            upstreamUrl = "socks5://127.0.0.1:18315"
        )
        val direct = args[args.indexOf("--route-direct") + 1]
        assertTrue(direct.contains("2.144.0.0/14"))
        assertTrue(direct.contains("domain:ir"))
        assertEquals("socks5://127.0.0.1:18315", args[args.indexOf("--upstream") + 1])
        // exitLoc is mapped by applyExitLoc, not by AetherArgs
        assertFalse(args.contains("--exit-loc"))
    }

    @Test
    fun buildEmitsKeyManagementAndAntiDpiFlags() {
        val args = AetherArgs.build(
            exe = "aether", port = 1, workDir = "/w",
            options = EngineOptions(
                transport = "masque_h2", peer = "1.2.3.4:443",
                aetherTeam = "team", aetherAccessId = "id", aetherAccessSecret = "sec",
                aetherAccessToken = "tok", aetherAccessEmail = "a@b.c",
                aetherDns = "1.1.1.1", aetherMasqueSni = "example.com",
                aetherNoize = "gfw", aetherOpener = "stun", aetherHandshakeVia = "DE",
                aetherNat64 = "auto", aetherIdentityFile = "/data/id.toml"
            ),
            iranDirect = false, iranCidrs = emptyList()
        )
        assertTrue(args.contains("--h2"))
        assertEquals("1.2.3.4:443", args[args.indexOf("--peer") + 1])
        assertEquals("team", args[args.indexOf("--team") + 1])
        assertEquals("id", args[args.indexOf("--access-id") + 1])
        assertEquals("sec", args[args.indexOf("--access-secret") + 1])
        assertEquals("tok", args[args.indexOf("--access-token") + 1])
        assertEquals("a@b.c", args[args.indexOf("--access-email") + 1])
        assertEquals("1.1.1.1", args[args.indexOf("--dns") + 1])
        assertEquals("example.com", args[args.indexOf("--masque-sni") + 1])
        assertTrue(args.contains("--fragment"))
        assertEquals("gfw", args[args.indexOf("--noize") + 1])
        assertEquals("stun", args[args.indexOf("--opener") + 1])
        assertEquals("DE", args[args.indexOf("--handshake-via") + 1])
        assertEquals("auto", args[args.indexOf("--nat64") + 1])
        // Manual identity file is used for --masque-config
        assertEquals("/data/id.toml", args[args.indexOf("--masque-config") + 1])
    }

    // ---------- exit location mapping ----------

    @Test
    fun applyExitLocMapsEveryEngine() {
        val loc = EngineOptions(exitLoc = "de")
        assertEquals("DE", MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.AETHER, loc).aetherExitLoc)
        assertEquals("DE", MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.PSIPHON, loc).region)
        assertEquals("DE", MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.SINGBOX, loc).region)
        assertEquals("DE", MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.ANYTLS, loc).region)
        assertEquals("{DE}", MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.TOR, loc).torExitNodes)
        val pnifox = MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.PNIFOX_CORE, loc)
        assertEquals("DE", pnifox.region)
        assertEquals("foreign_ip", pnifox.pnifoxMode)
        assertEquals("EU", MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.OPERA_VPN, loc).region)
        assertEquals("AM", MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.OPERA_VPN, EngineOptions(exitLoc = "US")).region)
        assertEquals("AS", MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.OPERA_VPN, EngineOptions(exitLoc = "JP")).region)
        assertEquals("SE", MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.OPERA_VPN, EngineOptions(exitLoc = "SE")).region)
        // Blank location keeps the engine's own setting
        val keep = EngineOptions(region = "NL")
        assertEquals("NL", MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.PSIPHON, keep).region)
        // Lantern has no exit switch
        assertEquals(loc.copy(exitLoc = "de"), MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).applyExitLoc(EngineId.LANTERN, loc))
        assertFalse(MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).supportsExitLocation(EngineId.LANTERN))
        assertTrue(MultiEngineManager.getInstance(RuntimeEnvironment.getApplication()).supportsExitLocation(EngineId.AETHER))
    }

    // ---------- Iran bypass ----------

    @Test
    fun iranCidrListIsLoadedFromAssets() {
        val ctx = RuntimeEnvironment.getApplication()
        val list = IranBypass.cidrs(ctx)
        assertTrue("expected a real CIDR list, got ${list.size}", list.size > 500)
        assertTrue(list.any { it.startsWith("2.144.") })
        assertNotNull(IranBypass.parseCidr("2.144.0.0/14"))
        assertEquals("2.144.0.0" to 14, IranBypass.parseCidr("2.144.0.0/14"))
        assertEquals(null, IranBypass.parseCidr("not-a-cidr"))
        assertEquals(null, IranBypass.parseCidr("1.2.3.4/40"))
    }

    @Test
    fun vpnRoutesExcludeIranRangesAndServerIp() {
        val ctx = RuntimeEnvironment.getApplication()
        val routes = IranBypass.vpnRoutes("199.1.1.1", iranDirect = true, context = ctx)
        assertTrue(routes.isNotEmpty())
        assertTrue("Iran list must be loaded from assets", IranBypass.cidrs(ctx).size > 500)
        // Full IPv4 coverage is preserved (0/1 + 128/1 split into sub-ranges)
        val withIran = IranBypass.vpnRoutes("199.1.1.1", iranDirect = false, ctx)
        assertTrue("Iran exclusion must remove routes", routes.size > withIran.size)
        // 2.144.0.0/14 (Iran) must not be inside any emitted route, and two Iranian IPs must be excluded
        for ((ip, p) in routes) {
            assertFalse("route $ip/$p swallows the Iranian 2.144.0.0/14 range",
                VpnRouteMath.containsIp(ip, p, "2.144.0.1"))
            assertFalse("route $ip/$p swallows the Iranian 2.144.0.0/14 range",
                VpnRouteMath.containsIp(ip, p, "2.144.3.250"))
        }
        // Non-Iranian destinations remain routed
        assertTrue(routes.any { (ip, p) -> VpnRouteMath.containsIp(ip, p, "8.8.8.8") })
        // The VPN server IP itself is never routed into the tunnel
        assertFalse(routes.any { (ip, p) -> VpnRouteMath.containsIp(ip, p, "199.1.1.1") })
    }

    @Test
    fun iranianDomainsAreRecognised() {
        assertTrue(IranBypass.isIranianDomain("www.aparat.ir"))
        assertTrue(IranBypass.isIranianDomain("IR"))
        assertTrue(IranBypass.isIranianDomain("shop.xn--mgba3a4f16a"))
        assertFalse(IranBypass.isIranianDomain("example.com"))
        assertFalse(IranBypass.isIranianDomain("iran.ir.example.com"))
    }

    @Test
    fun iranBypassPrefDefaultsOnAndPersists() {
        val ctx = RuntimeEnvironment.getApplication()
        assertTrue(VpnPrefs.iranBypassEnabled(ctx))
        VpnPrefs.setIranBypass(ctx, false)
        assertFalse(VpnPrefs.iranBypassEnabled(ctx))
        VpnPrefs.setIranBypass(ctx, true)
        assertTrue(VpnPrefs.iranBypassEnabled(ctx))
    }

    // ---------- Telegram token validation ----------

    @Test
    fun telegramTokenRegexAcceptsRealTokens() {
        val ok = Regex("^\\d{6,12}:[A-Za-z0-9_-]{30,}$")
        assertTrue(ok.matches("123456789:AAHdqTcvCH1vGWJxfSeofSAs0K5PALDsaw"))
        assertFalse("a GitHub PAT is not a bot token", ok.matches("ghp_1234567890abcdefghijklmnopqrstuvwxyz"))
        assertFalse(ok.matches("12345:short"))
        assertFalse(ok.matches(""))
    }

    // ---------- JSON round-trip used for option persistence ----------

    @Test
    fun engineOptionsSurviveJsonRoundTrip() {
        val o = EngineOptions(exitLoc = "NL", aetherExitLoc = "NL", chainUnderlays = listOf("tor", "aether"), aetherFragment = false, transport = "wg")
        val json = appJson.encodeToString(EngineOptions.serializer(), o)
        val back = appJson.decodeFromString(EngineOptions.serializer(), json)
        assertEquals("NL", back.exitLoc)
        assertEquals(listOf("tor", "aether"), back.chainUnderlays)
        assertFalse(back.aetherFragment)
        assertEquals("wg", back.transport)
        // Unknown/missing fields from an older save file fall back to defaults
        val partial = appJson.decodeFromString(EngineOptions.serializer(), """{"exitLoc":"DE"}""")
        assertEquals("DE", partial.exitLoc)
        assertEquals("masque", partial.transport)
    }

    // ---------- VPN front view-model: one exit pick for every protocol + persistence ----------

    @Test
    fun setExitLocationAppliesToEveryEngineAndPersists() {
        val app = RuntimeEnvironment.getApplication() as com.aether.controlcenter.AetherApplication
        val vm = VpnFrontViewModel(app.graph)
        vm.setExitLocation("de")
        for (eng in EngineId.entries) {
            assertEquals("engine ${eng.name} must follow the exit pick", "DE", vm.exitLocationOf(eng))
        }
        // Clearing back to Auto clears every engine
        vm.setExitLocation("")
        for (eng in EngineId.entries) assertEquals("", vm.exitLocationOf(eng))
        // Per-engine pick does not leak into other protocols
        vm.setExitLocation(EngineId.AETHER, "NL")
        assertEquals("NL", vm.exitLocationOf(EngineId.AETHER))
        assertEquals("", vm.exitLocationOf(EngineId.PSIPHON))
        // A fresh view-model (new process) restores the persisted choice
        val vm2 = VpnFrontViewModel(app.graph)
        assertEquals("NL", vm2.exitLocationOf(EngineId.AETHER))
    }

    @Test
    fun selectedEngineAndOptionsPersist() {
        val app = RuntimeEnvironment.getApplication() as com.aether.controlcenter.AetherApplication
        val vm = VpnFrontViewModel(app.graph)
        vm.setSelectedEngine(EngineId.TOR)
        vm.updateOptions(EngineId.AETHER) { o -> o.copy(transport = "wg", aetherFragment = false, chainUnderlays = listOf("tor")) }
        val vm2 = VpnFrontViewModel(app.graph)
        assertEquals(EngineId.TOR, vm2.selectedEngine.value)
        val o = vm2.options.value[EngineId.AETHER]!!
        assertEquals("wg", o.transport)
        assertFalse(o.aetherFragment)
        assertEquals(listOf("tor"), o.chainUnderlays)
    }
}
