package com.aether.controlcenter.network

import com.aether.controlcenter.data.db.ProxyServerEntity
import com.aether.controlcenter.security.KeystoreCipher
import com.aether.controlcenter.util.appJson
import kotlinx.serialization.json.*
import java.net.InetAddress
import java.net.URLDecoder
import java.util.Base64

/** Pure IPv4 route math used to exclude server IP and loopback from VpnService TUN routes (loop prevention). */
object VpnRouteMath {
    fun ipToLong(ip: String): Long {
        val parts = ip.split('.')
        require(parts.size == 4) { "Not an IPv4 address: $ip" }
        var r = 0L
        for (p in parts) {
            val v = p.toInt()
            require(v in 0..255) { "Invalid IPv4 octet" }
            r = (r shl 8) or v.toLong()
        }
        return r and 0xFFFFFFFFL
    }

    fun longToIp(v: Long): String =
        ((v shr 24) and 255).toString() + "." + ((v shr 16) and 255).toString() + "." + ((v shr 8) and 255).toString() + "." + (v and 255).toString()

    fun containsIp(cidrIp: String, prefix: Int, targetIp: String): Boolean {
        if (prefix == 0) return true
        val shift = 32 - prefix
        return (ipToLong(cidrIp) ushr shift) == (ipToLong(targetIp) ushr shift)
    }

    private fun mask(prefix: Int): Long = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL

    fun rangeToCidrs(start: Long, end: Long): List<Pair<String, Int>> {
        val out = mutableListOf<Pair<String, Int>>()
        var s = start and 0xFFFFFFFFL
        val e = end and 0xFFFFFFFFL
        while (s <= e) {
            val alignBits = if (s == 0L) 32 else java.lang.Long.numberOfTrailingZeros(s).coerceAtMost(32)
            var blockBits = alignBits
            while (blockBits > 0 && (1L shl blockBits) - 1 > (e - s)) blockBits--
            val prefix = 32 - blockBits
            out.add(longToIp(s) to prefix)
            s += (1L shl blockBits)
        }
        return out
    }

    fun subtract(baseIp: String, basePrefix: Int, excludes: List<Pair<String, Int>>): List<Pair<String, Int>> {
        var intervals = listOf(ipToLong(baseIp) and mask(basePrefix) to ((ipToLong(baseIp) and mask(basePrefix)) + (1L shl (32 - basePrefix)) - 1))
        for ((exIp, exPrefix) in excludes) {
            val exStart = ipToLong(exIp) and mask(exPrefix)
            val exEnd = exStart + (1L shl (32 - exPrefix)) - 1
            val next = mutableListOf<Pair<Long, Long>>()
            for ((s, e) in intervals) {
                if (exEnd < s || exStart > e) next.add(s to e)
                else {
                    if (s < exStart) next.add(s to (exStart - 1))
                    if (exEnd < e) next.add((exEnd + 1) to e)
                }
            }
            intervals = next
        }
        return intervals.flatMap { (s, e) -> rangeToCidrs(s, e) }
    }

    fun vpnRoutesExcluding(serverIpv4: String): List<Pair<String, Int>> {
        val excludes = mutableListOf("127.0.0.0" to 8)
        if (serverIpv4.isNotBlank() && !serverIpv4.contains(':')) excludes.add(serverIpv4 to 32)
        return listOf("0.0.0.0" to 1, "128.0.0.0" to 1).flatMap { (ip, p) -> subtract(ip, p, excludes) }
            .sortedBy { it.second }
    }
}

data class PlainServer(
    val id: String,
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
    companion object {
        fun fromEntity(e: ProxyServerEntity, decrypt: (String) -> String = { KeystoreCipher.decrypt(it) }): PlainServer = PlainServer(
            id = e.id, name = e.name, protocol = e.protocol, address = e.address, port = e.port,
            uuid = if (e.uuidEnc.isBlank()) "" else runCatching { decrypt(e.uuidEnc) }.getOrDefault(""),
            password = if (e.passwordEnc.isBlank()) "" else runCatching { decrypt(e.passwordEnc) }.getOrDefault(""),
            alterId = e.alterId, security = e.security, network = e.network, headerType = e.headerType,
            path = e.path, host = e.host, sni = e.sni, tls = e.tls, extraJson = e.extraJson
        )
    }
}

object XrayConfigBuilder {
    private val prettyJson = appJson

    /** Build full Xray config with local SOCKS5 on 127.0.0.1:10808 (UDP enabled) + private-IP direct routing. */
    fun buildClientConfig(server: PlainServer, socksPort: Int = 10808, resolveServerIp: Boolean = false, iranDirect: Boolean = false, iranCidrs: List<String> = emptyList()): String {
        val root = buildJsonObject {
            put("log", buildJsonObject { put("loglevel", "warning") })
            put("dns", buildJsonObject {
                putJsonArray("servers") {
                    add(JsonPrimitive("1.1.1.1"))
                    add(JsonPrimitive("1.0.0.1"))
                }
            })
            putJsonArray("inbounds") {
                add(buildJsonObject {
                    put("tag", "socks-in")
                    put("listen", "127.0.0.1")
                    put("port", socksPort)
                    put("protocol", "socks")
                    putJsonObject("settings") {
                        put("auth", "noauth")
                        put("udp", true)
                        put("ip", "127.0.0.1")
                    }
                    putJsonObject("sniffing") {
                        put("enabled", true)
                        putJsonArray("destOverride") { add(JsonPrimitive("http")); add(JsonPrimitive("tls")) }
                    }
                })
            }
            putJsonArray("outbounds") {
                add(outboundJson(server, resolveServerIp))
                add(buildJsonObject {
                    put("tag", "direct")
                    put("protocol", "freedom")
                    putJsonObject("settings") { put("domainStrategy", "UseIP") }
                })
                add(buildJsonObject {
                    put("tag", "block")
                    put("protocol", "blackhole")
                })
            }
            putJsonObject("routing") {
                put("domainStrategy", "IPIfNonMatch")
                putJsonArray("rules") {
                    add(buildJsonObject {
                        put("type", "field")
                        put("outboundTag", "direct")
                        putJsonArray("ip") {
                            add(JsonPrimitive("10.0.0.0/8"))
                            add(JsonPrimitive("172.16.0.0/12"))
                            add(JsonPrimitive("192.168.0.0/16"))
                            add(JsonPrimitive("127.0.0.0/8"))
                            add(JsonPrimitive("169.254.0.0/16"))
                        }
                    })
                    if (iranDirect) {
                        // Base rule Iran: .ir domains + Iranian CIDRs go direct (local ISP), bypassing the tunnel.
                        add(buildJsonObject {
                            put("type", "field")
                            put("outboundTag", "direct")
                            putJsonArray("domain") {
                                add(JsonPrimitive("domain:ir"))
                                add(JsonPrimitive("domain:xn--mgba3a4f16a"))
                            }
                        })
                        if (iranCidrs.isNotEmpty()) {
                            add(buildJsonObject {
                                put("type", "field")
                                put("outboundTag", "direct")
                                putJsonArray("ip") { iranCidrs.forEach { add(JsonPrimitive(it)) } }
                            })
                        }
                    }
                }
            }
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root)
    }

    fun outboundJson(server: PlainServer, resolveServerIp: Boolean = false): JsonObject {
        val connectAddress = if (resolveServerIp) {
            runCatching { InetAddress.getAllByName(server.address).firstOrNull()?.hostAddress ?: server.address }.getOrDefault(server.address)
        } else server.address
        val extra = runCatching { appJson.parseToJsonElement(server.extraJson).jsonObject }.getOrDefault(buildJsonObject {})

        val settings: JsonObject = when (server.protocol) {
            "vmess" -> buildJsonObject {
                putJsonArray("vnext") {
                    add(buildJsonObject {
                        put("address", connectAddress)
                        put("port", server.port)
                        putJsonArray("users") {
                            add(buildJsonObject {
                                put("id", server.uuid)
                                put("alterId", server.alterId)
                                put("security", server.security.ifBlank { "auto" })
                            })
                        }
                    })
                }
            }
            "vless" -> buildJsonObject {
                putJsonArray("vnext") {
                    add(buildJsonObject {
                        put("address", connectAddress)
                        put("port", server.port)
                        putJsonArray("users") {
                            add(buildJsonObject {
                                put("id", server.uuid)
                                put("encryption", extra["encryption"]?.jsonPrimitive?.content ?: "none")
                                extra["flow"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { put("flow", it) }
                            })
                        }
                    })
                }
            }
            "trojan" -> buildJsonObject {
                putJsonArray("servers") {
                    add(buildJsonObject {
                        put("address", connectAddress)
                        put("port", server.port)
                        put("password", server.password)
                    })
                }
            }
            "ss" -> buildJsonObject {
                putJsonArray("servers") {
                    add(buildJsonObject {
                        put("address", connectAddress)
                        put("port", server.port)
                        put("method", server.security.ifBlank { "aes-256-gcm" })
                        put("password", server.password)
                    })
                }
            }
            "socks" -> buildJsonObject {
                putJsonArray("servers") {
                    add(buildJsonObject {
                        put("address", connectAddress)
                        put("port", server.port)
                        val user = extra["username"]?.jsonPrimitive?.content.orEmpty().ifBlank { server.uuid }
                        if (user.isNotBlank()) {
                            putJsonArray("users") {
                                add(buildJsonObject { put("user", user); put("pass", server.password) })
                            }
                        }
                    })
                }
            }
            "http" -> buildJsonObject {
                putJsonArray("servers") {
                    add(buildJsonObject {
                        put("address", connectAddress)
                        put("port", server.port)
                        val user = extra["username"]?.jsonPrimitive?.content.orEmpty().ifBlank { server.uuid }
                        if (user.isNotBlank()) {
                            putJsonArray("users") {
                                add(buildJsonObject { put("user", user); put("pass", server.password) })
                            }
                        }
                    })
                }
            }
            else -> throw IllegalArgumentException("Unsupported outbound protocol: ${server.protocol}")
        }

        val stream = buildStreamSettings(server, extra)
        return buildJsonObject {
            put("tag", "proxy")
            put("protocol", if (server.protocol == "ss") "shadowsocks" else server.protocol)
            put("settings", settings)
            if (stream != null) put("streamSettings", stream)
        }
    }

    private fun buildStreamSettings(server: PlainServer, extra: JsonObject): JsonObject? {
        val net = server.network.ifBlank { "tcp" }
        val hasStream = server.tls || server.security.equals("reality", true) || server.security.equals("tls", true) || net != "tcp" || server.headerType != "none"
        if (!hasStream) return null
        return buildJsonObject {
            put("network", net)
            val transportSecurity = extra["transportSecurity"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: server.security
            when {
                transportSecurity.equals("reality", ignoreCase = true) -> {
                    put("security", "reality")
                    putJsonObject("realitySettings") {
                        put("serverName", server.sni.ifBlank { server.host })
                        put("publicKey", extra["pbk"]?.jsonPrimitive?.content.orEmpty())
                        put("shortId", extra["sid"]?.jsonPrimitive?.content.orEmpty())
                        put("spiderX", extra["spx"]?.jsonPrimitive?.content ?: "")
                        put("fingerprint", extra["fp"]?.jsonPrimitive?.content ?: "chrome")
                    }
                }
                server.tls || transportSecurity.equals("tls", ignoreCase = true) -> {
                    put("security", "tls")
                    putJsonObject("tlsSettings") {
                        val sni = server.sni.ifBlank { server.host }.ifBlank { server.address }
                        put("serverName", sni)
                        put("allowInsecure", false)
                    }
                }
                else -> put("security", "none")
            }
            when (net) {
                "ws" -> putJsonObject("wsSettings") {
                    put("path", server.path.ifBlank { "/" })
                    if (server.host.isNotBlank()) putJsonObject("headers") { put("Host", server.host) }
                }
                "grpc" -> putJsonObject("grpcSettings") {
                    put("serviceName", server.path)
                }
                "h2", "http" -> putJsonObject("httpSettings") {
                    put("path", server.path.ifBlank { "/" })
                    if (server.host.isNotBlank()) putJsonArray("host") { add(JsonPrimitive(server.host)) }
                }
                "tcp" -> if (server.headerType == "http") {
                    putJsonObject("tcpSettings") {
                        putJsonObject("header") {
                            put("type", "http")
                            putJsonObject("request") {
                                put("path", JsonArray(listOf(JsonPrimitive(server.path.ifBlank { "/" }))))
                                put("headers", buildJsonObject {
                                    if (server.host.isNotBlank()) put("Host", JsonArray(listOf(JsonPrimitive(server.host))))
                                })
                            }
                        }
                    }
                }
            }
        }
    }

    fun toShareUri(s: PlainServer): String {
        val name = java.net.URLEncoder.encode(s.name, "UTF-8")
        return when (s.protocol) {
            "vmess" -> {
                val obj = buildJsonObject {
                    put("v", "2"); put("ps", s.name); put("add", s.address); put("port", s.port.toString())
                    put("id", s.uuid); put("aid", s.alterId.toString()); put("scy", s.security.ifBlank { "auto" })
                    put("net", s.network); put("type", s.headerType); put("host", s.host); put("path", s.path)
                    put("tls", if (s.tls) "tls" else "")
                }.toString()
                "vmess://" + Base64.getEncoder().withoutPadding().encodeToString(obj.toByteArray())
            }
            "vless", "trojan" -> {
                val user = if (s.protocol == "vless") s.uuid else s.password
                val params = mutableListOf("type=${s.network}", "security=${if (s.tls) "tls" else s.security}")
                if (s.sni.isNotBlank()) params.add("sni=${enc(s.sni)}")
                if (s.path.isNotBlank()) params.add("path=${enc(s.path)}")
                if (s.host.isNotBlank()) params.add("host=${enc(s.host)}")
                val u = if (s.protocol == "vless") enc(user) else java.net.URLEncoder.encode(user, "UTF-8")
                "${s.protocol}://$u@${s.address}:${s.port}?${params.joinToString("&")}#$name"
            }
            "ss" -> {
                val mp = Base64.getUrlEncoder().withoutPadding().encodeToString("${s.security}:${s.password}".toByteArray())
                "ss://$mp@${s.address}:${s.port}#$name"
            }
            else -> "${s.protocol}://${s.address}:${s.port}#$name"
        }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
