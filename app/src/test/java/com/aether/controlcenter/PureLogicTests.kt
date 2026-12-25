package com.aether.controlcenter

import com.aether.controlcenter.ai.GgufParser
import com.aether.controlcenter.bot.TelegramApi
import com.aether.controlcenter.bot.YouTubeApi
import com.aether.controlcenter.bot.sanitizeSecretError
import com.aether.controlcenter.data.db.MonitorTargetEntity
import com.aether.controlcenter.knowledge.DocumentTextExtractor
import com.aether.controlcenter.knowledge.FeatureVectorizer
import com.aether.controlcenter.knowledge.TextChunker
import com.aether.controlcenter.knowledge.LinkExtractor
import com.aether.controlcenter.knowledge.RobotsPolicy
import com.aether.controlcenter.monitor.ConditionGroup
import com.aether.controlcenter.monitor.ConditionRule
import com.aether.controlcenter.monitor.DiffEngine
import com.aether.controlcenter.monitor.ElementLocator
import com.aether.controlcenter.network.PlainServer
import com.aether.controlcenter.network.SubscriptionParser
import com.aether.controlcenter.network.VpnRouteMath
import com.aether.controlcenter.network.XrayConfigBuilder
import com.aether.controlcenter.util.appJson
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SubscriptionParserTest {
    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray()).replace("=", "").replace("+", "-").replace("/", "_")

    @Test fun vmessBase64JsonParsesAllFields() {
        val json = """{"v":"2","ps":"HK Node","add":"hk.example.com","port":"443","id":"11111111-2222-3333-4444-555555555555","aid":"0","net":"ws","type":"none","host":"cdn.example.com","path":"/ray","tls":"tls","sni":"sni.example.com","scy":"aes-128-gcm"}"""
        val res = SubscriptionParser.parseSubscription("vmess://" + b64(json))
        assertEquals(1, res.servers.size)
        val s = res.servers[0]
        assertEquals("vmess", s.protocol)
        assertEquals("hk.example.com", s.address)
        assertEquals(443, s.port)
        assertEquals("ws", s.network)
        assertTrue(s.tls)
        assertEquals("/ray", s.path)
    }

    @Test fun vlessRealityAndTrojanAndSsAndSocksParse() {
        val vless = "vless://11111111-2222-3333-4444-555555555555@reality.example.com:443?security=reality&type=tcp&flow=xtls-rprx-vision&sni=www.microsoft.com&pbk=PUBLICKEY&sid=ab12&fp=chrome#VLESS-Reality"
        val trojan = "trojan://topsecretpw@trojan.example.org:8443?security=tls&type=ws&path=%2Fws&sni=trojan.example.org#Trojan"
        val ssUser = b64("aes-256-gcm:ss_password_123") + "@ss.example.net:8388"
        val ss = "ss://$ssUser#SS-Node"
        val socks = "socks5://user:pass@socks.example.net:1080#SOCKS"
        val input = listOf(vless, trojan, ss, socks, vless, "ssr://unsupported", "garbage://bad", "vmess://not-valid-base64-json").joinToString("\n")
        val wrapped = Base64.getEncoder().encodeToString(input.toByteArray())
        val res = SubscriptionParser.parseSubscription(wrapped)
        assertEquals(4, res.servers.size)
        assertEquals(1, res.invalidCount)
        assertTrue(res.unsupportedCount >= 1)
        val r = res.servers.first { it.protocol == "vless" }
        assertEquals("reality", r.security)
        assertEquals("xtls-rprx-vision", appJson.parseToJsonElement(r.extraJson).jsonObject["flow"]?.jsonPrimitive?.content)
        val ssParsed = res.servers.first { it.protocol == "ss" }
        assertEquals("ss_password_123", ssParsed.password)
        val socksP = res.servers.first { it.protocol == "socks" }
        assertEquals("pass", socksP.password)
        // Secrets must never leak into parser notes
        assertFalse(res.notes.joinToString("\n").contains("ss_password_123"))
        assertFalse(res.notes.joinToString("\n").contains("topsecretpw"))
    }

    @Test fun invalidPortsRejected() {
        val res = SubscriptionParser.parseSubscription("vless://u@host:99999?security=none")
        assertTrue(res.servers.isEmpty())
        assertTrue(res.invalidCount + res.unsupportedCount >= 1)
    }

    @Test fun ssLegacyFullBase64UriParses() {
        val full = b64("method:password456@1.2.3.4:8388")
        val res = SubscriptionParser.parseSubscription("ss://$full#Legacy")
        assertEquals(1, res.servers.size)
        assertEquals("1.2.3.4", res.servers[0].address)
        assertEquals(8388, res.servers[0].port)
    }
}

class XrayConfigBuilderTest {
    @Test fun buildsValidConfigForAllProtocols() {
        val servers = listOf(
            PlainServer("1", "v", "vmess", "vm.example.com", 443, uuid = "u1", alterId = 0, security = "auto", network = "ws", path = "/a", host = "h.com", tls = true, sni = "h.com"),
            PlainServer("2", "vl", "vless", "vl.example.com", 443, uuid = "u2", security = "reality", sni = "www.apple.com", extraJson = """{"flow":"xtls-rprx-vision","pbk":"pubkey","sid":"ab"}"""),
            PlainServer("3", "tr", "trojan", "tr.example.com", 443, password = "pw", tls = true, network = "grpc", path = "svc"),
            PlainServer("4", "ss", "ss", "ss.example.com", 8388, security = "aes-256-gcm", password = "pw2"),
            PlainServer("5", "so", "socks", "so.example.com", 1080, password = "pass", extraJson = """{"username":"usr"}"""),
            PlainServer("6", "ht", "http", "ht.example.com", 8080)
        )
        for (s in servers) {
            val json = appJson.parseToJsonElement(XrayConfigBuilder.buildClientConfig(s)).jsonObject
            val inbounds = json["inbounds"]!!.jsonArray
            assertEquals(10808, inbounds[0].jsonObject["port"]!!.jsonPrimitive.int)
            assertTrue(inbounds[0].jsonObject["settings"]!!.jsonObject["udp"]!!.jsonPrimitive.boolean)
            val outbounds = json["outbounds"]!!.jsonArray
            assertEquals(3, outbounds.size)
            assertNotNull(outbounds[0].jsonObject["settings"])
        }
    }

    @Test fun realityStreamSettingsContainPublicKeyAndVisionFlow() {
        val s = PlainServer("r", "R", "vless", "reality.example.com", 443, uuid = "uuid-r", security = "reality", sni = "www.yahoo.com", extraJson = """{"flow":"xtls-rprx-vision","pbk":"PUBKEY123","sid":"01ab","fp":"chrome"}""")
        val ob = XrayConfigBuilder.outboundJson(s)
        val stream = ob["streamSettings"]!!.jsonObject
        assertEquals("reality", stream["security"]!!.jsonPrimitive.content)
        val reality = stream["realitySettings"]!!.jsonObject
        assertEquals("PUBKEY123", reality["publicKey"]!!.jsonPrimitive.content)
        assertEquals("www.yahoo.com", reality["serverName"]!!.jsonPrimitive.content)
        assertTrue(XrayConfigBuilder.toShareUri(s).startsWith("vless://"))
    }

    @Test fun vpnRoutesExcludeLoopbackAndServerIp() {
        val serverIp = "203.0.113.77"
        val routes = VpnRouteMath.vpnRoutesExcluding(serverIp)
        assertFalse(routes.any { VpnRouteMath.containsIp(it.first, it.second, "127.0.0.1") })
        assertFalse(routes.any { VpnRouteMath.containsIp(it.first, it.second, serverIp) })
        assertTrue(routes.any { VpnRouteMath.containsIp(it.first, it.second, "8.8.8.8") })
        assertTrue(routes.any { VpnRouteMath.containsIp(it.first, it.second, "1.1.1.1") })
    }

    @Test fun vpnRouteUnionCoversExactlyNonExcludedAddresses() {
        val serverIp = "198.51.100.23"
        val routes = VpnRouteMath.vpnRoutesExcluding(serverIp)
        val rng = java.util.Random(42)
        repeat(5000) {
            val ip = "${1 + rng.nextInt(223)}.${rng.nextInt(256)}.${rng.nextInt(256)}.${rng.nextInt(256)}"
            val shouldBeRouted = !ip.startsWith("127.") && ip != serverIp
            val covered = routes.any { VpnRouteMath.containsIp(it.first, it.second, ip) }
            if (covered != shouldBeRouted) throw AssertionError("Route coverage mismatch for $ip (covered=$covered, expected=$shouldBeRouted)")
        }
    }
}

class GgufParserTest {
    private fun buildGguf(): ByteArray {
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        header.put(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
        header.putInt(3).putLong(100).putLong(6)
        out.write(header.array())

        fun key(k: String, type: Int): ByteArray {
            val b = ByteBuffer.allocate(4 + k.length + 4).order(ByteOrder.LITTLE_ENDIAN)
            b.putLong(k.length.toLong()).array() // placeholder (fixed below)
            val kb = k.toByteArray(StandardCharsets.UTF_8)
            val bb = ByteBuffer.allocate(8 + kb.size + 4).order(ByteOrder.LITTLE_ENDIAN)
            bb.putLong(kb.size.toLong()).put(kb).putInt(type)
            return bb.array()
        }
        fun u32(k: String, v: Int): ByteArray = key(k, 4) + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
        fun str(k: String, v: String): ByteArray {
            val vb = v.toByteArray(StandardCharsets.UTF_8)
            val tail = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(vb.size.toLong()).array()
            return key(k, 8) + tail + vb
        }
        out.write(str("general.architecture", "llama"))
        out.write(str("general.name", "TestModel-7B"))
        out.write(u32("general.file_type", 15))
        out.write(u32("llama.context_length", 8192))
        out.write(u32("llama.block_count", 32))
        // Large string array (simulating tokenizer vocab) to exercise non-allocating skip
        val tokens = ArrayList<ByteArray>()
        tokens.add(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(5000).array())
        repeat(5000) {
            val tb = "token_piece_$it".toByteArray(StandardCharsets.UTF_8)
            tokens.add(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(tb.size.toLong()).array())
            tokens.add(tb)
        }
        val arrBody = tokens.reduce { acc, b -> acc + b }
        out.write(key("tokenizer.ggml.tokens", 9) + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(8).array() + arrBody)
        return out.toByteArray()
    }

    @Test fun parsesMetadataAndSkipsLargeArrays() {
        val f = java.io.File.createTempFile("test_model", ".gguf")
        try {
            f.writeBytes(buildGguf())
            val info = GgufParser.validateAndRead(f.absolutePath).getOrThrow()
            assertEquals(3, info.version)
            assertEquals("llama", info.architecture)
            assertEquals("TestModel-7B", info.name)
            assertEquals("Q4_K_M", info.quantization)
            assertEquals(8192L, info.contextLength)
            assertEquals(32L, info.blockCount)
            assertEquals(100L, info.tensorCount)
        } finally { f.delete() }
    }

    @Test fun rejectsBadMagicAndVersion() {
        val f = java.io.File.createTempFile("bad_model", ".gguf")
        try {
            f.writeBytes(ByteArray(64) { 'X'.code.toByte() })
            assertTrue(GgufParser.validateAndRead(f.absolutePath).isFailure)
            val badVer = buildGguf()
            ByteBuffer.wrap(badVer).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 1)
            f.writeBytes(badVer)
            assertTrue(GgufParser.validateAndRead(f.absolutePath).isFailure)
        } finally { f.delete() }
    }
}

class MonitorLogicTest {
    private fun target(css: String, kind: String = "TEXT", extra: MonitorTargetEntity.() -> MonitorTargetEntity = { this }) =
        MonitorTargetEntity(id = "t1", siteId = "s1", label = "test", cssSelector = css, kind = kind).extra()

    @Test fun conditionOperatorsWork() {
        assertTrue(ConditionGroup("OR", listOf(ConditionRule("LESS_THAN", "500"))).evaluate("600", "$450.00").first)
        assertFalse(ConditionGroup("OR", listOf(ConditionRule("LESS_THAN", "500"))).evaluate("600", "$550").first)
        assertTrue(ConditionGroup("OR", listOf(ConditionRule("DECREASED_PERCENT", "10"))).evaluate("200", "175").first)
        assertFalse(ConditionGroup("AND", listOf(ConditionRule("CONTAINS", "sale"), ConditionRule("GREATER_THAN", "1000"))).evaluate("sale", "Sale now $500").first)
        assertTrue(ConditionGroup("OR", listOf(ConditionRule("REGEX", "in\\s+stock", false))).evaluate("", "IN STOCK").first)
        assertFalse(ConditionGroup("OR", listOf(ConditionRule("REGEX", "in\\s+stock", true))).evaluate("", "IN STOCK").first)
        assertFalse(ConditionGroup("OR", listOf(ConditionRule("REGEX", "[invalid", false))).evaluate("", "in stock").first)
        assertTrue(ConditionGroup().evaluate("x", "y").first)
    }

    @Test fun diffDetectsAddedRemovedModified() {
        val diff = DiffEngine.compare("alpha\nbeta\ngamma", "alpha\nbeta-changed\ngamma\ndelta")
        assertEquals(1, diff.added)
        assertTrue(diff.modified >= 1)
        val round = DiffEngine.fromJson(DiffEngine.toJson(diff))
        assertEquals(diff.entries.size, round.entries.size)
        val html = DiffEngine.renderVisualDiffHtml("old & <tag>", "new", "t")
        assertTrue(html.contains("&lt;tag&gt;"))
    }

    @Test fun locatorUsesCssThenFallbacksAndReportsNotFoundHonestly() {
        val html1 = """<html><body><div class="card active" id="price-box" data-sku="sku9">Price: $199</div><img class="hero" src="https://cdn.example.com/a.png"/></body></html>"""
        val t = target(".card.active", "PRICE")
        val r1 = ElementLocator.locate(html1, t)
        assertTrue(r1.found)
        assertTrue(r1.value.contains("199"))

        // Class changed: CSS fails, element-id fallback succeeds
        val html2 = """<html><body><div class="card new-theme" id="price-box">Price: $185</div></body></html>"""
        val t2 = t.copy(elementId = "price-box", tagName = "div")
        val r2 = ElementLocator.locate(html2, t2)
        assertTrue(r2.found)
        assertTrue(r2.value.contains("185"))
        assertTrue(r2.matchedVia != "NONE")

        // Everything different and unrelated: Target Not Found, never fabricated value
        val html3 = """<html><body><footer>Completely different footer text</footer></body></html>"""
        val r3 = ElementLocator.locate(html3, t.copy(cssSelector = ".nonexistent-xyz", elementId = "missing-id-999", textFingerprint = "zzzzz"))
        assertFalse(r3.found)
        assertTrue(r3.message.isNotBlank())

        val img = ElementLocator.locate(html1, target("img.hero", "IMAGE"))
        assertEquals("https://cdn.example.com/a.png", img.value)
    }
}

class KnowledgePureTest {
    @Test fun chunkerRespectsSizeAndOverlap() {
        val text = (1..120).joinToString(" ") { "sentence$it word common" }
        val chunks = TextChunker.chunk(text, maxChars = 200, overlap = 30)
        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.length <= 320 })
    }

    @Test fun vectorizerSimilarityRanksRelatedHigher() {
        val q = FeatureVectorizer.embedVector("mechanical keyboard price discount")
        val related = FeatureVectorizer.embedVector("keyboard mechanical discount sale price")
        val unrelated = FeatureVectorizer.embedVector("quantum physics wormhole relativity")
        fun cos(a: FloatArray, b: FloatArray) = a.zip(b).sumOf { (x, y) -> (x * y).toDouble() }
        assertTrue(cos(q, related) > cos(q, unrelated))
        val b64 = FeatureVectorizer.encodeBase64("mechanical keyboard price")
        assertTrue(FeatureVectorizer.cosineFromBase64(b64, b64) > 0.99f)
    }

    @Test fun docxXmlAndZipExtractionWorks() {
        val xml = """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Hello</w:t></w:r><w:r><w:t xml:space="preserve"> &amp; AETHER</w:t></w:r></w:p><w:p><w:r><w:t>Second paragraph</w:t></w:r></w:p></w:body></w:document>"""
        assertEquals("Hello & AETHER\nSecond paragraph", DocumentTextExtractor.parseWordXml(xml))
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            z.putNextEntry(ZipEntry("[Content_Types].xml")); z.write("<Types/>".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("word/document.xml")); z.write(xml.toByteArray()); z.closeEntry()
        }
        assertEquals("Hello & AETHER\nSecond paragraph", DocumentTextExtractor.extractDocx(ByteArrayInputStream(bos.toByteArray())))
    }

    @Test fun robotsSpecificityAndGroups() {
        val robots = """
            User-agent: *
            Disallow: /private
            Allow: /private/public-doc

            User-agent: AetherControlCenter
            Disallow: /bot-only/
        """.trimIndent()
        // RFC 9309: a specific User-Agent group overrides the wildcard group for that UA.
        assertTrue(RobotsPolicy.isAllowed(robots, "/private/secret", "AetherControlCenter"))
        assertFalse(RobotsPolicy.isAllowed(robots, "/private/secret", "MozillaBot"))
        assertTrue(RobotsPolicy.isAllowed(robots, "/private/public-doc", "MozillaBot"))
        assertFalse(RobotsPolicy.isAllowed(robots, "/bot-only/page", "AetherControlCenter/1.0"))
        assertTrue(RobotsPolicy.isAllowed(robots, "/bot-only/page", "OtherBot"))
    }

    @Test fun linkExtractorStripsScriptsAndDetectsCaptcha() {
        val html = """<html><head><title>Spec Page</title><meta name="description" content="A great description"></head><body><script>evil()</script><nav>menu</nav><article><h1>Heading</h1><p>This is a sufficiently long paragraph about aether control center and its local LLM engine.</p><a href="/rel">Rel</a><a href="https://other.org/x">Ext</a></article></body></html>"""
        val p = LinkExtractor.extractHtml(html, "https://example.com/post")
        assertEquals("Spec Page", p.title)
        assertFalse(p.readableText.contains("evil()"))
        assertTrue(p.links.contains("https://example.com/rel"))
        assertTrue(p.links.contains("https://other.org/x"))
        assertTrue(runCatching { LinkExtractor.extractHtml("<html><body><form><div class=\"g-recaptcha\" data-sitekey=\"abc\"></div></form></body></html>", "https://x.com") }.isFailure)
    }

    @Test fun extractiveSummaryProducesNonEmpty() {
        val t = "Aether Control Center is a local-first Android automation platform. It runs GGUF models locally on device using llama.cpp. Bots connect to Telegram and Discord with explicit approval rules. Website monitoring uses DOM selectors and snapshots."
        val s = LinkExtractor.extractiveSummary(t, 2)
        assertTrue(s.isNotBlank())
    }
}

class BotProtocolPureTest {
    @Test fun telegramMessageSplittingRespectsLimitAndKeepsText() {
        val long = buildString { repeat(500) { append("Hello world line ${it % 10}\n") } }
        val parts = TelegramApi.splitText(long, 4000)
        assertTrue(parts.size >= 3)
        assertTrue(parts.all { it.length <= 4000 })
        assertEquals(long.trim(), parts.joinToString("\n").replace("\n\n", "\n"))
        assertEquals(listOf("short"), TelegramApi.splitText("  short  ", 4000))
    }

    @Test fun secretSanitizationRedactsTokens() {
        val s = sanitizeSecretError(IllegalStateException("Failed for token 123456:ABC-secret-token host"), listOf("123456:ABC-secret-token"))
        assertFalse(s.contains("123456:ABC-secret-token"))
        assertTrue(s.contains("***"))
    }

    @Test fun youtubePkceRfc7636VectorAndAuthUrl() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1g"
        val challenge = YouTubeApi.codeChallenge(verifier)
        assertEquals("FjxBwVnLJ3ACPrF6UV44eOkiaMtoaDAD9IIAV-4_Fko", challenge) // cross-checked via python hashlib/base64
        val url = YouTubeApi.buildAuthUrl("client123.apps.googleusercontent.com", challenge, "state-xyz")
        assertTrue(url.startsWith("https://accounts.google.com/o/oauth2/v2/auth?"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("redirect_uri=" + java.net.URLEncoder.encode("aether://oauth/youtube", "UTF-8")))
        assertTrue(url.contains("youtube.force-ssl"))
        assertTrue(YouTubeApi.generateCodeVerifier().length >= 43)
    }
}
