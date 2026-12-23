package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FourPowerFeaturesTest {

    private class InMemoryKvStore : KeyValueStore {
        private val map = HashMap<String, String>()
        private val sets = HashMap<String, Set<String>>()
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
    }

    @Test
    fun offlinePagesManager_savesListsDeletesAndExcludesSecretTabs() {
        val store = InMemoryKvStore()
        val mgr = OfflinePagesManager(store)

        val secretAttempt = mgr.recordSavedPage("سري", "https://secret.test", "/tmp/a.mht", isSecret = true)
        assertNull(secretAttempt)
        assertTrue(mgr.listPages().isEmpty())

        val saved = mgr.recordSavedPage("مقال كوتلن", "https://kotlinlang.org/docs", "/tmp/p1.mht", isSecret = false, sizeBytes = 42_000L, nowMs = 1000L)
        assertNotNull(saved)
        assertEquals(1, mgr.listPages().size)

        // Integrates cleanly into MihwarLibraryEngine SAVED_PAGES tab
        val merged = MihwarLibraryEngine.mergeAll(emptyList(), emptyList(), emptyList(), mgr.listPages())
        val offlineHits = MihwarLibraryEngine.filterItems(merged, LibraryFilterTab.SAVED_PAGES, LibraryTimeFilter.ALL, "كوتلن", 2000L)
        assertEquals(1, offlineHits.size)
        assertEquals(LibraryItemType.OFFLINE_PAGE, offlineHits.first().type)

        val deleted = mgr.deletePage(saved!!.id)
        assertNotNull(deleted)
        assertTrue(mgr.listPages().isEmpty())
    }

    @Test
    fun liteDataSaverPolicy_propagatesIntoWebViewSitePolicy() {
        val policy = WebViewFactory.computeSitePolicy(
            sitePrefs = SiteDisplayPrefs(),
            globalDesktopMode = false,
            globalDarkWeb = true,
            globalTextZoom = 100,
            isSecret = false,
            allowAutoplayMedia = false,
            liteDataSaver = true
        )
        assertTrue(policy.liteDataSaver)
    }

    @Test
    fun cookieBannerBlockerJs_targetsConsentOverlaysAndRestoresScroll() {
        assertTrue(AdBlockEngine.cookieBannerBlockerJs.contains("onetrust"))
        assertTrue(AdBlockEngine.cookieBannerBlockerJs.contains("CybotCookiebotDialog"))
        assertTrue(AdBlockEngine.cookieBannerBlockerJs.contains("overflow"))
    }
}
