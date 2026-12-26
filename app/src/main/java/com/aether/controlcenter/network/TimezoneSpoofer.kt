package com.aether.controlcenter.network

import android.app.AlarmManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.TimeZone

/**
 * IP-based fake timezone engine.
 *
 * When the VPN / proxy exit IP is known, the device's app-process timezone is switched to the
 * exit IP's IANA timezone (e.g. VPN exits in Germany → Europe/Berlin) and — when the platform
 * grants it — the system-wide clock timezone is switched too via [AlarmManager.setTimeZone].
 * The original device timezone is restored when the tunnel stops or the user turns the spoof off.
 *
 * For WebView pages (Web Monitor browser), [webViewTimezoneJs] provides a JS shim that makes
 * `Intl.DateTimeFormat().resolvedOptions().timeZone`, `Date.prototype.getTimezoneOffset` and
 * `Date.prototype.toString` report the spoofed zone — so sites see the VPN location's timezone.
 */
class TimezoneSpoofer(private val context: Context?) {
    private val prefs = context?.getSharedPreferences("aether_timezone", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class TzState(
        val spoofing: Boolean = false,
        val timezoneId: String = "",
        val displayName: String = "",
        val offsetLabel: String = "",
        val deviceTimezone: String = "",
        val appliedToSystem: Boolean = false
    )

    private val _state = MutableStateFlow(TzState(deviceTimezone = TimeZone.getDefault().id))
    val state: StateFlow<TzState> = _state.asStateFlow()

    // NOTE: must NOT be a lazy val — the real device zone has to be captured from the CURRENT
    // TimeZone.getDefault() the first time we spoof (a lazy value would be frozen at construction time).
    @Volatile private var capturedOriginal: String? = null
    private val originalTzId: String
        get() = prefs?.getString("original_tz", null)?.takeIf { it.isNotBlank() }
            ?: capturedOriginal
            ?: TimeZone.getDefault().id

    @Volatile private var enabledMemory: Boolean = true

    var enabled: Boolean
        get() = prefs?.getBoolean("enabled", true) ?: enabledMemory
        set(value) {
            enabledMemory = value
            prefs?.edit()?.putBoolean("enabled", value)?.apply()
        }

    /** Applies a spoofed timezone. Returns true when a valid IANA zone was applied to this app process. */
    fun apply(timezoneId: String): Boolean {
        val id = timezoneId.trim().ifBlank { return false }
        if (!IpIntelEngine.isValidTimezone(id)) return false
        val tz = TimeZone.getTimeZone(id)
        if (tz.id == "GMT" && id != "GMT" && id != "UTC") return false
        // Capture the real device zone once (before the first change) so restore() is faithful.
        if (capturedOriginal == null && prefs?.getString("original_tz", null).isNullOrBlank()) {
            capturedOriginal = TimeZone.getDefault().id
        }
        prefs?.edit()?.putString("original_tz", originalTzId)?.apply()
        // Order matters: TimeZone.setDefault() reads "user.timezone" and only re-installs the
        // default zone when that property differs — set the property first on apply.
        System.setProperty("user.timezone", id)
        TimeZone.setDefault(tz)
        val sysOk = trySetSystemTimezone(id)
        _state.value = TzState(
            spoofing = true,
            timezoneId = id,
            displayName = tz.getDisplayName(true, TimeZone.SHORT),
            offsetLabel = offsetLabel(tz),
            deviceTimezone = originalTzId,
            appliedToSystem = sysOk
        )
        return true
    }

    /** Restores the device's original timezone (called when the tunnel stops or spoof is disabled). */
    fun restore() {
        val id = originalTzId
        val tz = TimeZone.getTimeZone(id)
        // Order matters: TimeZone.setDefault() reads the "user.timezone" system property and only
        // re-installs the default TimeZone when that property differs from the requested zone id.
        TimeZone.setDefault(tz)
        System.setProperty("user.timezone", id)
        capturedOriginal = null
        val sysOk = trySetSystemTimezone(id)
        _state.value = TzState(
            spoofing = false,
            timezoneId = "",
            displayName = "",
            offsetLabel = "",
            deviceTimezone = id,
            appliedToSystem = sysOk
        )
    }

    private fun trySetSystemTimezone(id: String): Boolean = runCatching {
        val am = context?.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setTimeZone(id)
        } else {
            @Suppress("DEPRECATION")
            am.setTimeZone(id)
        }
        true
    }.getOrDefault(false)

    /** Applies the timezone implied by an IP lookup result (resolved earlier by IpIntelEngine). */
    fun applyForIp(info: IpCountryInfo): Boolean {
        if (!enabled) return false
        val tz = info.timezone.trim().ifBlank { IpIntelEngine.timezoneForCountry(info.countryCode, info.city) }
        if (tz.isBlank() || tz == "UTC") {
            // Unknown region → do not silently change timezone
            return false
        }
        return apply(tz)
    }

    /** Called when the tunnel goes away: restore the real device timezone. */
    fun onTunnelStopped() {
        if (_state.value.spoofing || TimeZone.getDefault().id != originalTzId) restore()
    }

    /** Persisted fake timezone (used to re-apply after app restart while VPN is still considered on). */
    fun lastAppliedTimezone(): String = prefs?.getString("last_tz", "")?.ifBlank { null } ?: _state.value.timezoneId

    fun rememberLastApplied(id: String) { prefs?.edit()?.putString("last_tz", id)?.apply() }

    /**
     * JavaScript shim to inject into WebView pages so their Date/Intl APIs report the spoofed timezone.
     * Returns "" when no spoof is active.
     */
    fun webViewTimezoneJs(): String {
        val id = _state.value.timezoneId
        if (!_state.value.spoofing || id.isBlank()) return ""
        val tz = TimeZone.getTimeZone(id)
        val offsetMin = -tz.getOffset(System.currentTimeMillis()) / 60000  // getTimezoneOffset() sign convention
        val offsetLabel = offsetLabel(tz)
        val safeId = id.replace("'", "")
        val safeLabel = offsetLabel.replace("'", "")
        return """
(function(){
  try {
    var TZ_ID = '$safeId';
    var TZ_OFFSET_MIN = $offsetMin;
    var TZ_LABEL = '$safeLabel';
    if (window.__aetherTzSpoof) return;
    window.__aetherTzSpoof = { id: TZ_ID, offset: TZ_OFFSET_MIN };
    var origGetOffset = Date.prototype.getTimezoneOffset;
    Date.prototype.getTimezoneOffset = function() { return TZ_OFFSET_MIN; };
    var origToString = Date.prototype.toString;
    Date.prototype.toString = function() { return this.toLocaleString('en-US') + ' ' + TZ_LABEL; };
    var origToTimeString = Date.prototype.toTimeString;
    Date.prototype.toTimeString = function() {
      var h = this.getHours(), m = this.getMinutes(), s = this.getSeconds();
      function p(n){ return (n < 10 ? '0' : '') + n; }
      return p(h) + ':' + p(m) + ':' + p(s) + ' GMT' + TZ_LABEL + ' (' + TZ_ID + ')';
    };
    var origLocaleString = Date.prototype.toLocaleString;
    Date.prototype.toLocaleString = function(locale, opts) {
      try {
        var o = opts ? Object.assign({}, opts) : {};
        if (!o.timeZone) o.timeZone = TZ_ID;
        return origLocaleString.call(this, locale || 'en-US', o);
      } catch(e) { return origLocaleString.call(this, locale, opts); }
    };
    var origLocaleTimeString = Date.prototype.toLocaleTimeString;
    Date.prototype.toLocaleTimeString = function(locale, opts) {
      try {
        var o = opts ? Object.assign({}, opts) : {};
        if (!o.timeZone) o.timeZone = TZ_ID;
        return origLocaleTimeString.call(this, locale || 'en-US', o);
      } catch(e) { return origLocaleTimeString.call(this, locale, opts); }
    };
    var origLocaleDateString = Date.prototype.toLocaleDateString;
    Date.prototype.toLocaleDateString = function(locale, opts) {
      try {
        var o = opts ? Object.assign({}, opts) : {};
        if (!o.timeZone) o.timeZone = TZ_ID;
        return origLocaleDateString.call(this, locale || 'en-US', o);
      } catch(e) { return origLocaleDateString.call(this, locale, opts); }
    };
    if (window.Intl && Intl.DateTimeFormat) {
      var OrigDTF = Intl.DateTimeFormat;
      var origResolved = OrigDTF.prototype.resolvedOptions;
      OrigDTF.prototype.resolvedOptions = function() {
        var o = origResolved.call(this);
        try { o.timeZone = TZ_ID; } catch(e) {}
        return o;
      };
      var origDTF = OrigDTF;
      function PatchedDTF(locale, opts) {
        var o = opts ? Object.assign({}, opts) : {};
        if (!o.timeZone) o.timeZone = TZ_ID;
        return new origDTF(locale, o);
      }
      PatchedDTF.prototype = origDTF.prototype;
      PatchedDTF.supportedLocalesOf = origDTF.supportedLocalesOf;
      try { Intl.DateTimeFormat = PatchedDTF; } catch(e) {}
    }
  } catch (e) {}
})();
""".trimIndent()
    }

    companion object {
        fun offsetLabel(tz: TimeZone): String {
            val totalMin = tz.getOffset(System.currentTimeMillis()) / 60000
            val sign = if (totalMin >= 0) "+" else "-"
            val abs = kotlin.math.abs(totalMin)
            val h = abs / 60
            val m = abs % 60
            return if (m == 0) "GMT$sign$h" else "GMT$sign$h:%02d".format(m)
        }
    }
}
