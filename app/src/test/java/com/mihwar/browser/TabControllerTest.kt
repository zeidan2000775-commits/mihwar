package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryKeyValueStore : KeyValueStore {
    private val strings = mutableMapOf<String, String>()
    private val ints = mutableMapOf<String, Int>()
    private val bools = mutableMapOf<String, Boolean>()
    private val sets = mutableMapOf<String, Set<String>>()

    override fun save(key: String, value: String) { strings[key] = value }
    override fun load(key: String, defaultVal: String): String = strings[key] ?: defaultVal
    override fun saveInt(key: String, value: Int) { ints[key] = value }
    override fun loadInt(key: String, defaultVal: Int): Int = ints[key] ?: defaultVal
    override fun saveBool(key: String, value: Boolean) { bools[key] = value }
    override fun loadBool(key: String, defaultVal: Boolean): Boolean = bools[key] ?: defaultVal
    override fun saveStringSet(key: String, values: Set<String>) { sets[key] = values }
    override fun loadStringSet(key: String): Set<String> = sets[key] ?: emptySet()
    override fun remove(key: String) { strings.remove(key); ints.remove(key); bools.remove(key); sets.remove(key) }
    override fun contains(key: String): Boolean = key in strings || key in ints || key in bools || key in sets
}

class TabControllerTest {

    @Test
    fun recentlyClosedTabsExcludesSecretAndCapsAt15() {
        val state = TabLifecycleState(maxRecentlyClosed = 15)
        state.recordClosedTab(MihwarTab(1L, "Secret", "https://secret.example", isSecret = true))
        assertNull(state.popLastClosed())

        for (i in 1..20) {
            state.recordClosedTab(MihwarTab(i.toLong(), "Tab $i", "https://site$i.example", isSecret = false))
        }
        assertEquals(15, state.recentlyClosed.size)
        assertEquals("Tab 20" to "https://site20.example", state.popLastClosed())
    }

    @Test
    fun lruEvictionSelectsOldestInactiveTabsOnly() {
        val t1 = MihwarTab(1L, "Oldest", "https://a.com", lastAccessedAt = 100L)
        val t2 = MihwarTab(2L, "Middle", "https://b.com", lastAccessedAt = 200L)
        val t3 = MihwarTab(3L, "Active", "https://c.com", lastAccessedAt = 50L) // active even if older timestamp
        val t4 = MihwarTab(4L, "Newest", "https://d.com", lastAccessedAt = 400L)

        val victims = TabSessionMapper.selectLruEvictionVictims(
            tabs = listOf(t1, t2, t3, t4),
            activeTabId = 3L,
            maxKeepLive = 2,
            isLive = { true }
        )
        assertEquals(listOf(1L, 2L), victims.map { it.id })
    }

    @Test
    fun activityRecreateAndProcessDeathRestoresNormalTabsAndActiveIndex() {
        val persistentStore = InMemoryKeyValueStore()

        // Session 1: User opens 2 normal tabs + 1 secret tab, active is index 2 ("Wikipedia")
        val firstManager = TabManager(persistentStore)
        firstManager.addTab(MihwarTab(1L, "Google", "https://www.google.com", isSecret = false), makeActive = false)
        firstManager.addTab(MihwarTab(2L, "Secret", "https://private.example", isSecret = true), makeActive = false)
        firstManager.addTab(MihwarTab(3L, "Wikipedia", "https://ar.wikipedia.org", isSecret = false), makeActive = true)
        firstManager.saveSession(isHomeVisible = false)

        // Session 2: Simulate Activity recreate / process death with a brand-new TabManager
        val recreatedManager = TabManager(persistentStore)
        val (restoredEntries, restoredIdx) = recreatedManager.loadSavedSession()

        assertEquals(2, restoredEntries.size)
        assertEquals("https://www.google.com", restoredEntries[0].url)
        assertEquals("https://ar.wikipedia.org", restoredEntries[1].url)
        assertEquals(1, restoredIdx) // Wikipedia is index 1 after secret tab is excluded
        assertTrue(recreatedManager.wasLastScreenWeb())
    }

    @Test
    fun closingBackgroundTabKeepsActiveTabWithoutDataLoss() {
        val store = InMemoryKeyValueStore()
        val manager = TabManager(store)
        manager.addTab(MihwarTab(1L, "One", "https://one.com"), makeActive = false)
        manager.addTab(MihwarTab(2L, "Two", "https://two.com"), makeActive = true)
        manager.addTab(MihwarTab(3L, "Three", "https://three.com"), makeActive = false)

        val closedActive = manager.removeTabAt(0) {}
        assertFalse(closedActive)
        assertEquals(0, manager.activeIndex)
        assertEquals("https://two.com", manager.activeTab()?.url)
    }
}
