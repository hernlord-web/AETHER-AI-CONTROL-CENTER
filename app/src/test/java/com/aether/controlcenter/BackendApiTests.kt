package com.aether.controlcenter

import com.aether.controlcenter.bot.DiscordApi
import com.aether.controlcenter.bot.TelegramApi
import com.aether.controlcenter.bot.YouTubeApi
import com.aether.controlcenter.bot.YouTubeCredentials
import com.aether.controlcenter.monitor.TargetDescriptor
import com.aether.controlcenter.monitor.parseSelectorPayload
import com.aether.controlcenter.util.ApiException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class TelegramDiscordYouTubeNetworkTests {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown() }

    private fun okJson(json: String) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(json)

    @Test fun telegramGetMeGetUpdatesSendChunkedAndErrorRedaction() = runBlocking {
        val token = "12345:SECRET_TOKEN_FOR_TEST"
        server.enqueue(okJson("""{"ok":true,"result":{"id":42,"is_bot":true,"first_name":"AetherBot","username":"aether_test_bot"}}"""))
        server.enqueue(okJson("""{"ok":true,"result":[{"update_id":900,"message":{"message_id":3,"date":1700000000,"from":{"id":77,"username":"alice"},"chat":{"id":555,"type":"private","first_name":"Alice"},"text":"Hello bot"}}]}"""))
        // Long message split into 2 sendMessage calls (4000 char cap)
        server.enqueue(okJson("""{"ok":true,"result":{"message_id":11}}"""))
        server.enqueue(okJson("""{"ok":true,"result":{"message_id":12}}"""))
        server.enqueue(okJson("""{"ok":false,"error_code":401,"description":"Unauthorized: token $token rejected"}"""))

        val api = TelegramApi(token, baseUrlOverride = server.url("/bot$token/").toString())
        val me = api.getMe()
        assertEquals("aether_test_bot", me.username)
        assertEquals("/bot$token/getMe", server.takeRequest().path)

        val updates = api.getUpdates(0L)
        assertEquals(1, updates.size)
        assertEquals("Hello bot", updates[0].text)
        assertEquals("555", updates[0].chatId)

        val ids = api.sendMessage("555", "A".repeat(4500))
        assertEquals(listOf(11L, 12L), ids)
        assertEquals(2, server.requestCount.let { it - 2 })

        try {
            api.sendMessage("555", "short")
            fail("401 should throw")
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            assertFalse("Token leaked in exception: $msg", msg.contains(token))
        }
    }

    @Test fun telegramRateLimit429SurfacesRetryAfter() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "7").setBody("""{"ok":false,"error_code":429,"parameters":{"retry_after":7}}"""))
        val api = TelegramApi("dummy", baseUrlOverride = server.url("/").toString())
        try {
            api.getMe(); fail("Expected rate limit exception")
        } catch (e: ApiException) {
            assertEquals(429, e.httpCode)
            assertNotNull(e.retryAfterMs)
        }
    }

    @Test fun discordAuthHeaderChannelsAndSendMessage() = runBlocking {
        server.enqueue(okJson("""{"id":"bot99","username":"AetherDiscord"}"""))
        server.enqueue(okJson("""[{"id":"g1","name":"GuildOne"}]"""))
        server.enqueue(okJson("""[{"id":"c10","name":"general","type":0,"guild_id":"g1"}]"""))
        server.enqueue(okJson("""{"id":"m55"}"""))
        val api = DiscordApi("DISCORD_TOKEN_XYZ", baseUrlOverride = server.url("/api/v10").toString())
        val (id, username) = api.getCurrentUser()
        assertEquals("bot99", id); assertEquals("AetherDiscord", username)
        val req1 = server.takeRequest()
        assertEquals("Bot DISCORD_TOKEN_XYZ", req1.getHeader("Authorization"))
        assertEquals(listOf("g1"), api.listGuilds().map { it.id })
        server.takeRequest() // drain guilds GET
        val channels = api.listGuildChannels("g1")
        assertEquals("general", channels.first().name)
        server.takeRequest() // drain channels GET
        api.sendMessage("c10", "Ping from test")
        val post = server.takeRequest()
        assertEquals("POST", post.method)
        assertEquals("/api/v10/channels/c10/messages", post.path)
        assertTrue(post.body.readUtf8().contains("Ping from test"))
    }

    @Test fun youTubeOauthExchangeRefreshListAndReply() = runBlocking {
        server.enqueue(okJson("""{"access_token":"at-1","refresh_token":"rt-1","expires_in":3600}"""))
        val creds = YouTubeApi.exchangeCode("auth-code", "client-1", "verifier-1", server.url("/token").toString())
        assertEquals("at-1", creds.accessToken); assertEquals("rt-1", creds.refreshToken)
        assertTrue(server.takeRequest().body.readUtf8().contains("code_verifier=verifier-1"))

        var updatedCalls = 0
        val yt = YouTubeApi(
            creds.copy(expiresAtEpochMs = System.currentTimeMillis() - 1000), "client-1",
            apiBaseUrl = server.url("/youtube/v3").toString(), tokenUrl = server.url("/token").toString(),
            onCredentialsUpdated = { updatedCalls++ }
        )
        // 1) refresh token call, 2) channels GET
        server.enqueue(okJson("""{"access_token":"at-refreshed","expires_in":3600}"""))
        server.enqueue(okJson("""{"items":[{"id":"UC123","snippet":{"title":"My Channel"}}]}"""))
        val channels = yt.listMyChannels()
        assertEquals("UC123", channels.first().id)
        assertEquals(1, updatedCalls)
        val refreshReq = server.takeRequest()
        assertEquals("/token", refreshReq.path)
        val chanReq = server.takeRequest()
        assertTrue(chanReq.path!!.startsWith("/youtube/v3/channels"))
        assertEquals("Bearer at-refreshed", chanReq.getHeader("Authorization"))

        // 3) commentThreads GET with already-refreshed token
        server.enqueue(okJson("""{"items":[{"snippet":{"videoId":"vid9","topLevelComment":{"id":"com77","snippet":{"authorDisplayName":"Bob","textDisplay":"Great video!","likeCount":4,"publishedAt":"2026-01-01T00:00:00Z"}}}}]}"""))
        val comments = yt.listRecentComments("UC123", 10)
        assertEquals(1, comments.size)
        assertEquals("com77", comments[0].commentId)
        assertEquals("Great video!", comments[0].text)
        assertTrue(server.takeRequest().path!!.contains("/commentThreads"))

        // 4) reply POST
        server.enqueue(okJson("""{"id":"reply1"}"""))
        yt.replyToComment("com77", "Thanks for watching!")
        val post = server.takeRequest()
        assertEquals("POST", post.method)
        assertTrue(post.path!!.contains("/comments?part=snippet"))
        assertTrue(post.body.readUtf8().contains("Thanks for watching!"))
    }

    @Test fun selectorBridgePayloadsMapToDescriptorsAndRespectExclude() {
        // Simulates JSON emitted by CHOOSE_THIS / EXPAND_SELECTION / INCLUDE_SIMILAR_ELEMENTS / click callback
        val js = """
            {"ok":true,"action":"INCLUDE_SIMILAR_ELEMENTS","selected":[
              {"css":".price-1","exclude":false,"descriptor":{"cssSelector":".price-1","xpath":"/html[1]/body[1]/div[1]","domPath":"div.price-1","elementId":"","classes":"price-1","attributesJson":"{}","textFingerprint":"$25","tagName":"span","parentTag":"div","childCount":0,"previewText":"$25"}},
              {"css":"nav","exclude":true,"descriptor":{"cssSelector":"nav","xpath":"","domPath":"nav","elementId":"nav1","classes":"","attributesJson":"{}","textFingerprint":"Menu","tagName":"nav","parentTag":"body","childCount":3,"previewText":"Menu"}}
            ]}
        """.trimIndent()
        val parsed = parseSelectorPayload(js)
        assertEquals(2, parsed.size)
        assertFalse(parsed[0].second)
        assertTrue(parsed[1].second) // excluded element kept marked as excluded
        assertEquals("span", parsed[0].first.tagName)
        assertEquals(".price-1", parsed[0].first.cssSelector)
        assertTrue(parseSelectorPayload("{}").isEmpty())
        assertTrue(parseSelectorPayload("not json").isEmpty())
    }
}
