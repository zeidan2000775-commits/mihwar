package com.mihwar.browser

import android.os.Bundle
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject

data class MihwarTab(
    val id: Long,
    @Volatile var title: String,
    @Volatile var url: String,
    @Volatile var currentPageHost: String = UrlResolver.extractHost(url),
    val isSecret: Boolean = false,
    var webView: WebView? = null,
    var savedState: Bundle? = null,
    var lastAccessedAt: Long = System.currentTimeMillis()
)

data class PersistedTabEntry(val title: String, val url: String)

/**
 * F03, F04, F10, F12, F13: Clean tab state manager with LRU WebView eviction,
 * secret-safe session index mapping, and zero lazy-load storms on close-all.
 */
object TabSessionMapper {
    fun computeSavedActiveIndex(tabs: List<MihwarTab>, activeIndex: Int): Int {
        val normalTabs = tabs.filter { !it.isSecret }
        if (normalTabs.isEmpty()) return -1
        val activeTab = tabs.getOrNull(activeIndex)
        if (activeTab != null && !activeTab.isSecret) {
            return normalTabs.indexOfFirst { it.id == activeTab.id }
        }
        return normalTabs.lastIndex
    }

    fun computeIndexAfterClose(currentActiveIndex: Int, closedIndex: Int, newSize: Int): Int {
        if (newSize <= 0) return -1
        return when {
            closedIndex < currentActiveIndex -> currentActiveIndex - 1
            closedIndex > currentActiveIndex -> currentActiveIndex
            else -> closedIndex.coerceAtMost(newSize - 1)
        }
    }
}

class TabManager(private val store: MihwarMemoryStore) {
    companion object {
        const val MAX_LIVE_WEBVIEWS = 8
    }

    val tabs = ArrayList<MihwarTab>()
    var activeIndex: Int = -1
        private set

    fun activeTab(): MihwarTab? = tabs.getOrNull(activeIndex)

    fun setActiveIndex(idx: Int) {
        activeIndex = if (idx in tabs.indices) idx else -1
        activeTab()?.lastAccessedAt = System.currentTimeMillis()
    }

    fun addTab(tab: MihwarTab, makeActive: Boolean = true): Int {
        tabs.add(tab)
        val idx = tabs.lastIndex
        if (makeActive) setActiveIndex(idx)
        return idx
    }

    fun hasSecretTabs(): Boolean = tabs.any { it.isSecret }

    /**
     * F10: Evict least-recently-used inactive WebViews when exceeding MAX_LIVE_WEBVIEWS
     * or when Android signals memory pressure (onTrimMemory).
     */
    fun evictInactiveWebViews(maxKeepLive: Int = MAX_LIVE_WEBVIEWS, onDestroyView: (WebView) -> Unit) {
        val activeId = activeTab()?.id
        val liveInactive = tabs.filter { it.webView != null && it.id != activeId }
            .sortedBy { it.lastAccessedAt }
        val totalLive = tabs.count { it.webView != null }
        val toEvict = (totalLive - maxKeepLive).coerceAtLeast(0)
        for (i in 0 until minOf(toEvict, liveInactive.size)) {
            val victim = liveInactive[i]
            val wv = victim.webView ?: continue
            val bundle = Bundle()
            runCatching { wv.saveState(bundle) }
            victim.savedState = bundle
            victim.webView = null
            onDestroyView(wv)
        }
    }

    /**
     * F13: Closing a background tab never switches away from the currently active tab.
     * Returns true if the active tab itself was closed.
     */
    fun removeTabAt(index: Int, onDestroyView: (WebView) -> Unit): Boolean {
        if (index !in tabs.indices) return false
        val wasActive = (index == activeIndex)
        val removed = tabs.removeAt(index)
        removed.webView?.let { onDestroyView(it) }
        removed.webView = null
        activeIndex = TabSessionMapper.computeIndexAfterClose(activeIndex, index, tabs.size)
        return wasActive
    }

    /**
     * F03: Destroys ONLY already-instantiated WebViews without touching lazy tabs.
     */
    fun clearAllTabs(onDestroyView: (WebView) -> Unit): Boolean {
        val hadSecret = hasSecretTabs()
        for (tab in tabs) {
            tab.webView?.let { onDestroyView(it) }
            tab.webView = null
        }
        tabs.clear()
        activeIndex = -1
        return hadSecret
    }

    fun saveSession(isHomeVisible: Boolean) {
        val arr = JSONArray()
        for (tab in tabs) {
            if (tab.isSecret || tab.url.isBlank()) continue
            arr.put(JSONObject().apply {
                put("t", tab.title)
                put("u", tab.url)
            })
        }
        store.save("open_tabs_v8", arr.toString())
        val savedIdx = TabSessionMapper.computeSavedActiveIndex(tabs, activeIndex)
        store.saveInt("active_tab_idx", savedIdx)
        store.save("last_screen", if (isHomeVisible) "home" else "web")
    }

    fun loadSavedSession(): Pair<List<PersistedTabEntry>, Int> {
        val raw = store.load("open_tabs_v8", "")
        if (raw.isBlank()) return emptyList<PersistedTabEntry>() to -1
        val list = mutableListOf<PersistedTabEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val u = o.optString("u")
                val t = o.optString("t", u)
                if (u.startsWith("http")) list.add(PersistedTabEntry(t, u))
            }
        } catch (_: Exception) {}
        val savedIdx = store.loadInt("active_tab_idx", -1)
        val clampedIdx = if (list.isEmpty()) -1 else savedIdx.coerceIn(0, list.lastIndex)
        return list to clampedIdx
    }
}
