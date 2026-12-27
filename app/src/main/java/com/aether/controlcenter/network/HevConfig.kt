package com.aether.controlcenter.network

/**
 * Builders for the native pieces of the System VPN tunnel, kept free of Android framework calls
 * so they can be unit-tested on the JVM.
 *
 * The TUN side follows the reference AetherST / hev-socks5-tunnel configuration:
 *  - IPv4 198.18.0.1/24 + IPv6 fd00::1/120 inside the tunnel
 *  - DNS handed to apps is the hev "mapped DNS" address (198.18.0.2): hev answers every A query
 *    immediately with a fake IP from 100.64.0.0/10 and remembers the domain, so the SOCKS5
 *    connection to the engine is made with the *domain name* and DNS resolution happens on the
 *    exit side (critical on networks where local DNS is poisoned/blocked).
 */
object HevConfig {
    const val TUN_IPV4 = "198.18.0.1"
    const val TUN_IPV4_PREFIX = 24
    const val TUN_IPV6 = "fd00::1"
    const val TUN_IPV6_PREFIX = 120
    const val MAP_DNS_ADDRESS = "198.18.0.2"

    /** hev.yml consumed by libhev-socks5-tunnel.so (keys verified against hev-config.c). */
    fun buildYaml(socksPort: Int, mtu: Int = 1500): String {
        val m = mtu.coerceIn(1280, 9000)
        return """
            tunnel:
              mtu: $m
              ipv4: $TUN_IPV4
              ipv6: '$TUN_IPV6'
            socks5:
              address: 127.0.0.1
              port: $socksPort
              udp: 'tcp'
            mapdns:
              address: $MAP_DNS_ADDRESS
              port: 53
              network: 100.64.0.0
              netmask: 255.192.0.0
              cache-size: 10000
            misc:
              log-level: warn
              connect-timeout: 10000
              read-write-timeout: 60000
              udp-read-write-timeout: 180000
        """.trimIndent() + "\n"
    }
}

/** Small flag holder so the TUN connect coroutine can abort the moment the user taps stop. */
object VpnStopSignal {
    @Volatile
    var epoch: Long = 0L
        private set

    fun bump() {
        epoch = epoch + 1
    }
}

/** Exit-location verification helpers (pure JVM, unit-tested). */
object ExitLocCheck {
    private val PLAIN_CC = Regex("^[A-Z]{2}$")
    private val NOT_LISTS = Regex("^[!~]")
    /** Not ISO country codes: super-regions used by Opera/Psiphon/Aether and pseudo codes. */
    private val NON_COUNTRY = setOf("EU", "AS", "AM", "AF", "OC", "WW", "ZZ", "AA", "AN", "UN", "XX")

    /** Maps common country names / aliases (as they appear in node names) to ISO codes. */
    private val ALIASES: Map<String, String> = mapOf(
        "GERMANY" to "DE", "DEUTSCHLAND" to "DE", "FRANKFURT" to "DE", "NETHERLANDS" to "NL", "HOLLAND" to "NL",
        "AMSTERDAM" to "NL", "UNITEDSTATES" to "US", "USA" to "US", "AMERICA" to "US", "UNITEDSTATESOFAMERICA" to "US",
        "UNITEDKINGDOM" to "GB", "UK" to "GB", "ENGLAND" to "GB", "LONDON" to "GB", "FRANCE" to "FR", "PARIS" to "FR",
        "TURKEY" to "TR", "TURKIYE" to "TR", "SWEDEN" to "SE", "STOCKHOLM" to "SE", "FINLAND" to "FI", "SWITZERLAND" to "CH",
        "AUSTRIA" to "AT", "POLAND" to "PL", "RUSSIA" to "RU", "JAPAN" to "JP", "TOKYO" to "JP", "SINGAPORE" to "SG",
        "SOUTHKOREA" to "KR", "KOREA" to "KR", "CANADA" to "CA", "AUSTRALIA" to "AU", "SPAIN" to "ES", "ITALY" to "IT",
        "NORWAY" to "NO", "DENMARK" to "DK", "BELGIUM" to "BE", "CZECHIA" to "CZ", "CZECH" to "CZ", "ROMANIA" to "RO",
        "IRELAND" to "IE", "LATVIA" to "LV", "LITHUANIA" to "LT", "ESTONIA" to "EE", "UKRAINE" to "UA", "INDIA" to "IN",
        "HONGKONG" to "HK", "TAIWAN" to "TW", "CHINA" to "CN", "BRAZIL" to "BR", "ARGENTINA" to "AR", "MEXICO" to "MX",
        "UNITEDARABEMIRATES" to "AE", "ISRAEL" to "IL", "IRAN" to "IR", "KAZAKHSTAN" to "KZ", "ARMENIA" to "AM", "GEORGIA" to "GE",
        "AZERBAIJAN" to "AZ", "PORTUGAL" to "PT", "GREECE" to "GR", "HUNGARY" to "HU", "BULGARIA" to "BG", "SERBIA" to "RS",
        "CROATIA" to "HR", "SLOVAKIA" to "SK", "SLOVENIA" to "SI", "MOLDOVA" to "MD", "BELARUS" to "BY", "CYPRUS" to "CY",
        "MALAYSIA" to "MY", "THAILAND" to "TH", "VIETNAM" to "VN", "INDONESIA" to "ID", "PHILIPPINES" to "PH", "NEWZEALAND" to "NZ",
        "SOUTHAFRICA" to "ZA", "EGYPT" to "EG", "SAUDIARABIA" to "SA", "QATAR" to "QA", "KUWAIT" to "KW", "BAHRAIN" to "BH",
        "OMAN" to "OM", "JORDAN" to "JO", "LEBANON" to "LB", "IRAQ" to "IQ", "PAKISTAN" to "PK", "BANGLADESH" to "BD",
        "CHILE" to "CL", "COLOMBIA" to "CO", "PERU" to "PE"
    )

    /** Normalises a requested location to an allow-list country code, or null when it is not a plain CC (e.g. "!IR,RU", "{DE}", "EU"). */
    fun requestedCountry(requested: String?): String? {
        if (requested.isNullOrBlank()) return null
        val t = requested.trim()
        if (NOT_LISTS.containsMatchIn(t)) return null
        val stripped = t.removePrefix("{").removeSuffix("}").trim().uppercase()
        if (!PLAIN_CC.matches(stripped)) return null
        // "AM" is Armenia as a country but also America as an Opera region: keep it as a plain country only when
        // the caller did not mean a region, so super-regions are rejected here.
        if (stripped in NON_COUNTRY) return null
        return stripped
    }

    /** True when [text] (node name, tag, remark …) mentions country [cc] (ISO-2) by code or by a known name. */
    fun textMatchesCountry(text: String, cc: String): Boolean {
        val code = cc.trim().uppercase()
        if (code.length != 2) return false
        val up = text.uppercase()
        if (Regex("(^|[^A-Z])$code([^A-Z]|$)").containsMatchIn(up)) return true
        val normalized = up.replace(Regex("[^A-Z]"), "")
        // Only names of 5+ letters are matched as substrings ("USA"/"UK" would match too many words).
        return ALIASES.any { (name, c) -> c == code && name.length >= 5 && normalized.contains(name) }
    }

    /** True when the observed exit country matches the requested one; unknown actual country is treated as a mismatch. */
    fun matches(requested: String?, actualLoc: String?): Boolean {
        val req = requestedCountry(requested) ?: return true
        val actual = actualLoc?.trim()?.uppercase().orEmpty()
        if (actual.length != 2) return false
        return actual == req
    }
}
