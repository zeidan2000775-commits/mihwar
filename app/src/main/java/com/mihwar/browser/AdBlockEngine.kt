package com.mihwar.browser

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
        "inkvn.com", "thlaovn.pro", "buzzonclick.com", "blcoa.com", "toggle-vpn.org",
        "3oln.pages.dev", "alwingulla.com", "dolohen.com", "upgulpinon.com", "ptapjmp.com",
        "wpadmngr.com", "acscdn.com", "bet365.com", "1xbet.com", "melbet.com",
        "profitabledisplaynetwork.com", "highperformanceformat.com", "effectivegatecpm.com",
        "topcreativeformat.com", "adskeeper.com", "adtelligent.com", "richpush.co", "evadav.com",
        "galaksion.com", "trafficstars.com", "trafficjunky.net", "plugrush.com", "ero-advertising.com"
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

    // Confirmed popunder/forced-redirect hosts blocked even on navigation hops
    private val popunderHosts = hashSetOf(
        "inkvn.com", "thlaovn.pro", "buzzonclick.com", "blcoa.com", "toggle-vpn.org",
        "3oln.pages.dev", "popads.net", "popcash.net", "propellerads.com", "adsterra.com",
        "highcpmgate.com", "hilltopads.net", "clickadu.com", "monetag.com", "onclickalgo.com",
        "onclickmax.com", "alwingulla.com", "dolohen.com", "upgulpinon.com", "ptapjmp.com",
        "wpadmngr.com", "profitabledisplaynetwork.com", "effectivegatecpm.com",
        "highperformanceformat.com", "topcreativeformat.com", "popunder.net"
    )

    fun totalDomainCount(): Int = adHosts.size + trackerHosts.size

    fun isWhitelisted(pageHost: String): Boolean {
        val h = pageHost.lowercase().trim()
        return h.isNotEmpty() && whitelist.contains(h)
    }

    fun loadPersisted(store: MihwarMemoryStore) {
        blockedAds.set(store.loadInt("stat_ads", 0))
        blockedTrackers.set(store.loadInt("stat_trackers", 0))
        enabled = store.loadBool("shield_enabled", true)
        strictPopupShield = store.loadBool("shield_strict_popup", true)
        whitelist.clear()
        whitelist.addAll(store.loadStringSet("shield_whitelist"))
    }

    fun persistConfig(store: MihwarMemoryStore) {
        store.saveBool("shield_enabled", enabled)
        store.saveBool("shield_strict_popup", strictPopupShield)
        store.saveStringSet("shield_whitelist", whitelist)
    }

    fun persistStats(store: MihwarMemoryStore) {
        store.saveInt("stat_ads", blockedAds.get())
        store.saveInt("stat_trackers", blockedTrackers.get())
    }

    fun resetStats(store: MihwarMemoryStore) {
        blockedAds.set(0)
        blockedTrackers.set(0)
        persistStats(store)
    }

    /**
     * F05: Checks forced ad/popunder redirects during navigation.
     * Respects per-site whitelist and avoids broad false-positive substrings.
     */
    fun isSuspiciousRedirect(targetUrl: String, pageHost: String): Boolean {
        if (!enabled || !strictPopupShield) return false
        if (isWhitelisted(pageHost)) return false

        val targetHost = UrlResolver.extractHost(targetUrl)
        if (targetHost.isEmpty()) return false
        if (matchesSet(targetHost, popunderHosts)) {
            blockedAds.incrementAndGet()
            return true
        }
        val pathLower = targetUrl.lowercase()
        if (pathLower.contains("/jump/next.php") || pathLower.contains("/afu.php")) {
            blockedAds.incrementAndGet()
            return true
        }
        return false
    }

    /**
     * F05: Strict host-based blocking for subresources only.
     * NEVER blocks main-frame navigations so visiting segment.com/hotjar.com/sentry.io directly works.
     */
    fun shouldBlockRequest(requestUrl: String, pageHost: String, isMainFrame: Boolean): Boolean {
        if (!enabled) return false
        if (isMainFrame) return false
        if (isWhitelisted(pageHost)) return false

        val host = UrlResolver.extractHost(requestUrl)
        if (host.isEmpty()) return false

        if (matchesSet(host, adHosts) || requestUrl.contains("/pagead/")) {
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

    // F05: Removed false-positive 'pop' and 'vpn' substring blocks from window.open
    val cosmeticAndSkipJs = """
        (function(){
          if(window.__mihwarAdShield) return;
          window.__mihwarAdShield = true;
          var blockedOpenHosts = ['inkvn.com','buzzonclick.com','thlaovn.pro','blcoa.com','toggle-vpn.org','3oln.pages.dev','popads.net','popcash.net','propellerads.com','adsterra.com'];
          var origOpen = window.open;
          window.open = function(u){
            if(!u) return null;
            try {
              var parsed = new URL(String(u), window.location.href);
              var h = (parsed.hostname || '').toLowerCase();
              for (var i = 0; i < blockedOpenHosts.length; i++) {
                var b = blockedOpenHosts[i];
                if (h === b || h.endsWith('.' + b)) return null;
              }
            } catch(e){}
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
