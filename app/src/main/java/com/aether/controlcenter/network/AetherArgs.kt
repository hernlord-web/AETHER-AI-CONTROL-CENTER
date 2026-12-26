package com.aether.controlcenter.network

/**
 * Builds the native Aether core argument list from [EngineOptions].
 *
 * Kept separate from MultiEngineManager so every per-protocol setting can be unit-tested:
 * each UI switch maps 1:1 to a real flag of the bundled `libaether_core.so`
 * (--exit-loc, --team, --access-*, --dns, --masque-sni, --fragment, --noize, --opener,
 *  --handshake-via, --nat64, --scan, --route-direct, --upstream, --peer).
 */
object AetherArgs {
    private val SCAN_MODES = setOf("turbo", "balanced", "thorough", "verified", "ironclad")
    private val NOIZE_MODES = setOf("off", "light", "firewall", "balanced", "gfw", "aggressive")
    private val OPENER_MODES = setOf("auto", "stun", "quic-v2", "off")

    /** Normalises the --exit-loc spec: "de" → "DE", "!ir,ru" → "!IR,RU", blanks dropped. */
    fun normalizeExitLoc(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        val negate = t.startsWith("!")
        val codes = t.removePrefix("!").split(',', ' ', ';')
            .flatMap { it.trim().uppercase().split(' ') }
            .map { it.trim() }
            .filter { it.length == 2 && it.all { c -> c in 'A'..'Z' } }
            .distinct()
        if (codes.isEmpty()) return ""
        return (if (negate) "!" else "") + codes.joinToString(",")
    }

    /**
     * True when a country code passes an --exit-loc spec.
     *  - "" or "!..." → the country is not blocked
     *  - "DE" or "DE,NL" → the country must be one of the listed ones
     */
    fun matchesExitLoc(spec: String, countryCode: String): Boolean {
        val s = normalizeExitLoc(spec)
        if (s.isEmpty()) return true
        val cc = countryCode.trim().uppercase()
        return if (s.startsWith("!")) {
            s.removePrefix("!").split(',').none { it == cc }
        } else {
            s.split(',').any { it == cc }
        }
    }

    /**
     * Full argv for the Aether core.
     *
     * @param exe          absolute path of the native binary
     * @param port         local SOCKS5 port
     * @param workDir      engine work dir (identity files live here)
     * @param options      per-protocol settings from the UI
     * @param iranDirect   base rule "Iran" active → --route-direct with the Iranian CIDR list
     * @param iranCidrs    Iranian CIDR list (from assets)
     * @param upstreamUrl  SOCKS/HTTP upstream for chain underlays (blank = direct)
     */
    fun build(
        exe: String,
        port: Int,
        workDir: String,
        options: EngineOptions,
        iranDirect: Boolean,
        iranCidrs: List<String>,
        upstreamUrl: String = ""
    ): List<String> {
        val args = mutableListOf(exe)
        when (options.transport.trim().lowercase()) {
            "wg", "wireguard" -> args.add("--wg")
            "gool" -> args.add("--gool")
            "gool_classic", "gool-classic" -> args.add("--gool-classic")
            "mim" -> args.add("--mim")
            "masque_h2", "h2" -> { args.add("--masque"); args.add("--h2") }
            else -> args.add("--masque")
        }
        val scan = options.aetherScan.trim().lowercase().let { if (it in SCAN_MODES) it else "turbo" }
        val identity = options.aetherIdentityFile.trim()
        val wgCfg = if (identity.isNotEmpty()) identity else "$workDir/aether-wg.toml"
        val masqueCfg = if (identity.isNotEmpty()) identity else "$workDir/aether-masque.toml"
        args.addAll(listOf("--scan", scan, "--bind", "127.0.0.1:$port", "--config", wgCfg, "--masque-config", masqueCfg))
        if (options.peer.isNotBlank()) args.addAll(listOf("--peer", options.peer.trim()))

        normalizeExitLoc(options.aetherExitLoc).takeIf { it.isNotEmpty() }?.let { args.addAll(listOf("--exit-loc", it)) }

        if (options.aetherTeam.isNotBlank()) args.addAll(listOf("--team", options.aetherTeam.trim()))
        if (options.aetherAccessId.isNotBlank()) args.addAll(listOf("--access-id", options.aetherAccessId.trim()))
        if (options.aetherAccessSecret.isNotBlank()) args.addAll(listOf("--access-secret", options.aetherAccessSecret.trim()))
        if (options.aetherAccessToken.isNotBlank()) args.addAll(listOf("--access-token", options.aetherAccessToken.trim()))
        if (options.aetherAccessEmail.isNotBlank()) args.addAll(listOf("--access-email", options.aetherAccessEmail.trim()))
        if (options.aetherDns.isNotBlank()) args.addAll(listOf("--dns", options.aetherDns.trim()))
        if (options.aetherMasqueSni.isNotBlank()) args.addAll(listOf("--masque-sni", options.aetherMasqueSni.trim()))
        if (options.aetherFragment) args.addAll(listOf("--fragment", "--fragment-size", "8-16", "--fragment-delay", "2-10"))
        options.aetherNoize.trim().lowercase().takeIf { it in NOIZE_MODES }?.let { args.addAll(listOf("--noize", it)) }
        options.aetherOpener.trim().lowercase().takeIf { it in OPENER_MODES }?.let { args.addAll(listOf("--opener", it)) }
        if (options.aetherHandshakeVia.isNotBlank()) args.addAll(listOf("--handshake-via", options.aetherHandshakeVia.trim()))
        if (options.aetherNat64.isNotBlank()) args.addAll(listOf("--nat64", options.aetherNat64.trim()))

        // Base rule "Iran": Iranian CIDRs + .ir domains go direct (never enter the tunnel).
        if (iranDirect) {
            val list = (iranCidrs + listOf("domain:ir", "domain:xn--mgba3a4f16a")).joinToString(",")
            args.addAll(listOf("--route-direct", list))
        }
        if (upstreamUrl.isNotBlank()) args.addAll(listOf("--upstream", upstreamUrl))
        return args
    }

    /** Allowed values for the UI chips (kept here so UI and core stay in sync). */
    val scanModeOptions: List<Pair<String, String>> = listOf(
        "turbo" to "Turbo (fastest)", "balanced" to "Balanced", "thorough" to "Thorough",
        "verified" to "Verified", "ironclad" to "Ironclad (most thorough)"
    )
    val noizeOptions: List<Pair<String, String>> = listOf(
        "" to "Default", "off" to "Off", "light" to "Light", "firewall" to "Firewall",
        "balanced" to "Balanced", "gfw" to "GFW", "aggressive" to "Aggressive"
    )
    val openerOptions: List<Pair<String, String>> = listOf(
        "" to "Auto (core default)", "auto" to "Auto", "stun" to "STUN", "quic-v2" to "QUIC v2", "off" to "Off"
    )
    val nat64Options: List<Pair<String, String>> = listOf(
        "" to "Off", "auto" to "Auto", "DE" to "Germany", "NL" to "Netherlands", "US" to "United States", "SG" to "Singapore"
    )
}
