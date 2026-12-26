package com.aether.controlcenter.work

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * "Ask for allow battery usage" (Doze / App standby exemption).
 *
 * Without it Android freezes the process a few minutes after the screen is locked, which kills the
 * queue consumer, the local LLM answer and the bot polling loops. The app therefore asks the user
 * once (and offers a button in VPN settings + Settings) to allow unrestricted background usage.
 *
 * Flow: REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (system dialog, if the firmware allows it) →
 * fallback to the battery-optimization list → fallback to the app details page.
 */
object BatteryOptimizationHelper {

    private const val PREFS = "aether_battery"
    private const val KEY_ASKED = "asked_battery_opt"

    /** True when the app is already exempt from Doze battery restrictions. */
    fun isExempt(context: Context): Boolean {
        return runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)
    }

    /** Only ask once per install (the user sees a standard Android "Allow" dialog). */
    fun shouldAskOnce(context: Context): Boolean {
        if (isExempt(context)) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return !prefs.getBoolean(KEY_ASKED, false)
    }

    fun markAsked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ASKED, true).apply()
    }

    /** Standard system dialog: "Allow AETHER AI to run in the background?" */
    fun directRequestIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:${context.packageName}"))

    /** Manufacturer battery "unrestricted" page when the direct dialog is blocked. */
    fun batteryListIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Extra OEM battery settings (Xiaomi, Samsung, Huawei, Oppo, Vivo…) that shadow the AOSP switch. */
    private val oemComponents = listOf(
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
        ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
        ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
        ComponentName("com.letv.android.letvsafe", "com.letv.android.letvsafe.AutobootManageActivity"),
        ComponentName("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity")
    )

    /** Returns an intent that opens the battery-optimization screen best suited to this device. */
    fun batterySettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= 23 && batteryListIntent().resolveActivity(context.packageManager) != null) {
            batteryListIntent()
        } else {
            appDetailsIntent(context)
        }
    }

    /** Tries the OEM "unrestricted background" screen; returns true when one opened. */
    fun openOemBatterySettings(activity: Activity): Boolean {
        for (c in oemComponents) {
            runCatching {
                val i = Intent().setComponent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (i.resolveActivity(activity.packageManager) != null) {
                    activity.startActivity(i)
                    return true
                }
            }
        }
        return false
    }

    /** Launch the standard "allow battery usage" dialog; returns false when the firmware blocks it. */
    fun requestExemption(context: Context, activity: Activity? = null): Boolean {
        markAsked(context)
        val direct = directRequestIntent(context)
        return runCatching {
            if (activity != null) {
                activity.startActivity(direct)
            } else {
                context.startActivity(direct)
            }
            true
        }.getOrElse {
            runCatching {
                if (activity != null) activity.startActivity(batteryListIntent()) else context.startActivity(batteryListIntent())
                true
            }.getOrDefault(false)
        }
    }
}
