package com.aether.controlcenter.monitor

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.aether.controlcenter.work.MonitorCheckWorker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit

private val Context.monitorSettingsDataStore by preferencesDataStore(name = "aether_monitor_prefs")

data class MonitorPrefs(
    val languageTag: String = "en", // en, fa, ar, tr, ru, zh, fr, de, es, hi
    val networkMode: String = "WIFI_AND_MOBILE", // WIFI_AND_MOBILE, WIFI_ONLY, MANUAL
    val standbyChecks: Boolean = true,
    val anonymousReports: Boolean = false,
    val wifiIntervalMinutes: Int = 15,
    val mobileIntervalMinutes: Int = 30,
    val notifyOnChanges: Boolean = true,
    val ringtoneUri: String = "",
    val ringtoneTitle: String = "Default (Alpha)"
) {
    val isRtl: Boolean get() = languageTag == "fa" || languageTag == "ar"
}

class MonitorSettingsStore(private val context: Context) {
    private val kLang = stringPreferencesKey("language_tag")
    private val kNet = stringPreferencesKey("network_mode")
    private val kStandby = booleanPreferencesKey("standby_checks")
    private val kAnon = booleanPreferencesKey("anonymous_reports")
    private val kWifiInt = intPreferencesKey("wifi_interval")
    private val kMobileInt = intPreferencesKey("mobile_interval")
    private val kNotify = booleanPreferencesKey("notify_on_changes")
    private val kRing = stringPreferencesKey("ringtone_uri")
    private val kRingTitle = stringPreferencesKey("ringtone_title")

    val settings: Flow<MonitorPrefs> = context.monitorSettingsDataStore.data.map { p ->
        MonitorPrefs(
            languageTag = p[kLang] ?: "en",
            networkMode = p[kNet] ?: "WIFI_AND_MOBILE",
            standbyChecks = p[kStandby] ?: true,
            anonymousReports = p[kAnon] ?: false,
            wifiIntervalMinutes = p[kWifiInt] ?: 15,
            mobileIntervalMinutes = p[kMobileInt] ?: 30,
            notifyOnChanges = p[kNotify] ?: true,
            ringtoneUri = p[kRing] ?: "",
            ringtoneTitle = p[kRingTitle] ?: "Default (Alpha)"
        )
    }

    suspend fun update(transform: (MonitorPrefs) -> MonitorPrefs): MonitorPrefs {
        val cur = settings.first()
        val next = transform(cur)
        context.monitorSettingsDataStore.edit { p ->
            p[kLang] = next.languageTag
            p[kNet] = next.networkMode
            p[kStandby] = next.standbyChecks
            p[kAnon] = next.anonymousReports
            p[kWifiInt] = next.wifiIntervalMinutes
            p[kMobileInt] = next.mobileIntervalMinutes
            p[kNotify] = next.notifyOnChanges
            p[kRing] = next.ringtoneUri
            p[kRingTitle] = next.ringtoneTitle
        }
        applyWorkSchedule(next)
        return next
    }

    fun applyWorkSchedule(p: MonitorPrefs) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            if (p.networkMode == "MANUAL") {
                wm.cancelUniqueWork("aether_monitor_checks")
                return
            }
            val net = if (p.networkMode == "WIFI_ONLY") NetworkType.UNMETERED else NetworkType.CONNECTED
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(net)
                .setRequiresBatteryNotLow(!p.standbyChecks)
                .build()
            val base = minOf(p.wifiIntervalMinutes, p.mobileIntervalMinutes).coerceAtLeast(15)
            wm.enqueueUniquePeriodicWork(
                "aether_monitor_checks",
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<MonitorCheckWorker>(base.toLong(), TimeUnit.MINUTES).setConstraints(constraints).build()
            )
        }
    }

    companion object {
        val LANGUAGES = listOf(
            Triple("en", "English", "Default (Alpha)"),
            Triple("fa", "فارسی (Persian)", "پیش‌فرض (آلفا)"),
            Triple("ar", "العربية (Arabic)", "افتراضي (ألفا)"),
            Triple("tr", "Türkçe (Turkish)", "Varsayılan (Alfa)"),
            Triple("ru", "Русский (Russian)", "По умолчанию (Альфа)"),
            Triple("zh", "简体中文 (Chinese)", "默认 (阿尔法)"),
            Triple("fr", "Français (French)", "Par défaut (Alpha)"),
            Triple("de", "Deutsch (German)", "Standard (Alpha)"),
            Triple("es", "Español (Spanish)", "Predeterminado (Alfa)"),
            Triple("hi", "हिन्दी (Hindi)", "डिफ़ॉल्ट (अल्फा)")
        )

        val INTERVAL_OPTIONS = listOf(
            5 to "Every 5 minutes", 10 to "Every 10 minutes", 15 to "Every 15 minutes",
            30 to "Every 30 minutes", 60 to "Every 1 hour", 180 to "Every 3 hours",
            360 to "Every 6 hours", 720 to "Every 12 hours", 1440 to "Once a day"
        )

        fun intervalLabel(min: Int): String = INTERVAL_OPTIONS.firstOrNull { it.first == min }?.second
            ?: if (min % 60 == 0) "Every ${min / 60} hours" else "Every $min minutes"
    }
}

/** Localized UI strings for Web Monitor (all supported languages). */
object MonitorStrings {
    private val en = mapOf(
        "tab_browser" to "Browser", "tab_monitors" to "Monitors", "tab_activity" to "Activity", "tab_settings" to "Settings",
        "select_area" to "Select the Area", "what_matters" to "What matters to you?", "expand" to "Expand selection",
        "similar" to "Include similar elements", "choose" to "Choose this", "pick_help" to "Tap any element on the page to highlight it in blue. Use Expand selection for its container, Include similar elements for matching items (e.g. all search results), or Choose this to lock it in. Press ✓ to save.",
        "choose_lang" to "Choose Your Language", "auto_checks" to "Automatic Checks", "net_wifi_mobile" to "With Mobile Connection and WiFi (recommended)",
        "net_wifi_only" to "With WiFi only (recommended when metered)", "net_manual" to "Manual checks only",
        "standby" to "Checks during Standby", "anon" to "Anonymous usage & crash reports", "check_interval" to "Check Interval",
        "freq_wifi" to "Default Frequency (Wi-Fi)", "freq_mobile" to "Default Frequency (Mobile)", "notifications" to "Notifications",
        "notify_changes" to "Notifications for Changes", "ringtone" to "Ringtone"
    )
    private val fa = mapOf(
        "tab_browser" to "مرورگر", "tab_monitors" to "پایش‌ها", "tab_activity" to "فعالیت", "tab_settings" to "تنظیمات",
        "select_area" to "انتخاب ناحیه", "what_matters" to "برای شما چه چیزی مهم است؟", "expand" to "بسط انتخاب",
        "similar" to "شامل عناصر مشابه", "choose" to "انتخاب این", "pick_help" to "روی هر عنصر صفحه بزنید تا آبی مشخص شود. برای بزرگ‌تر کردن محدوده از «بسط انتخاب» استفاده کنید. با ✓ ذخیره کنید.",
        "choose_lang" to "انتخاب زبان", "auto_checks" to "بررسی‌های خودکار", "net_wifi_mobile" to "با اینترنت سیم‌کارت و وای‌فای (توصیه‌شده)",
        "net_wifi_only" to "فقط با وای‌فای", "net_manual" to "فقط بررسی دستی",
        "standby" to "بررسی در حالت آماده‌به‌کار", "anon" to "گزارش ناشناس استفاده و خطاها", "check_interval" to "فاصله بررسی",
        "freq_wifi" to "فرکانس پیش‌فرض (وای‌فای)", "freq_mobile" to "فرکانس پیش‌فرض (داده سیم‌کارت)", "notifications" to "اعلان‌ها",
        "notify_changes" to "اعلان برای تغییرات", "ringtone" to "زنگ اعلان"
    )
    private val ar = mapOf(
        "tab_browser" to "المتصفح", "tab_monitors" to "المراقبات", "tab_activity" to "النشاط", "tab_settings" to "الإعدادات",
        "select_area" to "تحديد المنطقة", "what_matters" to "ما الذي يهمك؟", "expand" to "توسيع التحديد",
        "similar" to "تضمين العناصر المشابهة", "choose" to "اختر هذا", "pick_help" to "اضغط على أي عنصر في الصفحة لتمييزه باللون الأزرق. استخدم توسيع التحديد للحاوية أو تضمين العناصر المشابهة للعناصر المطابقة، ثم اضغط ✓ للحفظ.",
        "choose_lang" to "اختر لغتك", "auto_checks" to "الفحوصات التلقائية", "net_wifi_mobile" to "مع بيانات الجوال وWiFi (موصى به)",
        "net_wifi_only" to "مع WiFi فقط", "net_manual" to "فحص يدوي فقط",
        "standby" to "الفحوصات أثناء الاستعداد", "anon" to "تقارير الاستخدام والأعطال المجهولة", "check_interval" to "فترة الفحص",
        "freq_wifi" to "التكرار الافتراضي (Wi-Fi)", "freq_mobile" to "التكرار الافتراضي (الجوال)", "notifications" to "الإشعارات",
        "notify_changes" to "الإشعارات عند حدوث تغيير", "ringtone" to "نغمة الرنين"
    )
    private val tr = mapOf(
        "tab_browser" to "Tarayıcı", "tab_monitors" to "İzleyiciler", "tab_activity" to "Etkinlik", "tab_settings" to "Ayarlar",
        "select_area" to "Alanı Seçin", "what_matters" to "Sizin için ne önemli?", "expand" to "Seçimi genişlet",
        "similar" to "Benzer öğeleri dahil et", "choose" to "Bunu seç", "choose_lang" to "Dilinizi Seçin", "auto_checks" to "Otomatik Kontroller",
        "net_wifi_mobile" to "Mobil Bağlantı ve WiFi ile (önerilen)", "net_wifi_only" to "Yalnızca WiFi ile", "net_manual" to "Yalnızca manuel",
        "standby" to "Beklemede kontroller", "anon" to "Anonim kullanım ve çökme raporları", "check_interval" to "Kontrol Aralığı",
        "freq_wifi" to "Varsayılan Sıklık (Wi-Fi)", "freq_mobile" to "Varsayılan Sıklık (Mobil)", "notifications" to "Bildirimler",
        "notify_changes" to "Değişiklikler için bildirimler", "ringtone" to "Zil sesi"
    )
    private val ru = mapOf(
        "tab_browser" to "Браузер", "tab_monitors" to "Мониторинг", "tab_activity" to "События", "tab_settings" to "Настройки",
        "select_area" to "Выберите область", "what_matters" to "Что для вас важно?", "expand" to "Расширить выделение",
        "similar" to "Включить похожие элементы", "choose" to "Выбрать это", "choose_lang" to "Выберите язык", "auto_checks" to "Автоматические проверки",
        "net_wifi_mobile" to "Через мобильную сеть и WiFi (рекомендуется)", "net_wifi_only" to "Только через WiFi", "net_manual" to "Только вручную",
        "standby" to "Проверки в режиме ожидания", "anon" to "Анонимные отчёты об использовании и сбоях", "check_interval" to "Интервал проверки",
        "freq_wifi" to "Частота по умолчанию (Wi-Fi)", "freq_mobile" to "Частота по умолчанию (мобильная)", "notifications" to "Уведомления",
        "notify_changes" to "Уведомления об изменениях", "ringtone" to "Рингтон"
    )
    private val zh = mapOf(
        "tab_browser" to "浏览器", "tab_monitors" to "监控", "tab_activity" to "动态", "tab_settings" to "设置",
        "select_area" to "选择区域", "what_matters" to "您最关心什么？", "expand" to "扩展选区",
        "similar" to "包含相似元素", "choose" to "选择此项", "choose_lang" to "选择您的语言", "auto_checks" to "自动检查",
        "net_wifi_mobile" to "使用移动网络和WiFi（推荐）", "net_wifi_only" to "仅使用WiFi", "net_manual" to "仅手动检查",
        "standby" to "待机期间检查", "anon" to "匿名使用和崩溃报告", "check_interval" to "检查间隔",
        "freq_wifi" to "默认频率 (Wi-Fi)", "freq_mobile" to "默认频率 (移动网络)", "notifications" to "通知",
        "notify_changes" to "更改通知", "ringtone" to "铃声"
    )
    private val fr = mapOf(
        "tab_browser" to "Navigateur", "tab_monitors" to "Surveillances", "tab_activity" to "Activité", "tab_settings" to "Paramètres",
        "select_area" to "Sélectionner la zone", "what_matters" to "Qu'est-ce qui compte pour vous ?", "expand" to "Étendre la sélection",
        "similar" to "Inclure les éléments similaires", "choose" to "Choisir celui-ci", "choose_lang" to "Choisissez votre langue", "auto_checks" to "Vérifications automatiques",
        "net_wifi_mobile" to "Avec connexion mobile et WiFi (recommandé)", "net_wifi_only" to "Avec WiFi uniquement", "net_manual" to "Vérifications manuelles uniquement",
        "standby" to "Vérifications en veille", "anon" to "Rapports d'utilisation et de plantage anonymes", "check_interval" to "Intervalle de vérification",
        "freq_wifi" to "Fréquence par défaut (Wi-Fi)", "freq_mobile" to "Fréquence par défaut (Mobile)", "notifications" to "Notifications",
        "notify_changes" to "Notifications de modifications", "ringtone" to "Sonnerie"
    )
    private val de = mapOf(
        "tab_browser" to "Browser", "tab_monitors" to "Überwachungen", "tab_activity" to "Aktivität", "tab_settings" to "Einstellungen",
        "select_area" to "Bereich auswählen", "what_matters" to "Was ist Ihnen wichtig?", "expand" to "Auswahl erweitern",
        "similar" to "Ähnliche Elemente einschließen", "choose" to "Dies auswählen", "choose_lang" to "Sprache wählen", "auto_checks" to "Automatische Prüfungen",
        "net_wifi_mobile" to "Mit Mobilfunk und WLAN (empfohlen)", "net_wifi_only" to "Nur mit WLAN", "net_manual" to "Nur manuelle Prüfungen",
        "standby" to "Prüfungen im Standby", "anon" to "Anonyme Nutzungs- und Absturzberichte", "check_interval" to "Prüfintervall",
        "freq_wifi" to "Standardhäufigkeit (WLAN)", "freq_mobile" to "Standardhäufigkeit (Mobil)", "notifications" to "Benachrichtigungen",
        "notify_changes" to "Benachrichtigungen bei Änderungen", "ringtone" to "Klingelton"
    )
    private val es = mapOf(
        "tab_browser" to "Navegador", "tab_monitors" to "Monitores", "tab_activity" to "Actividad", "tab_settings" to "Ajustes",
        "select_area" to "Seleccionar el área", "what_matters" to "¿Qué le importa?", "expand" to "Ampliar selección",
        "similar" to "Incluir elementos similares", "choose" to "Elegir este", "choose_lang" to "Elija su idioma", "auto_checks" to "Comprobaciones automáticas",
        "net_wifi_mobile" to "Con datos móviles y WiFi (recomendado)", "net_wifi_only" to "Solo con WiFi", "net_manual" to "Solo comprobaciones manuales",
        "standby" to "Comprobaciones en reposo", "anon" to "Informes anónimos de uso y fallos", "check_interval" to "Intervalo de comprobación",
        "freq_wifi" to "Frecuencia predeterminada (Wi-Fi)", "freq_mobile" to "Frecuencia predeterminada (móvil)", "notifications" to "Notificaciones",
        "notify_changes" to "Notificaciones de cambios", "ringtone" to "Tono de llamada"
    )
    private val hi = mapOf(
        "tab_browser" to "ब्राउज़र", "tab_monitors" to "मॉनिटर", "tab_activity" to "गतिविधि", "tab_settings" to "सेटिंग्स",
        "select_area" to "क्षेत्र चुनें", "what_matters" to "आपके लिए क्या महत्वपूर्ण है?", "expand" to "चयन का विस्तार करें",
        "similar" to "समान तत्व शामिल करें", "choose" to "यह चुनें", "choose_lang" to "अपनी भाषा चुनें", "auto_checks" to "स्वचालित जांच",
        "net_wifi_mobile" to "मोबाइल कनेक्शन और WiFi के साथ (अनुशंसित)", "net_wifi_only" to "केवल WiFi के साथ", "net_manual" to "केवल मैनुअल जांच",
        "standby" to "स्टैंडबाय के दौरान जांच", "anon" to "गुमनाम उपयोग और क्रैश रिपोर्ट", "check_interval" to "जांच अंतराल",
        "freq_wifi" to "डिफ़ॉल्ट आवृत्ति (Wi-Fi)", "freq_mobile" to "डिफ़ॉल्ट आवृत्ति (मोबाइल)", "notifications" to "सूचनाएं",
        "notify_changes" to "बदलावों के लिए सूचनाएं", "ringtone" to "रिंगटोन"
    )
    private val maps = mapOf("en" to en, "fa" to fa, "ar" to ar, "tr" to tr, "ru" to ru, "zh" to zh, "fr" to fr, "de" to de, "es" to es, "hi" to hi)
    fun of(lang: String, key: String): String = maps[lang]?.get(key) ?: en[key] ?: key
}
