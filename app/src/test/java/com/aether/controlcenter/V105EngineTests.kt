package com.aether.controlcenter

import com.aether.controlcenter.engine.AreaSelectorEngine
import com.aether.controlcenter.engine.CharsetDecodeEngine
import com.aether.controlcenter.engine.GlobeGeoMathEngine
import com.aether.controlcenter.engine.ProxyLinkParseEngine
import com.aether.controlcenter.engine.TelegramProxyLinkEngine
import com.aether.controlcenter.engine.XOAuthPostEngine
import com.aether.controlcenter.ui.theme.compileGlassShaderOnceForTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V105EngineTests {
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun liquidGlassAgslShaderCompilesOnNativeSkia() {
        val rs = compileGlassShaderOnceForTest()
        assertNotNull("AGSL shader must compile under native Skia (no IllegalArgumentException)", rs)
    }

    @Test
    fun dedicatedProxyAndTelegramLinkEnginesRoundTrip() {
        val p = ProxyLinkParseEngine()
        assertTrue(p.isValid("socks5://127.0.0.1:1080"))
        assertFalse(p.isValid(""))
        val link = TelegramProxyLinkEngine().deepLink("tg://socks?server=1.2.3.4&port=1080&user=a&pass=b")
        assertEquals("1.2.3.4", p.parse(link).host)
        val creds = XOAuthPostEngine().parseCredentials("""{"consumerKey":"k","consumerSecret":"s","accessToken":"t","accessTokenSecret":"ts"}""")
        assertTrue(XOAuthPostEngine().canPost(creds))
    }

    @Test
    fun charsetAreaSelectorAndGlobeEnginesWork() {
        val (text, cs) = CharsetDecodeEngine().decode("سلام".toByteArray(Charsets.UTF_8), "text/html")
        assertEquals("UTF-8", cs)
        assertEquals("سلام", text)
        val latinBytes = byteArrayOf('<'.code.toByte(), 'm'.code.toByte(), 'e'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte(), ' '.code.toByte()) + "charset=ISO-8859-1>".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0xE9.toByte())
        val (t2, cs2) = CharsetDecodeEngine().decode(latinBytes, null)
        assertEquals("ISO-8859-1", cs2)
        assertTrue(t2.endsWith("é"))

        val parsed = AreaSelectorEngine().parseSelection("""{"selected":[{"css":"div#price","exclude":false,"descriptor":{"cssSelector":"div#price","tag":"div","text":"10","textType":"TEXT","kind":"TEXT","attrName":"","pageTitle":"Shop","pageUrl":"https://x.test","selectorTag":"div","selectorId":"price","selectorClasses":[],"selectorPath":"div#price","confidence":0.9}}]}""")
        assertEquals(1, parsed.size)

        val geo = GlobeGeoMathEngine()
        assertEquals(190f, geo.shortestYawTo(170f, 170.0), 1e-3f)
        assertEquals(55f, geo.clampPitch(90.0))
    }
}
