package com.mihwar.browser

import android.webkit.WebSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityGuardTest {

    @Test
    fun cleartextPolicyBlocksHttpInProductionAndAllowsHttps() {
        assertTrue(SecurityGuard.isCleartextAllowed("https://example.com", isDebugBuild = false))
        assertFalse(SecurityGuard.isCleartextAllowed("http://example.com", isDebugBuild = false))
        assertFalse(SecurityGuard.isCleartextAllowed("http://localhost:3000", isDebugBuild = false))
        assertFalse(SecurityGuard.isCleartextAllowed("http://10.0.2.2:8080", isDebugBuild = false))
    }

    @Test
    fun cleartextPolicyAllowsOnlyLocalhostAndEmulatorInDebug() {
        assertTrue(SecurityGuard.isCleartextAllowed("http://localhost:3000", isDebugBuild = true))
        assertTrue(SecurityGuard.isCleartextAllowed("http://127.0.0.1:8000", isDebugBuild = true))
        assertTrue(SecurityGuard.isCleartextAllowed("http://10.0.2.2:8080/api", isDebugBuild = true))
        assertFalse(SecurityGuard.isCleartextAllowed("http://example.com", isDebugBuild = true))
    }

    @Test
    fun mixedContentIsNeverAllowedByDefaultAndRespectsExplicitSiteException() {
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, SecurityGuard.resolveMixedContentMode(false))
        assertEquals(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE, SecurityGuard.resolveMixedContentMode(true))
    }

    @Test
    fun thirdPartyCookiesAreDisabledByDefaultAndAlwaysOffInSecretMode() {
        assertFalse(SecurityGuard.resolveThirdPartyCookies(allowThirdPartyForSite = false, isSecretTab = false))
        assertTrue(SecurityGuard.resolveThirdPartyCookies(allowThirdPartyForSite = true, isSecretTab = false))
        assertFalse(SecurityGuard.resolveThirdPartyCookies(allowThirdPartyForSite = true, isSecretTab = true))
    }

    @Test
    fun secretTabNeverRecordsHistory() {
        assertFalse(SecurityGuard.shouldRecordHistory(isSecretTab = true, url = "https://example.com"))
        assertTrue(SecurityGuard.shouldRecordHistory(isSecretTab = false, url = "https://example.com"))
    }

    @Test
    fun jsBridgeRejectsMismatchedAndNonHttpOrigins() {
        assertTrue(SecurityGuard.isOriginMatching("https://example.com", "https://example.com/article?id=1"))
        assertFalse(SecurityGuard.isOriginMatching("https://evil.com", "https://example.com/article"))
        assertFalse(SecurityGuard.isOriginMatching("http://example.com", "https://example.com/article"))
        assertFalse(SecurityGuard.isOriginMatching("file:///etc/passwd", "https://example.com"))
        assertFalse(SecurityGuard.isOriginMatching("javascript:alert(1)", "https://example.com"))
    }

    @Test
    fun blobValidationRejectsOversizedDangerousAndMismatchedPayloads() {
        val good = SecurityGuard.validateBlobDownload(
            callerOrigin = "https://docs.example.com",
            tabCurrentUrl = "https://docs.example.com/export",
            dataUrl = "data:application/pdf;base64,JVBERi0xLjQK",
            mimeType = "application/pdf",
            fileName = "../../report.pdf"
        )
        assertTrue(good.allowed)
        assertEquals("report.pdf", good.sanitizedFileName)

        val badExt = SecurityGuard.validateBlobDownload(
            callerOrigin = "https://docs.example.com",
            tabCurrentUrl = "https://docs.example.com/export",
            dataUrl = "data:application/octet-stream;base64,AAAA",
            mimeType = "application/octet-stream",
            fileName = "payload.apk"
        )
        assertFalse(badExt.allowed)
        assertEquals("blocked_extension", badExt.rejectReason)

        val badOrigin = SecurityGuard.validateBlobDownload(
            callerOrigin = "https://attacker.test",
            tabCurrentUrl = "https://docs.example.com/export",
            dataUrl = "data:text/plain;base64,SGVsbG8=",
            mimeType = "text/plain",
            fileName = "note.txt"
        )
        assertFalse(badOrigin.allowed)
        assertEquals("origin_mismatch", badOrigin.rejectReason)
    }
}
