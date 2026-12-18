package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class TabSessionIndexTest {

    @Test
    fun savedActiveIndexExcludesSecretTabs() {
        val tabs = listOf(
            MihwarTab(1L, "Secret", "https://secret.test", isSecret = true),
            MihwarTab(2L, "Google", "https://google.com", isSecret = false),
            MihwarTab(3L, "YouTube", "https://youtube.com", isSecret = false)
        )
        // Active tab is index 2 (YouTube), which is index 1 in the filtered non-secret list
        assertEquals(1, TabSessionMapper.computeSavedActiveIndex(tabs, activeIndex = 2))
        // Active tab is secret (index 0) -> falls back to last normal tab (index 1)
        assertEquals(1, TabSessionMapper.computeSavedActiveIndex(tabs, activeIndex = 0))
    }

    @Test
    fun closingBackgroundTabPreservesActiveTabIndex() {
        // Active tab at 2, close background tab at 0 -> active shifts to 1
        assertEquals(1, TabSessionMapper.computeIndexAfterClose(currentActiveIndex = 2, closedIndex = 0, newSize = 2))
        // Active tab at 1, close background tab at 2 -> active stays 1
        assertEquals(1, TabSessionMapper.computeIndexAfterClose(currentActiveIndex = 1, closedIndex = 2, newSize = 2))
    }
}
