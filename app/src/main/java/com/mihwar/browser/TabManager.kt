package com.mihwar.browser

import android.os.Bundle
import android.webkit.WebView

enum class TabGroup(val code: String, val labelAr: String, val accentHex: String) {
    GENERAL("general", "عام", "#5C9CFF"),
    WORK("work", "العمل", "#38BDF8"),
    PERSONAL("personal", "الشخصي", "#34D399"),
    READING("reading", "قراءة", "#F59E0B"),
    VIDEO("video", "فيديو", "#F43F5E");

    companion object {
        fun fromCode(code: String?): TabGroup =
            values().firstOrNull { it.code.equals(code, ignoreCase = true) } ?: GENERAL
    }
}

data class MihwarTab(
    val id: Long,
    @Volatile var title: String,
    @Volatile var url: String,
    @Volatile var currentPageHost: String = UrlResolver.extractHost(url),
    val isSecret: Boolean = false,
    var webView: WebView? = null,
    var savedState: Bundle? = null,
    var lastAccessedAt: Long = System.currentTimeMillis(),
    @Volatile var lastBlobRequestAt: Long = 0L,
    @Volatile var group: TabGroup = TabGroup.GENERAL
)

data class PersistedTabEntry(
    val title: String,
    val url: String,
    val group: TabGroup = TabGroup.GENERAL
)

/**
 * Pure-Kotlin tab session mapper and JSON codec (backward-compatible with open_tabs_v8).
 * Zero Android org.json dependency so session persistence, groups & LRU selection are 100% JVM-testable.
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

    /**
     * Selects the least-recently-used inactive tabs to evict when live tab count exceeds maxKeepLive.
     */
    fun selectLruEvictionVictims(
        tabs: List<MihwarTab>,
        activeTabId: Long?,
        maxKeepLive: Int,
        isLive: (MihwarTab) -> Boolean = { it.webView != null }
    ): List<MihwarTab> {
        val totalLive = tabs.count(isLive)
        val toEvict = (totalLive - maxKeepLive).coerceAtLeast(0)
        if (toEvict == 0) return emptyList()
        return tabs.filter { isLive(it) && it.id != activeTabId }
            .sortedBy { it.lastAccessedAt }
            .take(toEvict)
    }

    fun encodeEntries(entries: List<PersistedTabEntry>): String {
        val sb = StringBuilder("[")
        entries.forEachIndexed { i, e ->
            if (i > 0) sb.append(',')
            sb.append("{\"t\":\"").append(escapeJson(e.title))
                .append("\",\"u\":\"").append(escapeJson(e.url))
                .append("\",\"g\":\"").append(escapeJson(e.group.code)).append("\"}")
        }
        sb.append(']')
        return sb.toString()
    }

    fun decodeEntries(raw: String): List<PersistedTabEntry> {
        if (raw.isBlank()) return emptyList()
        val result = mutableListOf<PersistedTabEntry>()
        val objRegex = Regex("\\{[^{}]*\\}")
        val fieldRegex = Regex("\"([tug])\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        for (match in objRegex.findAll(raw)) {
            var title = ""
            var url = ""
            var groupCode = TabGroup.GENERAL.code
            for (f in fieldRegex.findAll(match.value)) {
                val key = f.groupValues[1]
                val value = unescapeJson(f.groupValues[2])
                when (key) {
                    "t" -> title = value
                    "u" -> url = value
                    "g" -> groupCode = value
                }
            }
            if (url.startsWith("http://") || url.startsWith("https://")) {
                result.add(PersistedTabEntry(title.ifBlank { url }, url, TabGroup.fromCode(groupCode)))
            }
        }
        return result
    }

    private fun escapeJson(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    private fun unescapeJson(s: String): String = buildString(s.length) {
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (val next = s[i + 1]) {
                    '\\' -> append('\\')
                    '"' -> append('"')
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    '/' -> append('/')
                    else -> append(next)
                }
                i += 2
            } else {
                append(ch)
                i++
            }
        }
    }
}

class TabManager(private val store: KeyValueStore) {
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

    fun evictInactiveWebViews(maxKeepLive: Int = MAX_LIVE_WEBVIEWS, onDestroyView: (WebView) -> Unit) {
        val victims = TabSessionMapper.selectLruEvictionVictims(tabs, activeTab()?.id, maxKeepLive)
        for (victim in victims) {
            val wv = victim.webView ?: continue
            val bundle = Bundle()
            runCatching { wv.saveState(bundle) }
            victim.savedState = bundle
            victim.webView = null
            onDestroyView(wv)
        }
    }

    fun removeTabAt(index: Int, onDestroyView: (WebView) -> Unit): Boolean {
        if (index !in tabs.indices) return false
        val wasActive = (index == activeIndex)
        val removed = tabs.removeAt(index)
        removed.webView?.let { onDestroyView(it) }
        removed.webView = null
        activeIndex = TabSessionMapper.computeIndexAfterClose(activeIndex, index, tabs.size)
        return wasActive
    }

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

    fun clearSecretTabsOnly(onDestroyView: (WebView) -> Unit): Int {
        var removedCount = 0
        var i = tabs.lastIndex
        while (i >= 0) {
            if (tabs[i].isSecret) {
                removeTabAt(i, onDestroyView)
                removedCount++
            }
            i--
        }
        return removedCount
    }

    fun saveSession(isHomeVisible: Boolean) {
        val normalEntries = tabs
            .filter { !it.isSecret && it.url.isNotBlank() }
            .map { PersistedTabEntry(it.title, it.url, it.group) }
        store.save("open_tabs_v8", TabSessionMapper.encodeEntries(normalEntries))
        val savedIdx = TabSessionMapper.computeSavedActiveIndex(tabs, activeIndex)
        store.saveInt("active_tab_idx", savedIdx)
        store.save("last_screen", if (isHomeVisible) "home" else "web")
    }

    fun loadSavedSession(): Pair<List<PersistedTabEntry>, Int> {
        val raw = store.load("open_tabs_v8", "")
        if (raw.isBlank()) return emptyList<PersistedTabEntry>() to -1
        val list = TabSessionMapper.decodeEntries(raw)
        val savedIdx = store.loadInt("active_tab_idx", -1)
        val clampedIdx = if (list.isEmpty()) -1 else savedIdx.coerceIn(0, list.lastIndex)
        return list to clampedIdx
    }

    fun wasLastScreenWeb(): Boolean = store.load("last_screen", "home") == "web"
}
