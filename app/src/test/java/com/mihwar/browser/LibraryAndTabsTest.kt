package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryAndTabsTest {

    private class InMemoryKvStore : KeyValueStore {
        private val map = HashMap<String, String>()
        override fun save(key: String, value: String) { map[key] = value }
        override fun load(key: String, defaultValue: String): String = map[key] ?: defaultValue
        override fun saveBool(key: String, value: Boolean) { map[key] = value.toString() }
        override fun loadBool(key: String, defaultValue: Boolean): Boolean = map[key]?.toBooleanStrictOrNull() ?: defaultValue
        override fun saveInt(key: String, value: Int) { map[key] = value.toString() }
        override fun loadInt(key: String, defaultValue: Int): Int = map[key]?.toIntOrNull() ?: defaultValue
        override fun saveStringSet(key: String, values: Set<String>) { sets[key] = values.toSet() }
        override fun loadStringSet(key: String): Set<String> = sets[key].orEmpty()
        override fun remove(key: String) {
            map.remove(key)
            sets.remove(key)
        }
        override fun contains(key: String): Boolean = key in map || key in sets
        private val sets = HashMap<String, Set<String>>()
    }

    @Test
    fun unifiedLibrary_searchAndFilterByTypeAndTime() {
        val now = 1_700_000_000_000L
        val oneHourAgo = now - 3_600_000L
        val fiveDaysAgo = now - 5L * 86_400_000L
        val fortyDaysAgo = now - 40L * 86_400_000L

        val bookmarks = listOf(
            BookmarkItem("توثيق كوتلن الرسمي", "https://kotlinlang.org/docs", oneHourAgo),
            BookmarkItem("موقع أخبار قديم", "https://oldnews.example.com", fortyDaysAgo)
        )
        val history = listOf(
            HistoryItem("بحث أندرويد ويب فيو", "https://developer.android.com/webview", fiveDaysAgo)
        )
        val notes = listOf(
            MemoryNoteItem(101L, "ملاحظة حول كوتلن و Room", "https://kotlinlang.org", oneHourAgo)
        )

        val merged = MihwarLibraryEngine.mergeAll(bookmarks, history, notes)
        assertEquals(4, merged.size)
        // Newest-first ordering
        assertEquals(oneHourAgo, merged.first().timestamp)

        // Instant unified search across Bookmarks + Notes
        val kotlinHits = MihwarLibraryEngine.filterItems(merged, LibraryFilterTab.ALL, LibraryTimeFilter.ALL, "كوتلن", now)
        assertEquals(2, kotlinHits.size)
        assertTrue(kotlinHits.any { it.type == LibraryItemType.BOOKMARK })
        assertTrue(kotlinHits.any { it.type == LibraryItemType.NOTE })

        // Time filter: TODAY
        val todayOnly = MihwarLibraryEngine.filterItems(merged, LibraryFilterTab.ALL, LibraryTimeFilter.TODAY, "", now)
        assertEquals(2, todayOnly.size)

        // Time filter: LAST_7_DAYS + HISTORY type
        val recentHistory = MihwarLibraryEngine.filterItems(merged, LibraryFilterTab.HISTORY, LibraryTimeFilter.LAST_7_DAYS, "", now)
        assertEquals(1, recentHistory.size)
        assertEquals("https://developer.android.com/webview", recentHistory.first().url)

        // Future Saved Pages tab returns empty list with dedicated Arabic empty state
        val savedFuture = MihwarLibraryEngine.filterItems(merged, LibraryFilterTab.SAVED_PAGES, LibraryTimeFilter.ALL, "", now)
        assertTrue(savedFuture.isEmpty())
        val emptyState = MihwarLibraryEngine.emptyStateFor(LibraryFilterTab.SAVED_PAGES, LibraryTimeFilter.ALL, "")
        assertTrue(emptyState.title.contains("الصفحات المحفوظة"))
    }

    @Test
    fun sessionRestore_afterProcessDeath_preservesTabGroupsAndLegacyCompat() {
        val store = InMemoryKvStore()
        val mgr1 = TabManager(store)
        mgr1.addTab(MihwarTab(1L, "تقرير العمل", "https://work.example.com", isSecret = false, group = TabGroup.WORK))
        mgr1.addTab(MihwarTab(2L, "مقال تقني", "https://read.example.com", isSecret = false, group = TabGroup.READING))
        mgr1.addTab(MihwarTab(3L, "فيديو تعليمي", "https://video.example.com", isSecret = false, group = TabGroup.VIDEO))
        mgr1.setActiveIndex(1)
        mgr1.saveSession(isHomeVisible = false)

        // Simulate process death by instantiating fresh TabManager on same store
        val mgr2 = TabManager(store)
        val (restored, activeIdx) = mgr2.loadSavedSession()
        assertEquals(3, restored.size)
        assertEquals(1, activeIdx)
        assertEquals(TabGroup.WORK, restored[0].group)
        assertEquals(TabGroup.READING, restored[1].group)
        assertEquals(TabGroup.VIDEO, restored[2].group)
        assertTrue(mgr2.wasLastScreenWeb())

        // Backward compatibility with legacy JSON without "g" field
        val legacyDecoded = TabSessionMapper.decodeEntries("""[{"t":"Legacy","u":"https://example.org"}]""")
        assertEquals(1, legacyDecoded.size)
        assertEquals(TabGroup.GENERAL, legacyDecoded.first().group)
    }

    @Test
    fun secretTabs_neverRestoredAfterExitingSecretModeOrProcessDeath() {
        val store = InMemoryKvStore()
        val mgr1 = TabManager(store)
        mgr1.addTab(MihwarTab(1L, "عادي", "https://normal.example.com", isSecret = false, group = TabGroup.PERSONAL))
        mgr1.addTab(MihwarTab(2L, "سري خاص", "https://secret.example.com", isSecret = true))
        mgr1.setActiveIndex(1)
        mgr1.saveSession(isHomeVisible = false)

        // Exiting secret mode purges secret tabs
        val purged = mgr1.clearSecretTabsOnly {}
        assertEquals(1, purged)
        assertFalse(mgr1.hasSecretTabs())
        mgr1.saveSession(isHomeVisible = false)

        // Re-launching after process death must never contain the secret tab
        val mgr2 = TabManager(store)
        val (restored, activeIdx) = mgr2.loadSavedSession()
        assertEquals(1, restored.size)
        assertEquals(0, activeIdx)
        assertEquals("https://normal.example.com", restored.first().url)
        assertTrue(restored.none { it.url.contains("secret.example.com") })
    }

    @Test
    fun closeAllAndUndo_restoresNormalTabsWithGroupsAndExcludesSecretTabs() {
        val lifecycle = TabLifecycleState()
        val openTabs = listOf(
            MihwarTab(1L, "لوحة العمل", "https://work.example.com", isSecret = false, group = TabGroup.WORK),
            MihwarTab(2L, "مقطع فيديو", "https://video.example.com", isSecret = false, group = TabGroup.VIDEO),
            MihwarTab(3L, "جلسة سرية", "https://private.example.com", isSecret = true)
        )

        val restorable = lifecycle.recordCloseAllBatch(openTabs)
        assertEquals(2, restorable)
        assertTrue(lifecycle.hasUndoCloseAllBatch())

        val batch = lifecycle.popCloseAllBatch()
        assertEquals(2, batch.size)
        assertEquals(TabGroup.WORK, batch[0].group)
        assertEquals(TabGroup.VIDEO, batch[1].group)
        assertTrue(batch.none { it.url.contains("private.example.com") })

        // Undo batch is consumed once
        assertFalse(lifecycle.hasUndoCloseAllBatch())
        assertTrue(lifecycle.popCloseAllBatch().isEmpty())
    }

    @Test
    fun tabTrayUiState_searchGroupsSecretIsolationAndResponsiveSpanCount() {
        val tabs = listOf(
            MihwarTab(1L, "مستندات المشروع", "https://docs.work.test", isSecret = false, group = TabGroup.WORK),
            MihwarTab(2L, "كتاب القراءة", "https://books.test", isSecret = false, group = TabGroup.READING),
            MihwarTab(3L, "بحث سري", "https://hidden.test", isSecret = true)
        )

        // Group filter excludes secret tabs
        val workTabs = TabTrayEngine.filterTabs(tabs, "", TabTrayFilter.WORK)
        assertEquals(1, workTabs.size)
        assertEquals(0, workTabs.first().originalIndex)

        // Secret filter isolates only secret tabs
        val secretTabs = TabTrayEngine.filterTabs(tabs, "", TabTrayFilter.SECRET)
        assertEquals(1, secretTabs.size)
        assertEquals(2, secretTabs.first().originalIndex)

        // Search inside tabs
        val searchHits = TabTrayEngine.filterTabs(tabs, "قراءة", TabTrayFilter.ALL)
        assertEquals(1, searchHits.size)
        assertEquals("كتاب القراءة", searchHits.first().tab.title)

        // Visual isolation: secret tab accent differs from normal tab accents
        assertEquals(TabTrayEngine.SECRET_ACCENT_HEX, TabTrayEngine.tabAccentColorHex(tabs[2]))
        assertNotEquals(TabTrayEngine.tabAccentColorHex(tabs[0]), TabTrayEngine.tabAccentColorHex(tabs[2]))

        // Responsive grid layout for portrait, landscape & tablets
        assertEquals(2, TabTrayEngine.computeGridSpanCount(screenWidthDp = 390, isLandscape = false))
        assertEquals(3, TabTrayEngine.computeGridSpanCount(screenWidthDp = 390, isLandscape = true))
        assertEquals(3, TabTrayEngine.computeGridSpanCount(screenWidthDp = 640, isLandscape = false))
        assertEquals(4, TabTrayEngine.computeGridSpanCount(screenWidthDp = 900, isLandscape = true))
    }
}
