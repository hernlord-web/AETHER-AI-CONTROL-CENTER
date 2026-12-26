package com.aether.controlcenter.network

import com.aether.controlcenter.util.HttpClients
import com.aether.controlcenter.util.HttpClients.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.aether.controlcenter.util.appJson
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale

data class IpCountryInfo(
    val ip: String = "",
    val countryCode: String = "",
    val countryName: String = "",
    val city: String = "",
    val region: String = "",
    val org: String = "",
    val isp: String = "",
    val latitude: Double = 35.0,
    val longitude: Double = 51.4,
    val source: String = "",
    val routeLabel: String = "Direct",
    val tunneled: Boolean = false,
    val checkedAt: Long = 0L,
    val cached: Boolean = false,
    val error: String? = null,
    /** IANA timezone reported by the IP geolocation for this exit (e.g. "Asia/Tehran", "America/New_York"). */
    val timezone: String = ""
)

/** Exit IP & geolocation engine with route-awareness and short TTL cache. */
class IpIntelEngine(private val proxyProvider: () -> Proxy? = { null }) {
    private val _info = MutableStateFlow(IpCountryInfo())
    val info: StateFlow<IpCountryInfo> = _info.asStateFlow()
    private var lastFetchAt = 0L

    suspend fun check(force: Boolean = false, routeLabel: String = "Direct"): Result<IpCountryInfo> =
        checkWithProxy(proxyProvider(), force, routeLabel, explicitProxy = proxyProvider() != null)

    /** Explicitly checks exit IP through the given Proxy (e.g. engine SOCKS port) — never falls back to direct silently. */
    suspend fun checkWithProxy(proxy: Proxy?, force: Boolean = false, routeLabel: String = "Direct", explicitProxy: Boolean = proxy != null): Result<IpCountryInfo> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && _info.value.checkedAt > 0L && now - _info.value.checkedAt < 60_000L && _info.value.routeLabel == routeLabel && _info.value.tunneled == (proxy != null || explicitProxy)) {
            return@withContext Result.success(_info.value.copy(cached = true))
        }
        val client = HttpClients.proxiedBuilder(proxy, 8, 12).callTimeout(18, java.util.concurrent.TimeUnit.SECONDS).build()
        val ua = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"
        val tunneled = proxy != null || explicitProxy
        var lastErr: String? = null

        // 1. ipwho.is (HTTPS, rich country/city/lat/lon/ISP)
        runCatching {
            val r = client.newCall(Request.Builder().url("https://ipwho.is/?t=$now").header("User-Agent", ua).header("Cache-Control", "no-cache").build()).awaitResponse()
            r.use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val root = appJson.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                if (root["success"]?.jsonPrimitive?.content?.lowercase() == "false") throw IllegalStateException("ipwho.is rejected lookup")
                val cc = root["country_code"]?.jsonPrimitive?.content.orEmpty().uppercase()
                val country = root["country"]?.jsonPrimitive?.content.orEmpty()
                val conn = root["connection"]?.jsonObject
                val info = IpCountryInfo(
                    ip = root["ip"]?.jsonPrimitive?.content.orEmpty(),
                    countryCode = cc, countryName = country,
                    city = root["city"]?.jsonPrimitive?.content.orEmpty(),
                    region = root["region"]?.jsonPrimitive?.content.orEmpty(),
                    isp = conn?.get("isp")?.jsonPrimitive?.content.orEmpty(),
                    org = conn?.get("org")?.jsonPrimitive?.content.orEmpty(),
                    latitude = root["latitude"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: defaultCoords(cc).first,
                    longitude = root["longitude"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: defaultCoords(cc).second,
                    source = "ipwho.is", routeLabel = routeLabel, tunneled = tunneled, checkedAt = now,
                    timezone = root["timezone"]?.jsonObject?.get("id")?.jsonPrimitive?.content.orEmpty()
                        .ifBlank { timezoneForCountry(cc, city = root["city"]?.jsonPrimitive?.content.orEmpty()) }
                )
                lastFetchAt = now
                _info.value = info
                return@withContext Result.success(info)
            }
        }.onFailure { lastErr = it.message }

        // 2. ipapi.co JSON fallback (real city + lat/lon)
        runCatching {
            val r = client.newCall(Request.Builder().url("https://ipapi.co/json/?t=$now").header("User-Agent", ua).header("Cache-Control", "no-cache").header("Accept", "application/json").build()).awaitResponse()
            r.use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val root = appJson.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val cc = root["country_code"]?.jsonPrimitive?.content.orEmpty().uppercase()
                val ip = root["ip"]?.jsonPrimitive?.content.orEmpty()
                if (cc.isBlank() || ip.isBlank()) throw IllegalStateException("ipapi.co empty result")
                val coords = defaultCoords(cc)
                val info = IpCountryInfo(
                    ip = ip, countryCode = cc, countryName = root["country_name"]?.jsonPrimitive?.content.orEmpty().ifBlank { countryNameFor(cc) },
                    city = root["city"]?.jsonPrimitive?.content.orEmpty(),
                    region = root["region"]?.jsonPrimitive?.content.orEmpty(),
                    org = root["org"]?.jsonPrimitive?.content.orEmpty(),
                    isp = root["org"]?.jsonPrimitive?.content.orEmpty(),
                    latitude = root["latitude"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: coords.first,
                    longitude = root["longitude"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: coords.second,
                    source = "ipapi.co", routeLabel = routeLabel, tunneled = tunneled, checkedAt = now,
                    timezone = root["timezone"]?.jsonPrimitive?.content.orEmpty()
                        .ifBlank { timezoneForCountry(cc, city = root["city"]?.jsonPrimitive?.content.orEmpty()) }
                )
                _info.value = info
                return@withContext Result.success(info)
            }
        }.onFailure { lastErr = it.message }

        // 3. Cloudflare trace + country centroid fallback
        runCatching {
            val r = client.newCall(Request.Builder().url("https://www.cloudflare.com/cdn-cgi/trace?nocache=$now").header("User-Agent", ua).header("Cache-Control", "no-cache").build()).awaitResponse()
            r.use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val txt = resp.body?.string().orEmpty()
                val ip = Regex("(?m)^ip=([^\r\n]+)").find(txt)?.groupValues?.get(1)?.trim().orEmpty()
                val cc = Regex("(?m)^loc=([^\r\n]+)").find(txt)?.groupValues?.get(1)?.trim()?.uppercase(Locale.US).orEmpty()
                val coords = defaultCoords(cc)
                val info = IpCountryInfo(
                    ip = ip, countryCode = cc, countryName = countryNameFor(cc),
                    latitude = coords.first, longitude = coords.second,
                    source = "Cloudflare Trace", routeLabel = routeLabel, tunneled = tunneled, checkedAt = now,
                    timezone = timezoneForCountry(cc)
                )
                _info.value = info
                return@withContext Result.success(info)
            }
        }.onFailure { lastErr = it.message }

        val err = "IP lookup failed: ${lastErr ?: "network unreachable"}"
        _info.value = _info.value.copy(error = err, checkedAt = now, routeLabel = routeLabel)
        Result.failure(IllegalStateException(err))
    }

    suspend fun checkThroughSocksSuspend(port: Int, routeLabel: String): Result<IpCountryInfo> {
        val explicit = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
        return checkWithProxy(explicit, force = true, routeLabel = routeLabel, explicitProxy = true)
    }

    fun checkThroughSocks(port: Int, routeLabel: String): Result<IpCountryInfo> = kotlinx.coroutines.runBlocking {
        checkThroughSocksSuspend(port, routeLabel)
    }

    companion object {
        private val COUNTRY_COORDS = mapOf(
            "US" to Pair(38.0, -97.0), "CA" to Pair(56.1, -106.3), "GB" to Pair(55.4, -3.4), "DE" to Pair(51.2, 10.4),
            "FR" to Pair(46.2, 2.2), "NL" to Pair(52.1, 5.3), "IR" to Pair(32.4, 53.7), "TR" to Pair(39.0, 35.2),
            "RU" to Pair(61.5, 105.3), "CN" to Pair(35.9, 104.2), "JP" to Pair(36.2, 138.3), "KR" to Pair(36.5, 127.8),
            "IN" to Pair(20.6, 79.0), "BR" to Pair(-14.2, -51.9), "AU" to Pair(-25.3, 133.8), "SG" to Pair(1.35, 103.8),
            "AE" to Pair(23.4, 53.8), "SA" to Pair(23.9, 45.1), "FI" to Pair(61.9, 25.7), "SE" to Pair(60.1, 18.6),
            "NO" to Pair(60.5, 8.5), "CH" to Pair(46.8, 8.2), "AT" to Pair(47.5, 14.6), "IT" to Pair(41.9, 12.6),
            "ES" to Pair(40.5, -3.7), "PT" to Pair(39.4, -8.2), "PL" to Pair(51.9, 19.1), "UA" to Pair(48.4, 31.2),
            "KZ" to Pair(48.0, 66.9), "IQ" to Pair(33.2, 43.7), "AZ" to Pair(40.1, 47.6), "AM" to Pair(40.1, 45.0),
            "HK" to Pair(22.3, 114.2), "TW" to Pair(23.7, 121.0), "KR" to Pair(36.5, 127.8), "MY" to Pair(4.2, 101.9),
            "TH" to Pair(15.9, 101.0), "VN" to Pair(14.1, 108.3), "ID" to Pair(-0.8, 113.9), "PH" to Pair(12.9, 121.8),
            "MX" to Pair(23.6, -102.6), "AR" to Pair(-38.4, -63.6), "CL" to Pair(-35.7, -71.5), "CO" to Pair(4.6, -74.1),
            "ZA" to Pair(-30.6, 22.9), "EG" to Pair(26.8, 30.8), "NG" to Pair(9.1, 8.7), "PK" to Pair(30.4, 69.3),
            "BD" to Pair(23.7, 90.4), "IL" to Pair(31.0, 34.9), "QA" to Pair(25.4, 51.2), "KW" to Pair(29.3, 47.5),
            "OM" to Pair(21.5, 55.9), "CY" to Pair(35.1, 33.4), "RO" to Pair(45.9, 24.9), "BG" to Pair(42.7, 25.5),
            "CZ" to Pair(49.8, 15.5), "GR" to Pair(39.1, 21.8), "HU" to Pair(47.2, 19.5), "DK" to Pair(56.3, 9.5),
            "IE" to Pair(53.1, -8.2), "LU" to Pair(49.8, 6.1), "BE" to Pair(50.5, 4.5)
        )
        private val COUNTRY_NAMES = mapOf(
            "US" to "United States", "CA" to "Canada", "GB" to "United Kingdom", "DE" to "Germany", "FR" to "France",
            "NL" to "Netherlands", "IR" to "Iran", "TR" to "Türkiye", "RU" to "Russia", "CN" to "China", "JP" to "Japan",
            "SG" to "Singapore", "AE" to "United Arab Emirates", "FI" to "Finland", "SE" to "Sweden", "CH" to "Switzerland",
            "KR" to "South Korea", "IN" to "India", "BR" to "Brazil", "HK" to "Hong Kong, China", "TW" to "Taiwan, China"
        )
        /** Country (ISO alpha-2) → primary IANA timezone. Used when the IP lookup API does not return a timezone. */
        private val COUNTRY_TIMEZONES = mapOf(
            "US" to "America/New_York", "CA" to "America/Toronto", "GB" to "Europe/London", "DE" to "Europe/Berlin",
            "FR" to "Europe/Paris", "NL" to "Europe/Amsterdam", "IR" to "Asia/Tehran", "TR" to "Europe/Istanbul",
            "RU" to "Europe/Moscow", "CN" to "Asia/Shanghai", "JP" to "Asia/Tokyo", "KR" to "Asia/Seoul",
            "IN" to "Asia/Kolkata", "BR" to "America/Sao_Paulo", "AU" to "Australia/Sydney", "SG" to "Asia/Singapore",
            "AE" to "Asia/Dubai", "SA" to "Asia/Riyadh", "FI" to "Europe/Helsinki", "SE" to "Europe/Stockholm",
            "NO" to "Europe/Oslo", "CH" to "Europe/Zurich", "AT" to "Europe/Vienna", "IT" to "Europe/Rome",
            "ES" to "Europe/Madrid", "PT" to "Europe/Lisbon", "PL" to "Europe/Warsaw", "UA" to "Europe/Kyiv",
            "KZ" to "Asia/Almaty", "IQ" to "Asia/Baghdad", "AZ" to "Asia/Baku", "AM" to "Asia/Yerevan",
            "HK" to "Asia/Hong_Kong", "TW" to "Asia/Taipei", "MY" to "Asia/Kuala_Lumpur", "TH" to "Asia/Bangkok",
            "VN" to "Asia/Ho_Chi_Minh", "ID" to "Asia/Jakarta", "PH" to "Asia/Manila", "MX" to "America/Mexico_City",
            "AR" to "America/Argentina/Buenos_Aires", "CL" to "America/Santiago", "CO" to "America/Bogota",
            "ZA" to "Africa/Johannesburg", "EG" to "Africa/Cairo", "NG" to "Africa/Lagos", "PK" to "Asia/Karachi",
            "BD" to "Asia/Dhaka", "IL" to "Asia/Jerusalem", "QA" to "Asia/Qatar", "KW" to "Asia/Kuwait",
            "OM" to "Asia/Muscat", "CY" to "Asia/Nicosia", "RO" to "Europe/Bucharest", "BG" to "Europe/Sofia",
            "CZ" to "Europe/Prague", "GR" to "Europe/Athens", "HU" to "Europe/Budapest", "DK" to "Europe/Copenhagen",
            "IE" to "Europe/Dublin", "LU" to "Europe/Luxembourg", "BE" to "Europe/Brussels",
            "LT" to "Europe/Vilnius", "LV" to "Europe/Riga", "EE" to "Europe/Tallinn", "SK" to "Europe/Bratislava",
            "SI" to "Europe/Ljubljana", "HR" to "Europe/Zagreb", "RS" to "Europe/Belgrade", "BA" to "Europe/Sarajevo",
            "MK" to "Europe/Skopje", "AL" to "Europe/Tirane", "GE" to "Asia/Tbilisi", "MD" to "Europe/Chisinau",
            "BY" to "Europe/Minsk", "UZ" to "Asia/Tashkent", "KG" to "Asia/Bishkek", "TJ" to "Asia/Dushanbe",
            "TM" to "Asia/Ashgabat", "MN" to "Asia/Ulaanbaatar", "NP" to "Asia/Kathmandu", "LK" to "Asia/Colombo",
            "MM" to "Asia/Yangon", "KH" to "Asia/Phnom_Penh", "LA" to "Asia/Vientiane", "BN" to "Asia/Brunei",
            "JO" to "Asia/Amman", "LB" to "Asia/Beirut", "SY" to "Asia/Damascus", "YE" to "Asia/Aden",
            "BH" to "Asia/Bahrain", "NZ" to "Pacific/Auckland", "FJ" to "Pacific/Fiji", "MA" to "Africa/Casablanca",
            "DZ" to "Africa/Algiers", "TN" to "Africa/Tunis", "LY" to "Africa/Tripoli", "SD" to "Africa/Khartoum",
            "ET" to "Africa/Addis_Ababa", "KE" to "Africa/Nairobi", "TZ" to "Africa/Dar_es_Salaam", "UG" to "Africa/Kampala",
            "GH" to "Africa/Accra", "CI" to "Africa/Abidjan", "SN" to "Africa/Dakar", "CM" to "Africa/Douala",
            "AO" to "Africa/Luanda", "MZ" to "Africa/Maputo", "ZW" to "Africa/Harare", "ZM" to "Africa/Lusaka",
            "BW" to "Africa/Gaborone", "NA" to "Africa/Windhoek", "MU" to "Indian/Mauritius", "PE" to "America/Lima",
            "VE" to "America/Caracas", "EC" to "America/Guayaquil", "BO" to "America/La_Paz", "PY" to "America/Asuncion",
            "UY" to "America/Montevideo", "CR" to "America/Costa_Rica", "PA" to "America/Panama", "GT" to "America/Guatemala",
            "DO" to "America/Santo_Domingo", "PR" to "America/Puerto_Rico", "CU" to "America/Havana", "JM" to "America/Jamaica",
            "TT" to "America/Port_of_Spain", "IS" to "Atlantic/Reykjavik", "MT" to "Europe/Malta"
        )

        /** City overrides for large multi-timezone countries (best-effort; API timezone wins when present). */
        private val CITY_TIMEZONES = mapOf(
            "los angeles" to "America/Los_Angeles", "san francisco" to "America/Los_Angeles", "seattle" to "America/Los_Angeles",
            "chicago" to "America/Chicago", "dallas" to "America/Chicago", "houston" to "America/Chicago",
            "denver" to "America/Denver", "phoenix" to "America/Phoenix", "vancouver" to "America/Vancouver",
            "montreal" to "America/Toronto", "novosibirsk" to "Asia/Novosibirsk", "yekaterinburg" to "Asia/Yekaterinburg",
            "kolkata" to "Asia/Kolkata", "mumbai" to "Asia/Kolkata", "delhi" to "Asia/Kolkata", "new delhi" to "Asia/Kolkata",
            "chennai" to "Asia/Kolkata", "bengaluru" to "Asia/Kolkata", "bangalore" to "Asia/Kolkata",
            "perth" to "Australia/Perth", "adelaide" to "Australia/Adelaide", "brisbane" to "Australia/Brisbane",
            "sydney" to "Australia/Sydney", "melbourne" to "Australia/Melbourne", "sao paulo" to "America/Sao_Paulo",
            "manaus" to "America/Manaus", "rio de janeiro" to "America/Sao_Paulo", "tijuana" to "America/Tijuana",
            "juarez" to "America/Ciudad_Juarez", "mexico city" to "America/Mexico_City", "guadalajara" to "America/Mexico_City",
            "calgary" to "America/Edmonton", "winnipeg" to "America/Winnipeg", "halifax" to "America/Halifax",
            "hong kong" to "Asia/Hong_Kong", "macau" to "Asia/Macau", "taipei" to "Asia/Taipei", "kaohsiung" to "Asia/Taipei"
        )

        /** Resolves the best IANA timezone for an exit country code (and optional city). */
        fun timezoneForCountry(cc: String, city: String = ""): String {
            val key = cc.uppercase()
            val c = city.trim().lowercase(Locale.US)
            if (c.isNotBlank()) CITY_TIMEZONES[c]?.let { return it }
            COUNTRY_TIMEZONES[key]?.let { return it }
            return "UTC"
        }

        /** True when the given IANA id is a valid timezone recognised by the JVM. */
        fun isValidTimezone(id: String): Boolean = id.isNotBlank() && java.util.TimeZone.getAvailableIDs().contains(id)

        fun defaultCoords(cc: String): Pair<Double, Double> = COUNTRY_COORDS[cc.uppercase()] ?: Pair(30.0, 35.0)
        fun countryNameFor(cc: String): String = COUNTRY_NAMES[cc.uppercase()] ?: cc.ifBlank { "Unknown" }
        fun flagEmoji(cc: String): String {
            if (cc.length != 2 || cc.any { !it.isLetter() }) return "🌐"
            return cc.uppercase().map { Character.toChars(it.code + 0x1F1E6 - 'A'.code) }.joinToString("") { String(it) }
        }
    }
}
