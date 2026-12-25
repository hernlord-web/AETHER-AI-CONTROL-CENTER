package com.aether.controlcenter

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.aether.controlcenter.ai.SearchResult
import com.aether.controlcenter.ai.WebSearchService
import com.aether.controlcenter.bot.FeedParser
import com.aether.controlcenter.bot.TwitterApi
import com.aether.controlcenter.bot.TwitterCredentials
import com.aether.controlcenter.data.db.AetherDatabase
import com.aether.controlcenter.monitor.MonitorSettingsStore
import com.aether.controlcenter.monitor.MonitorStrings
import com.aether.controlcenter.network.ShardPoolBuilder
import com.aether.controlcenter.terminal.TerminalSession
import com.aether.controlcenter.terminal.WorkspaceManager
import com.aether.controlcenter.ui.theme.parseAccentColor
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.Dispatcher
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.URLEncoder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NewFeaturesTests {

    private fun readJsonAsset(rel: String): JSONObject {
        val candidates = listOf(File("schemas/$rel"), File("app/schemas/$rel"))
        val f = candidates.firstOrNull { it.exists() } ?: throw IllegalStateException("Schema $rel not found from ${File(".").absolutePath}")
        return JSONObject(f.readText())
    }

    @Test
    fun migration1To2UpgradesCleanlyAndPreservesData(): Unit = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(ctx.filesDir, "migration-test-${System.nanoTime()}.db")
        dbFile.delete()

        val v1 = readJsonAsset("com.aether.controlcenter.data.db.AetherDatabase/1.json")
        val v1Db = v1.getJSONObject("database")
        val v1Hash = v1Db.getString("identityHash")
        val entities = v1Db.getJSONArray("entities")

        val factory = FrameworkSQLiteOpenHelperFactory()
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(ctx)
            .name(dbFile.absolutePath)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    for (i in 0 until entities.length()) {
                        val e = entities.getJSONObject(i)
                        val sql = e.getString("createSql").replace("\${TABLE_NAME}", e.getString("tableName"))
                        db.execSQL(sql)
                        // insert indices
                        if (e.has("indices")) {
                            val idx = e.getJSONArray("indices")
                            for (j in 0 until idx.length()) {
                                val ix = idx.getJSONObject(j)
                                val cols = ix.getJSONArray("columnNames")
                                val colList = (0 until cols.length()).joinToString(",") { "`${cols.getString(it)}`" }
                                val uniq = if (ix.optBoolean("unique", false)) "UNIQUE " else ""
                                db.execSQL("CREATE ${uniq}INDEX IF NOT EXISTS `${ix.getString("name")}` ON `${e.getString("tableName")}` ($colList)")
                            }
                        }
                    }
                    db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
                    db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$v1Hash')")
                }
                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            }).build()
        val helper = factory.create(config)
        val sdb = helper.writableDatabase
        // Seed a model row in v1 shape using exact 1.json columns
        val modelEntity = (0 until entities.length()).map { entities.getJSONObject(it) }.first { it.getString("tableName") == "models" }
        val fieldsArr = modelEntity.getJSONArray("fields")
        val cols = mutableListOf<String>(); val vals = mutableListOf<String>()
        for (i in 0 until fieldsArr.length()) {
            val f = fieldsArr.getJSONObject(i)
            val cn = f.getString("columnName")
            cols.add("`$cn`")
            vals.add(when (f.getString("affinity")) {
                "TEXT" -> if (cn == "path") "'/tmp/test.gguf'" else "'x'"
                "REAL" -> "0.5"
                else -> "1"
            })
        }
        sdb.execSQL("INSERT INTO models (" + cols.joinToString(",") + ") VALUES (" + vals.joinToString(",") + ")")
        helper.close()

        val roomDb = Room.databaseBuilder(ctx, AetherDatabase::class.java, dbFile.absolutePath)
            .addMigrations(AetherDatabase.MIGRATION_1_2)
            .build()
        // Force open and validate migration
        val count = roomDb.openHelper.writableDatabase.query("SELECT COUNT(*) FROM models").use { c -> c.moveToFirst(); c.getInt(0) }
        assertEquals(1, count)
        val apiCount = roomDb.openHelper.writableDatabase.query("SELECT COUNT(*) FROM api_profiles").use { c -> c.moveToFirst(); c.getInt(0) }
        assertEquals(0, apiCount)
        val refCount = roomDb.openHelper.writableDatabase.query("SELECT COUNT(*) FROM reference_sources").use { c -> c.moveToFirst(); c.getInt(0) }
        assertEquals(0, refCount)
        roomDb.close()
        dbFile.delete()
    }

    @Test
    fun feedParserParsesPersianRssAndAtom() {
        val rss = """<?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"><channel><title>خبر</title>
            <item><title>سلام دنیا — گزارش جدید</title><link>https://example.com/1</link><guid>g1</guid><description><![CDATA[<p>متن <b>تست</b></p>]]></description><pubDate>Thu, 25 Dec 2026 10:00:00 GMT</pubDate></item>
            </channel></rss>"""
        val items = FeedParser.parse(rss)
        assertEquals(1, items.size)
        assertEquals("سلام دنیا — گزارش جدید", items[0].title)
        assertEquals("متن تست", items[0].text)
        assertEquals("g1", items[0].guid)

        val atom = """<feed xmlns="http://www.w3.org/2005/Atom"><entry><title>Post Two</title><link rel="alternate" href="https://x.com/a/1"/><id>tag:1</id><summary>Body</summary></entry></feed>"""
        val a = FeedParser.parse(atom)
        assertEquals(1, a.size)
        assertEquals("https://x.com/a/1", a[0].url)
    }

    @Test
    fun shardBuilderMapsFinalmaskCipherSuitesAndFingerprint() {
        val fmJson = JSONObject().put("type", "fake").toString()
        val fmEnc = URLEncoder.encode(fmJson, "UTF-8")
        val link = "vless://11111111-1111-1111-1111-111111111111@edge.example.com:443?type=ws&security=tls&path=%2Fws&host=cdn.example.com&sni=front.example.com&fp=chrome&cs=TLS_AES_128_GCM_SHA256%3ATLS_CHACHA20_POLY1305_SHA256&fm=$fmEnc#ShardNode"
        val trojan = "trojan://s3cret@5.6.7.8:8443?security=tls&sni=example.org&fp=firefox#Troj"
        val candidates = ShardPoolBuilder.parseLinks("$link\n# comment\n$trojan")
        assertEquals(2, candidates.size)
        val vless = candidates[0]
        assertEquals("edge.example.com", vless.host)
        val outbound = JSONObject(vless.outboundJson)
        val stream = outbound.getJSONObject("streamSettings")
        assertEquals("ws", stream.getString("network"))
        assertEquals(fmJson, stream.getJSONObject("finalmask").toString())
        val tls = stream.getJSONObject("tlsSettings")
        assertEquals("front.example.com", tls.getString("serverName"))
        assertEquals("chrome", tls.getString("fingerprint"))
        assertEquals("TLS_AES_128_GCM_SHA256:TLS_CHACHA20_POLY1305_SHA256", tls.getString("cipherSuites"))

        val cfg = JSONObject(ShardPoolBuilder.buildClientConfig(candidates, 18313))
        assertEquals(2, cfg.getJSONArray("outbounds").length())
        assertEquals(18313, cfg.getJSONArray("inbounds").getJSONObject(0).getInt("port"))
        assertTrue(cfg.getJSONObject("routing").has("balancers"))
    }

    @Test
    fun twitterThreadSplittingAndOAuth1SigningViaMockServer(): Unit = runBlocking {
        val longText = buildString { repeat(90) { append("سلام دنیا این یک متن آزمایشی است و ") } }
        val parts = TwitterApi.splitForTweets(longText, 275)
        assertTrue(parts.size >= 3)
        assertTrue(parts.all { it.length <= 275 })

        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"data":{"id":"9001"}}"""))
        val creds = TwitterCredentials(consumerKey = "ck", consumerSecret = "cs", accessToken = "at", accessTokenSecret = "ats")
        val api = TwitterApi(creds, baseUrl = server.url("/").toString().removeSuffix("/"))
        val ids = api.postTweet("سلام توییتر! تست OAuth1")
        assertEquals(listOf("9001"), ids)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/2/tweets", req.path)
        val auth = req.getHeader("Authorization").orEmpty()
        assertTrue(auth.startsWith("OAuth "))
        assertTrue(auth.contains("oauth_consumer_key=\"ck\""))
        assertTrue(auth.contains("oauth_signature=\""))
        server.shutdown()
    }

    @Test
    fun webSearchDecodesPersianQueryAndCharsetHtml(): Unit = runBlocking {
        val server = MockWebServer()
        val ddgHtml = """
            <html><head><meta charset="utf-8"></head><body>
            <div class="result"><a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Ffa.wikipedia.org%2Fwiki%2FTest">نتایج فارسی</a><div class="result__snippet">خلاصه متن</div></div>
            <div class="result"><a class="result__a" href="https://example.com/a2">Result Two</a></div>
            <div class="result"><a class="result__a" href="https://example.com/a3">Result Three</a></div>
            </body></html>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path.orEmpty().contains("html.duckduckgo") || request.path.orEmpty().startsWith("/ddg") ->
                    MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html; charset=utf-8").setBody(okio.Buffer().write(ddgHtml))
                request.path.orEmpty().contains("bing") ->
                    MockResponse().setResponseCode(200).setBody("<html><body><li class=\"b_algo\"><h2><a href=\"https://bing.example/x\">B1</a></h2></li></body></html>")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()

        val wss = WebSearchService(
            proxyProvider = { null },
            duckDuckGoUrl = server.url("/ddg").toString(),
            bingUrl = server.url("/bing").toString()
        )
        val results = wss.search("هوش مصنوعی تست", limit = 3, langHint = "fa")
        assertTrue(results.isNotEmpty())
        assertEquals("https://fa.wikipedia.org/wiki/Test", results[0].url)
        val firstReq = server.takeRequest()
        assertTrue(firstReq.path.orEmpty().contains("q="))
        assertTrue(firstReq.path.orEmpty().contains("%D9")) // UTF-8 percent-encoded Persian bytes
        server.shutdown()
    }

    @Test
    fun workspaceSandboxAndTerminalSessionWork(): Unit = runBlocking {
        val root = File(System.getProperty("java.io.tmpdir"), "ws-test-${System.nanoTime()}")
        val ws = WorkspaceManager(root)
        try {
            ws.write("notes/a.txt", "سلام")
            assertEquals("سلام", ws.read("notes/a.txt"))
            assertThrows(IllegalArgumentException::class.java) { ws.safeFile("../outside.txt") }
            assertThrows(IllegalArgumentException::class.java) { ws.read("../../etc/passwd") }
            assertTrue(ws.list("notes").isNotEmpty())

            val term = TerminalSession(ws, shellPath = "/bin/sh")
            val (rc1, out1) = term.execute("echo hello-world")
            assertEquals(0, rc1)
            assertTrue(out1.contains("hello-world"))
            ws.mkdir("subdir")
            val (rc2, _) = term.execute("cd subdir")
            assertEquals(0, rc2)
            assertTrue(term.cwd.endsWith("subdir"))
            term.execute("pwd") { line ->
                if (line.startsWith("/")) assertTrue(line.endsWith("subdir"))
            }
            term.cancelCurrent()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun themeHexAndMonitorLocalizationAreComplete() {
        assertNotNull(parseAccentColor("#19C6B3"))
        assertNotNull(parseAccentColor("5599ff"))
        assertNull(parseAccentColor("zzzzzz"))
        assertNull(parseAccentColor(null))

        val langs = MonitorSettingsStore.LANGUAGES.map { it.first }
        assertEquals(10, langs.size)
        val keys = listOf("tab_browser", "tab_monitors", "tab_activity", "tab_settings", "select_area", "what_matters", "expand", "similar", "choose", "choose_lang", "auto_checks", "standby", "anon", "check_interval", "freq_wifi", "freq_mobile", "notifications", "notify_changes", "ringtone")
        for (lang in langs) {
            for (k in keys) {
                assertTrue("Missing translation $lang/$k", MonitorStrings.of(lang, k).isNotBlank())
            }
        }
    }
}
