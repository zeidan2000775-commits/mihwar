package com.mihwar.browser

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

object AdBlockEngine {
    var enabled: Boolean = true
    var antiTracking: Boolean = true
    var blockedAds: Int = 0
    var blockedTrackers: Int = 0
    val whitelist: MutableSet<String> = mutableSetOf()

    private val blockedHosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "pagead2.googlesyndication.com", "google-analytics.com",
        "googletagmanager.com", "facebook.net", "connect.facebook.net",
        "taboola.com", "outbrain.com", "popads.net", "popcash.net", "propellerads.com",
        "adsterra.com", "exoclick.com", "juicyads.com", "mgid.com", "revcontent.com",
        "adnxs.com", "criteo.com", "rubiconproject.com", "pubmatic.com", "openx.net",
        "scorecardresearch.com", "quantserve.com", "hotjar.com", "mixpanel.com",
        "ads.youtube.com", "s.youtube.com", "ad.doubleclick.net", "static.ads-twitter.com",
        "analytics.tiktok.com", "mon.tiktokv.com", "mc.yandex.ru", "onclickalgo.com",
        "pushance.com", "profitabledisplaynetwork.com", "highcpmgate.com"
    )

    private val blockedKeywords = listOf(
        "/pagead/", "/adserver/", "popunder", "doubleclick", "googlesyndication",
        "/ads/video", "ad_break", "preroll", "vast.xml", "adframe"
    )

    fun isWhitelisted(pageUrl: String?): Boolean {
        val host = runCatching { Uri.parse(pageUrl ?: "").host?.lowercase() }.getOrNull() ?: return false
        return whitelist.any { host == it || host.endsWith(".$it") }
    }

    fun shouldBlock(requestUrl: String, pageUrl: String?): Boolean {
        if (!enabled) return false
        if (isWhitelisted(pageUrl)) return false
        val lower = requestUrl.lowercase()
        val host = runCatching { Uri.parse(lower).host }.getOrNull() ?: return false
        if (blockedHosts.any { host == it || host.endsWith(".$it") }) {
            if (host.contains("analytics") || host.contains("hotjar") || host.contains("mixpanel")) blockedTrackers++
            else blockedAds++
            return true
        }
        if (blockedKeywords.any { lower.contains(it) }) {
            blockedAds++
            return true
        }
        return false
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    val cosmeticAndSkipJs: String = """
        (function(){
          if(window.__mihwarAdGuard) return;
          window.__mihwarAdGuard = true;
          const style = document.createElement('style');
          style.textContent = `
            .ad-showing .video-ads, .ytp-ad-module, ytm-promoted-sparkles-web-renderer,
            ytm-companion-ad-renderer, [id*="google_ads"], [class*="ad-banner"],
            [class*="popup-overlay"], .adsbygoogle, iframe[src*="ads"] {
              display: none !important; visibility: hidden !important;
            }
          `;
          document.head && document.head.appendChild(style);
          setInterval(() => {
            const skip = document.querySelector('.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button');
            if(skip) skip.click();
            const v = document.querySelector('.ad-showing video');
            if(v && isFinite(v.duration) && v.duration > 0) { v.currentTime = v.duration; v.muted = true; }
          }, 600);
        })();
    """.trimIndent()
}
