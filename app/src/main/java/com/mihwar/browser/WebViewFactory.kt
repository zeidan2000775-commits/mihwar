package com.mihwar.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Pure-Kotlin security configuration policy for newly created WebViews.
 */
data class WebViewSecurityPolicy(
    val javaScriptEnabled: Boolean = true,
    val domStorageEnabled: Boolean = true,
    val databaseEnabled: Boolean,
    val allowFileAccess: Boolean = false,
    val javaScriptCanOpenWindowsAutomatically: Boolean = false,
    val mixedContentMode: Int = WebSettings.MIXED_CONTENT_NEVER_ALLOW,
    val cacheMode: Int,
    val safeBrowsingEnabled: Boolean = true,
    val thirdPartyCookiesDefault: Boolean = false,
    val mediaPlaybackRequiresUserGesture: Boolean = true,
    val liteDataSaver: Boolean = false
)

/**
 * Pure-Kotlin resolved per-site policy combining global defaults + per-site overrides + Secret Mode isolation.
 */
data class WebViewSitePolicy(
    val userAgent: String,
    val useDarkWeb: Boolean,
    val textZoom: Int,
    val mixedContentMode: Int,
    val allowThirdPartyCookies: Boolean,
    val mediaPlaybackRequiresUserGesture: Boolean = true,
    val liteDataSaver: Boolean = false
)

/**
 * Controller 2: Single source of truth for creating, hardening, styling,
 * and safely destroying WebView instances + Secret Profile cleanup.
 */
object WebViewFactory {
    const val SECRET_PROFILE_NAME = "mihwar_secret_profile"
    const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 15; SM-S928B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    const val DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    fun buildDefaultSecurityPolicy(isSecret: Boolean): WebViewSecurityPolicy {
        return WebViewSecurityPolicy(
            databaseEnabled = !isSecret,
            allowFileAccess = false,
            javaScriptCanOpenWindowsAutomatically = false,
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW, // Security: strict no mixed content by default
            cacheMode = if (isSecret) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT,
            safeBrowsingEnabled = true,
            thirdPartyCookiesDefault = false, // Security: 3P cookies OFF by default
            mediaPlaybackRequiresUserGesture = true // UX/Security: no unexpected autoplay by default
        )
    }

    fun computeSitePolicy(
        sitePrefs: SiteDisplayPrefs,
        globalDesktopMode: Boolean,
        globalDarkWeb: Boolean,
        globalTextZoom: Int,
        isSecret: Boolean,
        allowAutoplayMedia: Boolean = false,
        liteDataSaver: Boolean = false
    ): WebViewSitePolicy {
        val useDesktop = sitePrefs.desktopMode ?: globalDesktopMode
        val useDark = sitePrefs.darkWeb ?: globalDarkWeb
        val zoom = (sitePrefs.textZoom ?: globalTextZoom).coerceIn(75, 200)
        // Security: Secret Mode ALWAYS forbids mixed content and third-party cookies
        val mixedMode = if (isSecret) {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        } else {
            SecurityGuard.resolveMixedContentMode(sitePrefs.allowMixedContent)
        }
        val allow3p = SecurityGuard.resolveThirdPartyCookies(sitePrefs.allowThirdPartyCookies, isSecret)
        return WebViewSitePolicy(
            userAgent = if (useDesktop) DESKTOP_UA else MOBILE_UA,
            useDarkWeb = useDark,
            textZoom = zoom,
            mixedContentMode = mixedMode,
            allowThirdPartyCookies = allow3p,
            mediaPlaybackRequiresUserGesture = !allowAutoplayMedia,
            liteDataSaver = liteDataSaver
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun createWebView(
        context: Context,
        tab: MihwarTab,
        initialPolicy: WebViewSitePolicy,
        webViewClient: WebViewClient,
        webChromeClient: WebChromeClient,
        jsBridge: Any,
        onLongClickUrl: (String) -> Unit,
        onDownloadRequest: (url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) -> Unit,
        onScrollChanged: (scrollY: Int, oldScrollY: Int) -> Unit = { _, _ -> }
    ): WebView {
        val secret = tab.isSecret
        val policy = buildDefaultSecurityPolicy(secret)
        return WebView(context).apply {
            setBackgroundColor(Color.parseColor("#162238"))
            setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                onScrollChanged(scrollY, oldScrollY)
            }
            if (secret && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                runCatching { WebViewCompat.setProfile(this, SECRET_PROFILE_NAME) }
            }

            settings.apply {
                javaScriptEnabled = policy.javaScriptEnabled
                domStorageEnabled = policy.domStorageEnabled
                databaseEnabled = policy.databaseEnabled
                mediaPlaybackRequiresUserGesture = policy.mediaPlaybackRequiresUserGesture
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = policy.javaScriptCanOpenWindowsAutomatically
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                allowFileAccess = policy.allowFileAccess
                mixedContentMode = policy.mixedContentMode
                cacheMode = policy.cacheMode
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = policy.safeBrowsingEnabled
            }

            if (!secret) {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, policy.thirdPartyCookiesDefault)
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                runCatching {
                    ProfileStore.getInstance().getProfile(SECRET_PROFILE_NAME)?.cookieManager?.let { cm ->
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, false)
                    }
                }
            }

            applySitePolicy(this, initialPolicy, secret)

            addJavascriptInterface(jsBridge, "MihwarBridge")

            setOnLongClickListener {
                val res = hitTestResult
                if (res.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                    res.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE ||
                    res.type == WebView.HitTestResult.IMAGE_TYPE
                ) {
                    res.extra?.let(onLongClickUrl)
                    true
                } else {
                    false
                }
            }

            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                onDownloadRequest(url, userAgent, contentDisposition, mimeType)
            }

            this.webViewClient = webViewClient
            this.webChromeClient = webChromeClient
        }
    }

    fun applySitePolicy(
        wv: WebView,
        policy: WebViewSitePolicy,
        isSecret: Boolean
    ) {
        if (wv.settings.userAgentString != policy.userAgent) {
            wv.settings.userAgentString = policy.userAgent
        }
        wv.settings.textZoom = policy.textZoom
        wv.settings.mixedContentMode = policy.mixedContentMode
        wv.settings.mediaPlaybackRequiresUserGesture = policy.mediaPlaybackRequiresUserGesture
        wv.settings.loadsImagesAutomatically = !policy.liteDataSaver
        wv.settings.blockNetworkImage = policy.liteDataSaver
        applyWebDarkMode(wv, policy.useDarkWeb)
        if (!isSecret) {
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, policy.allowThirdPartyCookies)
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            runCatching {
                ProfileStore.getInstance().getProfile(SECRET_PROFILE_NAME)?.cookieManager
                    ?.setAcceptThirdPartyCookies(wv, false)
            }
        }
    }

    fun applyWebDarkMode(wv: WebView, enable: Boolean) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, enable)
        }
    }

    fun destroyWebViewSafely(wv: WebView) {
        runCatching {
            wv.stopLoading()
            wv.onPause()
            wv.destroy()
        }
    }

    fun cleanupSecretProfileIfEmpty(hasSecretTabs: Boolean) {
        if (!hasSecretTabs && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            runCatching {
                val storeProf = ProfileStore.getInstance()
                storeProf.getProfile(SECRET_PROFILE_NAME)?.let { prof ->
                    prof.cookieManager.removeAllCookies(null)
                    prof.webStorage.deleteAllData()
                }
                storeProf.deleteProfile(SECRET_PROFILE_NAME)
            }
        }
    }
}
