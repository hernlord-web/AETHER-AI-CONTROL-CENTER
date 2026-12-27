package com.aether.controlcenter

import com.aether.controlcenter.network.ExitLocCheck
import com.aether.controlcenter.network.HevConfig
import com.aether.controlcenter.network.PnifoxArgs
import com.aether.controlcenter.network.ShardPoolBuilder
import com.aether.controlcenter.network.SingBoxProfileBuilder
import com.aether.controlcenter.network.TorRuntime
import com.aether.controlcenter.network.VpnStopSignal
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** v1.5.0 VPN fixes: real TUN (mapdns/IPv6), stop-during-connect, exit location enforcement, SHARD/sing-box filters. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V150VpnFixTests {

    // ---------- hev-socks5-tunnel config (real TUN with mapped DNS + IPv6) ----------

    @Test
    fun hevYamlUsesMapDnsIpv6AndNoUnsupportedKeys() {
        val y = HevConfig.buildYaml(18311)
        assertTrue(y.contains("ipv4: 198.18.0.1"))
        assertTrue(y.contains("ipv6: 'fd00::1'"))
        assertTrue(y.contains("port: 18311"))
        assertTrue(y.contains("udp: 'tcp'"))
        assertTrue(y.contains("mapdns:"))
        assertTrue(y.contains("address: ${HevConfig.MAP_DNS_ADDRESS}"))
        assertTrue(y.contains("network: 100.64.0.0"))
        assertTrue(y.contains("netmask: 255.192.0.0"))
        assertTrue(y.contains("cache-size: 10000"))
        // keys that hev-config.c does not parse (and that could break startup) must be gone
        assertFalse(y.contains("icmp:"))
        assertFalse(y.contains("pipeline:"))
        assertTrue(y.contains("log-level: warn"))
        assertTrue(y.contains("udp-read-write-timeout: 180000"))
    }

    @Test
    fun vpnStopSignalEpochAdvances() {
        val before = VpnStopSignal.epoch
        VpnStopSignal.bump()
        assertNotEquals(before, VpnStopSignal.epoch)
    }

    // ---------- exit location verification ----------

    @Test
    fun requestedCountryOnlyAcceptsPlainAllowListCodes() {
        assertEquals("DE", ExitLocCheck.requestedCountry("de"))
        assertEquals("DE", ExitLocCheck.requestedCountry("{DE}"))
        assertNull(ExitLocCheck.requestedCountry("!IR,RU"))
        assertNull(ExitLocCheck.requestedCountry("EU"))
        assertNull(ExitLocCheck.requestedCountry(""))
    }

    @Test
    fun exitsMustMatchRequestedCountry() {
        assertTrue(ExitLocCheck.matches("DE", "DE"))
        assertTrue(ExitLocCheck.matches("de", "de"))
        assertFalse(ExitLocCheck.matches("DE", "NL"))
        assertFalse(ExitLocCheck.matches("DE", ""))
        assertTrue(ExitLocCheck.matches("", "IR")) // no request = any exit
    }

    @Test
    fun countryMatchingUsesCodesAndNames() {
        assertTrue(ExitLocCheck.textMatchesCountry("DE-1 | Frankfurt", "DE"))
        assertTrue(ExitLocCheck.textMatchesCountry("Germany VIP", "DE"))
        assertTrue(ExitLocCheck.textMatchesCountry("United States 03", "US"))
        assertTrue(ExitLocCheck.textMatchesCountry("Netherlands", "NL"))
        assertFalse(ExitLocCheck.textMatchesCountry("Sweden-01", "DE"))
        assertFalse(ExitLocCheck.textMatchesCountry("ID-Jakarta", "DE"))
        assertFalse(ExitLocCheck.textMatchesCountry("IRAN", "DE"))
    }

    // ---------- PNIFOX Core: global clean exit ----------

    @Test
    fun pnifoxForeignIpRoutesAllTrafficThroughCleanExit() {
        val args = PnifoxArgs.build("/bin/libpnifoxcore.so", 18318, "/data/w", "foreign_ip", "de")
        assertTrue(args.contains("-foreign-ip=true"))
        assertTrue(args.contains("-global-clean-exit=true"))
        assertEquals("DE", args[args.indexOf("-country") + 1])
        assertTrue(args.contains("-bypass-iran=true"))
        assertTrue(args.contains("-allow-direct-fallback=false"))
    }

    @Test
    fun pnifoxMimAlsoUsesGlobalCleanExit() {
        val args = PnifoxArgs.build("/bin/libpnifoxcore.so", 18318, "/data/w", "mim")
        assertTrue(args.contains("-mim=true"))
        assertTrue(args.contains("-global-clean-exit=true"))
        assertTrue(args.contains("-psiphon-fallback=false"))
        assertFalse(args.contains("-country"))
    }

    @Test
    fun pnifoxNativeMasqueKeepsFastLaneAndHonoursIranRule() {
        val args = PnifoxArgs.build("/bin/libpnifoxcore.so", 18318, "/data/w", "native_masque", bypassIran = false)
        assertTrue(args.contains("-masque-transport"))
        assertTrue(args.contains("-bypass-iran=false"))
        assertFalse(args.contains("-global-clean-exit=true"))
    }

    // ---------- Tor: StrictNodes 1 ----------

    @Test
    fun torExitNodesAreStrict() {
        val dir = Files.createTempDirectory("torrc").toFile()
        try {
            val rc = TorRuntime.writeTorrc(dir, 18315, "direct", "", emptyMap(), "", "{DE}")
            val text = rc.readText()
            assertTrue(text.contains("ExitNodes {DE}"))
            assertTrue(text.contains("StrictNodes 1"))
            assertFalse(text.contains("StrictNodes 0"))
            val any = TorRuntime.writeTorrc(dir, 18315, "direct", "", emptyMap(), "", "").readText()
            assertFalse(any.contains("ExitNodes"))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- SHARD pool filter ----------

    @Test
    fun shardPoolFilterKeepsOnlyRequestedCountry() {
        val links = """
            vless://00000000-0000-0000-0000-000000000001@1.1.1.1:443?security=tls#DE-Frankfurt-1
            vless://00000000-0000-0000-0000-000000000002@2.2.2.2:443?security=tls#NL-Amsterdam-1
            trojan://pw@3.3.3.3:443?security=tls#Germany-Backup
            vless://00000000-0000-0000-0000-000000000003@4.4.4.4:443?security=tls#US-NewYork
        """.trimIndent()
        val all = ShardPoolBuilder.parseLinks(links)
        assertEquals(4, all.size)
        val de = ShardPoolBuilder.filterByRegion(all, "DE")
        assertEquals(2, de.size)
        assertTrue(de.all { it.name.contains("DE") || it.name.contains("Germany") })
        assertEquals(1, ShardPoolBuilder.filterByRegion(all, "US").size)
        assertEquals(0, ShardPoolBuilder.filterByRegion(all, "FR").size)
        assertEquals(4, ShardPoolBuilder.filterByRegion(all, "").size)
    }

    // ---------- sing-box / AnyTLS profile pool: remark kept + filtered ----------

    @Test
    fun singBoxPoolFiltersByLinkRemark() {
        val input = """
            anytls://pw@a.example.com:443#DE-1
            anytls://pw@b.example.com:443#NL-1
            hysteria2://pw@c.example.com:443#Germany-2
            tuic://uuid:pw@d.example.com:443#US-3
        """.trimIndent()
        val de = JSONObject(SingBoxProfileBuilder.buildConfig(input, 18316, region = "de"))
        val outs = de.getJSONArray("outbounds")
        val tags = (0 until outs.length()).map { outs.getJSONObject(it).optString("tag") }.filter { it.startsWith("proxy-") }.toSet()
        assertEquals(setOf("proxy-0", "proxy-1"), tags)
        val servers = (0 until outs.length()).map { outs.getJSONObject(it).optString("server") }.toSet()
        assertTrue("a.example.com" in servers)
        assertTrue("c.example.com" in servers)
        assertFalse("b.example.com" in servers)

        val nl = JSONObject(SingBoxProfileBuilder.buildConfig(input, 18316, region = "NL"))
        val nlOuts = nl.getJSONArray("outbounds")
        val nlServers = (0 until nlOuts.length()).map { nlOuts.getJSONObject(it).optString("server") }.filter { it.isNotEmpty() }.toSet()
        assertEquals(setOf("b.example.com"), nlServers)
    }

    @Test(expected = IllegalArgumentException::class)
    fun singBoxPoolFailsClearlyWhenNoNodeMatchesCountry() {
        val input = """
            anytls://pw@a.example.com:443#DE-1
            anytls://pw@b.example.com:443#NL-1
        """.trimIndent()
        SingBoxProfileBuilder.buildConfig(input, 18316, region = "US")
        Unit
    }

    @Test
    fun parseLinkKeepsRemarkForAllSchemes() {
        assertEquals("DE-1", SingBoxProfileBuilder.parseLink("trojan://pw@h.example.com:443#DE-1").name)
        assertEquals("NL Amsterdam", SingBoxProfileBuilder.parseLink("hysteria2://pw@h.example.com:443#NL%20Amsterdam").name)
        assertEquals("US-2", SingBoxProfileBuilder.parseLink("tuic://uuid:pw@h.example.com:443#US-2").name)
    }
}
