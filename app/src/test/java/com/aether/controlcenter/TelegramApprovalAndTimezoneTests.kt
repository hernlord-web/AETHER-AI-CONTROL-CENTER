package com.aether.controlcenter

import com.aether.controlcenter.bot.TelegramApi
import com.aether.controlcenter.network.IpIntelEngine
import com.aether.controlcenter.network.TimezoneSpoofer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.TimeZone

/**
 * Tests for the new features:
 *  - Telegram inline-keyboard approval (callback_query parsing, reply_markup, edit/answer calls)
 *  - IP-based timezone mapping (country/city → IANA zone)
 *  - TimezoneSpoofer apply/restore on the JVM (process timezone + state)
 */
class TelegramApprovalAndTimezoneTests {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown() }

    private fun okJson(json: String) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(json)

    @Test fun approvalReplyMarkupContainsApproveAndRejectCallbacks() {
        val markup = TelegramApi.approvalReplyMarkup("task-abc")
        val rows = markup["inline_keyboard"]!!.jsonArray
        assertEquals(1, rows.size)
        val buttons = rows[0].jsonArray
        assertEquals(2, buttons.size)
        assertEquals("ap:task-abc", buttons[0].jsonObject["callback_data"]!!.jsonPrimitive.content)
        assertEquals("rj:task-abc", buttons[1].jsonObject["callback_data"]!!.jsonPrimitive.content)
        assertTrue(buttons[0].jsonObject["text"]!!.jsonPrimitive.content.contains("Approve"))
        assertTrue(buttons[1].jsonObject["text"]!!.jsonPrimitive.content.contains("Reject"))
    }

    @Test fun getUpdatesParsesCallbackQueryAndKeepsMessages() = runBlocking {
        server.enqueue(okJson("""{"ok":true,"result":[
          {"update_id":501,"callback_query":{"id":"cbq1","from":{"id":77,"username":"alice"},"message":{"message_id":9,"date":1700000100,"chat":{"id":555,"type":"private","first_name":"Alice"}},"data":"ap:task-abc"}},
          {"update_id":502,"message":{"message_id":10,"date":1700000200,"from":{"id":77,"username":"alice"},"chat":{"id":555,"type":"private","first_name":"Alice"},"text":"hello"}}
        ]}"""))
        val api = TelegramApi("123:TOKEN", baseUrlOverride = server.url("/bot123:TOKEN/").toString())
        val updates = api.getUpdates(0L)
        assertEquals(2, updates.size)
        val cb = updates[0]
        assertEquals("cbq1", cb.callbackQueryId)
        assertEquals("ap:task-abc", cb.callbackData)
        assertEquals("555", cb.chatId)
        assertEquals(9L, cb.messageId)
        assertEquals(501L, cb.updateId)
        assertNull(updates[1].callbackQueryId)
        assertEquals("hello", updates[1].text)
        // allowed_updates must request callback_query
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("callback_query"))
    }

    @Test fun sendMessageAttachesReplyMarkupAndCallbackCallsHitRightMethods() = runBlocking {
        server.enqueue(okJson("""{"ok":true,"result":{"message_id":31}}"""))
        server.enqueue(okJson("""{"ok":true,"result":true}"""))
        server.enqueue(okJson("""{"ok":true,"result":true}"""))
        val api = TelegramApi("123:TOKEN", baseUrlOverride = server.url("/bot123:TOKEN/").toString())
        val ids = api.sendMessage("555", "Approve this reply?", replyMarkup = TelegramApi.approvalReplyMarkup("t1"))
        assertEquals(listOf(31L), ids)
        val sendReq = server.takeRequest()
        assertEquals("/bot123:TOKEN/sendMessage", sendReq.path)
        val sendBody = sendReq.body.readUtf8()
        assertTrue(sendBody.contains("reply_markup"))
        assertTrue(sendBody.contains("ap:t1"))
        assertTrue(sendBody.contains("rj:t1"))

        assertTrue(api.answerCallbackQuery("cbq1", "Approved", true))
        val ansReq = server.takeRequest()
        assertEquals("/bot123:TOKEN/answerCallbackQuery", ansReq.path)
        val ansBody = ansReq.body.readUtf8()
        assertTrue(ansBody.contains("cbq1"))
        assertTrue(ansBody.contains("\"show_alert\":true"))

        assertTrue(api.editMessageText("555", 31L, "✅ Approved"))
        val editReq = server.takeRequest()
        assertEquals("/bot123:TOKEN/editMessageText", editReq.path)
        assertTrue(editReq.body.readUtf8().contains("\"message_id\":31"))
    }

    @Test fun sendMessageWithoutMarkupDoesNotSendReplyMarkup() = runBlocking {
        server.enqueue(okJson("""{"ok":true,"result":{"message_id":32}}"""))
        val api = TelegramApi("123:TOKEN", baseUrlOverride = server.url("/bot123:TOKEN/").toString())
        api.sendMessage("555", "plain")
        val body = server.takeRequest().body.readUtf8()
        assertFalse(body.contains("reply_markup"))
    }

    @Test fun timezoneMappingCountryAndCityOverrides() {
        assertEquals("Europe/Berlin", IpIntelEngine.timezoneForCountry("DE"))
        assertEquals("America/New_York", IpIntelEngine.timezoneForCountry("US"))
        assertEquals("America/Los_Angeles", IpIntelEngine.timezoneForCountry("US", "Los Angeles"))
        assertEquals("Asia/Tehran", IpIntelEngine.timezoneForCountry("ir"))
        assertEquals("Asia/Tokyo", IpIntelEngine.timezoneForCountry("JP", "Osaka"))
        // unknown country falls back to UTC (only canonical UTC-equivalent zones)
        val unknown = IpIntelEngine.timezoneForCountry("ZZ")
        assertTrue("Expected UTC-equivalent zone, got $unknown", unknown == "UTC" || unknown == "GMT")
        // every mapped zone id must be a real IANA zone available on the runtime
        assertTrue(IpIntelEngine.isValidTimezone("Europe/Berlin"))
        assertFalse(IpIntelEngine.isValidTimezone("Mars/Olympus"))
        // spot-check a broad set of country mappings resolve to valid zones
        listOf("US", "CA", "GB", "DE", "FR", "NL", "IR", "TR", "RU", "CN", "JP", "KR", "IN", "BR", "AU", "SG", "AE", "FI", "SE", "CH", "PL", "UA", "KZ", "ID", "TH", "VN", "PH", "MX", "AR", "ZA", "EG", "NG", "PK", "IL", "QA", "CY", "RO", "GR", "HU", "DK", "IE", "BE", "NZ", "IS", "MT")
            .forEach { cc ->
                val tz = IpIntelEngine.timezoneForCountry(cc)
                assertTrue("Invalid zone $tz for $cc", IpIntelEngine.isValidTimezone(tz))
                assertFalse("Missing mapping for $cc", tz == "UTC" || tz == "GMT")
            }
    }

    @Test fun timezoneSpooferAppliesAndRestoresProcessTimezone() {
        val original = TimeZone.getDefault().id
        val spoofer = TimezoneSpoofer(null) // no Android context → process-only (JVM-testable)
        try {
            assertTrue(spoofer.apply("Asia/Tokyo"))
            assertEquals("Asia/Tokyo", TimeZone.getDefault().id)
            assertEquals("Asia/Tokyo", spoofer.state.value.timezoneId)
            assertTrue(spoofer.state.value.spoofing)
            // webView shim JS mentions the spoofed zone id and the Intl override while spoofing
            val js = spoofer.webViewTimezoneJs()
            assertTrue(js.contains("Asia/Tokyo"))
            assertTrue(js.contains("Intl.DateTimeFormat"))
            assertTrue(js.contains("getTimezoneOffset"))
            // invalid zone must be rejected and leave the current zone intact
            assertFalse(spoofer.apply("Not/A_Zone"))
            assertEquals("Asia/Tokyo", TimeZone.getDefault().id)
            // restore puts the original device zone back and disables the shim
            spoofer.restore()
            assertEquals(original, TimeZone.getDefault().id)
            assertFalse(spoofer.state.value.spoofing)
            assertEquals("", spoofer.webViewTimezoneJs())
        } finally {
            // Pin the JVM default explicitly: TimeZone.setDefault with the same zone object as the
            // framework default does not re-install the default, so construct a fresh zone instance.
            TimeZone.setDefault(TimeZone.getTimeZone(original))
            System.setProperty("user.timezone", original)
        }
    }

    @Test fun timezoneSpooferSkipsWhenDisabled() {
        val original = TimeZone.getDefault().id
        val spoofer = TimezoneSpoofer(null)
        try {
            spoofer.enabled = false
            // applyForIp respects the enabled flag and does not change the process timezone
            val info = com.aether.controlcenter.network.IpCountryInfo(ip = "1.2.3.4", countryCode = "DE", timezone = "Europe/Berlin", tunneled = true, checkedAt = 1L)
            val applied = spoofer.applyForIp(info)
            assertFalse("applyForIp must be a no-op while disabled", applied)
            assertEquals("process zone must stay $original (got ${TimeZone.getDefault().id}, prop=${System.getProperty("user.timezone")})", original, TimeZone.getDefault().id)
            spoofer.enabled = true
            assertTrue("disabled spoof left spoofing=true", !spoofer.state.value.spoofing)
        } finally {
            // Pin the JVM default explicitly: TimeZone.setDefault with the same zone object as the
            // framework default does not re-install the default, so construct a fresh zone instance.
            TimeZone.setDefault(TimeZone.getTimeZone(original))
            System.setProperty("user.timezone", original)
        }
    }
}
