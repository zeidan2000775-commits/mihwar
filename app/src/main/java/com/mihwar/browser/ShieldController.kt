package com.mihwar.browser

import android.content.Context

/**
 * Controller 6: Owns AdBlock shield state, statistics persistence,
 * throttled badge updates, and the Shield BottomSheet.
 */
class ShieldController(
    private val context: Context,
    private val store: MihwarMemoryStore,
    private val uiHost: BrowserUiHost
) {
    private var lastBadgeUpdateAt: Long = 0L

    fun loadPersisted() {
        AdBlockEngine.loadPersisted(store)
    }

    fun persistStats() {
        AdBlockEngine.persistStats(store)
    }

    fun totalBlocked(): Long =
        AdBlockEngine.blockedAds.get().toLong() + AdBlockEngine.blockedTrackers.get().toLong()

    fun homeSummaryText(): String {
        val total = totalBlocked()
        return if (AdBlockEngine.enabled) "الدرع نشط • $total إعلان ومتتبع محجوب" else "الدرع متوقف مؤقتاً"
    }

    fun throttledRefresh(onRefresh: () -> Unit) {
        val now = System.currentTimeMillis()
        if (now - lastBadgeUpdateAt > 350L) {
            lastBadgeUpdateAt = now
            uiHost.runOnUi { onRefresh() }
        }
    }

    fun showShieldSheet(isHomeVisible: Boolean, activeTab: MihwarTab?) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        val host = activeTab?.currentPageHost.orEmpty()
        root.addView(SheetUiKit.sheetTitle(context, "درع مِحْوَر للحماية"))
        root.addView(
            SheetUiKit.sheetSubtitle(
                context,
                "الإعلانات المحجوبة: ${AdBlockEngine.blockedAds.get()}  •  المتتبعات: ${AdBlockEngine.blockedTrackers.get()}"
            )
        )
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (AdBlockEngine.enabled) "الدرع الشامل: مفعّل (اضغط للإيقاف)" else "الدرع الشامل: متوقف (اضغط للتفعيل)",
                accent = AdBlockEngine.enabled
            ) {
                AdBlockEngine.enabled = !AdBlockEngine.enabled
                AdBlockEngine.persistConfig(store)
                activeTab?.webView?.reload()
                uiHost.refreshAllBadges()
                sheet.dismiss()
            }
        )
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (AdBlockEngine.strictPopupShield) "حجب التحويلات والنوافذ المنبثقة: صارم" else "حجب التحويلات: متوقف"
            ) {
                AdBlockEngine.strictPopupShield = !AdBlockEngine.strictPopupShield
                AdBlockEngine.persistConfig(store)
                sheet.dismiss()
            }
        )
        if (!isHomeVisible && host.isNotBlank()) {
            val isWhite = AdBlockEngine.isWhitelisted(host)
            root.addView(
                SheetUiKit.sheetButton(
                    context,
                    if (isWhite) "إعادة تفعيل الدرع على $host" else "استثناء هذا الموقع ($host)"
                ) {
                    if (isWhite) AdBlockEngine.whitelist.remove(host) else AdBlockEngine.whitelist.add(host)
                    AdBlockEngine.persistConfig(store)
                    activeTab?.webView?.reload()
                    sheet.dismiss()
                }
            )
        }
        root.addView(SheetUiKit.sheetButton(context, "تصفير عدّاد الحجب") {
            AdBlockEngine.resetStats(store)
            uiHost.refreshAllBadges()
            uiHost.showToast("تم تصفير عدّاد الحجب")
            sheet.dismiss()
        })
        sheet.show()
    }
}
