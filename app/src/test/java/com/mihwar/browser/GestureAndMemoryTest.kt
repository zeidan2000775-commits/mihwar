package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureAndMemoryTest {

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
    fun scrollDirectionCalibration_hidesOnScrollDownAndShowsOnScrollUp() {
        // Finger swipes UP -> scrollY increases -> page scrolls down -> hide bottom bar
        assertEquals(ChromeScrollAction.HIDE_CHROME, BrowserGestureEngine.evaluateScrollChrome(scrollY = 300, oldScrollY = 250))
        // Finger swipes DOWN -> scrollY decreases -> page scrolls up -> reveal bottom bar
        assertEquals(ChromeScrollAction.SHOW_CHROME, BrowserGestureEngine.evaluateScrollChrome(scrollY = 200, oldScrollY = 260))
        // Small jitter stays in deadzone
        assertEquals(ChromeScrollAction.NONE, BrowserGestureEngine.evaluateScrollChrome(scrollY = 260, oldScrollY = 250))
        // Near top always reveals bar
        assertEquals(ChromeScrollAction.SHOW_CHROME, BrowserGestureEngine.evaluateScrollChrome(scrollY = 40, oldScrollY = 10))
    }

    @Test
    fun addressBarGestures_rtlTabSwitchAndSwipeUpToTabs() {
        assertEquals(HorizontalTabSwipe.NEXT_TAB, BrowserGestureEngine.classifyAddressBarSwipe(dx = 120f, dy = 10f, isRtl = true))
        assertEquals(HorizontalTabSwipe.PREV_TAB, BrowserGestureEngine.classifyAddressBarSwipe(dx = -120f, dy = 10f, isRtl = true))
        assertEquals(HorizontalTabSwipe.NONE, BrowserGestureEngine.classifyAddressBarSwipe(dx = 30f, dy = 10f, isRtl = true))
        assertTrue(BrowserGestureEngine.isSwipeUpToOpenTabs(dx = 12f, dy = -95f))
        assertFalse(BrowserGestureEngine.isSwipeUpToOpenTabs(dx = 12f, dy = 95f))
    }

    @Test
    fun scrollPositionMemory_persistsNormalPagesAndIgnoresSecretPages() {
        val store = InMemoryKvStore()
        val mem1 = ScrollPositionMemory(store)
        mem1.recordScroll("https://ar.wikipedia.org/wiki/Kotlin", 1420, isSecret = false)
        mem1.recordScroll("https://secret.example.com", 900, isSecret = true)
        mem1.saveFloatingState("https://m.youtube.com", 48, 320)

        // Fresh instance simulates app restart
        val mem2 = ScrollPositionMemory(store)
        assertEquals(1420, mem2.getSavedScroll("https://ar.wikipedia.org/wiki/Kotlin", isSecret = false))
        assertEquals(0, mem2.getSavedScroll("https://secret.example.com", isSecret = true))
        assertEquals(0, mem2.getSavedScroll("https://secret.example.com", isSecret = false))

        val floatState = mem2.loadFloatingState()
        assertEquals("https://m.youtube.com", floatState.lastUrl)
        assertEquals(48, floatState.bubbleX)
        assertEquals(320, floatState.bubbleY)
    }
}
