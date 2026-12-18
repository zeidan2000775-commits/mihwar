package com.mihwar.browser

import android.webkit.WebSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewFactoryPolicyTest {

    @Test
    fun defaultSecurityPolicyHardensNormalAndSecretWebViews() {
        val normal = WebViewFactory.buildDefaultSecurityPolicy(isSecret = false)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, normal.mixedContentMode)
        assertFalse(normal.allowFileAccess)
        assertFalse(normal.javaScriptCanOpenWindowsAutomatically)
        assertFalse(normal.thirdPartyCookiesDefault)
        assertTrue(normal.databaseEnabled)
        assertEquals(WebSettings.LOAD_DEFAULT, normal.cacheMode)

        val secret = WebViewFactory.buildDefaultSecurityPolicy(isSecret = true)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, secret.mixedContentMode)
        assertFalse(secret.databaseEnabled)
        assertFalse(secret.thirdPartyCookiesDefault)
        assertEquals(WebSettings.LOAD_NO_CACHE, secret.cacheMode)
    }

    @Test
    fun computeSitePolicyRespectsPerSiteOverridesAndClampsZoom() {
        val sitePrefs = SiteDisplayPrefs(
            desktopMode = true,
            darkWeb = true,
            textZoom = 250, // exceeds max 200
            allowMixedContent = true,
            allowThirdPartyCookies = true
        )
        val policy = WebViewFactory.computeSitePolicy(
            sitePrefs = sitePrefs,
            globalDesktopMode = false,
            globalDarkWeb = false,
            globalTextZoom = 100,
            isSecret = false
        )
        assertEquals(WebViewFactory.DESKTOP_UA, policy.userAgent)
        assertTrue(policy.useDarkWeb)
        assertEquals(200, policy.textZoom)
        assertEquals(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE, policy.mixedContentMode)
        assertTrue(policy.allowThirdPartyCookies)
    }

    @Test
    fun computeSitePolicyForcesStrictIsolationInSecretMode() {
        val permissiveSitePrefs = SiteDisplayPrefs(
            allowMixedContent = true,
            allowThirdPartyCookies = true
        )
        val secretPolicy = WebViewFactory.computeSitePolicy(
            sitePrefs = permissiveSitePrefs,
            globalDesktopMode = false,
            globalDarkWeb = false,
            globalTextZoom = 100,
            isSecret = true
        )
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, secretPolicy.mixedContentMode)
        assertFalse(secretPolicy.allowThirdPartyCookies)
    }

    @Test
    fun intentFallbackUrlExtractionWorksSafely() {
        val intentUrl = "intent://example.com/#Intent;scheme=https;S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fpage;end"
        assertEquals("https://example.com/page", BrowserController.extractIntentFallbackUrl(intentUrl))
        val queryIntentUrl = "intent://example.com/#Intent;scheme=https;S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fsearch%3Fq%3Done%2Btwo;end"
        assertEquals("https://example.com/search?q=one+two", BrowserController.extractIntentFallbackUrl(queryIntentUrl))
        assertEquals(null, BrowserController.extractIntentFallbackUrl("intent://no-fallback#Intent;end"))
    }
}
