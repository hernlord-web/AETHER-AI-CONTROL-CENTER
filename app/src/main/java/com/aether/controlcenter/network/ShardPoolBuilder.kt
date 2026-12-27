package com.aether.controlcenter.network

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

/**
 * SHARD node-pool builder following MSN-GUARD ShardFmtBase + ShardOutboundBuilder:
 * maps VLESS / Trojan / VMess / Shadowsocks share links including `fm` (finalmask),
 * `cs` (cipherSuites), `fp` (fingerprint) and `pbk`/`sid`/`spx` reality parameters.
 */
object ShardPoolBuilder {

    data class ShardCandidate(
        val tag: String,
        val name: String,
        val host: String,
        val port: Int,
        val protocol: String,
        val outboundJson: String
    )

    /**
     * Exit-location filter: keeps candidates whose remark/name mentions [cc] (ISO-2 code or a known
     * country name, e.g. "DE", "Germany", "Frankfurt"). Used to build a SHARD pool limited to the
     * requested country so the Xray balancer can only pick nodes there.
     */
    fun filterByRegion(candidates: List<ShardCandidate>, cc: String): List<ShardCandidate> {
        val code = cc.trim().uppercase()
        if (!code.matches(Regex("^[A-Z]{2}$"))) return candidates
        return candidates.filter { ExitLocCheck.textMatchesCountry(it.name, code) }
    }

    private fun dec(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun queryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in rawQuery.split('&')) {
            val idx = part.indexOf('=')
            if (idx > 0) out[part.substring(0, idx)] = dec(part.substring(idx + 1))
            else if (part.isNotBlank()) out[part] = ""
        }
        return out
    }

    fun parseLinks(text: String, maxLinks: Int = 400): List<ShardCandidate> {
        val out = ArrayList<ShardCandidate>()
        val seen = HashSet<String>()
        var idx = 0
        for (lineRaw in text.lineSequence()) {
            val line = lineRaw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val low = line.lowercase()
            if (!(low.startsWith("vless://") || low.startsWith("trojan://") || low.startsWith("vmess://") || low.startsWith("ss://"))) continue
            if (!seen.add(line)) continue
            val c = runCatching { parseLine(line, idx) }.getOrNull()
            if (c != null) {
                out.add(c)
                idx++
                if (out.size >= maxLinks) break
            }
        }
        return out
    }

    fun parseLine(line: String, index: Int): ShardCandidate? {
        return when {
            line.startsWith("vless://", true) -> parseVlessOrTrojan(line, index, isVless = true)
            line.startsWith("trojan://", true) -> parseVlessOrTrojan(line, index, isVless = false)
            line.startsWith("vmess://", true) -> parseVmess(line, index)
            line.startsWith("ss://", true) -> parseSs(line, index)
            else -> null
        }
    }

    private fun safeUri(raw: String): URI {
        // Tolerate raw '@' or spaces inside userinfo by taking the last '@' before host
        val schemeEnd = raw.indexOf("://")
        val afterScheme = raw.substring(schemeEnd + 3)
        val at = afterScheme.lastIndexOf('@')
        val qStart = afterScheme.indexOf('?')
        if (at >= 0 && (qStart < 0 || at < qStart)) {
            val userPart = afterScheme.substring(0, at).replace(" ", "%20").replace("@", "%40")
            val rest = afterScheme.substring(at + 1).replace(" ", "%20")
            return URI(raw.substring(0, schemeEnd) + "://" + userPart + "@" + rest)
        }
        return URI(raw)
    }

    private fun parseVlessOrTrojan(line: String, index: Int, isVless: Boolean): ShardCandidate? {
        val uri = safeUri(line)
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val user = uri.userInfo?.let { dec(it) }.orEmpty()
        if (isVless && user.isBlank()) return null
        if (!isVless && user.isBlank()) return null
        val qp = queryParams(uri.rawQuery)
        val name = runCatching { uri.fragment?.let { dec(it) } }.getOrNull()?.takeIf { it.isNotBlank() } ?: host
        val tag = "shard-$index"
        val proto = if (isVless) "vless" else "trojan"

        val settings = JSONObject()
        if (isVless) {
            val u = JSONObject().put("id", user).put("encryption", qp["encryption"] ?: "none")
            qp["flow"]?.takeIf { it.isNotBlank() }?.let { u.put("flow", it) }
            val vnext = JSONObject().put("address", host).put("port", port).put("users", JSONArray().put(u))
            settings.put("vnext", JSONArray().put(vnext))
        } else {
            val srv = JSONObject().put("address", host).put("port", port).put("password", user)
            qp["flow"]?.takeIf { it.isNotBlank() }?.let { srv.put("flow", it) }
            settings.put("servers", JSONArray().put(srv))
        }

        val stream = buildStreamSettings(qp, qp["type"] ?: "tcp", qp["host"], qp["path"], qp["security"] ?: "", qp["sni"], host)
        val out = JSONObject().put("tag", tag).put("protocol", proto).put("settings", settings).put("streamSettings", stream)
        return ShardCandidate(tag, "$name ($proto)", host, port, proto, out.toString())
    }

    private fun parseVmess(line: String, index: Int): ShardCandidate? {
        val b64 = line.substringAfter("://").substringBefore("#")
        val jsonText = String(Base64.decode(b64.replace('-', '+').replace('_', '/') + "=".repeat((4 - b64.length % 4) % 4), Base64.DEFAULT), Charsets.UTF_8)
        val j = JSONObject(jsonText)
        val host = j.optString("add").ifBlank { return null }
        val port = j.optInt("port", 443)
        val name = j.optString("ps").ifBlank { host }
        val net = j.optString("net").ifBlank { "tcp" }
        val sec = if (j.optString("tls") == "tls" || j.optBoolean("tls", false)) "tls" else ""
        val qp = mapOf(
            "path" to j.optString("path"),
            "serviceName" to (if (net == "grpc") j.optString("path") else ""),
            "type" to (if (net == "tcp") j.optString("type") else net),
            "headerType" to j.optString("type"),
            "host" to j.optString("host")
        )
        val stream = buildStreamSettings(qp, net, j.optString("host"), j.optString("path"), sec, j.optString("sni"), host)
        if (sec.isBlank()) stream.put("security", "none")
        val user = JSONObject().put("id", j.optString("id")).put("alterId", j.optInt("aid", 0)).put("security", j.optString("scy").ifBlank { "auto" })
        val settings = JSONObject().put("vnext", JSONArray().put(JSONObject().put("address", host).put("port", port).put("users", JSONArray().put(user))))
        val tag = "shard-$index"
        val out = JSONObject().put("tag", tag).put("protocol", "vmess").put("settings", settings).put("streamSettings", stream)
        return ShardCandidate(tag, "$name (vmess)", host, port, "vmess", out.toString())
    }

    private fun parseSs(line: String, index: Int): ShardCandidate? {
        val body = line.substringAfter("://")
        val mainPart = body.substringBefore("#")
        val (userInfo, hostPort) = if (mainPart.contains('@')) {
            val at = mainPart.lastIndexOf('@')
            dec(mainPart.substring(0, at)) to mainPart.substring(at + 1)
        } else {
            val decFull = String(Base64.decode(mainPart.replace('-', '+').replace('_', '/'), Base64.DEFAULT), Charsets.UTF_8)
            val at = decFull.lastIndexOf('@')
            if (at < 0) return null
            decFull.substring(0, at) to decFull.substring(at + 1)
        }
        val hp = URI("tcp://$hostPort")
        val host = hp.host ?: return null
        val port = if (hp.port > 0) hp.port else 8388
        val colon = userInfo.indexOf(':')
        if (colon < 0) return null
        val method = userInfo.substring(0, colon)
        val password = userInfo.substring(colon + 1)
        val srv = JSONObject().put("address", host).put("port", port).put("method", method).put("password", password)
        val settings = JSONObject().put("servers", JSONArray().put(srv))
        val tag = "shard-$index"
        val out = JSONObject().put("tag", tag).put("protocol", "shadowsocks").put("settings", settings)
        return ShardCandidate(tag, "$host (ss)", host, port, "shadowsocks", out.toString())
    }

    private fun isDomain(s: String?): Boolean = !s.isNullOrBlank() && !s.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) && s.contains('.')

    /** Mirrors MSN-GUARD ShardOutboundBuilder.populateTransportSettings + populateTlsSettings */
    private fun buildStreamSettings(
        qp: Map<String, String>,
        netRaw: String,
        hostParam: String?,
        pathParam: String?,
        secRaw: String,
        sniParam: String?,
        server: String
    ): JSONObject {
        val net = when (netRaw.lowercase()) {
            "ws" -> "ws"
            "grpc" -> "grpc"
            "h2", "http" -> "h2"
            "httpupgrade" -> "httpupgrade"
            "xhttp", "splithttp" -> "xhttp"
            "hysteria2", "hy2" -> "hysteria"
            else -> "tcp"
        }
        val stream = JSONObject()
        stream.put("network", net)
        val path = pathParam?.takeIf { it.isNotBlank() } ?: "/"
        val host = hostParam.orEmpty()
        var sniExt: String? = null

        when (net) {
            "tcp" -> {
                val headerType = qp["headerType"] ?: "none"
                val tcp = JSONObject()
                val header = JSONObject()
                if (headerType == "http") {
                    header.put("type", "http")
                    val headers = JSONObject()
                        .put("User-Agent", JSONArray().put("Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36"))
                        .put("Accept-Encoding", JSONArray().put("gzip, deflate"))
                        .put("Connection", JSONArray().put("keep-alive"))
                        .put("Pragma", "no-cache")
                    val hosts = host.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    if (hosts.isNotEmpty()) headers.put("Host", JSONArray().apply { hosts.forEach { put(it) } })
                    val paths = path.split(",").map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("/") }
                    val req = JSONObject().put("version", "1.1").put("method", "GET").put("headers", headers)
                        .put("path", JSONArray().apply { paths.forEach { put(it) } })
                    header.put("request", req)
                    sniExt = hosts.firstOrNull()
                } else {
                    header.put("type", "none")
                    sniExt = host.ifBlank { null }
                }
                stream.put("tcpSettings", tcp.put("header", header))
            }
            "ws" -> {
                stream.put("wsSettings", JSONObject().put("host", host).put("path", path))
                sniExt = host
            }
            "httpupgrade" -> {
                stream.put("httpupgradeSettings", JSONObject().put("host", host).put("path", path))
                sniExt = host
            }
            "xhttp" -> {
                val x = JSONObject().put("host", host).put("path", path)
                qp["mode"]?.takeIf { it.isNotBlank() }?.let { x.put("mode", it) }
                qp["extra"]?.takeIf { it.isNotBlank() }?.let { runCatching { x.put("extra", JSONObject(it)) } }
                stream.put("xhttpSettings", x)
                sniExt = host
            }
            "h2" -> {
                val hosts = host.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                stream.put("http2Settings", JSONObject().put("host", JSONArray().apply { if (hosts.isEmpty()) put("") else hosts.forEach { put(it) } }).put("path", path))
                sniExt = hosts.firstOrNull()
            }
            "grpc" -> {
                val authority = qp["authority"].orEmpty()
                stream.put("grpcSettings", JSONObject()
                    .put("multiMode", qp["mode"] == "multi")
                    .put("serviceName", qp["serviceName"].orEmpty())
                    .put("authority", authority)
                    .put("idle_timeout", 60)
                    .put("health_check_timeout", 20))
                sniExt = authority
            }
        }

        // SHARD `fm` finalmask overlay (MSN-GUARD exact behavior)
        qp["fm"]?.takeIf { it.isNotBlank() }?.let { fm ->
            runCatching { stream.put("finalmask", JSONObject(fm)) }
        }

        val sec = secRaw.lowercase()
        stream.put("security", sec.ifEmpty { "none" })
        if (sec != "tls" && sec != "reality") return stream

        val allowInsecure = (qp["insecure"] == "1" || qp["allowInsecure"] == "1" || qp["allow_insecure"] == "1") && qp["pcs"].isNullOrBlank()
        val sni = when {
            !sniParam.isNullOrBlank() -> sniParam
            isDomain(hostParam) -> hostParam
            isDomain(server) -> server
            else -> sniExt
        }
        val tls = JSONObject().put("allowInsecure", allowInsecure)
        if (!sni.isNullOrBlank()) tls.put("serverName", sni)
        // SHARD `fp` fingerprint and `cs` cipherSuites
        qp["fp"]?.takeIf { it.isNotBlank() }?.let { tls.put("fingerprint", it) }
        val alpns = qp["alpn"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (alpns.isNotEmpty()) tls.put("alpn", JSONArray().apply { alpns.forEach { put(it) } })
        qp["cs"]?.takeIf { it.isNotBlank() }?.let { tls.put("cipherSuites", it) }
        qp["ech"]?.takeIf { it.isNotBlank() }?.let { tls.put("echConfigList", it) }
        qp["vcn"]?.takeIf { it.isNotBlank() }?.let { tls.put("verifyPeerCertByName", it) }
        qp["pcs"]?.takeIf { it.isNotBlank() }?.let { tls.put("pinnedPeerCertSha256", it) }
        qp["pbk"]?.takeIf { it.isNotBlank() }?.let { tls.put("publicKey", it) }
        qp["sid"]?.takeIf { it.isNotBlank() }?.let { tls.put("shortId", it) }
        qp["spx"]?.takeIf { it.isNotBlank() }?.let { tls.put("spiderX", it) }
        qp["pqv"]?.takeIf { it.isNotBlank() }?.let { tls.put("mldsa65Verify", it) }
        if (sec == "tls") {
            qp["echOutbound"]?.takeIf { it.isNotBlank() }?.let { tls.put("echOutbound", it) }
            stream.put("tlsSettings", tls)
        } else {
            stream.put("realitySettings", tls)
        }
        return stream
    }

    fun buildClientConfig(outbounds: List<ShardCandidate>, socksPort: Int, upstreamSocksPort: Int? = null): String {
        val inbounds = JSONArray().put(
            JSONObject().put("tag", "socks-in").put("listen", "127.0.0.1").put("port", socksPort)
                .put("protocol", "socks").put("settings", JSONObject().put("auth", "noauth").put("udp", true))
                .put("sniffing", JSONObject().put("enabled", true).put("destOverride", JSONArray().put("http").put("tls")))
        )
        val obsArr = JSONArray()
        val outArr = JSONArray()
        outbounds.forEach { c ->
            val obj = JSONObject(c.outboundJson)
            if (upstreamSocksPort != null) {
                obj.put("proxySettings", JSONObject().put("tag", "chain-upstream"))
            }
            outArr.put(obj)
            obsArr.put(c.tag)
        }
        if (upstreamSocksPort != null) {
            outArr.put(
                JSONObject().put("tag", "chain-upstream").put("protocol", "socks")
                    .put("settings", JSONObject().put("servers", JSONArray().put(
                        JSONObject().put("address", "127.0.0.1").put("port", upstreamSocksPort)
                    )))
            )
        }
        val routing = JSONObject()
            .put("domainStrategy", "IPIfNonMatch")
            .put("rules", JSONArray().put(JSONObject().put("type", "field").put("inboundTag", JSONArray().put("socks-in")).put("balancerTag", "shard-bal")))
            .put("balancers", JSONArray().put(JSONObject().put("tag", "shard-bal").put("selector", JSONArray().put("shard-")).put("strategy", JSONObject().put("type", "leastPing"))))
        val root = JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("inbounds", inbounds)
            .put("outbounds", outArr)
            .put("routing", routing)
            .put("observatory", JSONObject().put("subjectSelector", obsArr).put("probeUrl", "https://www.gstatic.com/generate_204").put("probeInterval", "60s"))
        return root.toString(2)
    }
}
