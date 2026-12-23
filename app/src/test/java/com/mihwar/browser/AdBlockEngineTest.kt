package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AdBlockEngineTest {

    @Before
    fun setup() {
        AdBlockEngine.enabled = true
        AdBlockEngine.strictPopupShield = true
        AdBlockEngine.whitelist.clear()
        AdBlockEngine.blockedAds.set(0)
        AdBlockEngine.blockedTrackers.set(0)
    }

    @Test
    fun mainFrameDirectVisitToTrackerVendorIsNeverBlocked() {
        assertFalse(AdBlockEngine.shouldBlockRequest("https://segment.com/docs", "segment.com", isMainFrame = true))
        assertFalse(AdBlockEngine.shouldBlockRequest("https://sentry.io/welcome/", "sentry.io", isMainFrame = true))
        assertFalse(AdBlockEngine.shouldBlockRequest("https://hotjar.com/", "hotjar.com", isMainFrame = true))
    }

    @Test
    fun thirdPartyTrackerAndAdSubresourcesAreBlocked() {
        assertTrue(AdBlockEngine.shouldBlockRequest("https://cdn.segment.com/analytics.js", "example.com", isMainFrame = false))
        assertTrue(AdBlockEngine.shouldBlockRequest("https://googleads.g.doubleclick.net/pagead/ads", "example.com", isMainFrame = false))
    }

    @Test
    fun whitelistAppliesToSubresourcesAndRedirects() {
        AdBlockEngine.whitelist.add("example.com")
        assertFalse(AdBlockEngine.shouldBlockRequest("https://doubleclick.net/ad.js", "example.com", isMainFrame = false))
        assertFalse(AdBlockEngine.isSuspiciousRedirect("https://inkvn.com/go", "example.com"))
    }

    @Test
    fun legitimateAffiliateOrOnclickOrPopularLinksAreNotBlocked() {
        assertFalse(AdBlockEngine.isSuspiciousRedirect("https://shop.example.com/affiliate-program", "news.example.com"))
        assertFalse(AdBlockEngine.isSuspiciousRedirect("https://docs.example.com/onclick-events", "docs.example.com"))
        assertFalse(AdBlockEngine.isSuspiciousRedirect("https://example.com/popular-articles", "example.com"))
        assertTrue(AdBlockEngine.isSuspiciousRedirect("https://inkvn.com/r/123", "laroza-tv.cyou"))
    }

    @Test
    fun measuredDomainCountIsExact() {
        assertEquals(160, AdBlockEngine.totalDomainCount())
    }
}
