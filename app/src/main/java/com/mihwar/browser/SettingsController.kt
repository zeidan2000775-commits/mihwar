package com.mihwar.browser

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.webkit.WebView
import android.widget.EditText
import androidx.appcompat.app.AlertDialog

/**
 * Controller 8: Owns global browser preferences (plain prefs for non-sensitive settings,
 * hardware-backed encrypted SecureSettingsStore for sensitive settings like Secret Lock),
 * per-site display/security toggles, backup export/import, and Settings/Site sheets.
 */
class SettingsController(
    private val context: Context,
    private val store: MihwarMemoryStore,
    private val secureStore: SecureSettingsStore,
    val sitePerms: SitePermissionsManager,
    private val dataStore: BrowserDataStore,
    private val uiHost: BrowserUiHost
) {
    var globalDesktopMode: Boolean = false
        private set
    var globalDarkWeb: Boolean = false
        private set
    var globalTextZoom: Int = 100
        private set
    var secretLockEnabled: Boolean = false
        private set
    var secretUnlockedSession: Boolean = false
    var searchEngine: SearchEngine = SearchEngine.GOOGLE
        private set
    var ttsRate: Float = 1.0f
        private set
    var blockDangerousFileOpen: Boolean = false
        private set
    var allowAutoplayMedia: Boolean = false
        private set
    var eyeComfortEnabled: Boolean = false
    var liteDataSaverEnabled: Boolean = false
        private set

    fun loadAll() {
        globalDesktopMode = store.loadBool("pref_desktop_global", false)
        globalDarkWeb = store.loadBool("pref_dark_web", false)
        globalTextZoom = store.loadInt("pref_text_zoom", 100).coerceIn(75, 200)
        // Security: load sensitive Secret Mode lock flag from AES-256-GCM Keystore-backed prefs
        secretLockEnabled = secureStore.loadSecureBool("pref_secret_lock", false)
        searchEngine = SearchEngine.fromId(store.load("pref_search_engine", SearchEngine.GOOGLE.id))
        ttsRate = store.load("pref_tts_rate", "1.0").toFloatOrNull() ?: 1.0f
        blockDangerousFileOpen = store.loadBool("pref_block_dangerous_open", false)
        allowAutoplayMedia = store.loadBool("pref_allow_autoplay_media", false)
        eyeComfortEnabled = store.loadBool("pref_eye_comfort", false)
        liteDataSaverEnabled = store.loadBool("pref_lite_data_saver", false)
    }

    fun defaultUserAgent(): String = if (globalDesktopMode) WebViewFactory.DESKTOP_UA else WebViewFactory.MOBILE_UA

    fun resolveSitePolicy(host: String, isSecret: Boolean): WebViewSitePolicy {
        val sp = sitePerms.getDisplayPrefs(host)
        return WebViewFactory.computeSitePolicy(
            sitePrefs = sp,
            globalDesktopMode = globalDesktopMode,
            globalDarkWeb = globalDarkWeb,
            globalTextZoom = globalTextZoom,
            isSecret = isSecret,
            allowAutoplayMedia = allowAutoplayMedia,
        liteDataSaver = liteDataSaverEnabled
        )
    }

    fun applySiteDisplayPrefs(wv: WebView, host: String, isSecret: Boolean) {
        WebViewFactory.applySitePolicy(wv, resolveSitePolicy(host, isSecret), isSecret)
    }


    fun setEyeComfort(enabled: Boolean) {
        eyeComfortEnabled = enabled
        store.saveBool("pref_eye_comfort", enabled)
    }

    fun setLiteDataSaver(enabled: Boolean) {
        liteDataSaverEnabled = enabled
        store.saveBool("pref_lite_data_saver", enabled)
    }

    fun setSiteDesktopOverride(host: String, desktop: Boolean) {
        if (host.isBlank()) return
        sitePerms.setDesktopMode(host, desktop)
    }

    fun setAllowAutoplayMedia(allow: Boolean) {
        allowAutoplayMedia = allow
        store.saveBool("pref_allow_autoplay_media", allow)
    }

    fun setTtsRate(rate: Float) {
        ttsRate = rate.coerceIn(0.6f, 2.0f)
        store.save("pref_tts_rate", ttsRate.toString())
    }

    fun cycleTtsRate(): Float {
        ttsRate = when {
            ttsRate < 1.0f -> 1.0f
            ttsRate < 1.3f -> 1.3f
            ttsRate < 1.6f -> 1.6f
            else -> 0.8f
        }
        store.save("pref_tts_rate", ttsRate.toString())
        return ttsRate
    }

    fun showSiteInfoAndSettingsSheet(
        tab: MihwarTab?,
        onApplyPrefs: (WebView, String, Boolean) -> Unit
    ) {
        if (tab == null) return
        val host = tab.currentPageHost
        val isSecure = tab.url.lowercase().startsWith("https://")
        val sp = sitePerms.getDisplayPrefs(host)
        val curDesktop = sp.desktopMode ?: globalDesktopMode
        val curDark = sp.darkWeb ?: globalDarkWeb
        val curZoom = sp.textZoom ?: globalTextZoom

        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, if (isSecure) "اتصال آمن (HTTPS)" else "اتصال غير مشفّر (HTTP)"))
        root.addView(SheetUiKit.sheetSubtitle(context, host.ifBlank { tab.url.take(48) }))

        root.addView(SheetUiKit.sheetButton(context, "إعادة تحميل الصفحة", accent = true) {
            tab.webView?.reload()
            sheet.dismiss()
        })

        if (!tab.isSecret && tab.url.startsWith("http")) {
            val btnBookmark = SheetUiKit.sheetButton(context, "إضافة / إزالة من الإشارات المرجعية") {
                dataStore.toggleBookmarkAsync(tab.title, tab.url) { added ->
                    uiHost.runOnUi {
                        uiHost.showToast(if (added) "تمت الإضافة للإشارات المرجعية" else "تمت الإزالة من الإشارات")
                    }
                }
                sheet.dismiss()
            }
            root.addView(btnBookmark)
            dataStore.isBookmarkedAsync(tab.url) { saved ->
                uiHost.runOnUi {
                    btnBookmark.text = if (saved) "إزالة من الإشارات المرجعية" else "إضافة للإشارات المرجعية"
                }
            }
        }

        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (curDesktop) "وضع سطح المكتب لهذا الموقع: مفعّل" else "وضع سطح المكتب لهذا الموقع: متوقف"
            ) {
                sitePerms.setDesktopMode(host, !curDesktop)
                tab.webView?.let { onApplyPrefs(it, host, tab.isSecret); it.reload() }
                sheet.dismiss()
            }
        )
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (curDark) "الوضع الداكن لهذا الموقع: مفعّل" else "الوضع الداكن لهذا الموقع: متوقف"
            ) {
                sitePerms.setDarkWeb(host, !curDark)
                tab.webView?.let { onApplyPrefs(it, host, tab.isSecret) }
                sheet.dismiss()
            }
        )
        root.addView(
            SheetUiKit.sheetButton(context, "حجم النص لهذا الموقع ($curZoom%)") {
                sheet.dismiss()
                showTextZoomSheet(
                    forHost = host,
                    allTabs = listOf(tab),
                    activeTab = tab,
                    onApplyPrefs = onApplyPrefs
                )
            }
        )

        if (!tab.isSecret && host.isNotBlank()) {
            root.addView(
                SheetUiKit.sheetButton(
                    context,
                    if (sp.allowThirdPartyCookies) "ملفات تعريف الطرف الثالث لهذا الموقع: مفعّلة"
                    else "ملفات تعريف الطرف الثالث لهذا الموقع: معطّلة (موصى به)"
                ) {
                    sitePerms.setAllowThirdPartyCookies(host, !sp.allowThirdPartyCookies)
                    tab.webView?.let { onApplyPrefs(it, host, false); it.reload() }
                    sheet.dismiss()
                }
            )
            root.addView(
                SheetUiKit.sheetButton(
                    context,
                    if (sp.allowMixedContent) "المحتوى المختلط لهذا الموقع: مسموح (تحذير)"
                    else "المحتوى المختلط لهذا الموقع: محظور (آمن)"
                ) {
                    if (!sp.allowMixedContent) {
                        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("تحذير أمان: المحتوى المختلط")
                            .setMessage("السماح بالمحتوى المختلط (HTTP داخل HTTPS) لموقع $host قد يضعف تشفير الصفحة. هل تريد السماح له فقط؟")
                            .setPositiveButton("سماح لهذا الموقع فقط") { _, _ ->
                                sitePerms.setAllowMixedContent(host, true)
                                tab.webView?.let { onApplyPrefs(it, host, false); it.reload() }
                            }
                            .setNegativeButton("رفض", null)
                            .show()
                    } else {
                        sitePerms.setAllowMixedContent(host, false)
                        tab.webView?.let { onApplyPrefs(it, host, false); it.reload() }
                    }
                    sheet.dismiss()
                }
            )
        }

        root.addView(SheetUiKit.sheetButton(context, "إعادة ضبط صلاحيات وإعدادات هذا الموقع") {
            sitePerms.clearOrigin(host)
            tab.webView?.let { onApplyPrefs(it, host, tab.isSecret); it.reload() }
            uiHost.showToast("تمت إعادة ضبط إعدادات $host")
            sheet.dismiss()
        })
        sheet.show()
    }

    fun showTextZoomSheet(
        forHost: String? = null,
        allTabs: List<MihwarTab>,
        activeTab: MihwarTab?,
        onApplyPrefs: (WebView, String, Boolean) -> Unit
    ) {
        val levels = arrayOf("75%", "90%", "100% (افتراضي)", "115%", "130%", "150%", "175%", "200%")
        val values = intArrayOf(75, 90, 100, 115, 130, 150, 175, 200)
        val title = if (!forHost.isNullOrBlank()) "حجم النص لموقع $forHost" else "حجم النص الافتراضي ($globalTextZoom%)"
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(levels) { _, idx ->
                val chosen = values[idx]
                if (!forHost.isNullOrBlank()) {
                    sitePerms.setTextZoom(forHost, chosen)
                    activeTab?.webView?.let { onApplyPrefs(it, forHost, activeTab.isSecret) }
                } else {
                    globalTextZoom = chosen
                    store.saveInt("pref_text_zoom", chosen)
                    allTabs.forEach { t -> t.webView?.let { onApplyPrefs(it, t.currentPageHost, t.isSecret) } }
                }
                uiHost.showToast("تم ضبط حجم النص على $chosen%")
            }
            .show()
    }

    fun showSettingsAndSecuritySheet(
        allTabs: List<MihwarTab>,
        onApplyPrefs: (WebView, String, Boolean) -> Unit
    ) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, context.getString(R.string.menu_settings)))
        root.addView(SheetUiKit.sheetButton(context, "محرك البحث الافتراضي: ${searchEngine.label}", accent = true) {
            val engines = SearchEngine.entries.toTypedArray()
            AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("اختر محرك البحث")
                .setItems(engines.map { it.label }.toTypedArray()) { _, i ->
                    searchEngine = engines[i]
                    store.save("pref_search_engine", searchEngine.id)
                    uiHost.showToast("محرك البحث: ${searchEngine.label}")
                }
                .show()
            sheet.dismiss()
        })
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (secretLockEnabled) "قفل الوضع السري ببصمة/رمز الجهاز (مشفّر): مفعّل"
                else "قفل الوضع السري ببصمة/رمز الجهاز (مشفّر): متوقف"
            ) {
                secretLockEnabled = !secretLockEnabled
                secureStore.saveSecureBool("pref_secret_lock", secretLockEnabled)
                if (!secretLockEnabled) secretUnlockedSession = false
                uiHost.showToast(if (secretLockEnabled) "تم تفعيل قفل الوضع السري المشفّر" else "تم إيقاف قفل الوضع السري")
                sheet.dismiss()
            }
        )
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (globalDesktopMode) "وضع سطح المكتب الافتراضي: مفعّل" else "وضع سطح المكتب الافتراضي: متوقف"
            ) {
                globalDesktopMode = !globalDesktopMode
                store.saveBool("pref_desktop_global", globalDesktopMode)
                allTabs.forEach { t -> t.webView?.let { onApplyPrefs(it, t.currentPageHost, t.isSecret); it.reload() } }
                sheet.dismiss()
            }
        )
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (globalDarkWeb) "الوضع الداكن للمواقع: مفعّل" else "الوضع الداكن للمواقع: متوقف"
            ) {
                globalDarkWeb = !globalDarkWeb
                store.saveBool("pref_dark_web", globalDarkWeb)
                allTabs.forEach { t -> t.webView?.let { onApplyPrefs(it, t.currentPageHost, t.isSecret) } }
                sheet.dismiss()
            }
        )
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (blockDangerousFileOpen) "حظر فتح ملفات APK والتنفيذيات من مركز التنزيلات: مفعّل"
                else "التحذير قبل فتح ملفات APK والتنفيذيات: مفعّل"
            ) {
                blockDangerousFileOpen = !blockDangerousFileOpen
                store.saveBool("pref_block_dangerous_open", blockDangerousFileOpen)
                uiHost.showCalmFeedback(
                    if (blockDangerousFileOpen) "تم تفعيل الحظر الصارم لفتح ملفات APK والتنفيذيات"
                    else "سيتم عرض تحذير أمني قبل فتح ملفات APK"
                )
                sheet.dismiss()
            }
        )
        root.addView(SheetUiKit.sheetButton(context, "تصدير نسخة احتياطية للبيانات غير الحساسة (JSON)") {
            dataStore.exportNonSensitiveBackupJsonAsync { json ->
                uiHost.runOnUi {
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_SUBJECT, "نسخة احتياطية — متصفح مِحْوَر")
                                putExtra(Intent.EXTRA_TEXT, json)
                            },
                            "تصدير بيانات مِحْوَر"
                        )
                    )
                }
            }
            sheet.dismiss()
        })
        root.addView(SheetUiKit.sheetButton(context, "استيراد نسخة احتياطية (JSON)") {
            val et = EditText(context).apply { hint = "الصق نص JSON للنسخة الاحتياطية هنا..." }
            AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("استيراد بيانات مِحْوَر")
                .setView(et)
                .setPositiveButton("استيراد") { _, _ ->
                    val raw = et.text.toString().trim()
                    if (raw.isNotEmpty()) {
                        dataStore.importNonSensitiveBackupJsonAsync(raw) { imported ->
                            uiHost.runOnUi { uiHost.showToast("تم استيراد $imported عنصر بنجاح") }
                        }
                    }
                }
                .setNegativeButton("إلغاء", null)
                .show()
            sheet.dismiss()
        })
        root.addView(SheetUiKit.sheetButton(context, "تعيين مِحْوَر كمتصفح افتراضي مستقل") {
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            } catch (_: Exception) {
                uiHost.openAppSettings()
            }
            sheet.dismiss()
        })
        val savedRules = sitePerms.listSavedRules()
        if (savedRules.isNotEmpty()) {
            root.addView(SheetUiKit.sheetSubtitle(context, "صلاحيات المواقع المحفوظة (${savedRules.size}):"))
            savedRules.take(6).forEach { (origin, permsMap) ->
                val summary = permsMap.entries.joinToString(" • ") { (k, v) ->
                    val ar = when (k) {
                        "CAMERA" -> "كاميرا"
                        "MICROPHONE" -> "ميكروفون"
                        "GEOLOCATION" -> "موقع"
                        else -> k
                    }
                    "$ar: ${if (v == "ALLOW") "مسموح" else "مرفوض"}"
                }
                root.addView(SheetUiKit.sheetButton(context, "$origin ($summary) — إعادة ضبط") {
                    sitePerms.clearOrigin(origin)
                    uiHost.showToast("تمت إعادة ضبط صلاحيات $origin")
                    sheet.dismiss()
                })
            }
        }
        root.addView(SheetUiKit.sheetButton(context, "فتح إعدادات أذونات النظام") {
            uiHost.openAppSettings()
            sheet.dismiss()
        })
        sheet.show()
    }
}
