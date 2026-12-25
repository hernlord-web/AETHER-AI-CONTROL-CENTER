package com.aether.controlcenter

import com.aether.controlcenter.ai.DecisionTask
import com.aether.controlcenter.ai.GgufParser
import com.aether.controlcenter.ai.JevMath
import com.aether.controlcenter.ai.WebSearchService
import com.aether.controlcenter.ui.screens.projectLatLon
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.math.abs

class ReworkedEnginesTests {

    @Test
    fun ggufLargeFileAndMultiShardMetadataWorks() {
        val dir = File(System.getProperty("java.io.tmpdir"), "gguf-big-${System.nanoTime()}").apply { mkdirs() }
        try {
            // Clean 4-KV file with huge trailing array only
            val clean = ByteArrayOutputStream()
            val h2 = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            h2.put(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
            h2.putInt(3).putLong(1000).putLong(4)
            clean.write(h2.array())
            fun keyStr(k: String, v: String) {
                clean.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(k.length.toLong()).array()); clean.write(k.toByteArray())
                clean.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(8).array())
                clean.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v.length.toLong()).array()); clean.write(v.toByteArray())
            }
            keyStr("general.architecture", "qwen3")
            keyStr("general.name", "Unsloth Qwen3")
            clean.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong("general.file_type".length.toLong()).array()); clean.write("general.file_type".toByteArray())
            clean.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4).array())
            clean.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(15).array()) // Q4_K_M
            clean.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong("tokens.array".length.toLong()).array()); clean.write("tokens.array".toByteArray())
            clean.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(9).array())
            clean.write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(0).putLong(100_000_000L).array())
            val s1 = File(dir, "model-00001-of-00002.gguf")
            RandomAccessFile(s1, "rw").use { raf ->
                raf.write(clean.toByteArray())
                raf.setLength(5_200_000_000L) // 5.2 GB sparse file
            }
            val entry = GgufParser.resolveEntryShardPath(File(dir, "model-00002-of-00002.gguf").absolutePath)
            assertEquals(s1.absolutePath, entry)
            val info = GgufParser.validateAndRead(s1.absolutePath).getOrThrow()
            assertEquals("qwen3", info.architecture)
            assertEquals("Q4_K_M", info.quantization)
            assertEquals(5_200_000_000L, info.fileSizeBytes)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun jevMathSoftmaxAndHeuristicsWork() {
        val probs = JevMath.softmax(listOf(1f, 3f, 2f))
        assertEquals(1.0f, probs.sum(), 1e-4f)
        assertTrue(probs[1] > probs[2] && probs[2] > probs[0])

        val spam = JevMath.heuristic("Free money airdrop click here for investment return!!", DecisionTask.COMMENT_OR_REQUEST)
        assertEquals("SPAM", JevMath.argmaxLabel(DecisionTask.COMMENT_OR_REQUEST.labels, spam))

        val req = JevMath.heuristic("Please build and fix the VPN button now", DecisionTask.COMMENT_OR_REQUEST)
        assertEquals("REQUEST", JevMath.argmaxLabel(DecisionTask.COMMENT_OR_REQUEST.labels, req))
    }

    @Test
    fun globeProjectionMatchesMarkerAndCentering() {
        // Marker math and dot math now share projectLatLon: yaw=-lon, pitch=-lat puts (lat,lon) at screen center (x=0,y=0,z=1).
        val lat = 35.6892
        val lon = 51.3890
        val v = projectLatLon(lat, lon, -lon, -lat)
        assertEquals(0f, v.x, 1e-4f)
        assertEquals(0f, v.y, 1e-4f)
        assertEquals(1f, v.z, 1e-4f)

        // Point with lon=0 sits at x=0 (in front), lon=90 at x=+r — same coordinate frame as graticule
        val p90 = projectLatLon(0.0, 90.0, 0.0, 0.0)
        assertEquals(1f, p90.x, 1e-4f)
        assertEquals(0f, p90.z, 1e-4f)
        assertTrue(abs(p90.y) < 1e-5f)
    }

    @Test
    fun webSearchFallsBackToBingRssAndBraveWhenDdgBlocks() = runBlocking {
        val server = MockWebServer()
        val rss = """<?xml version="1.0" encoding="utf-8" ?><rss version="2.0"><channel>
            <item><title>Qwen3 GGUF Guide</title><link>https://example.org/qwen3</link><description>How to run Qwen3 GGUF</description></item>
            <item><title>Second Result</title><link>https://example.net/a2</link><description>Snippet 2</description></item>
        </channel></rss>""".trimIndent()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path.orEmpty().contains("format=rss") || request.path.orEmpty().startsWith("/rss") ->
                    MockResponse().setResponseCode(200).setHeader("Content-Type", "application/rss+xml; charset=utf-8").setBody(rss)
                else -> MockResponse().setResponseCode(202).setBody("<html>bot challenge</html>")
            }
        }
        server.start()
        try {
            val wss = WebSearchService(
                proxyProvider = { null },
                duckDuckGoUrl = server.url("/ddg").toString(),
                bingUrl = server.url("/bing-html").toString(),
                bingRssBaseUrl = server.url("/rss").toString().trimEnd('/'),
                braveUrl = server.url("/brave").toString(),
                wikipediaBaseUrl = server.url("/wiki").toString()
            )
            val results = wss.search("Qwen3 GGUF", limit = 5)
            assertTrue(results.isNotEmpty())
            assertTrue(results.any { it.url == "https://example.org/qwen3" })
        } finally {
            server.shutdown()
        }
    }
}
