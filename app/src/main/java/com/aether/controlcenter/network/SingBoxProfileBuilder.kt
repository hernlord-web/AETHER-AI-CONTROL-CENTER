package com.aether.controlcenter.network

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Builds configs for the pni-vpn protocol cores bundled as libpnisingbox.so:
 *  - mode "singbox": sing-box JSON (v1.11/1.12 schema, matching pni-vpn ConfigBuilders.kt)
 *  - mode "outline": Outline SDK stealth proxy (--listen / --transport)
 * Also builds the local SOCKS5 -> HTTP bridge used to expose Opera VPN's HTTP proxy
 * on a uniform local SOCKS5 port for chaining and hev-socks5-tunnel.
 */
object SingBoxProfileBuilder {

    data class ParsedProfile(val outbound: JSONObject, val isWireGuard: Boolean = false, val name: String = "")

    /** Decoded `#fragment` remark of a share link (the human name that usually carries the country, e.g. "DE-1"). */
    private fun fragmentOf(raw: String): String {
        val idx = raw.indexOf('#')
        if (idx < 0) return ""
        val f = raw.substring(idx + 1).trim()
        return runCatching { URLDecoder.decode(f, "UTF-8") }.getOrDefault(f)
    }

    fun parseHostPort(raw: String, defaultPort: Int): Pair<String, Int> {
        val s = raw.trim().removePrefix("[").removeSuffix("]")
        if (s.isBlank()) throw IllegalArgumentException("Server host:port is required")
        val idx = s.lastIndexOf(':')
        return if (idx > 0 && s.indexOf(':') == idx) {
            val h = s.substring(0, idx)
            val p = s.substring(idx + 1).toIntOrNull() ?: defaultPort
            h to p
        } else {
            s.removePrefix("[").removeSuffix("]") to defaultPort
        }
    }

    fun upstreamOutbound(tag: String, upstreamUrl: String): JSONObject {
        val clean = upstreamUrl.trim()
        val normalized = if (clean.contains("://")) clean else "socks5://$clean"
        val uri = Uri.parse(normalized)
        val scheme = uri.scheme?.lowercase() ?: "socks5"
        val host = uri.host ?: throw IllegalArgumentException("Invalid upstream proxy address: $upstreamUrl")
        val port = if (uri.port > 0) uri.port else if (scheme.startsWith("http")) 8080 else 1080
        return if (scheme.startsWith("http")) {
            JSONObject().put("type", "http").put("tag", tag).put("server", host).put("server_port", port)
        } else {
            JSONObject().put("type", "socks").put("tag", tag).put("version", "5").put("server", host).put("server_port", port)
                .apply {
                    val ui = uri.userInfo
                    if (!ui.isNullOrBlank() && ui.contains(':')) {
                        put("username", ui.substringBefore(':'))
                        put("password", ui.substringAfter(':'))
                    }
                }
        }
    }

    private fun decodeB64(s: String): String {
        val clean = s.trim()
        val flags = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        val padded = when (clean.length % 4) {
            2 -> "$clean=="
            3 -> "$clean="
            else -> clean
        }
        return String(Base64.decode(padded, flags), StandardCharsets.UTF_8)
    }

    private fun paramsOf(uri: Uri): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (k in uri.queryParameterNames) {
            map[k.lowercase()] = uri.getQueryParameter(k).orEmpty()
        }
        return map
    }

    private fun allowInsecure(p: Map<String, String>): Boolean {
        val v = p["insecure"] ?: p["allowinsecure"] ?: p["allow_insecure"] ?: return false
        return v == "1" || v.equals("true", true)
    }

    private fun transportFromParams(p: Map<String, String>, defaultPath: String = ""): JSONObject? {
        val net = p["type"]?.lowercase().orEmpty()
        return when (net) {
            "ws", "websocket" -> JSONObject().put("type", "ws")
                .put("path", p["path"]?.ifBlank { null } ?: defaultPath.ifBlank { "/" })
                .apply { p["host"]?.takeIf { it.isNotBlank() }?.let { put("headers", JSONObject().put("Host", it)) } }
            "grpc" -> JSONObject().put("type", "grpc")
                .put("service_name", p["serviceName"] ?: p["servicename"] ?: p["path"].orEmpty())
            "httpupgrade" -> JSONObject().put("type", "httpupgrade")
                .put("path", p["path"]?.ifBlank { null } ?: "/")
                .apply { p["host"]?.takeIf { it.isNotBlank() }?.let { put("host", it) } }
            else -> null
        }
    }

    private fun tlsObject(serverName: String, insecure: Boolean, fp: String = ""): JSONObject =
        JSONObject().put("enabled", true).put("server_name", serverName).apply {
            if (insecure) put("insecure", true)
            if (fp.isNotBlank()) put("utls", JSONObject().put("enabled", true).put("fingerprint", fp))
        }

    fun parseLink(link: String, defaultPassword: String = ""): ParsedProfile {
        val raw = link.trim()
        require(raw.isNotEmpty()) { "Empty profile link" }
        val lower = raw.lowercase()

        if (raw.startsWith("{")) {
            val obj = JSONObject(raw)
            require(obj.has("type")) { "Outbound JSON must contain \"type\"" }
            val tag = obj.optString("tag").ifBlank { "proxy" }
            obj.put("tag", tag)
            return ParsedProfile(obj, obj.optString("type") == "wireguard", tag)
        }

        val scheme = lower.substringBefore("://")
        return when (scheme) {
            "ss", "shadowsocks" -> {
                val body = raw.substringAfter("://").substringBefore('#')
                val method: String
                val pass: String
                val host: String
                val port: Int
                if (body.contains('@')) {
                    val uiRaw = body.substringBeforeLast('@')
                    val hostPort = body.substringAfterLast('@')
                    val decodedUi = runCatching { decodeB64(uiRaw) }.getOrDefault(uiRaw)
                    val userPass = if (decodedUi.contains(':')) decodedUi else uiRaw
                    method = userPass.substringBefore(':')
                    pass = userPass.substringAfter(':', "")
                    val hp = parseHostPort(hostPort, 8388)
                    host = hp.first; port = hp.second
                } else {
                    val decoded = decodeB64(body)
                    val mp = decoded.substringBefore('@').split(':', limit = 2)
                    method = mp[0]
                    pass = mp.getOrElse(1) { "" }
                    val hp = parseHostPort(decoded.substringAfter('@'), 8388)
                    host = hp.first; port = hp.second
                }
                val out = JSONObject().put("type", "shadowsocks").put("server", host).put("server_port", port)
                    .put("method", method.ifBlank { "aes-256-gcm" }).put("password", pass)
                ParsedProfile(out, name = fragmentOf(raw))
            }

            "vmess" -> {
                val jsonText = decodeB64(raw.substringAfter("://"))
                val j = JSONObject(jsonText)
                val host = j.optString("add")
                val port = j.optInt("port", 443)
                val net = j.optString("net").ifBlank { "tcp" }
                val out = JSONObject().put("type", "vmess").put("server", host).put("server_port", port)
                    .put("uuid", j.optString("id"))
                    .put("security", j.optString("scy").ifBlank { j.optString("security").ifBlank { "auto" } })
                val aid = (j.opt("aid")?.toString()?.toIntOrNull() ?: 0)
                if (aid > 0) out.put("alter_id", aid)
                if (j.optString("tls").equals("tls", true) || j.optString("tls") == "1") {
                    out.put("tls", tlsObject(j.optString("sni").ifBlank { j.optString("host").ifBlank { host } }, false))
                }
                if (net == "ws") {
                    val tr = JSONObject().put("type", "ws").put("path", j.optString("path").ifBlank { "/" })
                    val h = j.optString("host")
                    if (h.isNotBlank()) tr.put("headers", JSONObject().put("Host", h))
                    out.put("transport", tr)
                } else if (net == "grpc") {
                    out.put("transport", JSONObject().put("type", "grpc").put("service_name", j.optString("path")))
                }
                ParsedProfile(out, name = j.optString("ps"))
            }

            "vless", "trojan" -> {
                val uri = Uri.parse(raw)
                val host = uri.host ?: throw IllegalArgumentException("Missing host in link")
                val port = if (uri.port > 0) uri.port else 443
                val p = paramsOf(uri)
                val userInfo = uri.userInfo.orEmpty()
                val out = if (scheme == "vless") {
                    JSONObject().put("type", "vless").put("server", host).put("server_port", port).put("uuid", userInfo)
                        .apply { p["flow"]?.takeIf { it.isNotBlank() }?.let { put("flow", it) } }
                } else {
                    JSONObject().put("type", "trojan").put("server", host).put("server_port", port).put("password", userInfo)
                }
                val sec = p["security"]?.lowercase().orEmpty()
                val sni = p["sni"]?.ifBlank { p["peer"] } ?: host
                when {
                    sec == "reality" -> out.put("tls", tlsObject(sni, false, p["fp"] ?: "chrome")
                        .put("reality", JSONObject().put("enabled", true)
                            .put("public_key", p["pbk"].orEmpty()).put("short_id", p["sid"].orEmpty())))
                    sec == "tls" || scheme == "trojan" && sec != "none" -> out.put("tls", tlsObject(sni, allowInsecure(p), p["fp"].orEmpty()))
                    p["tls"] == "tls" -> out.put("tls", tlsObject(sni, allowInsecure(p)))
                }
                transportFromParams(p)?.let { out.put("transport", it) }
                ParsedProfile(out, name = fragmentOf(raw))
            }

            "hysteria2", "hy2" -> {
                val uri = Uri.parse(raw)
                val host = uri.host ?: throw IllegalArgumentException("Missing host in Hysteria2 link")
                val port = if (uri.port > 0) uri.port else 443
                val p = paramsOf(uri)
                val password = (uri.userInfo?.takeIf { it.isNotBlank() } ?: defaultPassword)
                    .let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                val out = JSONObject().put("type", "hysteria2").put("server", host).put("server_port", port)
                    .put("password", password)
                    .put("tls", tlsObject(p["sni"]?.ifBlank { null } ?: host, allowInsecure(p)))
                val obfs = p["obfs"].orEmpty()
                val obfsPass = p["obfs-password"].orEmpty()
                if (obfs.isNotBlank() && !obfs.equals("none", true) && obfsPass.isNotBlank()) {
                    out.put("obfs", JSONObject().put("type", obfs).put("password", obfsPass))
                }
                ParsedProfile(out, name = fragmentOf(raw))
            }

            "tuic" -> {
                val uri = Uri.parse(raw)
                val host = uri.host ?: throw IllegalArgumentException("Missing host in TUIC link")
                val port = if (uri.port > 0) uri.port else 443
                val p = paramsOf(uri)
                val ui = uri.userInfo.orEmpty()
                val uuid = ui.substringBefore(':')
                val pwd = ui.substringAfter(':', "")
                val out = JSONObject().put("type", "tuic").put("server", host).put("server_port", port)
                    .put("uuid", uuid)
                    .apply { if (pwd.isNotEmpty()) put("password", pwd) }
                    .put("congestion_control", p["congestion_control"]?.ifBlank { null } ?: "bbr")
                    .put("tls", tlsObject(p["sni"]?.ifBlank { null } ?: host, allowInsecure(p)).put("alpn", JSONArray().put("h3")))
                ParsedProfile(out, name = fragmentOf(raw))
            }

            "anytls" -> {
                val uri = Uri.parse(raw)
                val host = uri.host ?: throw IllegalArgumentException("Missing host in AnyTLS link")
                val port = if (uri.port > 0) uri.port else 443
                val p = paramsOf(uri)
                val password = (uri.userInfo?.takeIf { it.isNotBlank() } ?: defaultPassword)
                val out = JSONObject().put("type", "anytls").put("server", host).put("server_port", port)
                    .put("password", password)
                    .put("tls", tlsObject(p["sni"]?.ifBlank { p["peer"] } ?: host, allowInsecure(p)))
                ParsedProfile(out, name = fragmentOf(raw))
            }

            "ssh" -> {
                val uri = Uri.parse(raw)
                val host = uri.host ?: throw IllegalArgumentException("Missing host in SSH link")
                val port = if (uri.port > 0) uri.port else 22
                val ui = uri.userInfo.orEmpty()
                val user = if (ui.contains(':')) ui.substringBefore(':') else ui.ifBlank { "root" }
                val pwd = (if (ui.contains(':')) ui.substringAfter(':') else defaultPassword)
                val out = JSONObject().put("type", "ssh").put("server", host).put("server_port", port).put("user", user)
                    .apply { if (pwd.isNotBlank()) put("password", pwd) }
                ParsedProfile(out, name = fragmentOf(raw))
            }

            "wireguard", "wg" -> {
                val uri = Uri.parse(raw)
                val host = uri.host ?: throw IllegalArgumentException("Missing WireGuard server host")
                val port = if (uri.port > 0) uri.port else 51820
                val p = paramsOf(uri)
                val priv = p["privatekey"] ?: p["private_key"] ?: uri.userInfo.orEmpty()
                val pub = p["publickey"] ?: p["public_key"] ?: p["peer_pubkey"] ?: p["peerpublickey"] ?: ""
                require(priv.isNotBlank() && pub.isNotBlank()) { "WireGuard link requires privatekey and publickey parameters" }
                val addrs = (p["address"] ?: "172.16.0.2/32").split(',').map { it.trim() }.filter { it.isNotBlank() }
                    .map { if (it.contains('/')) it else if (it.contains(':')) "$it/128" else "$it/32" }
                val peer = JSONObject().put("address", host).put("port", port).put("public_key", pub)
                    .put("allowed_ips", JSONArray().put("0.0.0.0/0").put("::/0"))
                    .apply {
                        (p["presharedkey"] ?: p["pre_shared_key"])?.takeIf { it.isNotBlank() }?.let { put("pre_shared_key", it) }
                        p["keepalive"]?.toIntOrNull()?.let { put("persistent_keepalive_interval", it) }
                    }
                val ep = JSONObject().put("type", "wireguard").put("system", false)
                    .put("address", JSONArray().apply { addrs.forEach { put(it) } })
                    .put("private_key", priv).put("peers", JSONArray().put(peer))
                p["mtu"]?.toIntOrNull()?.takeIf { it in 1280..1500 }?.let { ep.put("mtu", it) }
                ParsedProfile(ep, isWireGuard = true, name = fragmentOf(raw))
            }

            else -> throw IllegalArgumentException("Unsupported profile scheme '$scheme'. Supported: vless, vmess, trojan, ss, hysteria2/hy2, tuic, anytls, ssh, wireguard/wg (or sing-box JSON).")
        }
    }

    private fun splitLinks(input: String): List<String> {
        val t = input.trim()
        if (t.startsWith("{")) return listOf(t)
        return t.split(Regex("\\r?\\n"))
            .flatMap { line -> line.split(Regex("(?=(?:vless|vmess|trojan|ss|hysteria2|hy2|tuic|anytls|ssh|wireguard|wg)://)", RegexOption.IGNORE_CASE)) }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    /**
     * Builds a sing-box JSON config for [port].
     * [chainUpstream] is an optional upstream URL (socks5:// or http://) applied via sing-box `detour`.
     */
    fun buildConfig(
        input: String,
        port: Int,
        defaultProtocol: String = "auto",
        password: String = "",
        serverAddress: String = "",
        chainUpstream: String = "",
        region: String = ""
    ): String {
        val trimmed = input.trim()
        val root = if (trimmed.startsWith("{")) {
            val json = JSONObject(trimmed)
            if (json.has("outbounds")) {
                // Full sing-box config supplied by user: pin SOCKS inbound to our loopback port.
                val cleanedInbounds = JSONArray()
                    .put(JSONObject().put("type", "socks").put("tag", "socks-in").put("listen", "127.0.0.1").put("listen_port", port))
                json.put("inbounds", cleanedInbounds)
                if (!json.has("outbounds") || json.getJSONArray("outbounds").length() == 0) {
                    throw IllegalArgumentException("Custom sing-box JSON has no outbounds")
                }
                if (!json.has("route")) {
                    val firstTag = json.getJSONArray("outbounds").getJSONObject(0).optString("tag", "proxy-0")
                    json.put("route", JSONObject().put("final", firstTag).put("default_domain_resolver", "dns-direct"))
                }
                if (!json.has("log")) json.put("log", JSONObject().put("level", "info"))
                json
            } else {
                assembleFromProfiles(listOf(parseLink(trimmed, password)), port, chainUpstream)
            }
        } else {
            val lines = splitLinks(trimmed)
            if (lines.isEmpty()) {
                if (defaultProtocol == "anytls" && serverAddress.isNotBlank()) {
                    val hp = parseHostPort(serverAddress, 443)
                    val out = JSONObject().put("type", "anytls").put("tag", "proxy")
                        .put("server", hp.first).put("server_port", hp.second).put("password", password)
                        .put("tls", tlsObject(hp.first, false))
                    assembleFromProfiles(listOf(ParsedProfile(out)), port, chainUpstream)
                } else {
                    throw IllegalArgumentException(
                        "No sing-box profile supplied. Paste a link (hysteria2://, tuic://, anytls://, vless://, trojan://, vmess://, ss://, ssh://, wireguard://) or sing-box JSON."
                    )
                }
            } else {
                var parsed = lines.map { line -> parseLink(line, password) }
                // Exit location: when a 2-letter country code is chosen, keep ONLY pool nodes whose
                // remark/name/tag/server mentions that country (code or known name, e.g. "DE", "Germany").
                // Previously the filter looked at outbound tags that parseLink never set, so it never matched
                // and the urltest balancer picked a random node — the exit country never changed.
                val cc = region.trim().uppercase()
                if (cc.matches(Regex("^[A-Z]{2}$")) && lines.size > 1) {
                    val matched = parsed.filter { p ->
                        val text = listOf(p.name, p.outbound.optString("tag"), p.outbound.optString("server"), p.outbound.optString("server_name"))
                            .joinToString(" ")
                        ExitLocCheck.textMatchesCountry(text, cc)
                    }
                    if (matched.isNotEmpty()) {
                        parsed = matched
                    } else if (trimmed.startsWith("{")) {
                        // single JSON outbound: nothing to choose
                    } else {
                        throw IllegalArgumentException(
                            "No sing-box profile in the pool matches exit country $cc. Add a link for $cc (e.g. remark \"$cc-1\") or change the exit location."
                        )
                    }
                }
                assembleFromProfiles(parsed, port, chainUpstream)
            }
        }
        applyChainUpstream(root, chainUpstream)
        return root.toString(2)
    }

    private fun assembleFromProfiles(profiles: List<ParsedProfile>, port: Int, chainUpstream: String): JSONObject {
        val outbounds = JSONArray()
        val endpoints = JSONArray()
        val wgCount = profiles.count { it.isWireGuard }

        val tags = mutableListOf<String>()
        profiles.forEachIndexed { i, p ->
            val tag = if (profiles.size == 1) "proxy" else "proxy-$i"
            val obj = p.outbound
            obj.put("tag", tag)
            if (p.isWireGuard && wgCount == profiles.size) {
                endpoints.put(obj)
            } else if (!p.isWireGuard) {
                outbounds.put(obj)
            } else {
                // Mixed pool with a WireGuard entry: convert WG to a local detour target is complex;
                // keep non-WG entries in urltest pool to avoid sing-box dialer type conflicts.
                return@forEachIndexed
            }
            tags.add(tag)
        }
        require(tags.isNotEmpty()) { "Profile pool contained no usable sing-box outbounds" }

        if (tags.size > 1) {
            val group = JSONObject().put("type", "urltest").put("tag", "proxy")
                .put("outbounds", JSONArray().apply { tags.forEach { put(it) } })
                .put("url", "https://www.gstatic.com/generate_204")
                .put("interval", "3m").put("tolerance", 100)
            outbounds.put(group)
        }
        outbounds.put(JSONObject().put("type", "direct").put("tag", "direct"))

        val root = JSONObject()
            .put("log", JSONObject().put("level", "info").put("timestamp", true))
            .put("inbounds", JSONArray().put(
                JSONObject().put("type", "socks").put("tag", "socks-in").put("listen", "127.0.0.1").put("listen_port", port)
            ))

        if (endpoints.length() > 0) root.put("endpoints", endpoints)
        root.put("outbounds", outbounds)
        root.put("dns", JSONObject().put("servers", JSONArray()
            .put(JSONObject().put("type", "udp").put("tag", "dns-remote").put("server", "1.1.1.1").put("detour", "proxy"))
            .put(JSONObject().put("type", "udp").put("tag", "dns-direct").put("server", "1.0.0.1"))
        ).put("final", "dns-remote"))
        val route = JSONObject().put("default_domain_resolver", "dns-direct").put("final", "proxy")
        // Base rule "Iran": .ir domains + Iranian CIDRs go direct (bypass the tunnel).
        val iranCidrs = IranBypass.cachedCidrs
        if (IranBypass.routingEnabled) {
            val rules = JSONArray()
            rules.put(JSONObject().put("domain_suffix", JSONArray().put("ir").put("xn--mgba3a4f16a")).put("outbound", "direct"))
            if (iranCidrs.isNotEmpty()) {
                rules.put(JSONObject().put("ip_cidr", JSONArray(iranCidrs)).put("outbound", "direct"))
            }
            route.put("rules", rules)
        }
        root.put("route", route)
        return root
    }

    private fun applyChainUpstream(root: JSONObject, chainUpstream: String) {
        if (chainUpstream.isBlank()) return
        val outs = root.getJSONArray("outbounds")
        val upTag = "chain-upstream"
        var alreadyHas = false
        for (i in 0 until outs.length()) {
            if (outs.getJSONObject(i).optString("tag") == upTag) alreadyHas = true
        }
        if (!alreadyHas) outs.put(upstreamOutbound(upTag, chainUpstream))
        for (i in 0 until outs.length()) {
            val o = outs.getJSONObject(i)
            val t = o.optString("tag")
            val type = o.optString("type")
            if (t != upTag && type != "direct" && type != "urltest" && type != "selector") {
                o.put("detour", upTag)
            }
        }
        // Route final should stay on "proxy" (which itself detours via chain-upstream).
    }

    /** Local SOCKS5 inbound on [socksPort] forwarding to local HTTP CONNECT proxy at 127.0.0.1:[httpPort]. */
    fun buildHttpToSocksBridgeConfig(httpPort: Int, socksPort: Int, upstreamTag: String = "opera-http"): String {
        val root = JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put("inbounds", JSONArray().put(
                JSONObject().put("type", "socks").put("tag", "socks-in").put("listen", "127.0.0.1").put("listen_port", socksPort)
            ))
            .put("outbounds", JSONArray()
                .put(JSONObject().put("type", "http").put("tag", upstreamTag).put("server", "127.0.0.1").put("server_port", httpPort))
                .put(JSONObject().put("type", "direct").put("tag", "direct")))
            .put("route", JSONObject().put("final", upstreamTag))
        return root.toString(2)
    }
}
