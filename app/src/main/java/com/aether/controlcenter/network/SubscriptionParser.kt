package com.aether.controlcenter.network

import com.aether.controlcenter.util.appJson
import kotlinx.serialization.json.*
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64

data class ParsedServer(
    val name: String,
    val protocol: String,
    val address: String,
    val port: Int,
    val uuid: String = "",
    val password: String = "",
    val alterId: Int = 0,
    val security: String = "",
    val network: String = "tcp",
    val headerType: String = "none",
    val path: String = "",
    val host: String = "",
    val sni: String = "",
    val tls: Boolean = false,
    val extraJson: String = "{}"
) {
    fun dedupKey(): String = listOf(protocol, address.lowercase(), port, uuid, password, network, path, host, security).joinToString("|")
}

data class SubscriptionParseResult(
    val servers: List<ParsedServer>,
    val invalidCount: Int = 0,
    val unsupportedCount: Int = 0,
    val notes: List<String> = emptyList()
)

/**
 * Robust V2Ray/Xray subscription parser. Handles base64-wrapped or plain multi-line lists and
 * vmess/vless/trojan/ss/socks/http URIs. Never echoes raw credentials or URLs in errors.
 */
object SubscriptionParser {

    private fun decodeBase64Loose(input: String): String? {
        val clean = input.trim().replace("\n", "").replace("\r", "").replace(" ", "")
        if (clean.isEmpty()) return null
        val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
        val candidates = listOf(
            { Base64.getMimeDecoder().decode(clean) },
            { Base64.getDecoder().decode(padded) },
            { Base64.getUrlDecoder().decode(padded) }
        )
        for (fn in candidates) {
            val bytes = runCatching { fn() }.getOrNull() ?: continue
            val s = String(bytes, StandardCharsets.UTF_8)
            if (s.isNotBlank()) return s
        }
        return null
    }

    fun parseSubscription(rawInput: String): SubscriptionParseResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return SubscriptionParseResult(emptyList(), notes = listOf("Subscription response is empty"))
        val decoded = decodeBase64Loose(trimmed)
        val content = if (decoded != null && (decoded.contains("://") || decoded.lines().size >= 1 && !trimmed.contains("\n"))) {
            if (decoded.contains("://")) decoded else trimmed
        } else trimmed

        var invalid = 0
        var unsupported = 0
        val notes = mutableListOf<String>()
        val dedup = LinkedHashMap<String, ParsedServer>()

        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") && !line.startsWith("#!")) {
                if (line.startsWith("#") && line.length < 40) { /* could be comment */ }
                if (line.isEmpty()) continue
                if (!line.contains("://")) continue
            }
            if (!line.contains("://")) { invalid++; continue }
            val scheme = line.substringBefore("://").lowercase()
            try {
                val server = when (scheme) {
                    "vmess" -> parseVmess(line)
                    "vless" -> parseStandardUri(line, "vless")
                    "trojan" -> parseStandardUri(line, "trojan")
                    "ss" -> parseShadowsocks(line)
                    "socks", "socks5" -> parseSocksOrHttp(line, "socks")
                    "http", "https" -> if (line.contains("@")) parseSocksOrHttp(line, "http") else { unsupported++; null }
                    "ssr", "tuic", "hysteria", "hysteria2", "hy2", "naive", "wireguard" -> {
                        unsupported++
                        notes.add("Unsupported protocol '$scheme' skipped (requires specific core transport support)")
                        null
                    }
                    else -> { unsupported++; null }
                }
                if (server != null) {
                    val key = server.dedupKey()
                    if (!dedup.containsKey(key)) dedup[key] = server
                } else if (scheme in listOf("vmess", "vless", "trojan", "ss", "socks", "socks5")) {
                    invalid++
                }
            } catch (e: Exception) {
                invalid++
                notes.add("Invalid $scheme entry skipped: ${(e.message ?: "parse error").take(120)}")
            }
        }
        return SubscriptionParseResult(dedup.values.toList(), invalid, unsupported, notes.distinct().take(10))
    }

    private fun parseVmess(line: String): ParsedServer? {
        val payload = line.substringAfter("vmess://").trim()
        val jsonStr = decodeBase64Loose(payload) ?: throw IllegalArgumentException("VMess base64 decode failed")
        val o = appJson.parseToJsonElement(jsonStr).jsonObject
        val addr = o["add"]?.jsonPrimitive?.content?.trim().orEmpty()
        val port = when (val p = o["port"]) {
            is JsonPrimitive -> p.longOrNull?.toInt() ?: p.content.toIntOrNull() ?: 0
            else -> 0
        }
        val id = o["id"]?.jsonPrimitive?.content.orEmpty()
        if (addr.isBlank() || !validPort(port)) throw IllegalArgumentException("Missing or invalid address/port")
        if (id.isBlank()) throw IllegalArgumentException("Missing VMess UUID")
        val tlsVal = o["tls"]?.jsonPrimitive?.content.orEmpty()
        val network = o["net"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: "tcp"
        val extra = buildJsonObject {
            o["scy"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { put("scy", it) }
            o["flow"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { put("flow", it) }
        }.toString()
        return ParsedServer(
            name = o["ps"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: addr,
            protocol = "vmess",
            address = addr,
            port = port,
            uuid = id,
            alterId = o["aid"]?.jsonPrimitive?.content?.toIntOrNull() ?: o["aid"]?.jsonPrimitive?.intOrNull ?: 0,
            security = o["scy"]?.jsonPrimitive?.content ?: "auto",
            network = network,
            headerType = o["type"]?.jsonPrimitive?.content ?: "none",
            path = o["path"]?.jsonPrimitive?.content.orEmpty(),
            host = o["host"]?.jsonPrimitive?.content.orEmpty(),
            sni = o["sni"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: o["host"]?.jsonPrimitive?.content.orEmpty(),
            tls = tlsVal.equals("tls", ignoreCase = true) || tlsVal == "1" || tlsVal.equals("true", ignoreCase = true),
            extraJson = extra
        )
    }

    private fun parseStandardUri(line: String, proto: String): ParsedServer? {
        val schemePart = line.substringBefore("://")
        val rest = line.substringAfter("://")
        // Split fragment before URI parsing so encoded '#' or malformed chars in path don't break
        val fragIdx = rest.indexOf('#')
        val name = if (fragIdx >= 0) decodeUrl(rest.substring(fragIdx + 1)) else ""
        val main = if (fragIdx >= 0) rest.substring(0, fragIdx) else rest
        val qIdx = main.indexOf('?')
        val authorityPart = if (qIdx >= 0) main.substring(0, qIdx) else main
        val query = if (qIdx >= 0) parseQuery(main.substring(qIdx + 1)) else emptyMap()

        val atIdx = authorityPart.lastIndexOf('@')
        val userInfo = if (atIdx >= 0) authorityPart.substring(0, atIdx) else ""
        val hostPort = if (atIdx >= 0) authorityPart.substring(atIdx + 1) else authorityPart
        val (host, port) = splitHostPort(hostPort)
        if (host.isBlank() || !validPort(port)) throw IllegalArgumentException("Invalid host or port")
        if (proto == "vless" && userInfo.isBlank()) throw IllegalArgumentException("Missing VLESS UUID")
        if (proto == "trojan" && userInfo.isBlank()) throw IllegalArgumentException("Missing Trojan password")

        val network = query["type"] ?: "tcp"
        val sec = query["security"] ?: ""
        val tls = sec.equals("tls", ignoreCase = true) || sec.equals("reality", ignoreCase = true) || query["tls"] == "1"
        val extra = buildJsonObject {
            put("transportSecurity", sec)
            listOf("flow", "pbk", "sid", "fp", "spx", "grpc-service-name", "encryption", "mode", "authority").forEach { k ->
                query[k]?.let { put(k, it) }
            }
        }.toString()
        return ParsedServer(
            name = name.ifBlank { host },
            protocol = proto,
            address = host,
            port = port,
            uuid = if (proto == "vless") userInfo else "",
            password = if (proto == "trojan") decodeUrl(userInfo) else "",
            security = sec.ifBlank { if (tls) "tls" else "none" },
            network = network,
            headerType = query["headerType"] ?: "none",
            path = query["path"]?.let { decodeUrl(it) } ?: query["serviceName"].orEmpty(),
            host = query["host"]?.let { decodeUrl(it) } ?: "",
            sni = query["sni"] ?: query["peer"] ?: "",
            tls = tls,
            extraJson = extra
        )
    }

    private fun parseShadowsocks(line: String): ParsedServer? {
        val rest = line.substringAfter("ss://")
        val hashIdx = rest.indexOf('#')
        val name = if (hashIdx >= 0) decodeUrl(rest.substring(hashIdx + 1)) else ""
        val main = if (hashIdx >= 0) rest.substring(0, hashIdx) else rest
        val atIdx = main.lastIndexOf('@')
        val userInfo: String
        val hostPort: String
        if (atIdx >= 0) {
            val rawUser = main.substring(0, atIdx)
            hostPort = main.substring(atIdx + 1)
            userInfo = if (rawUser.contains(":")) rawUser else decodeBase64Loose(rawUser) ?: throw IllegalArgumentException("SS userinfo decode failed")
        } else {
            val whole = decodeBase64Loose(main) ?: throw IllegalArgumentException("SS base64 payload invalid")
            val p = whole.lastIndexOf('@')
            if (p < 0) throw IllegalArgumentException("SS payload missing @")
            userInfo = whole.substring(0, p)
            hostPort = whole.substring(p + 1)
        }
        val colon = userInfo.indexOf(':')
        if (colon <= 0) throw IllegalArgumentException("SS method/password malformed")
        val method = userInfo.substring(0, colon)
        val password = userInfo.substring(colon + 1)
        val (host, port) = splitHostPort(hostPort)
        if (host.isBlank() || !validPort(port)) throw IllegalArgumentException("Invalid SS host/port")
        return ParsedServer(name.ifBlank { host }, "ss", host, port, password = password, security = method)
    }

    private fun parseSocksOrHttp(line: String, proto: String): ParsedServer {
        val rest = line.substringAfter("://")
        val hashIdx = rest.indexOf('#')
        val name = if (hashIdx >= 0) decodeUrl(rest.substring(hashIdx + 1)) else ""
        val main = if (hashIdx >= 0) rest.substring(0, hashIdx) else rest
        val qIdx = main.indexOf('?')
        val authorityPart = if (qIdx >= 0) main.substring(0, qIdx) else main
        val atIdx = authorityPart.lastIndexOf('@')
        var user = ""
        var pass = ""
        val hostPort: String
        if (atIdx >= 0) {
            val rawUser = authorityPart.substring(0, atIdx)
            hostPort = authorityPart.substring(atIdx + 1)
            val decodedUser = if (rawUser.contains(":")) rawUser else decodeBase64Loose(rawUser) ?: rawUser
            val c = decodedUser.indexOf(':')
            if (c >= 0) { user = decodeUrl(decodedUser.substring(0, c)); pass = decodeUrl(decodedUser.substring(c + 1)) }
            else user = decodeUrl(decodedUser)
        } else hostPort = authorityPart
        val (host, port) = splitHostPort(hostPort)
        if (host.isBlank() || !validPort(port)) throw IllegalArgumentException("Invalid proxy host/port")
        return ParsedServer(name.ifBlank { host }, proto, host, port, uuid = user, password = pass, tls = false)
    }

    private fun splitHostPort(hp: String): Pair<String, Int> {
        val s = hp.trim()
        if (s.startsWith("[")) {
            val close = s.indexOf(']')
            if (close < 0) return "" to 0
            val host = s.substring(1, close)
            val portStr = s.substring(close + 1).removePrefix(":")
            return host to (portStr.toIntOrNull() ?: 0)
        }
        val colon = s.lastIndexOf(':')
        return if (colon < 0) s to 0 else s.substring(0, colon) to (s.substring(colon + 1).toIntOrNull() ?: 0)
    }

    private fun validPort(port: Int): Boolean = port in 1..65535

    private fun parseQuery(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty() || !pair.contains('=')) continue
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=')
            out[decodeUrl(k)] = v
        }
        return out
    }

    private fun decodeUrl(s: String): String = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)
}
