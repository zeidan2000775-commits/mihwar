package com.mihwar.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.KeyguardManager
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.util.Rational
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.webkit.ProfileStore
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.mihwar.browser.databinding.ActivityMainBinding
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val SECRET_PROFILE_NAME = "mihwar_secret_profile"
    }

    data class QuickSite(val title: String, val url: String, val iconKey: String, val isAddTile: Boolean = false)

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: MihwarMemoryStore
    private lateinit var dataStore: BrowserDataStore
    private lateinit var sitePerms: SitePermissionsManager
    private lateinit var tabManager: TabManager
    private lateinit var voiceEngine: MihwarVoiceEngine

    private val quickSites = ArrayList<QuickSite>()
    private val recentlyClosedTabs = ArrayDeque<Pair<String, String>>()
    private lateinit var quickAdapter: QuickIconAdapter
    private lateinit var tabGridAdapter: TabGridAdapter

    private var isHomeVisible = true
    private var globalDesktopMode = false
    private var globalDarkWeb = false
    private var globalTextZoom = 100
    private var secretLockEnabled = false
    private var secretUnlockedSession = false
    private var searchEngine = SearchEngine.GOOGLE
    private var backgroundPlayEnabled = false
    private var ttsRate = 1.0f
    private var lastBackPressAt = 0L
    private var lastBadgeUpdateAt = 0L

    private val sniffedMedia: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())

    private var customFullscreenView: View? = null
    private var customFullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var pendingApprovedWebResources: List<String> = emptyList()
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private var pendingVoiceSearchAfterPerm = false
    private var pendingSecretAction: (() -> Unit)? = null
    private var pendingFailedUrl: String? = null

    private val mobileUA =
        "Mozilla/5.0 (Linux; Android 15; SM-S928B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val desktopUA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    private val deviceAuthLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == RESULT_OK) {
                secretUnlockedSession = true
                pendingSecretAction?.invoke()
            } else {
                Toast.makeText(this, "تم إلغاء التحقق للوضع السري", Toast.LENGTH_SHORT).show()
            }
            pendingSecretAction = null
        }

    private val osPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (pendingVoiceSearchAfterPerm) {
                pendingVoiceSearchAfterPerm = false
                if (results[Manifest.permission.RECORD_AUDIO] == true || hasPerm(Manifest.permission.RECORD_AUDIO)) {
                    launchVoiceRecognizerIntent()
                } else {
                    Toast.makeText(this, "يلزم إذن الميكروفون للبحث الصوتي", Toast.LENGTH_SHORT).show()
                }
            }
            pendingWebPermissionRequest?.let { req ->
                val granted = mutableListOf<String>()
                for (res in pendingApprovedWebResources) {
                    when (res) {
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                            if (results[Manifest.permission.CAMERA] == true || hasPerm(Manifest.permission.CAMERA)) granted.add(res)
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                            if (results[Manifest.permission.RECORD_AUDIO] == true || hasPerm(Manifest.permission.RECORD_AUDIO)) granted.add(res)
                    }
                }
                if (granted.isNotEmpty()) req.grant(granted.toTypedArray()) else req.deny()
                pendingWebPermissionRequest = null
                pendingApprovedWebResources = emptyList()
            }
            pendingGeoCallback?.let { cb ->
                val ok = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                    results[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
                    hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)
                cb.invoke(pendingGeoOrigin, ok, false)
                pendingGeoCallback = null
                pendingGeoOrigin = null
            }
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val uris = WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data)
            filePathCallback?.onReceiveValue(uris)
            filePathCallback = null
        }

    private val voiceLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) navigateInput(spoken)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = MihwarMemoryStore(this)
        dataStore = BrowserDataStore(store)
        sitePerms = SitePermissionsManager(store)
        tabManager = TabManager(store)
        AdBlockEngine.loadPersisted(store)

        globalDesktopMode = store.loadBool("pref_desktop_global", false)
        globalDarkWeb = store.loadBool("pref_dark_web", false)
        globalTextZoom = store.loadInt("pref_text_zoom", 100).coerceIn(75, 200)
        secretLockEnabled = store.loadBool("pref_secret_lock", false)
        searchEngine = SearchEngine.fromId(store.load("pref_search_engine", SearchEngine.GOOGLE.id))
        ttsRate = store.load("pref_tts_rate", "1.0").toFloatOrNull() ?: 1.0f

        voiceEngine = MihwarVoiceEngine(this) { speaking ->
            runOnUiThread { binding.btnSpeakPage.alpha = if (speaking) 1.0f else 0.85f }
        }

        setupSystemBarsAndInsets()
        setupNativeHomeGrid()
        setupTabSwitcherGrid()
        setupControls()
        setupErrorOverlay()
        setupDoubleSwipeBackGuard()
        restorePersistedTabs()
        handleIncomingIntent(intent)
        refreshAllBadges()
        updateNavButtons()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.dataString
        if (!data.isNullOrBlank() && (data.startsWith("http://") || data.startsWith("https://"))) {
            openUrlInNewTab(data, secret = false)
        }
    }

    private fun runWithSecretGuard(action: () -> Unit) {
        if (!secretLockEnabled || secretUnlockedSession) {
            action(); return
        }
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        @Suppress("DEPRECATION")
        val authIntent = if (km?.isDeviceSecure == true) {
            km.createConfirmDeviceCredentialIntent("قفل الوضع السري — مِحْوَر", "تحقق من هويتك للدخول إلى التبويبات السرية")
        } else null
        if (authIntent != null) {
            pendingSecretAction = action
            deviceAuthLauncher.launch(authIntent)
        } else {
            action()
        }
    }

    private fun setupSystemBarsAndInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowInsetsControllerCompat(window, binding.root).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun setupErrorOverlay() {
        binding.btnErrorRetry.setOnClickListener {
            binding.errorOverlay.visibility = View.GONE
            val tab = tabManager.activeTab()
            val retryUrl = pendingFailedUrl ?: tab?.url
            if (tab != null && !retryUrl.isNullOrBlank()) ensureTabWebView(tab).loadUrl(retryUrl)
        }
        binding.btnErrorHome.setOnClickListener {
            binding.errorOverlay.visibility = View.GONE
            showNativeHome()
        }
    }

    private fun showNativeErrorOverlay(title: String, desc: String, failedUrl: String) {
        pendingFailedUrl = failedUrl
        binding.tvErrorTitle.text = title
        binding.tvErrorDesc.text = desc
        binding.tvErrorUrl.text = failedUrl
        binding.errorOverlay.visibility = View.VISIBLE
    }

    private fun setupNativeHomeGrid() {
        loadQuickSites()
        quickAdapter = QuickIconAdapter(
            items = quickSites,
            onClick = { site ->
                if (site.isAddTile) showAddQuickSiteSheet()
                else openUrlInActiveOrNewTab(site.url)
            },
            onLongClick = { site ->
                if (!site.isAddTile) {
                    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("حذف الاختصار")
                        .setMessage("هل تريد إزالة \"${site.title}\" من الشاشة الرئيسية؟")
                        .setPositiveButton("حذف") { _, _ ->
                            quickSites.remove(site)
                            saveQuickSites()
                            quickAdapter.notifyDataSetChanged()
                        }
                        .setNegativeButton("إلغاء", null)
                        .show()
                }
            }
        )
        binding.rvQuickIcons.layoutManager = GridLayoutManager(this, 4)
        binding.rvQuickIcons.adapter = quickAdapter
    }

    private fun loadQuickSites() {
        quickSites.clear()
        val raw = store.load("quick_sites_v9", "")
        if (raw.isNotBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    quickSites.add(QuickSite(o.getString("t"), o.getString("u"), o.optString("i", "globe")))
                }
            } catch (_: Exception) {}
        }
        if (quickSites.isEmpty()) {
            quickSites.addAll(listOf(
                QuickSite("Google", "https://www.google.com", "google"),
                QuickSite("YouTube", "https://m.youtube.com", "youtube"),
                QuickSite("ويكيبيديا", "https://ar.wikipedia.org", "globe"),
                QuickSite("الترجمة", "https://translate.google.com", "translate"),
                QuickSite("X", "https://x.com", "x"),
                QuickSite("واتساب ويب", "https://web.whatsapp.com", "whatsapp"),
                QuickSite("خرائط Google", "https://maps.google.com", "globe"),
                QuickSite("أخبار Google", "https://news.google.com", "globe")
            ))
            saveQuickSites()
        }
        quickSites.add(QuickSite("إضافة", "", "add", isAddTile = true))
    }

    private fun saveQuickSites() {
        val arr = JSONArray()
        quickSites.filter { !it.isAddTile }.forEach {
            arr.put(JSONObject().apply { put("t", it.title); put("u", it.url); put("i", it.iconKey) })
        }
        store.save("quick_sites_v9", arr.toString())
    }

    private fun restorePersistedTabs() {
        val (savedList, savedIdx) = tabManager.loadSavedSession()
        for ((i, entry) in savedList.withIndex()) {
            tabManager.addTab(
                MihwarTab(id = System.currentTimeMillis() + i, title = entry.title, url = entry.url, isSecret = false),
                makeActive = false
            )
        }
        if (savedList.isNotEmpty() && savedIdx >= 0) {
            tabManager.setActiveIndex(savedIdx)
            if (store.load("last_screen", "home") == "web") {
                switchToTab(savedIdx)
                return
            }
        }
        showNativeHome()
    }

    private fun showNativeHome() {
        isHomeVisible = true
        binding.errorOverlay.visibility = View.GONE
        binding.nativeHomeScroll.visibility = View.VISIBLE
        binding.swipeRefresh.visibility = View.GONE
        binding.addressBarRow.visibility = View.GONE
        binding.findBar.visibility = View.GONE
        binding.progressBar.visibility = View.GONE
        binding.tvSecretBanner.visibility = View.GONE
        tabManager.saveSession(isHomeVisible = true)
        refreshAllBadges()
        updateNavButtons()
    }

    private fun showWebContainer() {
        isHomeVisible = false
        binding.nativeHomeScroll.visibility = View.GONE
        binding.swipeRefresh.visibility = View.VISIBLE
        binding.addressBarRow.visibility = View.VISIBLE
        tabManager.saveSession(isHomeVisible = false)
        refreshAllBadges()
        updateNavButtons()
    }

    private fun updateNavButtons() {
        val wv = tabManager.activeTab()?.webView
        val canBack = !isHomeVisible
        val canForward = !isHomeVisible && (wv?.canGoForward() == true)
        binding.btnBack.isEnabled = canBack
        binding.btnBack.alpha = if (canBack) 1.0f else 0.35f
        binding.btnForward.isEnabled = canForward
        binding.btnForward.alpha = if (canForward) 1.0f else 0.35f
    }

    private fun updateSecurityIndicator(url: String) {
        val isSecure = url.lowercase().startsWith("https://")
        binding.btnSiteSecurity.setImageResource(if (isSecure) R.drawable.ic_https_ok else R.drawable.ic_http_warn)
    }

    private fun applySiteDisplayPrefs(wv: WebView, host: String) {
        val sp = sitePerms.getDisplayPrefs(host)
        val useDesktop = sp.desktopMode ?: globalDesktopMode
        val useDark = sp.darkWeb ?: globalDarkWeb
        val zoom = (sp.textZoom ?: globalTextZoom).coerceIn(75, 200)
        val desiredUa = if (useDesktop) desktopUA else mobileUA
        if (wv.settings.userAgentString != desiredUa) wv.settings.userAgentString = desiredUa
        wv.settings.textZoom = zoom
        applyWebDarkMode(wv, useDark)
    }

    private fun openUrlInActiveOrNewTab(url: String) {
        val cur = tabManager.activeTab()
        if (!isHomeVisible && cur != null) {
            binding.errorOverlay.visibility = View.GONE
            cur.url = url
            cur.currentPageHost = UrlResolver.extractHost(url)
            val wv = ensureTabWebView(cur)
            applySiteDisplayPrefs(wv, cur.currentPageHost)
            wv.loadUrl(url)
            updateSecurityIndicator(url)
            showWebContainer()
        } else {
            openUrlInNewTab(url, secret = false)
        }
    }

    private fun openUrlInNewTab(url: String, secret: Boolean) {
        val launch = {
            val tab = MihwarTab(
                id = System.currentTimeMillis(),
                title = if (secret) "تبويب سري" else url.removePrefix("https://").removePrefix("http://").take(26),
                url = url,
                currentPageHost = UrlResolver.extractHost(url),
                isSecret = secret
            )
            val idx = tabManager.addTab(tab, makeActive = true)
            switchToTab(idx)
        }
        if (secret) runWithSecretGuard(launch) else launch()
    }

    private fun switchToTab(index: Int) {
        if (index !in tabManager.tabs.indices) { showNativeHome(); return }
        val targetTab = tabManager.tabs[index]
        val doSwitch = {
            tabManager.setActiveIndex(index)
            val wv = ensureTabWebView(targetTab)
            applySiteDisplayPrefs(wv, targetTab.currentPageHost)

            tabManager.evictInactiveWebViews(TabManager.MAX_LIVE_WEBVIEWS) { victim ->
                binding.webViewHost.removeView(victim)
                destroyWebViewSafely(victim)
            }

            binding.errorOverlay.visibility = View.GONE
            binding.webViewHost.removeAllViews()
            (wv.parent as? ViewGroup)?.removeView(wv)
            binding.webViewHost.addView(
                wv,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            )
            wv.onResume()

            binding.etAddress.setText(targetTab.url)
            updateSecurityIndicator(targetTab.url)
            if (targetTab.isSecret) {
                val multiProfileOk = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
                binding.tvSecretBanner.text = getString(
                    if (multiProfileOk) R.string.secret_banner_isolated else R.string.secret_banner_partial
                )
                binding.tvSecretBanner.visibility = View.VISIBLE
            } else {
                binding.tvSecretBanner.visibility = View.GONE
            }
            showWebContainer()
            tabGridAdapter.notifyDataSetChanged()
        }
        if (targetTab.isSecret) runWithSecretGuard(doSwitch) else doSwitch()
    }

    private fun ensureTabWebView(tab: MihwarTab): WebView {
        tab.webView?.let { return it }
        val wv = createWebView(tab)
        tab.webView = wv
        val restored = tab.savedState?.let { bundle ->
            val ok = wv.restoreState(bundle) != null
            tab.savedState = null
            ok
        } ?: false
        if (!restored && tab.url.startsWith("http")) wv.loadUrl(tab.url)
        return wv
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(tab: MihwarTab): WebView {
        val secret = tab.isSecret
        return WebView(this).apply {
            setBackgroundColor(Color.parseColor("#05080F"))
            if (secret && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                runCatching { WebViewCompat.setProfile(this, SECRET_PROFILE_NAME) }
            }

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = !secret
                mediaPlaybackRequiresUserGesture = false
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = false
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                allowFileAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = if (secret) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = true
            }

            applySiteDisplayPrefs(this, tab.currentPageHost)

            if (!secret) {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                runCatching {
                    ProfileStore.getInstance().getProfile(SECRET_PROFILE_NAME)?.cookieManager?.let { cm ->
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, false)
                    }
                }
            }

            addJavascriptInterface(MihwarJsBridge(), "MihwarBridge")

            setOnLongClickListener {
                val res = hitTestResult
                if (res.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                    res.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE ||
                    res.type == WebView.HitTestResult.IMAGE_TYPE) {
                    res.extra?.let { showLinkContextSheet(it) }
                    true
                } else false
            }

            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                startSmartDownload(url, contentDisposition, mimeType, userAgent, tab.url, tab.isSecret)
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    val req = request ?: return null
                    val reqUrl = req.url?.toString() ?: return null
                    val low = reqUrl.lowercase()
                    if (low.contains(".m3u8") || low.contains(".mp4") || low.contains(".mpd")) sniffedMedia.add(reqUrl)
                    if (AdBlockEngine.shouldBlockRequest(reqUrl, tab.currentPageHost, req.isForMainFrame)) {
                        throttledBadgeRefresh()
                        return AdBlockEngine.emptyResponse()
                    }
                    return null
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    val urlStr = uri.toString()
                    val scheme = uri.scheme?.lowercase() ?: return false

                    if (scheme == "http" || scheme == "https") {
                        if (AdBlockEngine.isSuspiciousRedirect(urlStr, tab.currentPageHost)) {
                            throttledBadgeRefresh()
                            runOnUiThread { Toast.makeText(this@MainActivity, "الدرع حجب تحويلاً إعلانياً", Toast.LENGTH_SHORT).show() }
                            return true
                        }
                        return false
                    }

                    if (scheme == "intent") {
                        val fallback = extractIntentFallbackUrl(urlStr)
                        if (!fallback.isNullOrBlank() &&
                            (fallback.startsWith("http://") || fallback.startsWith("https://")) &&
                            !AdBlockEngine.isSuspiciousRedirect(fallback, tab.currentPageHost)
                        ) {
                            view?.loadUrl(fallback)
                        } else {
                            AdBlockEngine.blockedAds.incrementAndGet()
                            throttledBadgeRefresh()
                            runOnUiThread { Toast.makeText(this@MainActivity, "تم منع الخروج إلى تطبيق خارجي", Toast.LENGTH_SHORT).show() }
                        }
                        return true
                    }

                    if (scheme in setOf("tel", "mailto", "sms", "smsto", "geo", "whatsapp", "tg", "market")) {
                        runOnUiThread { confirmExternalAppLaunch(scheme, uri) }
                        return true
                    }
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (!url.isNullOrBlank() && url.startsWith("http")) {
                        tab.url = url
                        val host = UrlResolver.extractHost(url)
                        tab.currentPageHost = host
                        view?.let { applySiteDisplayPrefs(it, host) }
                        if (tabManager.activeTab()?.id == tab.id) {
                            binding.errorOverlay.visibility = View.GONE
                            binding.etAddress.setText(url)
                            updateSecurityIndicator(url)
                            updateNavButtons()
                        }
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    if (!url.isNullOrBlank() && url.startsWith("http")) {
                        tab.url = url
                        tab.currentPageHost = UrlResolver.extractHost(url)
                        if (tabManager.activeTab()?.id == tab.id) {
                            binding.etAddress.setText(url)
                            updateSecurityIndicator(url)
                            updateNavButtons()
                        }
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    binding.swipeRefresh.isRefreshing = false
                    binding.progressBar.visibility = View.GONE
                    if (!url.isNullOrBlank() && url.startsWith("http")) {
                        tab.url = url
                        tab.currentPageHost = UrlResolver.extractHost(url)
                        tab.title = view?.title?.takeIf { it.isNotBlank() } ?: tab.currentPageHost.ifBlank { url }
                        if (tabManager.activeTab()?.id == tab.id) {
                            binding.etAddress.setText(url)
                            updateSecurityIndicator(url)
                            updateNavButtons()
                        }
                        if (!tab.isSecret) dataStore.addHistory(tab.title, url)
                        tabManager.saveSession(isHomeVisible)
                        tabGridAdapter.notifyDataSetChanged()
                    }
                    if (AdBlockEngine.enabled && !AdBlockEngine.isWhitelisted(tab.currentPageHost)) {
                        view?.evaluateJavascript(AdBlockEngine.cosmeticAndSkipJs, null)
                    }
                    view?.evaluateJavascript(VideoAssistantJs.injectScript, null)
                    if (backgroundPlayEnabled) view?.evaluateJavascript(VideoAssistantJs.enableBackgroundVisibilityJs, null)
                    AdBlockEngine.persistStats(store)
                    refreshAllBadges()
                }

                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        val failedUrl = request.url?.toString() ?: tab.url
                        val (title, desc) = classifyWebError(error?.errorCode ?: ERROR_UNKNOWN)
                        runOnUiThread {
                            if (tabManager.activeTab()?.id == tab.id) showNativeErrorOverlay(title, desc, failedUrl)
                        }
                    }
                }

                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    if (handler == null) return
                    val host = UrlResolver.extractHost(error?.url ?: tab.url).ifBlank { "هذا الموقع" }
                    val reason = when (error?.primaryError) {
                        SslError.SSL_EXPIRED -> "شهادة الأمان منتهية الصلاحية."
                        SslError.SSL_IDMISMATCH -> "شهادة الأمان لا تطابق اسم النطاق."
                        SslError.SSL_UNTRUSTED -> "جهة إصدار الشهادة غير موثوقة."
                        SslError.SSL_NOTYETVALID -> "شهادة الأمان غير صالحة بعد."
                        else -> "توجد مشكلة في شهادة الأمان لهذا الموقع."
                    }
                    runOnUiThread {
                        var handled = false
                        AlertDialog.Builder(this@MainActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("تحذير أمان (TLS/SSL)")
                            .setMessage("الاتصال بـ $host غير آمن.\n$reason\n\nيُوصى بالعودة للأمان وعدم المتابعة.")
                            .setPositiveButton("العودة للأمان") { _, _ -> handled = true; handler.cancel() }
                            .setNeutralButton("متابعة رغم الخطر") { _, _ -> handled = true; handler.proceed() }
                            .setOnDismissListener { if (!handled) handler.cancel() }
                            .show()
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun getDefaultVideoPoster(): Bitmap =
                    Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.parseColor("#05080F")) }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        tab.title = title
                        tabGridAdapter.notifyDataSetChanged()
                    }
                }

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (isHomeVisible) return
                    binding.progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                    binding.progressBar.progress = newProgress
                }

                override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                    if (AdBlockEngine.strictPopupShield && !isUserGesture) {
                        AdBlockEngine.blockedAds.incrementAndGet()
                        throttledBadgeRefresh()
                        return false
                    }
                    val href = view?.hitTestResult?.extra
                    if (!href.isNullOrBlank() && href.startsWith("http")) {
                        if (AdBlockEngine.isSuspiciousRedirect(href, tab.currentPageHost)) {
                            throttledBadgeRefresh(); return false
                        }
                        openUrlInNewTab(href, secret = tab.isSecret)
                        return false
                    }
                    return false
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (customFullscreenView != null) { callback?.onCustomViewHidden(); return }
                    customFullscreenView = view
                    customFullscreenCallback = callback
                    binding.fullscreenContainer.addView(view)
                    binding.fullscreenContainer.visibility = View.VISIBLE
                }

                override fun onHideCustomView() {
                    customFullscreenView?.let { binding.fullscreenContainer.removeView(it) }
                    customFullscreenView = null
                    customFullscreenCallback?.onCustomViewHidden()
                    customFullscreenCallback = null
                    binding.fullscreenContainer.visibility = View.GONE
                }

                override fun onShowFileChooser(wv: WebView?, cb: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = cb
                    return try {
                        fileChooserLauncher.launch(params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply { type = "*/*" })
                        true
                    } catch (_: Exception) {
                        filePathCallback = null; false
                    }
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    val req = request ?: return
                    val origin = req.origin?.host?.lowercase().orEmpty()
                    val requested = req.resources.filter {
                        it == PermissionRequest.RESOURCE_VIDEO_CAPTURE || it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
                    }
                    if (requested.isEmpty()) { req.deny(); return }

                    val types = requested.map {
                        if (it == PermissionRequest.RESOURCE_VIDEO_CAPTURE) SitePermissionType.CAMERA
                        else SitePermissionType.MICROPHONE
                    }
                    if (types.any { sitePerms.getDecision(origin, it) == PermissionDecision.DENY }) { req.deny(); return }
                    if (!tab.isSecret && types.all { sitePerms.getDecision(origin, it) == PermissionDecision.ALLOW }) {
                        grantSiteWebResourcesAfterOsCheck(req, requested); return
                    }

                    val labels = types.joinToString(" و") { if (it == SitePermissionType.CAMERA) "الكاميرا" else "الميكروفون" }
                    runOnUiThread {
                        var responded = false
                        val builder = AlertDialog.Builder(this@MainActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("طلب صلاحية من موقع")
                            .setMessage("يطلب الموقع ($origin) الوصول إلى: $labels.")
                            .setPositiveButton("السماح هذه المرة") { _, _ -> responded = true; grantSiteWebResourcesAfterOsCheck(req, requested) }
                            .setNegativeButton("رفض") { _, _ ->
                                responded = true
                                if (!tab.isSecret) types.forEach { sitePerms.setDecision(origin, it, PermissionDecision.DENY) }
                                req.deny()
                            }
                            .setOnDismissListener { if (!responded) req.deny() }
                        if (!tab.isSecret) {
                            builder.setNeutralButton("السماح دائماً لهذا الموقع") { _, _ ->
                                responded = true
                                types.forEach { sitePerms.setDecision(origin, it, PermissionDecision.ALLOW) }
                                grantSiteWebResourcesAfterOsCheck(req, requested)
                            }
                        }
                        builder.show()
                    }
                }

                override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                    val host = UrlResolver.extractHost(origin).ifBlank { origin.orEmpty() }
                    val saved = if (tab.isSecret) null else sitePerms.getDecision(host, SitePermissionType.GEOLOCATION)
                    if (saved == PermissionDecision.DENY) { callback?.invoke(origin, false, false); return }
                    if (saved == PermissionDecision.ALLOW) {
                        if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) callback?.invoke(origin, true, false)
                        else {
                            pendingGeoOrigin = origin; pendingGeoCallback = callback
                            osPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }
                        return
                    }
                    runOnUiThread {
                        var responded = false
                        val builder = AlertDialog.Builder(this@MainActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("طلب الموقع الجغرافي")
                            .setMessage("يطلب الموقع ($host) الوصول إلى موقعك الجغرافي.")
                            .setPositiveButton("السماح هذه المرة") { _, _ ->
                                responded = true
                                if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) callback?.invoke(origin, true, false)
                                else {
                                    pendingGeoOrigin = origin; pendingGeoCallback = callback
                                    osPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                                }
                            }
                            .setNegativeButton("رفض") { _, _ ->
                                responded = true
                                if (!tab.isSecret) sitePerms.setDecision(host, SitePermissionType.GEOLOCATION, PermissionDecision.DENY)
                                callback?.invoke(origin, false, false)
                            }
                            .setOnDismissListener { if (!responded) callback?.invoke(origin, false, false) }
                        if (!tab.isSecret) {
                            builder.setNeutralButton("السماح دائماً لهذا الموقع") { _, _ ->
                                responded = true
                                sitePerms.setDecision(host, SitePermissionType.GEOLOCATION, PermissionDecision.ALLOW)
                                if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) callback?.invoke(origin, true, false)
                                else {
                                    pendingGeoOrigin = origin; pendingGeoCallback = callback
                                    osPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                                }
                            }
                        }
                        builder.show()
                    }
                }
            }
        }
    }

    private fun confirmExternalAppLaunch(scheme: String, uri: Uri) {
        val label = when (scheme) {
            "tel" -> "تطبيق الاتصال"; "mailto" -> "تطبيق البريد الإلكتروني"
            "sms", "smsto" -> "تطبيق الرسائل"; "geo" -> "تطبيق الخرائط"
            "whatsapp" -> "واتساب"; "tg" -> "تيليجرام"; "market" -> "متجر التطبيقات"
            else -> "تطبيق خارجي"
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("فتح رابط خارجي")
            .setMessage("هل تريد فتح هذا الرابط في $label؟\n\n${uri.toString().take(80)}")
            .setPositiveButton("فتح") { _, _ ->
                try { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                catch (_: Exception) { Toast.makeText(this, "لا يوجد تطبيق مثبّت لفتح هذا الرابط ($scheme)", Toast.LENGTH_SHORT).show() }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun grantSiteWebResourcesAfterOsCheck(req: PermissionRequest, approvedResources: List<String>) {
        val neededOs = mutableListOf<String>()
        if (approvedResources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) && !hasPerm(Manifest.permission.CAMERA)) {
            neededOs.add(Manifest.permission.CAMERA)
        }
        if (approvedResources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) && !hasPerm(Manifest.permission.RECORD_AUDIO)) {
            neededOs.add(Manifest.permission.RECORD_AUDIO)
        }
        if (neededOs.isEmpty()) req.grant(approvedResources.toTypedArray())
        else {
            pendingWebPermissionRequest = req
            pendingApprovedWebResources = approvedResources
            osPermissionLauncher.launch(neededOs.toTypedArray())
        }
    }

    private fun classifyWebError(errorCode: Int): Pair<String, String> = when (errorCode) {
        WebViewClient.ERROR_HOST_LOOKUP -> "تعذّر العثور على الخادم (DNS)" to "تحقق من اتصالك بالإنترنت أو من صحة عنوان الموقع."
        WebViewClient.ERROR_TIMEOUT -> "انتهت مهلة الاتصال" to "استغرق الخادم وقتاً طويلاً للاستجابة. حاول مجدداً."
        WebViewClient.ERROR_CONNECT -> "تعذّر الاتصال بالخادم" to "الخادم رفض الاتصال أو غير متاح حالياً."
        WebViewClient.ERROR_REDIRECT_LOOP -> "تحويلات متكررة أكثر من اللازم" to "الصفحة دخلت في حلقة إعادة توجيه."
        else -> "تعذّر تحميل الصفحة" to "تحقق من الاتصال بالشبكة وحاول إعادة التحميل."
    }

    private fun extractIntentFallbackUrl(intentUrl: String): String? {
        val marker = "S.browser_fallback_url="
        val idx = intentUrl.indexOf(marker)
        if (idx == -1) return null
        val encoded = intentUrl.substring(idx + marker.length).substringBefore(";")
        return runCatching { Uri.decode(encoded) }.getOrNull()
    }

    private fun destroyWebViewSafely(wv: WebView) {
        runCatching { wv.stopLoading(); wv.onPause(); wv.destroy() }
    }

    private fun cleanupSecretProfileIfEmpty() {
        if (!tabManager.hasSecretTabs() && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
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

    private fun setupControls() {
        binding.etHomeSearch.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH) {
                val q = v.text.toString().trim()
                if (q.isNotEmpty()) { v.text = ""; hideKeyboard(v); navigateInput(q) }
                true
            } else false
        }

        binding.etAddress.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH) {
                val q = v.text.toString().trim()
                if (q.isNotEmpty()) { hideKeyboard(v); navigateInput(q) }
                true
            } else false
        }

        binding.btnHomeVoice.setOnClickListener { startVoiceSearch() }
        binding.btnVoiceSearchLive.setOnClickListener { startVoiceSearch() }
        binding.btnHomeSecret.setOnClickListener { openUrlInNewTab("https://www.google.com", secret = true) }
        binding.btnHomeBookmarks.setOnClickListener { showBookmarksSheet() }
        binding.btnSiteSecurity.setOnClickListener { showSiteInfoAndSettingsSheet() }
        binding.btnShield.setOnClickListener { showShieldSheet() }
        binding.btnSpeakPage.setOnClickListener { showVoiceSpeakerSheet() }

        binding.btnBack.setOnClickListener {
            if (!isHomeVisible) {
                val wv = tabManager.activeTab()?.webView
                if (wv != null && wv.canGoBack()) wv.goBack() else showNativeHome()
            }
        }
        binding.btnForward.setOnClickListener {
            val wv = tabManager.activeTab()?.webView
            if (!isHomeVisible && wv != null && wv.canGoForward()) wv.goForward()
        }
        binding.btnHome.setOnClickListener { showNativeHome() }
        binding.btnBrowsingAssist.setOnClickListener { showBrowsingAssistSheet() }
        binding.btnTabsLive.setOnClickListener { openTabSwitcher() }
        binding.btnMenu.setOnClickListener { showOneUiIconMenuSheet() }

        binding.swipeRefresh.setColorSchemeColors(Color.parseColor("#E6C896"))
        binding.swipeRefresh.setProgressBackgroundColorSchemeColor(Color.parseColor("#131C30"))
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            val wv = tabManager.activeTab()?.webView ?: return@setOnChildScrollUpCallback false
            wv.canScrollVertically(-1) || wv.scrollY > 0
        }
        binding.swipeRefresh.setOnRefreshListener {
            tabManager.activeTab()?.webView?.reload() ?: run { binding.swipeRefresh.isRefreshing = false }
        }

        binding.btnCloseTabOverlay.setOnClickListener { binding.tabSwitcherOverlay.visibility = View.GONE }
        binding.btnCloseAllTabs.setOnClickListener {
            tabManager.tabs.filter { !it.isSecret && it.url.startsWith("http") }.forEach {
                recentlyClosedTabs.addFirst(it.title to it.url)
                while (recentlyClosedTabs.size > 15) recentlyClosedTabs.removeLast()
            }
            binding.webViewHost.removeAllViews()
            val hadSecret = tabManager.clearAllTabs { wv -> destroyWebViewSafely(wv) }
            if (hadSecret) cleanupSecretProfileIfEmpty()
            binding.tabSwitcherOverlay.visibility = View.GONE
            showNativeHome()
            tabGridAdapter.notifyDataSetChanged()
        }
        binding.btnNewTabFromGrid.setOnClickListener {
            binding.tabSwitcherOverlay.visibility = View.GONE
            showNativeHome()
        }
        binding.btnSecretTabFromGrid.setOnClickListener {
            binding.tabSwitcherOverlay.visibility = View.GONE
            openUrlInNewTab("https://www.google.com", secret = true)
        }

        binding.etFindQuery.addTextChangedListener(simpleWatcher {
            tabManager.activeTab()?.webView?.findAllAsync(it)
        })
        binding.btnFindNext.setOnClickListener { tabManager.activeTab()?.webView?.findNext(true) }
        binding.btnFindPrev.setOnClickListener { tabManager.activeTab()?.webView?.findNext(false) }
        binding.btnFindClose.setOnClickListener {
            tabManager.activeTab()?.webView?.clearMatches()
            binding.etFindQuery.setText("")
            binding.findBar.visibility = View.GONE
        }
    }

    private fun setupDoubleSwipeBackGuard() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customFullscreenView != null) { tabManager.activeTab()?.webView?.webChromeClient?.onHideCustomView(); return }
                if (binding.tabSwitcherOverlay.visibility == View.VISIBLE) { binding.tabSwitcherOverlay.visibility = View.GONE; return }
                if (binding.findBar.visibility == View.VISIBLE) { binding.findBar.visibility = View.GONE; tabManager.activeTab()?.webView?.clearMatches(); return }
                if (binding.errorOverlay.visibility == View.VISIBLE) { binding.errorOverlay.visibility = View.GONE; showNativeHome(); return }
                if (!isHomeVisible) {
                    val wv = tabManager.activeTab()?.webView
                    if (wv != null && wv.canGoBack()) { wv.goBack(); return }
                    showNativeHome(); return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressAt < 2000L) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                } else {
                    lastBackPressAt = now
                    Toast.makeText(this@MainActivity, "اسحب مرة أخرى للخروج من مِحْوَر", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    private fun setupTabSwitcherGrid() {
        tabGridAdapter = TabGridAdapter(
            tabs = tabManager.tabs,
            isActive = { idx -> idx == tabManager.activeIndex && !isHomeVisible },
            onSelect = { idx -> binding.tabSwitcherOverlay.visibility = View.GONE; switchToTab(idx) },
            onClose = { idx -> closeTab(idx) }
        )
        binding.rvTabsGrid.layoutManager = GridLayoutManager(this, 2)
        binding.rvTabsGrid.adapter = tabGridAdapter
    }

    private fun openTabSwitcher() {
        binding.tvTabsHeaderTitle.text = "${getString(R.string.tabs_title)} (${tabManager.tabs.size})"
        tabGridAdapter.notifyDataSetChanged()
        binding.tabSwitcherOverlay.visibility = View.VISIBLE
    }

    private fun closeTab(index: Int) {
        val target = tabManager.tabs.getOrNull(index)
        if (target != null && !target.isSecret && target.url.startsWith("http")) {
            recentlyClosedTabs.addFirst(target.title to target.url)
            while (recentlyClosedTabs.size > 15) recentlyClosedTabs.removeLast()
        }
        val removedWasSecret = target?.isSecret == true
        val closedActive = tabManager.removeTabAt(index) { wv ->
            binding.webViewHost.removeView(wv)
            destroyWebViewSafely(wv)
        }
        if (removedWasSecret) cleanupSecretProfileIfEmpty()

        binding.tvTabsHeaderTitle.text = "${getString(R.string.tabs_title)} (${tabManager.tabs.size})"
        tabGridAdapter.notifyDataSetChanged()
        refreshAllBadges()

        if (tabManager.tabs.isEmpty()) {
            binding.tabSwitcherOverlay.visibility = View.GONE
            showNativeHome()
        } else if (closedActive && !isHomeVisible) {
            switchToTab(tabManager.activeIndex)
        } else {
            tabManager.saveSession(isHomeVisible)
        }
    }

    private fun reopenLastClosedTab() {
        val last = recentlyClosedTabs.removeFirstOrNull()
        if (last == null) {
            Toast.makeText(this, "لا يوجد تبويب مغلق مؤخراً", Toast.LENGTH_SHORT).show()
        } else {
            openUrlInNewTab(last.second, secret = false)
        }
    }

    private fun navigateInput(raw: String) {
        val target = UrlResolver.resolveInput(raw, searchEngine)
        if (target.isNotEmpty()) openUrlInActiveOrNewTab(target)
    }

    // ---------- ONE UI 7 BOTTOM SHEETS (100% dp()-scaled) ----------
    private fun createStyledSheet(): Pair<BottomSheetDialog, LinearLayout> {
        val sheet = BottomSheetDialog(this, R.style.Theme_Mihwar_BottomSheet)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_sheet_dark)
            setPadding(20.dp(), 12.dp(), 20.dp(), 22.dp())
        }
        val handle = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(42.dp(), 4.dp()).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = 14.dp()
            }
            setBackgroundColor(Color.parseColor("#334466"))
        }
        root.addView(handle)
        sheet.setContentView(root)
        return sheet to root
    }

    private fun showOneUiIconMenuSheet() {
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle(getString(R.string.menu_title)))

        if (recentlyClosedTabs.isNotEmpty()) {
            val lastTitle = recentlyClosedTabs.first().first.take(28)
            root.addView(sheetButton("إعادة فتح آخر تبويب مغلق ($lastTitle)", accent = true) {
                sheet.dismiss(); reopenLastClosedTab()
            })
        }

        val grid = GridLayout(this).apply {
            columnCount = 3
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 6.dp()
            }
        }

        val tiles = listOf(
            Triple(R.drawable.ic_history, getString(R.string.menu_history)) { sheet.dismiss(); showHistorySheet() },
            Triple(R.drawable.ic_bookmark, getString(R.string.menu_bookmarks)) { sheet.dismiss(); showBookmarksSheet() },
            Triple(R.drawable.ic_memory, getString(R.string.menu_memory)) { sheet.dismiss(); showMemorySheet() },
            Triple(R.drawable.ic_download, getString(R.string.menu_downloads)) { sheet.dismiss(); showDownloadsSheet() },
            Triple(R.drawable.ic_video, getString(R.string.menu_video)) { sheet.dismiss(); showVideoAssistantSheet() },
            Triple(R.drawable.ic_add, getString(R.string.menu_pin)) { sheet.dismiss(); pinCurrentPageToHome() },
            Triple(R.drawable.ic_search, getString(R.string.menu_find)) { sheet.dismiss(); openFindInPage() },
            Triple(R.drawable.ic_desktop, getString(R.string.menu_zoom)) { sheet.dismiss(); showTextZoomSheet() },
            Triple(R.drawable.ic_speaker, getString(R.string.menu_speaker)) { sheet.dismiss(); showVoiceSpeakerSheet() },
            Triple(R.drawable.ic_print, getString(R.string.menu_print)) { sheet.dismiss(); printCurrentPage() },
            Triple(R.drawable.ic_close, getString(R.string.menu_clear_data)) { sheet.dismiss(); showClearDataSheet() },
            Triple(R.drawable.ic_shield, getString(R.string.menu_settings)) { sheet.dismiss(); showSettingsAndSecuritySheet() }
        )

        for ((iconRes, label, action) in tiles) {
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_menu_tile)
                setPadding(8.dp(), 12.dp(), 8.dp(), 10.dp())
                minimumHeight = 76.dp()
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0; height = ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(5.dp(), 5.dp(), 5.dp(), 5.dp())
                }
                setOnClickListener { action() }
            }
            tile.addView(ImageView(this).apply {
                setImageResource(iconRes)
                layoutParams = LinearLayout.LayoutParams(24.dp(), 24.dp())
            })
            tile.addView(TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#EDF1F7"))
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(0, 6.dp(), 0, 0)
            })
            grid.addView(tile)
        }
        root.addView(grid)
        sheet.show()
    }

    private fun showSiteInfoAndSettingsSheet() {
        val tab = tabManager.activeTab() ?: return
        val host = tab.currentPageHost
        val isSecure = tab.url.lowercase().startsWith("https://")
        val sp = sitePerms.getDisplayPrefs(host)
        val curDesktop = sp.desktopMode ?: globalDesktopMode
        val curDark = sp.darkWeb ?: globalDarkWeb
        val curZoom = sp.textZoom ?: globalTextZoom

        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle(if (isSecure) "اتصال آمن (HTTPS)" else "اتصال غير مشفّر (HTTP)"))
        root.addView(sheetSubtitle(host.ifBlank { tab.url.take(48) }))

        root.addView(sheetButton("إعادة تحميل الصفحة", accent = true) {
            tab.webView?.reload(); sheet.dismiss()
        })

        if (!tab.isSecret && tab.url.startsWith("http")) {
            val bookmarked = dataStore.isBookmarked(tab.url)
            root.addView(sheetButton(if (bookmarked) "إزالة من الإشارات المرجعية" else "إضافة للإشارات المرجعية") {
                val added = dataStore.toggleBookmark(tab.title, tab.url)
                Toast.makeText(this, if (added) "تمت الإضافة للإشارات المرجعية" else "تمت الإزالة من الإشارات", Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            })
        }

        root.addView(sheetButton(if (curDesktop) "وضع سطح المكتب لهذا الموقع: مفعّل" else "وضع سطح المكتب لهذا الموقع: متوقف") {
            sitePerms.setDesktopMode(host, !curDesktop)
            tab.webView?.let { applySiteDisplayPrefs(it, host); it.reload() }
            sheet.dismiss()
        })
        root.addView(sheetButton(if (curDark) "الوضع الداكن لهذا الموقع: مفعّل" else "الوضع الداكن لهذا الموقع: متوقف") {
            sitePerms.setDarkWeb(host, !curDark)
            tab.webView?.let { applySiteDisplayPrefs(it, host) }
            sheet.dismiss()
        })
        root.addView(sheetButton("حجم النص لهذا الموقع ($curZoom%)") { sheet.dismiss(); showTextZoomSheet(forHost = host) })
        root.addView(sheetButton("إعادة ضبط صلاحيات وإعدادات هذا الموقع") {
            sitePerms.clearOrigin(host)
            tab.webView?.let { applySiteDisplayPrefs(it, host); it.reload() }
            Toast.makeText(this, "تمت إعادة ضبط إعدادات $host", Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        })
        sheet.show()
    }

    private fun showTextZoomSheet(forHost: String? = null) {
        val levels = arrayOf("75%", "90%", "100% (افتراضي)", "115%", "130%", "150%", "175%", "200%")
        val values = intArrayOf(75, 90, 100, 115, 130, 150, 175, 200)
        val title = if (!forHost.isNullOrBlank()) "حجم النص لموقع $forHost" else "حجم النص الافتراضي ($globalTextZoom%)"
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(levels) { _, idx ->
                val chosen = values[idx]
                if (!forHost.isNullOrBlank()) {
                    sitePerms.setTextZoom(forHost, chosen)
                    tabManager.activeTab()?.webView?.let { applySiteDisplayPrefs(it, forHost) }
                } else {
                    globalTextZoom = chosen
                    store.saveInt("pref_text_zoom", chosen)
                    tabManager.tabs.forEach { t -> t.webView?.let { applySiteDisplayPrefs(it, t.currentPageHost) } }
                }
                Toast.makeText(this, "تم ضبط حجم النص على $chosen%", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showBookmarksSheet() {
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle(getString(R.string.menu_bookmarks)))
        val curTab = tabManager.activeTab()
        if (!isHomeVisible && curTab != null && !curTab.isSecret && curTab.url.startsWith("http")) {
            val isSaved = dataStore.isBookmarked(curTab.url)
            root.addView(sheetButton(if (isSaved) "إزالة الصفحة الحالية من الإشارات" else "حفظ الصفحة الحالية كإشارة مرجعية", accent = !isSaved) {
                dataStore.toggleBookmark(curTab.title, curTab.url); sheet.dismiss(); showBookmarksSheet()
            })
        }
        val etSearch = styledEditText("ابحث في الإشارات المرجعية...")
        root.addView(etSearch)
        val scroll = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 300.dp()) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(box); root.addView(scroll)

        fun render(query: String) {
            box.removeAllViews()
            val q = query.trim().lowercase()
            val items = dataStore.loadBookmarks().filter { q.isEmpty() || it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
            if (items.isEmpty()) { box.addView(sheetSubtitle("لا توجد إشارات مرجعية مطابقة.")); return }
            items.forEach { b ->
                box.addView(deletableRow("${b.title}\n${b.url.take(44)}",
                    onClick = { openUrlInActiveOrNewTab(b.url); sheet.dismiss() },
                    onDelete = { dataStore.deleteBookmark(b.url); render(etSearch.text.toString()) }
                ))
            }
        }
        render("")
        etSearch.addTextChangedListener(simpleWatcher { render(it) })
        sheet.show()
    }

    private fun showHistorySheet() {
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle(getString(R.string.menu_history)))
        val etSearch = styledEditText("ابحث في سجل التصفح...")
        root.addView(etSearch)
        val scroll = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 310.dp()) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(box); root.addView(scroll)
        val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.getDefault())

        fun render(query: String) {
            box.removeAllViews()
            val q = query.trim().lowercase()
            val items = dataStore.loadHistory().filter { q.isEmpty() || it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
            if (items.isEmpty()) { box.addView(sheetSubtitle("السجل فارغ.")); return }
            items.take(80).forEach { h ->
                val timeStr = if (h.visitedAt > 0) fmt.format(Date(h.visitedAt)) else ""
                box.addView(deletableRow("${h.title}\n$timeStr • ${h.url.take(36)}",
                    onClick = { openUrlInActiveOrNewTab(h.url); sheet.dismiss() },
                    onDelete = { dataStore.deleteHistoryUrl(h.url); render(etSearch.text.toString()) }
                ))
            }
        }
        render("")
        etSearch.addTextChangedListener(simpleWatcher { render(it) })
        root.addView(sheetButton("مسح سجل التصفح فقط") {
            dataStore.clearHistory(); Toast.makeText(this, "تم مسح سجل التصفح", Toast.LENGTH_SHORT).show(); sheet.dismiss()
        })
        sheet.show()
    }

    private fun showMemorySheet() {
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle(getString(R.string.menu_memory)))
        root.addView(sheetSubtitle("محفوظة محلياً على جهازك فقط — اضغط على أي ملاحظة لتعديلها أو فتح رابطها"))
        val etNote = styledEditText("أضف ملاحظة جديدة...")
        root.addView(etNote)
        root.addView(sheetButton("حفظ الملاحظة", accent = true) {
            val txt = etNote.text.toString().trim()
            if (txt.isNotEmpty()) {
                dataStore.addNote(txt); etNote.setText("")
                Toast.makeText(this, "تم الحفظ في الذاكرة", Toast.LENGTH_SHORT).show()
                sheet.dismiss(); showMemorySheet()
            }
        })
        val etSearch = styledEditText("ابحث في ملاحظاتك...").apply { (layoutParams as? LinearLayout.LayoutParams)?.topMargin = 10.dp() }
        root.addView(etSearch)
        val scroll = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 240.dp()) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(box); root.addView(scroll)

        fun render(query: String) {
            box.removeAllViews()
            val q = query.trim().lowercase()
            val notes = dataStore.loadNotes().filter { q.isEmpty() || it.text.lowercase().contains(q) || it.url.lowercase().contains(q) }
            if (notes.isEmpty()) { box.addView(sheetSubtitle("لا توجد ملاحظات.")); return }
            notes.forEach { n ->
                val display = if (n.url.isNotBlank()) "${n.text}\n${n.url.take(40)}" else n.text
                box.addView(deletableRow(display,
                    onClick = { showNoteActionsDialog(n) { render(etSearch.text.toString()) } },
                    onDelete = { dataStore.deleteNote(n.id); render(etSearch.text.toString()) }
                ))
            }
        }
        render("")
        etSearch.addTextChangedListener(simpleWatcher { render(it) })
        root.addView(sheetButton("تصدير ومشاركة كل الملاحظات") {
            val exported = dataStore.exportNotesText()
            if (exported.isBlank()) Toast.makeText(this, "لا توجد ملاحظات للتصدير", Toast.LENGTH_SHORT).show()
            else startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, "ملاحظات متصفح مِحْوَر"); putExtra(Intent.EXTRA_TEXT, exported)
            }, "تصدير الملاحظات"))
        })
        sheet.show()
    }

    private fun showNoteActionsDialog(note: MemoryNoteItem, onChanged: () -> Unit) {
        val actions = mutableListOf("تعديل الملاحظة", "قراءة صوتية (TTS)", "نسخ النص", "حذف")
        if (note.url.startsWith("http")) actions.add(0, "فتح الرابط")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("خيارات الملاحظة")
            .setItems(actions.toTypedArray()) { _, idx ->
                when (actions[idx]) {
                    "فتح الرابط" -> openUrlInActiveOrNewTab(note.url)
                    "تعديل الملاحظة" -> {
                        val et = EditText(this).apply { setText(note.text) }
                        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("تعديل الملاحظة").setView(et)
                            .setPositiveButton("حفظ") { _, _ ->
                                val updated = et.text.toString().trim()
                                if (updated.isNotEmpty()) { dataStore.updateNote(note.id, updated); onChanged() }
                            }
                            .setNegativeButton("إلغاء", null).show()
                    }
                    "قراءة صوتية (TTS)" -> voiceEngine.speak(note.text, ttsRate)
                    "نسخ النص" -> copyToClipboard(note.text)
                    "حذف" -> { dataStore.deleteNote(note.id); onChanged() }
                }
            }.show()
    }

    private fun showClearDataSheet() {
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle(getString(R.string.menu_clear_data)))
        root.addView(sheetSubtitle("اختر البيانات التي تريد مسحها بدقة:"))
        fun makeCheck(label: String, checked: Boolean) = CheckBox(this).apply {
            text = label; isChecked = checked; setTextColor(Color.parseColor("#EDF1F7")); textSize = 13.5f
            setPadding(8.dp(), 10.dp(), 8.dp(), 10.dp())
        }
        val cbHistory = makeCheck("سجل التصفح", true)
        val cbCookies = makeCheck("ملفات التعريف (Cookies) وبيانات المواقع", false)
        val cbCache = makeCheck("ذاكرة التخزين المؤقت (Cache)", true)
        val cbStats = makeCheck("عدّاد الإعلانات المحجوبة", false)
        root.addView(cbHistory); root.addView(cbCookies); root.addView(cbCache); root.addView(cbStats)
        root.addView(sheetButton("مسح البيانات المحددة", accent = true) {
            if (cbHistory.isChecked) dataStore.clearHistory()
            if (cbCookies.isChecked) { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush(); WebStorage.getInstance().deleteAllData() }
            if (cbCache.isChecked) tabManager.tabs.forEach { it.webView?.clearCache(true) }
            if (cbStats.isChecked) { AdBlockEngine.resetStats(store); refreshAllBadges() }
            Toast.makeText(this, "تم مسح البيانات المحددة", Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        })
        sheet.show()
    }

    private fun showDownloadsSheet() {
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle(getString(R.string.menu_downloads)))
        root.addView(sheetButton("فتح مجلد التنزيلات في النظام", accent = true) {
            runCatching { startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }; sheet.dismiss()
        })
        val downloads = dataStore.loadDownloads()
        val scroll = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 280.dp()) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (downloads.isEmpty()) box.addView(sheetSubtitle("لا توجد تنزيلات مسجّلة عبر مِحْوَر بعد."))
        else {
            val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.getDefault())
            downloads.take(40).forEach { d ->
                box.addView(sheetButton("${d.fileName}\n${fmt.format(Date(d.createdAt))} • ${d.mimeType.ifBlank { "ملف" }}") {
                    copyToClipboard(d.url); runCatching { startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }; sheet.dismiss()
                })
            }
        }
        scroll.addView(box); root.addView(scroll); sheet.show()
    }

    private fun showBrowsingAssistSheet() {
        val tab = tabManager.activeTab()
        if (isHomeVisible || tab == null || tab.webView == null) {
            Toast.makeText(this, "افتح صفحة ويب أولاً لاستخدام مساعد التصفح", Toast.LENGTH_SHORT).show()
            return
        }
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle("استكشف معاً • مساعد التصفح"))
        root.addView(sheetSubtitle(tab.title))

        val tvOutput = TextView(this).apply {
            text = "اختر إجراءً للصفحة الحالية (وضع القراءة، استخلاص النقاط، ترجمة، قراءة صوتية، أو حفظ)."
            setTextColor(Color.parseColor("#C7D2E5")); textSize = 13.5f; setPadding(0, 6.dp(), 0, 12.dp())
        }
        root.addView(tvOutput)

        root.addView(sheetButton("وضع القراءة المريح (بدون تشتيت)", accent = true) {
            toggleReaderMode(tab.webView)
            sheet.dismiss()
        })
        root.addView(sheetButton("استخراج أبرز النقاط (محلي)") {
            tvOutput.text = "جاري تحليل النص واستخراج أبرز النقاط..."
            tab.webView?.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
                val summary = LocalSummarizer.extractKeyPoints(decodeJsString(raw))
                runOnUiThread { tvOutput.text = summary }
            }
        })
        root.addView(sheetButton("ترجمة الصفحة للعربية") {
            if (tab.isSecret) Toast.makeText(this, "الوضع السري يمنع إرسال الرابط لخدمة ترجمة خارجية", Toast.LENGTH_LONG).show()
            else {
                val encoded = URLEncoder.encode(tab.url, "UTF-8")
                openUrlInActiveOrNewTab("https://translate.google.com/translate?sl=auto&tl=ar&u=$encoded")
                sheet.dismiss()
            }
        })
        root.addView(sheetButton("قراءة الصفحة كاملة بصوت واضح (TTS)") {
            tab.webView?.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
                val pageText = decodeJsString(raw)
                runOnUiThread {
                    Toast.makeText(this, if (voiceEngine.speak(pageText, ttsRate)) "بدأت القراءة الصوتية الكاملة" else "تعذّرت القراءة الصوتية", Toast.LENGTH_SHORT).show()
                }
            }
        })
        root.addView(sheetButton("حفظ الصفحة في الذاكرة الشخصية") {
            if (tab.isSecret) Toast.makeText(this, "الوضع السري يمنع الحفظ في الذاكرة الدائمة", Toast.LENGTH_LONG).show()
            else { dataStore.addNote(tab.title, tab.url); Toast.makeText(this, "تم الحفظ في الذاكرة الشخصية", Toast.LENGTH_SHORT).show(); sheet.dismiss() }
        })
        root.addView(sheetButton("نسخ الرابط / مشاركة") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, tab.title); putExtra(Intent.EXTRA_TEXT, tab.url)
            }, "مشاركة الرابط"))
            sheet.dismiss()
        })
        sheet.show()
    }

    private fun toggleReaderMode(wv: WebView?) {
        val readerJs = """
            (function(){
              var id = '__mihwar_reader_overlay';
              var existing = document.getElementById(id);
              if(existing){ existing.remove(); return; }
              var main = document.querySelector('article, main, [role="main"]') || document.body;
              var clone = main.cloneNode(true);
              clone.querySelectorAll('script,style,nav,footer,header,aside,iframe,ins,noscript').forEach(function(n){ n.remove(); });
              var txt = (clone.innerText || '').trim();
              if(txt.length < 40) return;
              var box = document.createElement('div');
              box.id = id;
              box.style.cssText = 'position:fixed;inset:0;z-index:2147483647;background:#080D18;color:#E8EEF7;overflow-y:auto;padding:24px 20px 64px;font-family:system-ui,sans-serif;font-size:19px;line-height:1.85;direction:auto;';
              var btn = document.createElement('button');
              btn.textContent = 'إغلاق وضع القراءة ✕';
              btn.style.cssText = 'display:block;margin:0 auto 20px;padding:10px 20px;border-radius:20px;border:none;background:#E6C896;color:#080D18;font-weight:bold;font-size:14px;';
              btn.onclick = function(){ box.remove(); };
              var h = document.createElement('h1');
              h.textContent = document.title || '';
              h.style.cssText = 'font-size:23px;line-height:1.4;margin-bottom:18px;color:#F5E6C8;';
              var p = document.createElement('div');
              p.style.whiteSpace = 'pre-line';
              p.textContent = txt;
              box.appendChild(btn); box.appendChild(h); box.appendChild(p);
              document.body.appendChild(box);
            })();
        """.trimIndent()
        wv?.evaluateJavascript(readerJs, null)
    }

    private fun showShieldSheet() {
        val (sheet, root) = createStyledSheet()
        val host = tabManager.activeTab()?.currentPageHost.orEmpty()
        root.addView(sheetTitle("درع مِحْوَر للحماية"))
        root.addView(sheetSubtitle("الإعلانات المحجوبة: ${AdBlockEngine.blockedAds.get()}  •  المتتبعات: ${AdBlockEngine.blockedTrackers.get()}"))
        root.addView(sheetButton(if (AdBlockEngine.enabled) "الدرع الشامل: مفعّل (اضغط للإيقاف)" else "الدرع الشامل: متوقف (اضغط للتفعيل)", accent = AdBlockEngine.enabled) {
            AdBlockEngine.enabled = !AdBlockEngine.enabled; AdBlockEngine.persistConfig(store)
            tabManager.activeTab()?.webView?.reload(); refreshAllBadges(); sheet.dismiss()
        })
        root.addView(sheetButton(if (AdBlockEngine.strictPopupShield) "حجب التحويلات والنوافذ المنبثقة: صارم" else "حجب التحويلات: متوقف") {
            AdBlockEngine.strictPopupShield = !AdBlockEngine.strictPopupShield; AdBlockEngine.persistConfig(store); sheet.dismiss()
        })
        if (!isHomeVisible && host.isNotBlank()) {
            val isWhite = AdBlockEngine.isWhitelisted(host)
            root.addView(sheetButton(if (isWhite) "إعادة تفعيل الدرع على $host" else "استثناء هذا الموقع ($host)") {
                if (isWhite) AdBlockEngine.whitelist.remove(host) else AdBlockEngine.whitelist.add(host)
                AdBlockEngine.persistConfig(store); tabManager.activeTab()?.webView?.reload(); sheet.dismiss()
            })
        }
        root.addView(sheetButton("تصفير عدّاد الحجب") {
            AdBlockEngine.resetStats(store); refreshAllBadges(); Toast.makeText(this, "تم تصفير عدّاد الحجب", Toast.LENGTH_SHORT).show(); sheet.dismiss()
        })
        sheet.show()
    }

    private fun showSettingsAndSecuritySheet() {
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle(getString(R.string.menu_settings)))
        root.addView(sheetButton("محرك البحث الافتراضي: ${searchEngine.label}", accent = true) {
            val engines = SearchEngine.entries.toTypedArray()
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("اختر محرك البحث")
                .setItems(engines.map { it.label }.toTypedArray()) { _, i ->
                    searchEngine = engines[i]; store.save("pref_search_engine", searchEngine.id)
                    Toast.makeText(this, "محرك البحث: ${searchEngine.label}", Toast.LENGTH_SHORT).show()
                }.show()
            sheet.dismiss()
        })
        root.addView(sheetButton(if (secretLockEnabled) "قفل الوضع السري ببصمة/رمز الجهاز: مفعّل" else "قفل الوضع السري ببصمة/رمز الجهاز: متوقف") {
            secretLockEnabled = !secretLockEnabled
            store.saveBool("pref_secret_lock", secretLockEnabled)
            if (!secretLockEnabled) secretUnlockedSession = false
            Toast.makeText(this, if (secretLockEnabled) "تم تفعيل قفل الوضع السري" else "تم إيقاف قفل الوضع السري", Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        })
        root.addView(sheetButton(if (globalDesktopMode) "وضع سطح المكتب الافتراضي: مفعّل" else "وضع سطح المكتب الافتراضي: متوقف") {
            globalDesktopMode = !globalDesktopMode; store.saveBool("pref_desktop_global", globalDesktopMode)
            tabManager.tabs.forEach { t -> t.webView?.let { applySiteDisplayPrefs(it, t.currentPageHost); it.reload() } }
            sheet.dismiss()
        })
        root.addView(sheetButton(if (globalDarkWeb) "الوضع الداكن للمواقع: مفعّل" else "الوضع الداكن للمواقع: متوقف") {
            globalDarkWeb = !globalDarkWeb; store.saveBool("pref_dark_web", globalDarkWeb)
            tabManager.tabs.forEach { t -> t.webView?.let { applySiteDisplayPrefs(it, t.currentPageHost) } }
            sheet.dismiss()
        })
        root.addView(sheetButton("تعيين مِحْوَر كمتصفح افتراضي مستقل") {
            try { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } catch (_: Exception) { openAppSettings() }
            sheet.dismiss()
        })
        val savedRules = sitePerms.listSavedRules()
        if (savedRules.isNotEmpty()) {
            root.addView(sheetSubtitle("صلاحيات المواقع المحفوظة (${savedRules.size}):"))
            savedRules.take(6).forEach { (origin, permsMap) ->
                val summary = permsMap.entries.joinToString(" • ") { (k, v) ->
                    val ar = when (k) { "CAMERA" -> "كاميرا"; "MICROPHONE" -> "ميكروفون"; "GEOLOCATION" -> "موقع"; else -> k }
                    "$ar: ${if (v == "ALLOW") "مسموح" else "مرفوض"}"
                }
                root.addView(sheetButton("$origin ($summary) — إعادة ضبط") {
                    sitePerms.clearOrigin(origin); Toast.makeText(this, "تمت إعادة ضبط صلاحيات $origin", Toast.LENGTH_SHORT).show(); sheet.dismiss()
                })
            }
        }
        root.addView(sheetButton("فتح إعدادات أذونات النظام") { openAppSettings(); sheet.dismiss() })
        sheet.show()
    }

    private fun showVideoAssistantSheet() {
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle("مساعد الفيديو PRO"))
        root.addView(sheetSubtitle("انقر مرتين يمين أو يسار أي فيديو للتقديم والترجيع 10 ثوانٍ"))
        val tab = tabManager.activeTab(); val wv = tab?.webView
        root.addView(sheetButton("صورة داخل صورة (PiP)", accent = true) { sheet.dismiss(); enterPipModeNow() })
        root.addView(sheetButton(if (backgroundPlayEnabled) "التشغيل بالخلفية (خدمة نشطة): مفعّل" else "تفعيل التشغيل بالخلفية (خدمة مستمرة)") {
            backgroundPlayEnabled = !backgroundPlayEnabled
            if (backgroundPlayEnabled) {
                if (Build.VERSION.SDK_INT >= 33 && !hasPerm(Manifest.permission.POST_NOTIFICATIONS)) {
                    osPermissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                }
                wv?.evaluateJavascript(VideoAssistantJs.enableBackgroundVisibilityJs, null)
            } else MihwarMediaService.stop(this)
            Toast.makeText(this, if (backgroundPlayEnabled) "تم تفعيل التشغيل بالخلفية" else "تم إيقاف التشغيل بالخلفية", Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        })
        root.addView(sheetButton("كتم / تشغيل صوت الصفحة") {
            wv?.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){m.muted=!m.muted;});", null)
            Toast.makeText(this, "تم تبديل كتم صوت الصفحة", Toast.LENGTH_SHORT).show()
        })
        root.addView(sheetButton("ترجيع -10 ثوانٍ / تقديم +10 ثوانٍ") {
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("التحكم بالوقت")
                .setItems(arrayOf("ترجيع -10 ثوانٍ", "تقديم +10 ثوانٍ", "تقديم +30 ثانية")) { _, i ->
                    wv?.evaluateJavascript(VideoAssistantJs.seekByJs(intArrayOf(-10, 10, 30)[i]), null)
                }.show()
        })
        root.addView(sheetButton("تغيير سرعة الفيديو") {
            val speeds = arrayOf("0.75x", "1.0x", "1.25x", "1.5x", "2.0x")
            val vals = doubleArrayOf(0.75, 1.0, 1.25, 1.5, 2.0)
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("سرعة الفيديو").setItems(speeds) { _, i -> wv?.evaluateJavascript(VideoAssistantJs.setPlaybackRateJs(vals[i]), null) }.show()
        })
        root.addView(sheetButton("ملء الشاشة / احتواء (Fit/Fill)") { wv?.evaluateJavascript(VideoAssistantJs.toggleFitJs, null) })
        val mediaSnapshot = synchronized(sniffedMedia) { sniffedMedia.toList().takeLast(3) }
        if (mediaSnapshot.isNotEmpty()) {
            root.addView(sheetSubtitle("تم التقاط ${mediaSnapshot.size} رابط وسائط:"))
            mediaSnapshot.forEach { mUrl ->
                root.addView(sheetButton("تحميل وسائط: ${mUrl.takeLast(32)}") {
                    startSmartDownload(mUrl, null, guessMimeFromUrl(mUrl), wv?.settings?.userAgentString, tab?.url.orEmpty(), tab?.isSecret == true)
                    sheet.dismiss()
                })
            }
        }
        root.addView(sheetButton("نسخ الرابط للتحميل عبر Seal APK") {
            val targetUrl = tab?.url.orEmpty()
            if (targetUrl.isNotBlank()) copyToClipboard(targetUrl)
            openUrlInNewTab("https://github.com/JunkFood02/Seal/releases", secret = false)
            sheet.dismiss()
        })
        sheet.show()
    }

    private fun showVoiceSpeakerSheet() {
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle(getString(R.string.menu_speaker)))
        root.addView(sheetSubtitle("السرعة الحالية: ${String.format("%.1f", ttsRate)}x"))
        val etSpeak = styledEditText("اكتب نصاً لقراءته بصوت عربي أو إنجليزي...").apply { minLines = 2 }
        root.addView(etSpeak)
        root.addView(sheetButton("قراءة النص المكتوب", accent = true) {
            val txt = etSpeak.text.toString().trim()
            if (txt.isNotEmpty()) voiceEngine.speak(txt, ttsRate)
        })
        if (!isHomeVisible) {
            root.addView(sheetButton("قراءة الصفحة المفتوحة كاملة") {
                tabManager.activeTab()?.webView?.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
                    val pageText = decodeJsString(raw)
                    runOnUiThread { voiceEngine.speak(pageText, ttsRate) }
                }
                sheet.dismiss()
            })
        }
        root.addView(sheetButton("تغيير سرعة الصوت (${String.format("%.1f", ttsRate)}x)") {
            ttsRate = when { ttsRate < 1.0f -> 1.0f; ttsRate < 1.3f -> 1.3f; ttsRate < 1.6f -> 1.6f; else -> 0.8f }
            store.save("pref_tts_rate", ttsRate.toString())
            Toast.makeText(this, "سرعة الصوت: ${String.format("%.1f", ttsRate)}x", Toast.LENGTH_SHORT).show()
            sheet.dismiss()
        })
        root.addView(sheetButton("إيقاف القراءة") { voiceEngine.stop(); sheet.dismiss() })
        sheet.show()
    }

    private fun showAddQuickSiteSheet() {
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle("إضافة موقع للشاشة الرئيسية"))
        val etName = styledEditText("اسم الموقع (مثال: أمازون)")
        val etUrl = styledEditText("الرابط (مثال: amazon.sa)").apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 10.dp() }
        }
        root.addView(etName); root.addView(etUrl)
        root.addView(sheetButton("إضافة الأيقونة", accent = true) {
            val name = etName.text.toString().trim(); val rawUrl = etUrl.text.toString().trim()
            if (name.isNotEmpty() && rawUrl.isNotEmpty()) {
                val url = if (rawUrl.startsWith("http")) rawUrl else "https://$rawUrl"
                quickSites.add((quickSites.size - 1).coerceAtLeast(0), QuickSite(name, url, guessIconKey(url)))
                saveQuickSites(); quickAdapter.notifyDataSetChanged(); sheet.dismiss()
            }
        })
        sheet.show()
    }

    private fun showLinkContextSheet(url: String) {
        val tab = tabManager.activeTab()
        val (sheet, root) = createStyledSheet()
        root.addView(sheetTitle("خيارات الرابط")); root.addView(sheetSubtitle(url.take(64)))
        root.addView(sheetButton("فتح في تبويب جديد", accent = true) { openUrlInNewTab(url, false); sheet.dismiss() })
        root.addView(sheetButton("فتح في تبويب سري معزول") { openUrlInNewTab(url, true); sheet.dismiss() })
        root.addView(sheetButton("نسخ الرابط") { copyToClipboard(url); sheet.dismiss() })
        root.addView(sheetButton("تحميل الملف") {
            startSmartDownload(url, null, guessMimeFromUrl(url), tab?.webView?.settings?.userAgentString, tab?.url.orEmpty(), tab?.isSecret == true)
            sheet.dismiss()
        })
        sheet.show()
    }

    private fun deletableRow(label: String, onClick: () -> Unit, onDelete: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.bg_menu_tile)
        setPadding(12.dp(), 10.dp(), 6.dp(), 10.dp())
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 8.dp() }
        addView(TextView(this@MainActivity).apply {
            text = label; setTextColor(Color.parseColor("#EDF1F7")); textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        })
        addView(ImageButton(this@MainActivity).apply {
            setImageResource(R.drawable.ic_close); background = null; contentDescription = "حذف"
            layoutParams = LinearLayout.LayoutParams(48.dp(), 48.dp())
            setOnClickListener { onDelete() }
        })
    }

    private fun styledEditText(hintText: String) = EditText(this).apply {
        hint = hintText; setHintTextColor(Color.parseColor("#8896AE")); setTextColor(Color.parseColor("#EDF1F7"))
        textSize = 13.5f; setBackgroundResource(R.drawable.bg_pill_bar)
        setPadding(16.dp(), 12.dp(), 16.dp(), 12.dp()); minimumHeight = 48.dp()
    }

    private fun sheetTitle(text: String) = TextView(this).apply {
        this.text = text; setTextColor(Color.parseColor("#EDF1F7")); textSize = 17.5f
        setTypeface(null, android.graphics.Typeface.BOLD); setPadding(0, 0, 0, 6.dp())
    }

    private fun sheetSubtitle(text: String) = TextView(this).apply {
        this.text = text; setTextColor(Color.parseColor("#8896AE")); textSize = 12.5f; setPadding(0, 0, 0, 10.dp())
    }

    private fun sheetButton(label: String, accent: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(if (accent) Color.parseColor("#0A0F1A") else Color.parseColor("#EDF1F7"))
        textSize = 13.5f
        setTypeface(null, if (accent) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        setBackgroundResource(if (accent) R.drawable.bg_pill_bar else R.drawable.bg_menu_tile)
        if (accent) background.setTint(Color.parseColor("#E6C896"))
        setPadding(16.dp(), 13.dp(), 16.dp(), 13.dp()); minimumHeight = 48.dp(); gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 8.dp() }
        setOnClickListener { onClick() }
    }

    private fun simpleWatcher(onChange: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { onChange(s?.toString().orEmpty()) }
        override fun afterTextChanged(s: Editable?) {}
    }

    private fun pinCurrentPageToHome() {
        val tab = tabManager.activeTab() ?: return
        if (isHomeVisible || !tab.url.startsWith("http")) { Toast.makeText(this, "افتح موقعاً أولاً لتثبيته", Toast.LENGTH_SHORT).show(); return }
        if (tab.isSecret) { Toast.makeText(this, "الوضع السري يمنع التثبيت على الشاشة الرئيسية", Toast.LENGTH_SHORT).show(); return }
        quickSites.add((quickSites.size - 1).coerceAtLeast(0), QuickSite(tab.title.take(14), tab.url, guessIconKey(tab.url)))
        saveQuickSites(); quickAdapter.notifyDataSetChanged()
        Toast.makeText(this, "تم تثبيت الموقع على الشاشة الرئيسية", Toast.LENGTH_SHORT).show()
    }

    private fun guessIconKey(url: String): String {
        val u = url.lowercase()
        return when {
            u.contains("youtube") -> "youtube"; u.contains("translate.google") || u.contains("google.com/translate") -> "translate"
            u.contains("google.") -> "google"; u.contains("x.com") || u.contains("twitter") -> "x"
            u.contains("whatsapp") -> "whatsapp"; u.contains("github") -> "github"; u.contains("netlify") -> "netlify"
            u.contains("absher") -> "absher"; u.contains("seal") -> "seal"; else -> "globe"
        }
    }

    private fun guessMimeFromUrl(url: String): String {
        val ext = MimeTypeMap.getFileExtensionFromUrl(url)?.lowercase().orEmpty()
        if (ext == "m3u8") return "application/vnd.apple.mpegurl"
        if (ext == "mpd") return "application/dash+xml"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun applyWebDarkMode(wv: WebView, enable: Boolean) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, enable)
        }
    }

    private fun openFindInPage() {
        if (isHomeVisible) { Toast.makeText(this, "افتح صفحة ويب أولاً", Toast.LENGTH_SHORT).show(); return }
        binding.findBar.visibility = View.VISIBLE; binding.etFindQuery.requestFocus()
    }

    private fun printCurrentPage() {
        val wv = tabManager.activeTab()?.webView ?: return
        val pm = getSystemService(Context.PRINT_SERVICE) as PrintManager
        pm.print("Mihwar PDF", wv.createPrintDocumentAdapter(tabManager.activeTab()?.title ?: "Mihwar_Page"), PrintAttributes.Builder().build())
    }

    private fun startSmartDownload(url: String, contentDisposition: String?, mimeType: String?, userAgent: String? = null, refererUrl: String = "", isSecret: Boolean = false) {
        val low = url.lowercase()
        if (low.contains(".m3u8") || low.contains(".mpd")) {
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("بث فيديو مجزّأ (HLS/DASH)")
                .setMessage("هذا الرابط بث مجزّأ لا يدعمه مدير التنزيلات العادي مباشرة. يمكنك نسخه وتحميله عبر تطبيق Seal APK.")
                .setPositiveButton("نسخ الرابط وفتح Seal") { _, _ ->
                    copyToClipboard(url); openUrlInNewTab("https://github.com/JunkFood02/Seal/releases", secret = false)
                }
                .setNegativeButton("إلغاء", null).show()
            return
        }
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() } ?: guessMimeFromUrl(url)
        val fileName = URLUtil.guessFileName(url, contentDisposition, resolvedMime)
        if (low.startsWith("blob:")) {
            tabManager.activeTab()?.webView?.let { wv ->
                Toast.makeText(this, "جاري تجهيز ملف التحميل...", Toast.LENGTH_SHORT).show()
                wv.evaluateJavascript(VideoAssistantJs.fetchBlobToBridgeJs(url, fileName, resolvedMime), null)
            }
            return
        }
        try {
            val req = DownloadManager.Request(Uri.parse(url))
            req.setTitle(fileName); req.setDescription("تحميل عبر مِحْوَر"); req.setMimeType(resolvedMime)
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            req.addRequestHeader("User-Agent", userAgent ?: if (globalDesktopMode) desktopUA else mobileUA)
            if (refererUrl.startsWith("http")) req.addRequestHeader("Referer", refererUrl)
            if (!isSecret) {
                val cookies = CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) req.addRequestHeader("Cookie", cookies)
            }
            (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            if (!isSecret) dataStore.addDownload(fileName, url, resolvedMime)
            Toast.makeText(this, "بدأ التحميل: $fileName", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "تعذّر بدء التحميل", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startVoiceSearch() {
        if (!hasPerm(Manifest.permission.RECORD_AUDIO)) {
            pendingVoiceSearchAfterPerm = true
            osPermissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        launchVoiceRecognizerIntent()
    }

    private fun launchVoiceRecognizerIntent() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث الآن للبحث...")
            }
            voiceLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "البحث الصوتي غير متوفر على هذا الجهاز", Toast.LENGTH_SHORT).show()
        }
    }

    private fun enterPipModeNow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (customFullscreenView == null) {
                tabManager.activeTab()?.webView?.evaluateJavascript(
                    "var v=document.querySelector('video'); if(v && v.requestFullscreen){ v.requestFullscreen().catch(function(){}); }", null
                )
            }
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        binding.bottomChrome.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        binding.tvSecretBanner.visibility = if (isInPictureInPictureMode || tabManager.activeTab()?.isSecret != true || isHomeVisible) View.GONE else View.VISIBLE
        binding.findBar.visibility = View.GONE
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun hasPerm(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun copyToClipboard(text: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Mihwar", text))
        Toast.makeText(this, "تم النسخ", Toast.LENGTH_SHORT).show()
    }

    private fun hideKeyboard(v: View) {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try { JSONArray("[$raw]").optString(0, "") } catch (_: Exception) { raw.trim('"') }
    }

    private fun throttledBadgeRefresh() {
        val now = System.currentTimeMillis()
        if (now - lastBadgeUpdateAt > 350L) { lastBadgeUpdateAt = now; runOnUiThread { refreshAllBadges() } }
    }

    private fun refreshAllBadges() {
        val total = AdBlockEngine.blockedAds.get() + AdBlockEngine.blockedTrackers.get()
        binding.tvBlockedBadge.text = total.toString()
        binding.tvTabCountLive.text = tabManager.tabs.size.toString()
        binding.tvHomeShieldSummary.text =
            if (AdBlockEngine.enabled) "الدرع نشط • $total إعلان ومتتبع محجوب" else "الدرع متوقف مؤقتاً"
    }

    override fun onPause() {
        super.onPause()
        tabManager.saveSession(isHomeVisible)
        AdBlockEngine.persistStats(store)
        if (backgroundPlayEnabled && (!isHomeVisible || voiceEngine.isSpeakingNow)) {
            runCatching { MihwarMediaService.start(this, tabManager.activeTab()?.title ?: "مِحْوَر") }
        } else {
            tabManager.activeTab()?.webView?.onPause()
        }
    }

    override fun onResume() {
        super.onResume()
        MihwarMediaService.stop(this)
        tabManager.activeTab()?.webView?.onResume()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            tabManager.evictInactiveWebViews(maxKeepLive = 1) { victim ->
                binding.webViewHost.removeView(victim); destroyWebViewSafely(victim)
            }
        }
    }

    override fun onDestroy() {
        MihwarMediaService.stop(this)
        voiceEngine.shutdown()
        val hadSecret = tabManager.hasSecretTabs()
        tabManager.tabs.forEach { it.webView?.let { wv -> destroyWebViewSafely(wv) }; it.webView = null }
        if (hadSecret) {
            runCatching {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                    ProfileStore.getInstance().getProfile(SECRET_PROFILE_NAME)?.let { prof ->
                        prof.cookieManager.removeAllCookies(null); prof.webStorage.deleteAllData()
                    }
                    ProfileStore.getInstance().deleteProfile(SECRET_PROFILE_NAME)
                }
            }
        }
        super.onDestroy()
    }

    inner class MihwarJsBridge {
        @JavascriptInterface
        fun onMediaFound(jsonList: String) {
            try {
                val arr = JSONArray(jsonList)
                for (i in 0 until arr.length()) sniffedMedia.add(arr.getString(i))
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun onBlobDownloaded(dataUrl: String, mimeType: String, fileName: String) {
            try {
                val base64Part = dataUrl.substringAfter("base64,", "")
                if (base64Part.isEmpty()) return
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                val safeName = fileName.ifBlank { "mihwar_file_${System.currentTimeMillis()}" }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)?.let { uri ->
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    }
                } else {
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    dir.mkdirs()
                    FileOutputStream(File(dir, safeName)).use { it.write(bytes) }
                }
                dataStore.addDownload(safeName, "blob://local", mimeType)
                runOnUiThread { Toast.makeText(this@MainActivity, "تم حفظ الملف: $safeName", Toast.LENGTH_SHORT).show() }
            } catch (_: Exception) {
                runOnUiThread { Toast.makeText(this@MainActivity, "تعذّر حفظ الملف", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    class QuickIconAdapter(
        private val items: List<QuickSite>,
        private val onClick: (QuickSite) -> Unit,
        private val onLongClick: (QuickSite) -> Unit
    ) : RecyclerView.Adapter<QuickIconAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.ivSiteIcon)
            val label: TextView = v.findViewById(R.id.tvSiteLabel)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_quick_icon, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.label.text = item.title
            holder.icon.setImageResource(
                when (item.iconKey) {
                    "youtube" -> R.drawable.ic_brand_youtube; "google" -> R.drawable.ic_brand_google
                    "x" -> R.drawable.ic_brand_x; "whatsapp" -> R.drawable.ic_brand_whatsapp
                    "github" -> R.drawable.ic_brand_github; "netlify" -> R.drawable.ic_brand_netlify
                    "absher" -> R.drawable.ic_brand_absher; "translate" -> R.drawable.ic_brand_translate
                    "seal" -> R.drawable.ic_brand_seal; "add" -> R.drawable.ic_add
                    else -> R.drawable.ic_brand_globe
                }
            )
            holder.itemView.setOnClickListener { onClick(item) }
            holder.itemView.setOnLongClickListener { onLongClick(item); true }
        }
    }

    class TabGridAdapter(
        private val tabs: List<MihwarTab>,
        private val isActive: (Int) -> Boolean,
        private val onSelect: (Int) -> Unit,
        private val onClose: (Int) -> Unit
    ) : RecyclerView.Adapter<TabGridAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val title: TextView = v.findViewById(R.id.tvTabCardTitle)
            val url: TextView = v.findViewById(R.id.tvTabCardUrl)
            val badge: TextView = v.findViewById(R.id.tvTabCardBadge)
            val close: ImageButton = v.findViewById(R.id.btnCloseTabCard)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_tab_card, parent, false))

        override fun getItemCount(): Int = tabs.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val tab = tabs[position]
            holder.title.text = tab.title
            holder.url.text = tab.url.removePrefix("https://").removePrefix("http://")
            holder.badge.text = when {
                tab.isSecret -> "سري معزول"
                isActive(position) -> "نشط"
                tab.webView == null -> "محفوظ"
                else -> "مفتوح"
            }
            holder.itemView.alpha = if (isActive(position)) 1.0f else 0.88f
            holder.itemView.setOnClickListener { onSelect(position) }
            holder.close.setOnClickListener { onClose(position) }
        }
    }
}
