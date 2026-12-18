package com.mihwar.browser

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

object AdBlockEngine {
    @Volatile var enabled = true
    @Volatile var strictPopupShield = true
    val blockedAds = AtomicInteger(0)
    val blockedTrackers = AtomicInteger(0)
    val whitelist = ConcurrentHashMap.newKeySet<String>()

    // Includes Arabic streaming/drama/anime popunder networks seen in real usage (laroza, etc.)
    private val adHosts = hashSetOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "pagead2.googlesyndication.com", "tpc.googlesyndication.com",
        "adnxs.com", "adsrvr.org", "taboola.com", "outbrain.com", "criteo.com", "criteo.net",
        "pubmatic.com", "rubiconproject.com", "openx.net", "casalemedia.com", "amazon-adsystem.com",
        "popads.net", "popcash.net", "propellerads.com", "exoclick.com", "juicyads.com",
        "adsterra.com", "highcpmgate.com", "hilltopads.net", "clickadu.com", "monetag.com",
        "mgid.com", "revcontent.com", "zedo.com", "adcolony.com", "applovin.com", "unityads.unity3d.com",
        "vungle.com", "inmobi.com", "mopub.com", "bidswitch.net", "smartadserver.com", "yieldmo.com",
        "sharethrough.com", "triplelift.com", "indexww.com", "33across.com", "spotxchange.com",
        "adform.net", "advertising.com", "media.net", "undertone.com", "teads.tv", "tapjoy.com",
        "a-ads.com", "adcash.com", "admaven.com", "popunder.net", "pushame.com", "notifpush.com",
        "onclickalgo.com", "onclickmax.com", "realsrv.com", "syndication.realsrv.com", "tsyndicate.com",
        // Real Arabic streaming popunder & redirect trap domains
        "inkvn.com", "thlaovn.pro", "buzzonclick.com", "blcoa.com", "toggle-vpn.org",
        "3oln.pages.dev", "alwingulla.com", "dolohen.com", "upgulpinon.com", "ptapjmp.com",
        "wpadmngr.com", "acscdn.com", "bet365.com", "1xbet.com", "melbet.com"
    )

    private val trackerHosts = hashSetOf(
        "google-analytics.com", "analytics.google.com", "googletagmanager.com",
        "connect.facebook.net", "pixel.facebook.com", "graph.facebook.com",
        "bat.bing.com", "clarity.ms", "hotjar.com", "static.hotjar.com",
        "mixpanel.com", "segment.io", "segment.com", "amplitude.com",
        "scorecardresearch.com", "quantserve.com", "newrelic.com", "nr-data.net",
        "sentry.io", "bugsnag.com", "branch.io", "appsflyer.com", "adjust.com",
        "mc.yandex.ru", "tiktokv.com", "analytics.tiktok.com", "ads-twitter.com",
        "static.ads-twitter.com", "sc-static.net", "tr.snapchat.com", "omtrdc.net"
    )

    fun loadPersistedStats(store: MihwarMemoryStore) {
        blockedAds.set(store.loadInt("stat_ads", 0))
        blockedTrackers.set(store.loadInt("stat_trackers", 0))
    }

    fun persistStats(store: MihwarMemoryStore) {
        store.saveInt("stat_ads", blockedAds.get())
        store.saveInt("stat_trackers", blockedTrackers.get())
    }

    fun isSuspiciousRedirect(targetUrl: String, currentPageUrl: String): Boolean {
        if (!enabled || !strictPopupShield) return false
        val low = targetUrl.lowercase()
        if (low.contains("/jump/next.php") || low.contains("popunder") || low.contains("clickid=") ||
            low.contains("zoneid=") || low.contains("affiliate") || low.contains("vpn-offer")) {
            blockedAds.incrementAndGet()
            return true
        }
        return shouldBlock(targetUrl, currentPageUrl)
    }

    fun shouldBlock(requestUrl: String, pageUrl: String): Boolean {
        if (!enabled) return false
        val pageHost = runCatching { Uri.parse(pageUrl).host?.lowercase() }.getOrNull().orEmpty()
        if (pageHost.isNotEmpty() && whitelist.contains(pageHost)) return false

        val host = runCatching { Uri.parse(requestUrl).host?.lowercase() }.getOrNull() ?: return false

        if (matchesSet(host, adHosts) || requestUrl.contains("/pagead/") || requestUrl.contains("doubleclick")) {
            blockedAds.incrementAndGet()
            return true
        }
        if (matchesSet(host, trackerHosts)) {
            blockedTrackers.incrementAndGet()
            return true
        }
        return false
    }

    private fun matchesSet(host: String, set: HashSet<String>): Boolean {
        if (set.contains(host)) return true
        var idx = host.indexOf('.')
        while (idx != -1 && idx + 1 < host.length) {
            val sub = host.substring(idx + 1)
            if (set.contains(sub)) return true
            idx = host.indexOf('.', idx + 1)
        }
        return false
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    val cosmeticAndSkipJs = """
        (function(){
          if(window.__mihwarAdShield) return;
          window.__mihwarAdShield = true;
          // Neutralize sneaky window.open popunder traps on streaming sites
          var origOpen = window.open;
          window.open = function(u){
            if(!u) return null;
            var s = String(u).toLowerCase();
            if(s.indexOf('inkvn')>-1 || s.indexOf('buzzonclick')>-1 || s.indexOf('thlaovn')>-1 || s.indexOf('blcoa')>-1 || s.indexOf('pop')>-1){
              return null;
            }
            return origOpen.apply(window, arguments);
          };
          var s = document.createElement('style');
          s.textContent = '.ytp-ad-module,.ytp-ad-overlay-container,ytd-ad-slot-renderer,ytm-promoted-sparkles-web-renderer,[id*="google_ads"],ins.adsbygoogle,.ad-banner,.popup-ad,.floating-ad{display:none!important}';
          (document.head||document.documentElement).appendChild(s);
          setInterval(function(){
            var skip = document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');
            if(skip) skip.click();
            var v = document.querySelector('video');
            if(v && document.querySelector('.ad-showing') && isFinite(v.duration) && v.duration > 0){
              v.currentTime = v.duration;
            }
          }, 800);
        })();
    """.trimIndent()
}
