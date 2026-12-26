package com.aether.controlcenter

import androidx.test.core.app.ApplicationProvider
import com.aether.controlcenter.network.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProtocolEnginesTests {

    @Test
    fun allNineEngineIdsResolveFromKeys() {
        assertEquals(EngineId.entries.size, 9)
        for (e in EngineId.entries) {
            assertNotNull(EngineId.fromKey(e.key))
            assertNotNull(EngineId.fromKey(e.name))
            assertNotEquals(0, e.defaultSocksPort)
        }
        assertEquals(EngineId.TOR, EngineId.fromKey("tor"))
        assertEquals(EngineId.PNIFOX_CORE, EngineId.fromKey("pnifoxcore"))
        assertEquals(EngineId.SINGBOX, EngineId.fromKey("sing-box"))
        assertEquals(EngineId.OPERA_VPN, EngineId.fromKey("opera"))
        // All SOCKS ports distinct
        assertEquals(9, EngineId.entries.map { it.defaultSocksPort }.toSet().size)
    }

    @Test
    fun singBoxParsesProtocolLinks() {
        val hy2 = SingBoxProfileBuilder.parseLink("hysteria2://pass123@example.com:443?sni=sni.example.com&insecure=1")
        assertEquals("hysteria2", hy2.outbound.getString("type"))
        assertEquals("pass123", hy2.outbound.getString("password"))
        assertEquals(443, hy2.outbound.getInt("server_port"))
        assertTrue(hy2.outbound.getJSONObject("tls").getBoolean("insecure"))

        val tuic = SingBoxProfileBuilder.parseLink("tuic://00000000-0000-0000-0000-000000000001:mypass@example.com:8443")
        assertEquals("tuic", tuic.outbound.getString("type"))
        assertEquals("mypass", tuic.outbound.getString("password"))

        val anytls = SingBoxProfileBuilder.parseLink("anytls://secretpw@example.com:443?sni=a.example.com")
        assertEquals("anytls", anytls.outbound.getString("type"))
        assertEquals("secretpw", anytls.outbound.getString("password"))

        val credsB64 = Base64.getUrlEncoder().withoutPadding().encodeToString("aes-256-gcm:secret".toByteArray())
        val ss = SingBoxProfileBuilder.parseLink("ss://$credsB64@1.2.3.4:8388#label")
        assertEquals("shadowsocks", ss.outbound.getString("type"))
        assertEquals("aes-256-gcm", ss.outbound.getString("method"))
        assertEquals("secret", ss.outbound.getString("password"))

        val vmessJson = """{"v":"2","ps":"t","add":"1.2.3.4","port":"443","id":"00000000-0000-0000-0000-000000000001","aid":"0","net":"ws","path":"/ws","host":"cdn.example.com","tls":"tls"}"""
        val vmess = SingBoxProfileBuilder.parseLink("vmess://" + Base64.getUrlEncoder().withoutPadding().encodeToString(vmessJson.toByteArray()))
        assertEquals("vmess", vmess.outbound.getString("type"))
        assertEquals("ws", vmess.outbound.getJSONObject("transport").getString("type"))

        val vless = SingBoxProfileBuilder.parseLink("vless://00000000-0000-0000-0000-000000000001@1.2.3.4:443?security=reality&sni=www.microsoft.com&pbk=abc&sid=12&type=ws&path=/v")
        assertEquals("vless", vless.outbound.getString("type"))
        assertTrue(vless.outbound.getJSONObject("tls").getJSONObject("reality").getBoolean("enabled"))
        assertEquals("ws", vless.outbound.getJSONObject("transport").getString("type"))

        val wg = SingBoxProfileBuilder.parseLink("wireguard://PRIVKEY@1.2.3.4:51820?publickey=PUBKEY&address=172.16.0.2/32")
        assertTrue(wg.isWireGuard)
        assertEquals("wireguard", wg.outbound.getString("type"))
    }

    @Test
    fun singBoxMultiLinkPoolAndChainDetour() {
        val input = """
            anytls://p1@h1.example.com:443
            hysteria2://p2@h2.example.com:443
        """.trimIndent()
        val cfg = JSONObject(SingBoxProfileBuilder.buildConfig(input, 18316, chainUpstream = "socks5://127.0.0.1:18311"))
        val outs = cfg.getJSONArray("outbounds")
        var foundGroup = false
        var foundUpstream = false
        for (i in 0 until outs.length()) {
            val o = outs.getJSONObject(i)
            when (o.optString("tag")) {
                "proxy" -> {
                    foundGroup = true
                    assertEquals("urltest", o.getString("type"))
                }
                "chain-upstream" -> {
                    foundUpstream = true
                    assertEquals("socks", o.getString("type"))
                    assertEquals(18311, o.getInt("server_port"))
                }
                "proxy-0", "proxy-1" -> assertEquals("chain-upstream", o.getString("detour"))
            }
        }
        assertTrue(foundGroup)
        assertTrue(foundUpstream)
        assertEquals("proxy", cfg.getJSONObject("route").getString("final"))
        assertEquals(18316, cfg.getJSONArray("inbounds").getJSONObject(0).getInt("listen_port"))
    }

    @Test
    fun anyTlsHostAndPasswordFallback() {
        val cfg = JSONObject(SingBoxProfileBuilder.buildConfig("", 18317, defaultProtocol = "anytls", password = "pw", serverAddress = "vpn.example.com:8443"))
        val o = cfg.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("anytls", o.getString("type"))
        assertEquals("vpn.example.com", o.getString("server"))
        assertEquals(8443, o.getInt("server_port"))
    }

    @Test
    fun operaHttpBridgeConfig() {
        val cfg = JSONObject(SingBoxProfileBuilder.buildHttpToSocksBridgeConfig(httpPort = 18519, socksPort = 18319))
        assertEquals(18319, cfg.getJSONArray("inbounds").getJSONObject(0).getInt("listen_port"))
        assertEquals("http", cfg.getJSONArray("outbounds").getJSONObject(0).getString("type"))
        assertEquals(18519, cfg.getJSONArray("outbounds").getJSONObject(0).getInt("server_port"))
    }

    @Test
    fun torrcChainingRulesAvoidSocks5WithBridges() {
        val work = File.createTempFile("tor-work", "dir")
        work.delete()
        work.mkdirs()
        try {
            val directRc = TorRuntime.writeTorrc(work, 18315, "direct", "", emptyMap(), "socks5://127.0.0.1:18311").readText()
            assertTrue(directRc.contains("SocksPort 127.0.0.1:18315"))
            assertTrue(directRc.contains("Socks5Proxy 127.0.0.1:18311"))
            assertFalse(directRc.contains("ClientTransportPlugin"))

            val brRc = TorRuntime.writeTorrc(work, 18315, "obfs4", "", mapOf("obfs4" to "127.0.0.1:23001"), "socks5://127.0.0.1:18311").readText()
            assertTrue(brRc.contains("UseBridges 1"))
            assertTrue(brRc.contains("ClientTransportPlugin obfs4 socks5 127.0.0.1:23001"))
            assertFalse("Tor rejects Socks5Proxy with PT lines", brRc.contains("Socks5Proxy"))
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun xrayShardUpstreamProxySettings() {
        val c = ShardPoolBuilder.parseLinks("trojan://secret@1.2.3.4:443?sni=example.com#n1")
        assertTrue(c.isNotEmpty())
        val cfg = JSONObject(ShardPoolBuilder.buildClientConfig(c, 18313, upstreamSocksPort = 18312))
        assertEquals("chain-upstream", cfg.getJSONArray("outbounds").getJSONObject(0).getJSONObject("proxySettings").getString("tag"))
        val last = cfg.getJSONArray("outbounds").getJSONObject(cfg.getJSONArray("outbounds").length() - 1)
        assertEquals("chain-upstream", last.getString("tag"))
        assertEquals(18312, last.getJSONObject("settings").getJSONArray("servers").getJSONObject(0).getInt("port"))
    }

    @Test
    fun psiphonConfigUpstreamProxyUrl() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val mgr = MultiEngineManager(ctx)
        val wd = File(ctx.cacheDir, "psitest").apply { mkdirs() }
        val chained = JSONObject(mgr.buildPsiphonConfigJson(18312, wd, File(wd, "state"), "DE", "auto", "socks5://127.0.0.1:18311"))
        assertEquals("socks5://127.0.0.1:18311", chained.getString("UpstreamProxyURL"))
        assertEquals("DE", chained.getString("EgressRegion"))

        val solo = JSONObject(mgr.buildPsiphonConfigJson(18312, wd, File(wd, "state"), "", "auto"))
        assertFalse(solo.has("UpstreamProxyURL"))
    }
}
