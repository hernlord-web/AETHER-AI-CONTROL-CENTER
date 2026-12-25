package com.aether.controlcenter

import com.aether.controlcenter.network.InsideProxyParser
import com.aether.controlcenter.ui.theme.GlassPressPhysics
import com.aether.controlcenter.ui.theme.GlassSpring
import com.aether.controlcenter.ui.theme.GlassSpringSpec
import com.aether.controlcenter.util.CacheEngine
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class V104FeatureTests {
    @Test
    fun telegramAndSocksProxyLinksParseCorrectly() {
        val tgSocks = InsideProxyParser.parse("tg://socks?server=1.2.3.4&port=1080&user=u1&pass=p1")
        assertEquals("SOCKS5", tgSocks.kind)
        assertEquals("1.2.3.4", tgSocks.host)
        assertEquals(1080, tgSocks.port)
        assertEquals("u1", tgSocks.user)
        assertEquals("p1", tgSocks.password)
        assertNotNull(tgSocks.toJavaProxy())

        val tgMt = InsideProxyParser.parse("https://t.me/proxy?server=proxy.example.com&port=443&secret=ee001122334455")
        assertEquals("MTPROTO", tgMt.kind)
        assertEquals("proxy.example.com", tgMt.host)
        assertEquals(443, tgMt.port)
        assertEquals("ee001122334455", tgMt.secret)
        assertNull(tgMt.toJavaProxy()) // MTProto cannot be an OkHttp Proxy directly

        val authSocks = InsideProxyParser.parse("socks5://alice:secret@10.0.0.2:9050")
        assertEquals("SOCKS5", authSocks.kind)
        assertEquals(9050, authSocks.port)
        assertEquals("alice", authSocks.user)
        assertEquals("secret", authSocks.password)
        assertNotNull(authSocks.toJavaProxy())

        val bare = InsideProxyParser.parse("192.168.1.20:10808")
        assertEquals(10808, bare.port)
        assertTrue(bare.telegramDeepLink().startsWith("tg://socks"))

        val http = InsideProxyParser.parse("http://127.0.0.1:8080")
        assertEquals("HTTP", http.kind)
        assertEquals(8080, http.port)

        assertThrows(IllegalArgumentException::class.java) { InsideProxyParser.parse("") }
    }

    @Test
    fun moeratGlassSpringAndPressPhysicsSettleAndStretch() {
        val spring = GlassSpring(0.0)
        spring.setTarget(1.0, GlassSpringSpec(0.4, 0.85))
        var steps = 0
        while (spring.active && steps < 600) { spring.step(1.0 / 60.0); steps++ }
        assertFalse(spring.active)
        assertEquals(1.0, spring.value, 1e-3)
        assertEquals(0.0, spring.velocity, 1e-3)

        val press = GlassPressPhysics()
        press.size(220.0, 56.0)
        press.press(30.0, 28.0)
        press.move(95.0, 28.0)
        var f = press.advance(1.0 / 60.0)
        repeat(40) { f = press.advance(1.0 / 60.0) }
        assertTrue("Pressed glass must expand lens", f.scaleX > 1.0f)
        assertTrue("Press light must rise", f.light > 0.5f)
        assertTrue("Lateral pull shifts body", Math.abs(f.offsetX) > 0.01f)

        press.release()
        repeat(300) { f = press.advance(1.0 / 60.0) }
        assertFalse(press.moving)
        assertEquals(1.0f, f.scaleX, 1e-2f)
        assertEquals(1.0f, f.scaleY, 1e-2f)
        assertEquals(0f, f.light, 1e-2f)
    }

    @Test
    fun cacheEngineNamespacesAndExpiryWork() {
        val dir = File(System.getProperty("java.io.tmpdir"), "aether_cache_test_${System.nanoTime()}")
        val cache = CacheEngine(dir, maxDiskBytes = 1_000_000L, maxMemEntries = 4)
        cache.put("ip", "trace", "DE", 60_000L)
        cache.put("sub", "trace", "vless://x", 60_000L)
        assertEquals("DE", cache.get("ip", "trace"))
        assertEquals("vless://x", cache.get("sub", "trace"))
        cache.put("short", "k", "v", -10L)
        assertNull(cache.get("short", "k"))
        cache.clearAll()
        assertNull(cache.get("ip", "trace"))
        dir.deleteRecursively()
    }
}
