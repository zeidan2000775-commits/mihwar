package com.mihwar.browser

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

object AdBlockEngine {
    @Volatile var enabled = true
    @Volatile var strictPopupShield = true
    @Volatile var blockCookieBanners = true
    val blockedAds = AtomicInteger(0)
    val blockedTrackers = AtomicInteger(0)
    val whitelist = ConcurrentHashMap.newKeySet<String>()

    private val adHosts = hashSetOf(
        // Google / YouTube Ad Infrastructure
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "pagead2.googlesyndication.com", "tpc.googlesyndication.com",
        "imasdk.googleapis.com", "fundingchoicesmessages.google.com", "googleads.g.doubleclick.net",
        "pubads.g.doubleclick.net", "securepubads.g.doubleclick.net", "static.doubleclick.net",
        "ads.youtube.com", "s0.2mdn.net", "2mdn.net",
        // Major Programmatic & Native Ad Networks
        "adnxs.com", "adsrvr.org", "taboola.com", "outbrain.com", "criteo.com", "criteo.net",
        "pubmatic.com", "rubiconproject.com", "openx.net", "casalemedia.com", "amazon-adsystem.com",
        "adroll.com", "rlcdn.com", "lijit.com", "sovrn.com", "gumgum.com", "kargo.com",
        "contextweb.com", "mathtag.com", "turn.com", "bluekai.com", "krxd.net", "exelator.com",
        "mgid.com", "revcontent.com", "zedo.com", "adcolony.com", "applovin.com", "unityads.unity3d.com",
        "vungle.com", "inmobi.com", "mopub.com", "bidswitch.net", "smartadserver.com", "yieldmo.com",
        "sharethrough.com", "triplelift.com", "indexww.com", "33across.com", "spotxchange.com",
        "adform.net", "advertising.com", "media.net", "undertone.com", "teads.tv", "tapjoy.com",
        "chartboost.com", "ironsrc.com", "supersonicads.com", "fyber.com", "smaato.net", "flurry.com",
        // Popunder / Aggressive Mobile Redirect Networks
        "popads.net", "popcash.net", "propellerads.com", "exoclick.com", "juicyads.com",
        "adsterra.com", "highcpmgate.com", "hilltopads.net", "clickadu.com", "monetag.com",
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
        "bat.bing.com", "clarity.ms", "hotjar.com", "static.hotjar.com", "fullstory.com",
        "mixpanel.com", "segment.io", "segment.com", "amplitude.com", "heapanalytics.com",
        "scorecardresearch.com", "quantserve.com", "newrelic.com", "nr-data.net",
        "sentry.io", "bugsnag.com", "branch.io", "appsflyer.com", "adjust.com", "kochava.com",
        "mc.yandex.ru", "tiktokv.com", "analytics.tiktok.com", "ads-twitter.com",
        "static.ads-twitter.com", "sc-static.net", "tr.snapchat.com", "omtrdc.net",
        "chartbeat.com", "chartbeat.net", "parsely.com", "mouseflow.com", "crazyegg.com",
        "optimizely.com", "demdex.net", "everesttech.net", "agkn.com", "tapad.com"
    )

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
        blockCookieBanners = store.loadBool("shield_cookie_banners", true)
        whitelist.clear()
        whitelist.addAll(store.loadStringSet("shield_whitelist"))
    }

    fun persistConfig(store: MihwarMemoryStore) {
        store.saveBool("shield_enabled", enabled)
        store.saveBool("shield_strict_popup", strictPopupShield)
        store.saveBool("shield_cookie_banners", blockCookieBanners)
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
     * Checks YouTube-specific ad/tracking subresource endpoints without ever breaking real video playback.
     */
    fun isYouTubeAdEndpoint(requestUrl: String, host: String): Boolean {
        val lower = requestUrl.lowercase()
        if (host.endsWith("youtube.com") || host.endsWith("youtu.be")) {
            if (lower.contains("/api/stats/ads") ||
                lower.contains("/pagead/") ||
                lower.contains("/ptracking") ||
                lower.contains("/get_midroll_") ||
                lower.contains("/pcs/activeview") ||
                lower.contains("/youtubei/v1/log_event")
            ) return true
        }
        if (host.endsWith("googlevideo.com")) {
            if (lower.contains("&oad=") || lower.contains("?oad=") || lower.contains("adformat=")) {
                return true
            }
        }
        return false
    }

    fun shouldBlockRequest(requestUrl: String, pageHost: String, isMainFrame: Boolean): Boolean {
        if (!enabled) return false
        if (isMainFrame) return false
        if (isWhitelisted(pageHost)) return false

        val host = UrlResolver.extractHost(requestUrl)
        if (host.isEmpty()) return false

        if (isYouTubeAdEndpoint(requestUrl, host)) {
            blockedAds.incrementAndGet()
            return true
        }
        if (matchesSet(host, adHosts) || requestUrl.contains("/pagead/") || requestUrl.contains("/ads/js/")) {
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

    // Supercharged YouTube + Global Web Cosmetic & Auto-Skip Shield
    val cosmeticAndSkipJs = """
        (function(){
          if(window.__mihwarAdShieldV10) return;
          window.__mihwarAdShieldV10 = true;
          var blockedOpenHosts = ['inkvn.com','buzzonclick.com','thlaovn.pro','blcoa.com','toggle-vpn.org','3oln.pages.dev','popads.net','popcash.net','propellerads.com','adsterra.com','monetag.com','clickadu.com'];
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
          s.textContent = [
            '.ytp-ad-module,.ytp-ad-overlay-container,.ytp-ad-player-overlay,.ytp-ad-image-overlay',
            'ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer,ytd-banner-promo-renderer,ytd-promoted-sparkles-web-renderer',
            'ytm-promoted-sparkles-web-renderer,ytm-promoted-video-renderer,ad-slot-renderer,yt-mealbar-promo-renderer',
            'ytd-enforcement-message-view-model,ytd-player-legacy-desktop-watch-ads-renderer,.ytp-suggested-action',
            '[id*="google_ads"],ins.adsbygoogle,[data-ad-slot],[data-ad-client]',
            '.ad-banner,.popup-ad,.floating-ad,.sticky-ad,.sponsored-post,.taboola,.outbrain,.mgid'
          ].join(',') + '{display:none!important;visibility:hidden!important;height:0!important;min-height:0!important;}';
          (document.head||document.documentElement).appendChild(s);

          function neutralizeYouTubeAds(){
            try {
              var skipBtns = document.querySelectorAll('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button,.ytp-ad-skip-button-slot button');
              skipBtns.forEach(function(b){ if(b && b.click) b.click(); });
              var adActive = document.querySelector('.ad-showing,.ad-interrupting');
              var v = document.querySelector('video');
              if(v && adActive){
                v.muted = true;
                if(isFinite(v.duration) && v.duration > 0){
                  v.currentTime = v.duration;
                }
              }
              var enforcement = document.querySelector('ytd-enforcement-message-view-model');
              if(enforcement){
                var dlg = enforcement.closest('tp-yt-paper-dialog');
                if(dlg) dlg.remove(); else enforcement.remove();
                if(v && v.paused) v.play().catch(function(){});
              }
            } catch(e){}
          }
          neutralizeYouTubeAds();
          setInterval(neutralizeYouTubeAds, 450);
        })();
    """.trimIndent()

    // Feature 2: Auto Cookie-Consent & Annoyance Modal Blocker + Scroll-Lock Restorer
    val cookieBannerBlockerJs = """
        (function(){
          if(window.__mihwarCookieShield) return;
          window.__mihwarCookieShield = true;
          var s = document.createElement('style');
          s.textContent = [
            '#onetrust-consent-sdk,#onetrust-banner-sdk,.onetrust-pc-dark-filter',
            '#CybotCookiebotDialog,#CybotCookiebotDialogBodyUnderlay',
            '.qc-cmp2-container,.fc-consent-root,.cc-window,.cookie-banner,.cookie-consent,.cookie-notice',
            '[id*="cookie-banner"],[id*="cookie-consent"],[class*="cookie-banner"],[class*="cookie-modal"]',
            '.smartbanner,.app-download-banner,.open-in-app-banner'
          ].join(',') + '{display:none!important;visibility:hidden!important;pointer-events:none!important;}';
          (document.head||document.documentElement).appendChild(s);
          try {
            if(document.body && getComputedStyle(document.body).overflow === 'hidden'){
              document.body.style.overflow = 'auto';
            }
            if(document.documentElement && getComputedStyle(document.documentElement).overflow === 'hidden'){
              document.documentElement.style.overflow = 'auto';
            }
          } catch(e){}
        })();
    """.trimIndent()

}
