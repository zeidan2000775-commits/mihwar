package com.mihwar.browser

import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout

data class ClosedTabRecord(
    val title: String,
    val url: String,
    val group: TabGroup = TabGroup.GENERAL
)

data class IndexedTab(
    val originalIndex: Int,
    val tab: MihwarTab
)

enum class TabTrayFilter(val labelAr: String, val group: TabGroup? = null, val secretOnly: Boolean = false) {
    ALL("الكل"),
    WORK("العمل", TabGroup.WORK),
    PERSONAL("الشخصي", TabGroup.PERSONAL),
    READING("قراءة", TabGroup.READING),
    VIDEO("فيديو", TabGroup.VIDEO),
    SECRET("سري", secretOnly = true)
}

/**
 * Pure-Kotlin Tab Tray helper for search, group filtering, visual color accents,
 * secret tab isolation, and responsive landscape/tablet grid span counts.
 */
object TabTrayEngine {
    const val SECRET_ACCENT_HEX = "#C9A0DC"
    const val SECRET_CARD_BG_HEX = "#46384B"
    const val NORMAL_CARD_BG_HEX = "#2B3B55"
    const val ACTIVE_CARD_BG_HEX = "#22334F"

    private val domainPalette = listOf("#5C9CFF", "#38BDF8", "#34D399", "#F59E0B", "#EC4899", "#818CF8")

    fun computeGridSpanCount(screenWidthDp: Int, isLandscape: Boolean): Int = when {
        screenWidthDp >= 840 -> 4
        screenWidthDp >= 600 -> 3
        isLandscape -> 3
        else -> 2
    }

    fun tabAccentColorHex(tab: MihwarTab): String {
        if (tab.isSecret) return SECRET_ACCENT_HEX
        if (tab.group != TabGroup.GENERAL) return tab.group.accentHex
        val host = tab.currentPageHost.ifBlank { UrlResolver.extractHost(tab.url) }
        if (host.isBlank()) return TabGroup.GENERAL.accentHex
        val idx = (host.hashCode() and 0x7FFFFFFF) % domainPalette.size
        return domainPalette[idx]
    }

    fun filterTabs(
        tabs: List<MihwarTab>,
        query: String,
        filter: TabTrayFilter
    ): List<IndexedTab> {
        val q = query.trim().lowercase()
        val out = ArrayList<IndexedTab>()
        for (i in tabs.indices) {
            val t = tabs[i]
            val filterOk = when {
                filter == TabTrayFilter.ALL -> true
                filter.secretOnly -> t.isSecret
                filter.group != null -> !t.isSecret && t.group == filter.group
                else -> true
            }
            if (!filterOk) continue
            if (q.isNotEmpty()) {
                val matches = t.title.lowercase().contains(q) ||
                    t.url.lowercase().contains(q) ||
                    t.currentPageHost.lowercase().contains(q) ||
                    t.group.labelAr.lowercase().contains(q) ||
                    (t.isSecret && "سري".contains(q))
                if (!matches) continue
            }
            out.add(IndexedTab(i, t))
        }
        return out
    }
}

/**
 * Pure-Kotlin tab controller logic for recently-closed history, close-all batch Undo,
 * and strict secret-tab exclusion. Tested directly on JVM in TabControllerTest & LibraryAndTabsTest.
 */
class TabLifecycleState(private val maxRecentlyClosed: Int = 15) {
    val recentlyClosed = ArrayDeque<Pair<String, String>>()
    val recentlyClosedRecords = ArrayDeque<ClosedTabRecord>()
    private val lastClosedBatch = ArrayList<ClosedTabRecord>()

    fun recordClosedTab(tab: MihwarTab) {
        if (tab.isSecret || !tab.url.startsWith("http")) return
        val rec = ClosedTabRecord(tab.title.ifBlank { tab.url }, tab.url, tab.group)
        recentlyClosed.addFirst(rec.title to rec.url)
        recentlyClosedRecords.addFirst(rec)
        while (recentlyClosed.size > maxRecentlyClosed) recentlyClosed.removeLast()
        while (recentlyClosedRecords.size > maxRecentlyClosed) recentlyClosedRecords.removeLast()
    }

    fun recordCloseAllBatch(tabs: List<MihwarTab>): Int {
        lastClosedBatch.clear()
        for (tab in tabs) {
            if (tab.isSecret || !tab.url.startsWith("http")) continue
            val rec = ClosedTabRecord(tab.title.ifBlank { tab.url }, tab.url, tab.group)
            lastClosedBatch.add(rec)
            recordClosedTab(tab)
        }
        return lastClosedBatch.size
    }

    fun popCloseAllBatch(): List<ClosedTabRecord> {
        if (lastClosedBatch.isEmpty()) return emptyList()
        val copy = ArrayList(lastClosedBatch)
        lastClosedBatch.clear()
        return copy
    }

    fun hasUndoCloseAllBatch(): Boolean = lastClosedBatch.isNotEmpty()

    fun popLastClosed(): Pair<String, String>? {
        recentlyClosedRecords.removeFirstOrNull()
        return recentlyClosed.removeFirstOrNull()
    }

    fun popLastClosedRecord(): ClosedTabRecord? {
        recentlyClosed.removeFirstOrNull()
        return recentlyClosedRecords.removeFirstOrNull()
    }

    fun peekLastClosedTitle(): String? = recentlyClosed.firstOrNull()?.first
}

/**
 * Controller 3: Owns tab creation, switching, closing, close-all + Undo, undo-close,
 * tab groups, LRU WebView eviction, and lifecycle save/restore across Activity recreate & process death.
 */
class TabController(
    val tabManager: TabManager,
    private val settingsController: SettingsController,
    private val uiHost: BrowserUiHost,
    private val webViewHost: FrameLayout,
    private val onShowHome: () -> Unit,
    private val onShowWeb: () -> Unit,
    private val webViewCreator: (MihwarTab) -> WebView
) {
    companion object {
        private const val STATE_IS_HOME_VISIBLE = "mihwar_state_is_home_visible"
        private const val STATE_ACTIVE_INDEX = "mihwar_state_active_index"
    }

    val lifecycleState = TabLifecycleState()
    var isHomeVisible: Boolean = true
        private set

    fun activeTab(): MihwarTab? = tabManager.activeTab()

    fun setHomeVisibleState(home: Boolean) {
        isHomeVisible = home
        tabManager.saveSession(isHomeVisible = home)
    }

    fun saveInstanceState(outState: Bundle) {
        tabManager.saveSession(isHomeVisible = isHomeVisible)
        outState.putBoolean(STATE_IS_HOME_VISIBLE, isHomeVisible)
        outState.putInt(STATE_ACTIVE_INDEX, tabManager.activeIndex)
    }

    fun restorePersistedTabs(savedInstanceState: Bundle?) {
        val (savedList, savedIdx) = tabManager.loadSavedSession()
        for ((i, entry) in savedList.withIndex()) {
            tabManager.addTab(
                MihwarTab(
                    id = System.currentTimeMillis() + i,
                    title = entry.title,
                    url = entry.url,
                    isSecret = false,
                    group = entry.group
                ),
                makeActive = false
            )
        }
        val restoredHome = savedInstanceState?.getBoolean(STATE_IS_HOME_VISIBLE, !tabManager.wasLastScreenWeb())
            ?: !tabManager.wasLastScreenWeb()
        val targetIdx = savedInstanceState?.getInt(STATE_ACTIVE_INDEX, savedIdx)
            ?.takeIf { it in tabManager.tabs.indices } ?: savedIdx

        if (savedList.isNotEmpty() && targetIdx >= 0) {
            tabManager.setActiveIndex(targetIdx)
            if (!restoredHome) {
                switchToTab(targetIdx)
                return
            }
        }
        onShowHome()
    }

    fun openUrlInActiveOrNewTab(url: String) {
        val cur = tabManager.activeTab()
        if (!isHomeVisible && cur != null) {
            uiHost.hideErrorOverlay()
            cur.url = url
            cur.currentPageHost = UrlResolver.extractHost(url)
            val wv = ensureTabWebView(cur)
            settingsController.applySiteDisplayPrefs(wv, cur.currentPageHost, cur.isSecret)
            wv.loadUrl(url)
            uiHost.updateSecurityIndicator(url)
            onShowWeb()
        } else {
            openUrlInNewTab(url, secret = false)
        }
    }

    fun openUrlInNewTab(url: String, secret: Boolean, group: TabGroup = TabGroup.GENERAL) {
        val launch = {
            val tab = MihwarTab(
                id = System.currentTimeMillis(),
                title = if (secret) "تبويب سري" else url.removePrefix("https://").removePrefix("http://").take(26),
                url = url,
                currentPageHost = UrlResolver.extractHost(url),
                isSecret = secret,
                group = if (secret) TabGroup.GENERAL else group
            )
            val idx = tabManager.addTab(tab, makeActive = true)
            switchToTab(idx)
        }
        if (secret) uiHost.runWithSecretGuard(launch) else launch()
    }

    fun assignTabGroup(index: Int, group: TabGroup) {
        val tab = tabManager.tabs.getOrNull(index) ?: return
        if (tab.isSecret) {
            uiHost.showToast("التبويبات السرية تبقى معزولة ولا تُضم لمجموعات عادية")
            return
        }
        tab.group = group
        tabManager.saveSession(isHomeVisible)
        uiHost.notifyTabsChanged()
    }

    fun switchToTab(index: Int) {
        if (index !in tabManager.tabs.indices) {
            onShowHome()
            return
        }
        val targetTab = tabManager.tabs[index]
        val doSwitch = {
            tabManager.setActiveIndex(index)
            val wv = ensureTabWebView(targetTab)
            settingsController.applySiteDisplayPrefs(wv, targetTab.currentPageHost, targetTab.isSecret)

            evictInactive(TabManager.MAX_LIVE_WEBVIEWS)

            uiHost.hideErrorOverlay()
            webViewHost.removeAllViews()
            (wv.parent as? ViewGroup)?.removeView(wv)
            webViewHost.addView(
                wv,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            wv.onResume()

            uiHost.updateAddressBar(targetTab.url)
            uiHost.updateSecurityIndicator(targetTab.url)
            uiHost.updateSecretBanner(targetTab.isSecret)
            onShowWeb()
            uiHost.notifyTabsChanged()
        }
        if (targetTab.isSecret) uiHost.runWithSecretGuard(doSwitch) else doSwitch()
    }

    fun ensureTabWebView(tab: MihwarTab): WebView {
        tab.webView?.let { return it }
        val wv = webViewCreator(tab)
        tab.webView = wv
        val restored = tab.savedState?.let { bundle ->
            val ok = wv.restoreState(bundle) != null
            tab.savedState = null
            ok
        } ?: false
        if (!restored && tab.url.startsWith("http")) wv.loadUrl(tab.url)
        return wv
    }

    fun closeTab(index: Int, onEmpty: () -> Unit = {}) {
        val target = tabManager.tabs.getOrNull(index)
        if (target != null) lifecycleState.recordClosedTab(target)
        val removedWasSecret = target?.isSecret == true
        val closedActive = tabManager.removeTabAt(index) { wv ->
            webViewHost.removeView(wv)
            WebViewFactory.destroyWebViewSafely(wv)
        }
        if (removedWasSecret) WebViewFactory.cleanupSecretProfileIfEmpty(tabManager.hasSecretTabs())

        uiHost.notifyTabsChanged()
        uiHost.refreshAllBadges()

        if (tabManager.tabs.isEmpty()) {
            onEmpty()
            onShowHome()
        } else if (closedActive && !isHomeVisible) {
            switchToTab(tabManager.activeIndex)
        } else {
            tabManager.saveSession(isHomeVisible)
        }
    }

    fun closeAllTabs(): Int {
        val restorableNormalCount = lifecycleState.recordCloseAllBatch(tabManager.tabs)
        webViewHost.removeAllViews()
        val hadSecret = tabManager.clearAllTabs { wv -> WebViewFactory.destroyWebViewSafely(wv) }
        if (hadSecret) WebViewFactory.cleanupSecretProfileIfEmpty(hasSecretTabs = false)
        onShowHome()
        uiHost.notifyTabsChanged()
        return restorableNormalCount
    }

    fun undoCloseAllTabs(): Int {
        val batch = lifecycleState.popCloseAllBatch()
        if (batch.isEmpty()) return 0
        var lastIdx = -1
        for ((i, rec) in batch.withIndex()) {
            lastIdx = tabManager.addTab(
                MihwarTab(
                    id = System.currentTimeMillis() + i,
                    title = rec.title,
                    url = rec.url,
                    isSecret = false,
                    group = rec.group
                ),
                makeActive = false
            )
        }
        tabManager.saveSession(isHomeVisible = false)
        if (lastIdx >= 0) switchToTab(lastIdx)
        uiHost.refreshAllBadges()
        uiHost.notifyTabsChanged()
        return batch.size
    }

    fun exitSecretModeAndPurgeSecretTabs(): Int {
        val removed = tabManager.clearSecretTabsOnly { wv ->
            webViewHost.removeView(wv)
            WebViewFactory.destroyWebViewSafely(wv)
        }
        if (removed > 0) {
            WebViewFactory.cleanupSecretProfileIfEmpty(hasSecretTabs = false)
            settingsController.secretUnlockedSession = false
            tabManager.saveSession(isHomeVisible)
            uiHost.refreshAllBadges()
            uiHost.notifyTabsChanged()
            if (tabManager.tabs.isEmpty()) onShowHome()
        }
        return removed
    }

    fun reopenLastClosedTab() {
        val last = lifecycleState.popLastClosedRecord()
        if (last == null) {
            uiHost.showToast("لا يوجد تبويب مغلق مؤخراً")
        } else {
            openUrlInNewTab(last.url, secret = false, group = last.group)
        }
    }

    fun evictInactive(maxKeepLive: Int = TabManager.MAX_LIVE_WEBVIEWS) {
        tabManager.evictInactiveWebViews(maxKeepLive) { victim ->
            webViewHost.removeView(victim)
            WebViewFactory.destroyWebViewSafely(victim)
        }
    }

    fun destroyAllOnActivityDestroy() {
        val hadSecret = tabManager.hasSecretTabs()
        tabManager.tabs.forEach {
            it.webView?.let { wv -> WebViewFactory.destroyWebViewSafely(wv) }
            it.webView = null
        }
        if (hadSecret) WebViewFactory.cleanupSecretProfileIfEmpty(hasSecretTabs = false)
    }
}
