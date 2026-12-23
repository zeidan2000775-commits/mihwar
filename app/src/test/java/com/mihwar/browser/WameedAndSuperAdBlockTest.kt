package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WameedAndSuperAdBlockTest {

    @Test
    fun youtubeAdEndpoints_blockedWhileRealVideoPlaybackAllowed() {
        AdBlockEngine.enabled = true
        AdBlockEngine.whitelist.clear()

        assertTrue(AdBlockEngine.shouldBlockRequest("https://www.youtube.com/api/stats/ads?foo=1", "m.youtube.com", false))
        assertTrue(AdBlockEngine.shouldBlockRequest("https://www.youtube.com/pagead/interaction/", "m.youtube.com", false))
        assertTrue(AdBlockEngine.shouldBlockRequest("https://www.youtube.com/get_midroll_info", "m.youtube.com", false))
        assertTrue(AdBlockEngine.shouldBlockRequest("https://www.youtube.com/ptracking?video_id=abc", "m.youtube.com", false))
        assertTrue(AdBlockEngine.shouldBlockRequest("https://rr1---sn.googlevideo.com/videoplayback?id=1&oad=5200", "m.youtube.com", false))
        assertTrue(AdBlockEngine.shouldBlockRequest("https://imasdk.googleapis.com/js/sdkloader/ima3.js", "m.youtube.com", false))

        // Real video stream MUST NOT be blocked
        assertFalse(AdBlockEngine.shouldBlockRequest("https://rr1---sn.googlevideo.com/videoplayback?id=12345&itag=22", "m.youtube.com", false))
        // Main frame navigation MUST NEVER be blocked
        assertFalse(AdBlockEngine.shouldBlockRequest("https://m.youtube.com/watch?v=dQw4w9WgXcQ", "m.youtube.com", true))
    }

    @Test
    fun trackingParamStripper_removesTrackersAndKeepsEssentialVideoParams() {
        val yt = "https://www.youtube.com/watch?v=abc123&t=42s&si=TRACK999&utm_source=share"
        assertEquals("https://www.youtube.com/watch?v=abc123&t=42s", UrlResolver.stripTrackingParams(yt))

        val article = "https://example.com/post?fbclid=IwAR123&gclid=999&utm_campaign=promo#sec2"
        assertEquals("https://example.com/post#sec2", UrlResolver.stripTrackingParams(article))
    }

    @Test
    fun backgroundPlayAndLoopJs_containsVisibilitySpoofAndLoopLogic() {
        assertTrue(VideoAssistantJs.enableBackgroundVisibilityJs.contains("visibilitychange"))
        assertTrue(VideoAssistantJs.enableBackgroundVisibilityJs.contains("webkitVisibilityState"))
        assertTrue(VideoAssistantJs.toggleLoopJs.contains("m.loop"))
        assertTrue(AdBlockEngine.cosmeticAndSkipJs.contains("ytd-enforcement-message-view-model"))
    }
}
