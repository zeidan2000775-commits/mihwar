package com.mihwar.browser

import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSummarizerTest {

    @Test
    fun extractsScoredKeyPointsFromLongArticle() {
        val article = """
            Android browsers require strong tab isolation and memory management for long sessions.
            Unrelated filler sentence about weather today being warm and sunny outside.
            Memory management prevents crashes when users keep thirty tabs open across restarts.
            Another short note without much overlap with core browser topics here.
            Strong tab isolation ensures secret mode cookies never leak into normal browsing sessions.
            Privacy controls also include per-site camera permissions and TLS certificate warnings.
        """.trimIndent()
        val summary = LocalSummarizer.extractKeyPoints(article, maxSentences = 3)
        assertTrue(summary.contains("isolation"))
        assertTrue(summary.contains("• "))
    }
}
