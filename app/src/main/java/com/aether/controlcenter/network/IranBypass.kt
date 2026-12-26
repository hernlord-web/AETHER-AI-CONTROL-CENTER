package com.aether.controlcenter.network

import android.content.Context

/**
 * "Base rule: Iran" — Iranian traffic is bypassed (sent direct via the phone's local ISP),
 * everything else goes through the VPN tunnel.
 *
 * Two layers cooperate:
 *  1. TUN split-exclusion: Iranian IPv4 ranges are NOT routed into the VPN interface, so
 *     connections to Iranian IPs leave directly via the normal connection.
 *  2. Xray/sing-box routing: `.ir` domains and the same Iranian CIDRs are routed to `direct`.
 *
 * The range list lives in `assets/iran_cidrs.txt` (collapsed RIPE allocations) so it can be
 * refreshed without code changes.
 */
object IranBypass {
    const val RULE_NAME = "iran"

    /** Fallback set covering the major Iranian ISP allocations if the asset is missing. */
    private val FALLBACK_CIDRS: List<String> = listOf(
        "2.144.0.0/14", "2.176.0.0/12", "5.22.0.0/17", "5.52.0.0/16", "5.72.0.0/15", "5.106.0.0/16",
        "31.2.0.0/16", "37.32.0.0/13", "37.148.0.0/14", "37.202.0.0/15", "37.255.0.0/16",
        "46.32.0.0/16", "62.102.0.0/16", "77.104.64.0/18", "78.38.0.0/15", "79.127.0.0/17",
        "80.191.0.0/12", "81.12.0.0/15", "83.147.0.0/18", "85.133.0.0/16", "85.185.0.0/16",
        "85.198.0.0/16", "87.107.0.0/16", "88.132.0.0/14", "89.32.0.0/14", "89.144.0.0/16",
        "91.98.0.0/15", "91.107.0.0/16", "91.184.0.0/13", "94.101.0.0/16", "95.38.0.0/16",
        "95.156.0.0/15", "109.125.0.0/16", "109.162.0.0/16", "109.201.0.0/16", "113.197.0.0/16",
        "151.232.0.0/14", "158.58.0.0/16", "159.20.0.0/16", "164.215.0.0/16", "178.22.0.0/16",
        "178.131.0.0/16", "178.173.128.0/17", "185.48.0.0/22", "185.56.84.0/22", "188.0.240.0/20",
        "188.34.0.0/16", "188.121.96.0/19", "188.158.0.0/15", "188.208.0.0/13", "188.229.0.0/16",
        "193.1.0.0/17", "195.146.32.0/19", "195.181.0.0/16", "195.245.64.0/19", "212.16.64.0/18",
        "212.33.192.0/18", "213.176.0.0/13", "213.195.0.0/17", "217.11.16.0/20", "217.25.48.0/20",
        "217.144.104.0/23", "217.146.160.0/22", "217.194.200.0/21", "217.198.190.0/24",
        "217.218.0.0/15", "220.100.0.0/16"
    )

    @Volatile private var cached: List<String>? = null

    /** Context-free snapshot for config builders (set by the manager via [prepare]). */
    @Volatile var cachedCidrs: List<String> = emptyList()
        private set

    /** True when the "Iran bypass" base rule is active for config generation. */
    @Volatile var routingEnabled: Boolean = true

    /** Called once with the app context so builders can read the CIDR list without a Context. */
    fun prepare(context: Context) {
        cachedCidrs = cidrs(context)
    }

    /** Reads `iran_cidrs.txt` from assets once. */
    @Synchronized
    fun cidrs(context: Context): List<String> {
        cached?.let { return it }
        val loaded = runCatching {
            context.assets.open("iran_cidrs.txt").bufferedReader().useLines { lines ->
                lines.map { it.trim() }.filter { it.contains('/') }.toList()
            }
        }.getOrNull().orEmpty()
        cached = if (loaded.size >= 100) loaded else FALLBACK_CIDRS
        return cached!!
    }

    /** Parses a CIDR string into (networkIp, prefixLength); null when malformed. */
    fun parseCidr(cidr: String): Pair<String, Int>? {
        val idx = cidr.indexOf('/')
        if (idx <= 0) return null
        val ip = cidr.substring(0, idx).trim()
        val prefix = cidr.substring(idx + 1).trim().toIntOrNull() ?: return null
        if (prefix !in 0..32) return null
        return ip to prefix
    }

    /**
     * TUN routes: the full IPv4 space minus loopback, the VPN server IP and (when enabled) all
     * Iranian ranges, so Iranian destinations leave via the normal connection instead of the tunnel.
     */
    fun vpnRoutes(serverIpv4: String, iranDirect: Boolean, context: Context? = null): List<Pair<String, Int>> {
        val excludes = mutableListOf("127.0.0.0" to 8)
        if (serverIpv4.isNotBlank() && !serverIpv4.contains(':')) excludes.add(serverIpv4 to 32)
        if (iranDirect && context != null) {
            for (c in cidrs(context)) parseCidr(c)?.let { excludes.add(it) }
        }
        return listOf("0.0.0.0" to 1, "128.0.0.0" to 1)
            .flatMap { (ip, p) -> VpnRouteMath.subtract(ip, p, excludes) }
            .sortedBy { it.second }
    }

    /** True for domains under `.ir` and their well-known Iranian-service aliases. */
    fun isIranianDomain(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h.endsWith(".ir") || h == "ir") return true
        return h.endsWith(".xn--mgba3a4f16a") // punycode "ایران"
    }
}
