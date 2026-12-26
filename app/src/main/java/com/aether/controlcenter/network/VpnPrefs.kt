package com.aether.controlcenter.network

import android.content.Context

/** Small persisted flags shared between the VPN front UI, the TUN service and the router. */
object VpnPrefs {
    private const val PREFS = "aether_vpn_prefs"
    private const val KEY_IRAN_BYPASS = "iran_bypass"

    /** Base rule "Iran": bypass Iranian traffic direct (default ON per product rule). */
    fun iranBypassEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_IRAN_BYPASS, true)

    fun setIranBypass(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_IRAN_BYPASS, enabled).commit()
    }
}
