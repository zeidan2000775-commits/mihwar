package com.mihwar.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.TextWatcher
import android.util.Rational
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.mihwar.browser.databinding.ActivityMainBinding
import org.json.JSONArray
import org.json.JSONObject

data class BrowserTab(
    val id: Long,
    val webView: WebView,
    var title: String = "تبويب جديد",
    var url: String = "",
    val isSecret: Boolean = false,
    var thumbnail: Bitmap? = null
)

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var memoryStore: MihwarMemoryStore
    private lateinit var voiceEngine: MihwarVoiceEngine

    private val tabs = ArrayList<BrowserTab>()
    private var activeTabIndex = -1
    private lateinit var tabAdapter: TabGridAdapter

    private var desktopMode = false
    private var forceDarkWeb = true
    private var backgroundPlay = true
    private var textZoom = 100
    private var ttsRate = 1.0f
    private var lastBadgeUpdateMs = 0L
    private var lastBackPressMs = 0L

    private val sniffedMedia = LinkedHashSet<String>()
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fileUploadCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null

    private val channelId = "mihwar_alerts_v7"

    private val mobileChromeUA =
        "Mozilla/5.0 (Linux; Android 15; SM-S928B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val desktopChromeUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val activeTab: BrowserTab?
        get() = if (activeTabIndex in tabs.indices) tabs[activeTabIndex] else null

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        pendingWebPermissionRequest?.let { req ->
            val allowed = ArrayList<String>()
            req.resources.forEach { res ->
                when (res) {
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                        if (hasPerm(Manifest.permission.RECORD_AUDIO)) allowed.add(res)
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                        if (hasPerm(Manifest.permission.CAMERA)) allowed.add(res)
                    else -> allowed.add(res)
                }
            }
            if (allowed.isNotEmpty()) req.grant(allowed.toTypedArray()) else req.deny()
            pendingWebPermissionRequest = null
        }

        pendingGeoCallback?.let { cb ->
            val ok = hasPerm(Manifest.permission.ACCESS_FINE_LOCATION) ||
                hasPerm(Manifest.permission.ACCESS_COARSE_LOCATION)
            cb.invoke(pendingGeoOrigin, ok, false)
            pendingGeoCallback = null
            pendingGeoOrigin = null
        }

        if (grants[Manifest.permission.POST_NOTIFICATIONS] == true) {
            sendMihwarNotification("مِحْوَر جاهز للعمل", "تم تفعيل الإشعارات بنجاح لمتابعة التنزيلات والتنبيهات.")
        }
    }

    private val voiceSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
            if (!spoken.isNullOrEmpty()) {
                openLiveUrl(spoken, newTab = false, secret = false)
            }
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = fileUploadCallback
        fileUploadCallback = null
        if (callback == null) return@registerForActivityResult

        if (result.resultCode != RESULT_OK || result.data == null) {
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }

        val data = result.data!!
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val insetsCtrl = WindowCompat.getInsetsController(window, window.decorView)
        insetsCtrl.isAppearanceLightStatusBars = false
        insetsCtrl.isAppearanceLightNavigationBars = false

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            view.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = bars.bottom
            )
            WindowInsetsCompat.CONSUMED
        }

        createNotificationChannel()
        requestStartupNotificationPermission()

        memoryStore = MihwarMemoryStore(this)
        AdBlockEngine.loadPersistedStats(memoryStore)
        forceDarkWeb = memoryStore.load("force_dark_web", "true") == "true"

        voiceEngine = MihwarVoiceEngine(this) { speaking ->
            runOnUiThread {
                binding.btnSpeakPage.alpha = if (speaking) 1.0f else 0.78f
                binding.homeWebView.evaluateJavascript(
                    "window.__onNativeSpeakState && window.__onNativeSpeakState($speaking)",
                    null
                )
            }
        }

        setupTabGrid()
        setupHomeWebView()
        setupLiveControls()
        setupBackNavigation()

        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            (activeTab?.webView?.scrollY ?: 0) > 0
        }
        binding.swipeRefresh.setOnRefreshListener {
            activeTab?.webView?.reload() ?: run { binding.swipeRefresh.isRefreshing = false }
        }

        val incomingUrl = intent?.dataString
        if (!incomingUrl.isNullOrBlank()) {
            openLiveUrl(incomingUrl, newTab = true, secret = false)
        }
    }

    private fun setupTabGrid() {
        tabAdapter = TabGridAdapter(
            onSelect = { idx ->
                binding.tabSwitcherOverlay.visibility = View.GONE
                switchToTab(idx)
            },
            onClose = { idx ->
                closeTab(idx)
                tabAdapter.notifyDataSetChanged()
                updateTabHeaderTitle()
                if (tabs.isEmpty()) binding.tabSwitcherOverlay.visibility = View.GONE
            }
        )
        binding.rvTabsGrid.layoutManager = GridLayoutManager(this, 2)
        binding.rvTabsGrid.adapter = tabAdapter

        binding.btnCloseTabOverlay.setOnClickListener {
            binding.tabSwitcherOverlay.visibility = View.GONE
        }
        binding.btnCloseAllTabs.setOnClickListener {
            while (tabs.isNotEmpty()) closeTab(0)
            binding.tabSwitcherOverlay.visibility = View.GONE
        }
        binding.btnNewTabFromGrid.setOnClickListener {
            binding.tabSwitcherOverlay.visibility = View.GONE
            showFlagshipHome()
        }
        binding.btnSecretTabFromGrid.setOnClickListener {
            binding.tabSwitcherOverlay.visibility = View.GONE
            openLiveUrl("https://www.google.com", newTab = true, secret = true)
        }
    }

    private fun captureCurrentTabThumb() {
        val tab = activeTab ?: return
        val wv = tab.webView
        if (wv.width <= 0 || wv.height <= 0) return
        runCatching {
            val scale = 0.35f
            val bmp = Bitmap.createBitmap(
                (wv.width * scale).toInt().coerceAtLeast(1),
                (wv.height * scale).toInt().coerceAtLeast(1),
                Bitmap.Config.RGB_565
            )
            val c = Canvas(bmp)
            c.scale(scale, scale)
            wv.draw(c)
            tab.thumbnail?.recycle()
            tab.thumbnail = bmp
        }
    }

    private fun openVisualTabSwitcher() {
        captureCurrentTabThumb()
        updateTabHeaderTitle()
        tabAdapter.notifyDataSetChanged()
        binding.tabSwitcherOverlay.visibility = View.VISIBLE
    }

    private fun updateTabHeaderTitle() {
        binding.tvTabsHeaderTitle.text = "علامات التبويب (${tabs.size})"
    }

    private fun hasPerm(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        currentFocus?.let { imm.hideSoftInputFromWindow(it.windowToken, 0) }
        binding.etAddress.clearFocus()
        binding.etFindQuery.clearFocus()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "إشعارات متصفح مِحْوَر",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "إشعارات التنزيلات والتنبيهات السريعة لمتصفح مِحْوَر"
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun requestStartupNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasPerm(Manifest.permission.POST_NOTIFICATIONS)) {
            runtimePermissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    private fun sendMihwarNotification(title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasPerm(Manifest.permission.POST_NOTIFICATIONS)) {
            return
        }
        runCatching {
            val notif = NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle(title)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(this).notify((System.currentTimeMillis() % 9000).toInt(), notif)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupHomeWebView() {
        val hwv = binding.homeWebView
        hwv.setBackgroundColor(0xFF070B12.toInt())
        hwv.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        hwv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                offscreenPreRaster = true
            }
        }

        hwv.addJavascriptInterface(object {
            @JavascriptInterface
            fun openUrl(url: String) {
                runOnUiThread { openLiveUrl(url, newTab = false, secret = false) }
            }

            @JavascriptInterface
            fun openSecretUrl(url: String) {
                runOnUiThread { openLiveUrl(url, newTab = true, secret = true) }
            }

            @JavascriptInterface
            fun openTabSwitcher() {
                runOnUiThread { openVisualTabSwitcher() }
            }

            @JavascriptInterface
            fun downloadUrl(url: String, fileName: String) {
                runOnUiThread { startNativeDownload(url, mobileChromeUA, null, null, fileName) }
            }

            @JavascriptInterface
            fun saveMemory(key: String, value: String) {
                memoryStore.save(key, value)
            }

            @JavascriptInterface
            fun loadMemory(key: String): String {
                return memoryStore.load(key, "")
            }

            @JavascriptInterface
            fun speak(text: String, rate: Float) {
                runOnUiThread {
                    val ok = voiceEngine.speak(text, rate)
                    if (!ok) toast("تأكد من تفعيل محرك النطق العربي في إعدادات الجهاز")
                }
            }

            @JavascriptInterface
            fun stopSpeaking() {
                runOnUiThread { voiceEngine.stop() }
            }

            @JavascriptInterface
            fun startVoiceSearch() {
                runOnUiThread { launchVoiceSearch() }
            }

            @JavascriptInterface
            fun openPermissionsDialog() {
                runOnUiThread { showPermissionsManagerDialog() }
            }

            @JavascriptInterface
            fun getBlockedAds(): Int = AdBlockEngine.blockedAds.get()

            @JavascriptInterface
            fun getBlockedTrackers(): Int = AdBlockEngine.blockedTrackers.get()

            @JavascriptInterface
            fun getTabCount(): Int = tabs.size

            @JavascriptInterface
            fun setAdBlockEnabled(enabled: Boolean) {
                AdBlockEngine.enabled = enabled
                memoryStore.save("adblock_enabled", enabled.toString())
            }
        }, "MihwarNative")

        hwv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                syncStatsToHome()
            }
        }
        hwv.webChromeClient = WebChromeClient()
        hwv.loadUrl("file:///android_asset/mihwar_home.html")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(secret: Boolean): WebView {
        val wv = WebView(this)
        wv.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        wv.setBackgroundColor(0xFF070B12.toInt())
        wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(!secret)
        cm.setAcceptThirdPartyCookies(wv, !secret)

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = !secret
            databaseEnabled = !secret
            cacheMode = if (secret) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            userAgentString = if (desktopMode) desktopChromeUA else mobileChromeUA
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            setGeolocationEnabled(true)
            allowFileAccess = true
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            textZoom = this@MainActivity.textZoom
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                offscreenPreRaster = true
            }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, forceDarkWeb)
        }

        wv.addJavascriptInterface(object {
            @JavascriptInterface
            fun onMediaFound(jsonList: String) {
                runCatching {
                    val arr = JSONArray(jsonList)
                    for (i in 0 until arr.length()) sniffedMedia.add(arr.getString(i))
                }
            }
        }, "MihwarBridge")

        wv.setOnLongClickListener {
            val hit = wv.hitTestResult
            val extra = hit.extra ?: return@setOnLongClickListener false
            when (hit.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE,
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    showLinkContextMenu(extra, isImage = hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)
                    true
                }
                WebView.HitTestResult.IMAGE_TYPE -> {
                    showLinkContextMenu(extra, isImage = true)
                    true
                }
                else -> false
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase().orEmpty()
                val full = uri.toString()

                if (scheme == "http" || scheme == "https") {
                    if (AdBlockEngine.isSuspiciousRedirect(full, activeTab?.url.orEmpty())) {
                        throttledBadgeUpdate()
                        runOnUiThread { toast("تم حجب تحويل إعلاني تلقائياً") }
                        return true
                    }
                    return false
                }
                return runCatching {
                    val intent = if (scheme == "intent") {
                        Intent.parseUri(full, Intent.URI_INTENT_SCHEME)
                    } else {
                        Intent(Intent.ACTION_VIEW, uri)
                    }
                    startActivity(intent)
                    true
                }.getOrDefault(true)
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return super.shouldInterceptRequest(view, request)
                if (reqUrl.contains(".mp4") || reqUrl.contains(".m3u8") || reqUrl.contains(".mp3") || reqUrl.contains(".webm")) {
                    sniffedMedia.add(reqUrl)
                }
                if (AdBlockEngine.shouldBlock(reqUrl, activeTab?.url.orEmpty())) {
                    throttledBadgeUpdate()
                    return AdBlockEngine.emptyResponse()
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    val failedUrl = request.url?.toString().orEmpty()
                    val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) error?.description?.toString().orEmpty() else ""
                    val offlineHtml = """
                        <!DOCTYPE html><html lang="ar" dir="rtl"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                        <style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#070B12;color:#F3EFE6;font-family:system-ui,sans-serif;padding:24px;text-align:center}
                        .box{max-width:340px;background:#151E30;border:1px solid rgba(212,184,149,.25);border-radius:22px;padding:24px}
                        h2{margin:0 0 10px;font-size:18px;color:#D4B895}p{margin:0 0 18px;font-size:13px;color:#93A0B4;line-height:1.6}
                        button{background:#D4B895;color:#080D18;border:none;border-radius:12px;padding:11px 20px;font-size:13px;font-weight:700;cursor:pointer;width:100%}</style></head>
                        <body><div class="box"><h2>تعذر تحميل الصفحة</h2><p>تأكد من اتصالك بالإنترنت أو صحة الرابط.<br><small>$desc</small></p>
                        <button onclick="location.href='$failedUrl'">إعادة المحاولة</button></div></body></html>
                    """.trimIndent()
                    view?.loadDataWithBaseURL(failedUrl, offlineHtml, "text/html", "UTF-8", failedUrl)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val tab = tabs.find { it.webView === view }
                if (tab != null && url != null && !url.startsWith("data:")) {
                    tab.url = url
                    tab.title = view?.title?.takeIf { it.isNotBlank() } ?: formatDisplayHost(url)
                }
                if (activeTab?.webView === view) {
                    binding.swipeRefresh.isRefreshing = false
                    binding.progressBar.visibility = View.GONE
                    updateAddressDisplay(tab?.url.orEmpty())
                }
                view?.evaluateJavascript(AdBlockEngine.cosmeticAndSkipJs, null)
                view?.evaluateJavascript(VideoAssistantJs.injectScript, null)
                AdBlockEngine.persistStats(memoryStore)
                updateLiveBadgeOnly()
                if (tab != null && !tab.isSecret && !url.isNullOrBlank() && !url.startsWith("data:")) {
                    val safeTitle = JSONObject.quote(tab.title)
                    val safeUrl = JSONObject.quote(tab.url)
                    binding.homeWebView.evaluateJavascript(
                        "window.__recordNativeVisit && window.__recordNativeVisit($safeTitle, $safeUrl)",
                        null
                    )
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (activeTab?.webView === view) {
                    binding.progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                    binding.progressBar.progress = newProgress
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileUploadCallback?.onReceiveValue(null)
                fileUploadCallback = filePathCallback
                val intent = runCatching {
                    fileChooserParams?.createIntent()
                }.getOrNull() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                return runCatching {
                    fileChooserLauncher.launch(Intent.createChooser(intent, "اختر ملفاً للرفع"))
                    true
                }.onFailure {
                    fileUploadCallback = null
                    toast("تعذر فتح منتقي الملفات")
                }.getOrDefault(false)
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                if (origin == null || callback == null) return
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("طلب صلاحية الموقع")
                    .setMessage("يطلب الموقع ($origin) الوصول إلى موقعك الجغرافي.")
                    .setPositiveButton("سماح") { _, _ ->
                        if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) {
                            callback.invoke(origin, true, false)
                        } else {
                            pendingGeoOrigin = origin
                            pendingGeoCallback = callback
                            runtimePermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        }
                    }
                    .setNegativeButton("رفض") { _, _ -> callback.invoke(origin, false, false) }
                    .show()
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                runOnUiThread {
                    val needed = ArrayList<String>()
                    request.resources.forEach { res ->
                        if (res == PermissionRequest.RESOURCE_AUDIO_CAPTURE && !hasPerm(Manifest.permission.RECORD_AUDIO)) {
                            needed.add(Manifest.permission.RECORD_AUDIO)
                        }
                        if (res == PermissionRequest.RESOURCE_VIDEO_CAPTURE && !hasPerm(Manifest.permission.CAMERA)) {
                            needed.add(Manifest.permission.CAMERA)
                        }
                    }
                    if (needed.isEmpty()) {
                        request.grant(request.resources)
                    } else {
                        pendingWebPermissionRequest = request
                        runtimePermissionLauncher.launch(needed.toTypedArray())
                    }
                }
            }

            // Smart Popunder Shield: blocks ad popups on streaming sites while allowing real links!
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val href = view?.hitTestResult?.extra
                if (href.isNullOrBlank()) {
                    // Almost all streaming video-player overlays spawn blank-href popunders!
                    if (AdBlockEngine.enabled && AdBlockEngine.strictPopupShield) {
                        AdBlockEngine.blockedAds.incrementAndGet()
                        throttledBadgeUpdate()
                        return false
                    }
                } else if (href.startsWith("http://") || href.startsWith("https://")) {
                    if (AdBlockEngine.isSuspiciousRedirect(href, activeTab?.url.orEmpty())) {
                        throttledBadgeUpdate()
                        runOnUiThread { toast("تم حجب نافذة إعلانية منبثقة") }
                        return false
                    }
                    openLiveUrl(href, newTab = true, secret = activeTab?.isSecret ?: false)
                    return false
                }
                return false
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                customView = view
                customViewCallback = callback
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                binding.fullscreenContainer.apply {
                    removeAllViews()
                    addView(view)
                    visibility = View.VISIBLE
                }
            }

            override fun onHideCustomView() {
                binding.fullscreenContainer.removeAllViews()
                binding.fullscreenContainer.visibility = View.GONE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                customViewCallback?.onCustomViewHidden()
                customView = null
            }
        }

        wv.setDownloadListener { url, ua, disp, mime, _ ->
            startNativeDownload(url, ua, disp, mime, "")
        }

        return wv
    }

    private fun showLinkContextMenu(url: String, isImage: Boolean) {
        val options = ArrayList<String>()
        options.add("فتح في تبويب جديد")
        options.add("فتح في الوضع السري")
        options.add("نسخ الرابط")
        if (isImage) options.add("تحميل الصورة")
        options.add("مشاركة الرابط")

        showDarkSheet(url.take(46), options) { chosen ->
            when (chosen) {
                "فتح في تبويب جديد" -> openLiveUrl(url, newTab = true, secret = false)
                "فتح في الوضع السري" -> openLiveUrl(url, newTab = true, secret = true)
                "نسخ الرابط" -> copyTextToClipboard(url, "تم نسخ الرابط")
                "تحميل الصورة" -> startNativeDownload(url, mobileChromeUA, null, "image/*", "")
                "مشاركة الرابط" -> shareText(url)
            }
        }
    }

    // Sleek One UI 7 Dark Bottom Sheet Helper (replaces ugly grey AlertDialogs!)
    private fun showDarkSheet(title: String, items: List<String>, onPick: (String) -> Unit) {
        val dialog = BottomSheetDialog(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_sheet_dark)
            setPadding(42, 36, 42, 48)
        }
        val titleTv = TextView(this).apply {
            text = title
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.mihwar_accent))
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 26)
        }
        container.addView(titleTv)

        items.forEach { label ->
            val row = TextView(this).apply {
                text = label
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.mihwar_text))
                textSize = 14.5f
                setPadding(16, 28, 16, 28)
                setOnClickListener {
                    dialog.dismiss()
                    onPick(label)
                }
            }
            container.addView(row)
        }

        dialog.setContentView(container)
        dialog.show()
    }

    private fun showBrowsingAssistSheet() {
        val tab = activeTab ?: return
        val options = listOf(
            "تلخيص الصفحة (ذكاء محلي مجاني)",
            "ترجمة الصفحة كاملة للعربية",
            if (voiceEngine.isSpeakingNow) "إيقاف القراءة الصوتية" else "قراءة الصفحة بصوت عالٍ",
            "حفظ الصفحة في ذاكرة مِحْوَر"
        )
        showDarkSheet("استكشف معاً — مساعد التصفح", options) { pick ->
            when {
                pick.startsWith("تلخيص") -> runLocalPageSummary()
                pick.startsWith("ترجمة") -> openLiveUrl("https://translate.google.com/translate?sl=auto&tl=ar&u=${Uri.encode(tab.url)}", newTab = false, secret = tab.isSecret)
                pick.contains("القراءة") || pick.contains("قراءة") -> toggleSpeakCurrentPage()
                pick.startsWith("حفظ") -> {
                    val safeTitle = JSONObject.quote(tab.title)
                    val safeUrl = JSONObject.quote(tab.url)
                    binding.homeWebView.evaluateJavascript(
                        "window.__saveQuickMemoryItem && window.__saveQuickMemoryItem($safeTitle, $safeUrl)",
                        null
                    )
                    toast("تم حفظ الصفحة في ذاكرة مِحْوَر")
                }
            }
        }
    }

    private fun runLocalPageSummary() {
        val wv = activeTab?.webView ?: return
        toast("جاري تلخيص النص...")
        wv.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
            val pageText = runCatching { JSONArray("[$raw]").optString(0, "") }.getOrDefault("")
            if (pageText.length < 40) {
                toast("لا يوجد محتوى نصي كافٍ للتلخيص في هذه الصفحة")
                return@evaluateJavascript
            }
            val sentences = pageText.split(Regex("[.!؟\n]+"))
                .map { it.trim() }
                .filter { it.length in 25..240 }
                .distinct()
                .take(4)
            val summary = if (sentences.isEmpty()) pageText.take(420)
            else sentences.joinToString("\n\n• ", prefix = "• ")

            val dialog = BottomSheetDialog(this)
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_sheet_dark)
                setPadding(44, 38, 44, 48)
            }
            box.addView(TextView(this).apply {
                text = "ملخص الصفحة"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.mihwar_accent))
                textSize = 16f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(0, 0, 0, 20)
            })
            box.addView(TextView(this).apply {
                text = summary
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.mihwar_text))
                textSize = 14f
                setLineSpacing(10f, 1.15f)
                setPadding(0, 0, 0, 28)
            })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(TextView(this).apply {
                text = "قراءة الملخص صوتياً"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.mihwar_accent))
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(0, 14, 32, 14)
                setOnClickListener { voiceEngine.speak(summary, ttsRate) }
            })
            actions.addView(TextView(this).apply {
                text = "نسخ الملخص"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.mihwar_ok))
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(0, 14, 24, 14)
                setOnClickListener { copyTextToClipboard(summary, "تم نسخ الملخص") }
            })
            box.addView(actions)
            dialog.setContentView(box)
            dialog.show()
        }
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        activeTabIndex = index
        val tab = tabs[index]
        binding.webViewHost.removeAllViews()
        (tab.webView.parent as? FrameLayout)?.removeView(tab.webView)
        binding.webViewHost.addView(tab.webView)
        binding.liveWebContainer.visibility = View.VISIBLE
        binding.tvSecretBanner.visibility = if (tab.isSecret) View.VISIBLE else View.GONE
        updateAddressDisplay(tab.url)
        updateTabCounters()
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val removed = tabs.removeAt(index)
        binding.webViewHost.removeView(removed.webView)
        removed.thumbnail?.recycle()
        removed.webView.stopLoading()
        removed.webView.destroy()

        if (tabs.isEmpty()) {
            activeTabIndex = -1
            showFlagshipHome()
        } else {
            val nextIdx = (index - 1).coerceAtLeast(0).coerceAtMost(tabs.lastIndex)
            switchToTab(nextIdx)
        }
        updateTabCounters()
    }

    private fun updateTabCounters() {
        val count = tabs.size.coerceAtLeast(1)
        binding.tvTabCountLive.text = count.toString()
        binding.homeWebView.evaluateJavascript(
            "window.__syncTabCount && window.__syncTabCount(${tabs.size})",
            null
        )
    }

    private fun formatDisplayHost(url: String): String {
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        return host.removePrefix("www.").removePrefix("m.").ifBlank { url }
    }

    private fun updateAddressDisplay(url: String) {
        if (!binding.etAddress.hasFocus()) {
            binding.etAddress.setText(formatDisplayHost(url))
        }
    }

    private fun setupLiveControls() {
        binding.etAddress.setOnFocusChangeListener { _, hasFocus ->
            val currentUrl = activeTab?.url.orEmpty()
            if (hasFocus) {
                binding.etAddress.setText(currentUrl)
                binding.etAddress.selectAll()
            } else {
                binding.etAddress.setText(formatDisplayHost(currentUrl))
            }
        }

        binding.etAddress.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                val input = binding.etAddress.text.toString()
                hideKeyboard()
                openLiveUrl(input, newTab = false, secret = activeTab?.isSecret ?: false)
                true
            } else false
        }

        binding.etFindQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                activeTab?.webView?.findAllAsync(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnFindNext.setOnClickListener { activeTab?.webView?.findNext(true) }
        binding.btnFindPrev.setOnClickListener { activeTab?.webView?.findNext(false) }
        binding.btnFindClose.setOnClickListener {
            binding.findBar.visibility = View.GONE
            binding.etFindQuery.setText("")
            activeTab?.webView?.clearMatches()
            hideKeyboard()
        }

        binding.btnBack.setOnClickListener {
            val wv = activeTab?.webView
            if (wv != null && wv.canGoBack()) wv.goBack() else showFlagshipHome()
        }
        binding.btnHome.setOnClickListener { showFlagshipHome() }
        binding.btnBrowsingAssist.setOnClickListener { showBrowsingAssistSheet() }
        binding.btnTabsLive.setOnClickListener { openVisualTabSwitcher() }
        binding.btnVoiceSearchLive.setOnClickListener { launchVoiceSearch() }
        binding.btnSpeakPage.setOnClickListener { toggleSpeakCurrentPage() }
        binding.btnShield.setOnClickListener { showPrivacyDialog() }
        binding.btnVideoAssist.setOnClickListener { showVideoAssistantMenu() }
        binding.btnMenu.setOnClickListener { showQuickMenuSheet() }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.fullscreenContainer.visibility == View.VISIBLE) {
                    customViewCallback?.onCustomViewHidden()
                    return
                }
                if (binding.tabSwitcherOverlay.visibility == View.VISIBLE) {
                    binding.tabSwitcherOverlay.visibility = View.GONE
                    return
                }
                if (binding.findBar.visibility == View.VISIBLE) {
                    binding.findBar.visibility = View.GONE
                    activeTab?.webView?.clearMatches()
                    hideKeyboard()
                    return
                }
                if (binding.liveWebContainer.visibility == View.VISIBLE) {
                    val wv = activeTab?.webView
                    if (wv != null && wv.canGoBack()) {
                        wv.goBack()
                    } else {
                        showFlagshipHome()
                    }
                    return
                }

                binding.homeWebView.evaluateJavascript(
                    "(window.__closeActiveModalIfOpen && window.__closeActiveModalIfOpen()) ? 'closed' : 'none'"
                ) { res ->
                    if (res?.contains("closed") == true) return@evaluateJavascript
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressMs < 2000L) {
                        finish()
                    } else {
                        lastBackPressMs = now
                        toast("اسحب مرة أخرى خلال ثانيتين للخروج من مِحْوَر")
                    }
                }
            }
        })
    }

    private fun openLiveUrl(raw: String, newTab: Boolean, secret: Boolean) {
        val q = raw.trim()
        if (q.isEmpty()) return
        sniffedMedia.clear()
        val url = when {
            q.startsWith("http://") || q.startsWith("https://") -> q
            q.contains(".") && !q.contains(" ") -> "https://$q"
            else -> "https://www.google.com/search?q=${Uri.encode(q)}"
        }

        if (newTab || activeTab == null) {
            val wv = createConfiguredWebView(secret)
            val tab = BrowserTab(System.currentTimeMillis(), wv, formatDisplayHost(url), url, secret)
            tabs.add(tab)
            switchToTab(tabs.lastIndex)
            wv.loadUrl(url)
        } else {
            val tab = activeTab!!
            tab.url = url
            binding.liveWebContainer.visibility = View.VISIBLE
            updateAddressDisplay(url)
            tab.webView.loadUrl(url)
        }
        updateTabCounters()
    }

    private fun showFlagshipHome() {
        captureCurrentTabThumb()
        hideKeyboard()
        binding.findBar.visibility = View.GONE
        binding.liveWebContainer.visibility = View.GONE
        syncStatsToHome()
        updateTabCounters()
    }

    private fun throttledBadgeUpdate() {
        val now = System.currentTimeMillis()
        if (now - lastBadgeUpdateMs > 600) {
            lastBadgeUpdateMs = now
            runOnUiThread { updateLiveBadgeOnly() }
        }
    }

    private fun updateLiveBadgeOnly() {
        val total = AdBlockEngine.blockedAds.get() + AdBlockEngine.blockedTrackers.get()
        binding.tvBlockedBadge.text = total.toString()
    }

    private fun syncStatsToHome() {
        updateLiveBadgeOnly()
        binding.homeWebView.evaluateJavascript(
            "window.__syncNativeStats && window.__syncNativeStats(${AdBlockEngine.blockedAds.get()}, ${AdBlockEngine.blockedTrackers.get()})",
            null
        )
    }

    private fun copyTextToClipboard(text: String, msg: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Mihwar", text))
        toast(msg)
    }

    private fun shareText(text: String) {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(share, "مشاركة عبر"))
    }

    private fun printCurrentPage() {
        val tab = activeTab ?: return
        val pm = getSystemService(Context.PRINT_SERVICE) as PrintManager
        val adapter = tab.webView.createPrintDocumentAdapter(tab.title.take(30))
        pm.print("Mihwar - ${tab.title}", adapter, PrintAttributes.Builder().build())
    }

    private fun showPermissionsManagerDialog() {
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) hasPerm(Manifest.permission.POST_NOTIFICATIONS) else true
        val micOk = hasPerm(Manifest.permission.RECORD_AUDIO)
        val camOk = hasPerm(Manifest.permission.CAMERA)
        val locOk = hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)

        val items = listOf(
            "الإشعارات: ${if (notifOk) "مفعلة" else "اضغط للتفعيل"}",
            "الميكروفون (البحث الصوتي): ${if (micOk) "مفعل" else "اضغط للتفعيل"}",
            "الكاميرا (للمواقع): ${if (camOk) "مفعلة" else "اضغط للتفعيل"}",
            "الموقع الجغرافي: ${if (locOk) "مفعل" else "اضغط للتفعيل"}",
            "اختبار إشعار فوري الآن",
            "فتح إعدادات صلاحيات التطبيق في النظام"
        )
        showDarkSheet("الصلاحيات والإشعارات", items) { pick ->
            when {
                pick.startsWith("الإشعارات") -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    runtimePermissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                } else toast("الإشعارات مفعلة تلقائياً")
                pick.startsWith("الميكروفون") -> runtimePermissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                pick.startsWith("الكاميرا") -> runtimePermissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                pick.startsWith("الموقع") -> runtimePermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                pick.startsWith("اختبار") -> sendMihwarNotification("إشعار تجريبي من مِحْوَر", "نظام الإشعارات والصلاحيات يعمل بأعلى كفاءة.")
                pick.startsWith("فتح إعدادات") -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
        }
    }

    private fun launchVoiceSearch() {
        if (!hasPerm(Manifest.permission.RECORD_AUDIO)) {
            runtimePermissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث للبحث في مِحْوَر...")
        }
        runCatching { voiceSearchLauncher.launch(intent) }
            .onFailure { toast("ميزة البحث الصوتي غير مفعلة على هذا الجهاز") }
    }

    private fun toggleSpeakCurrentPage() {
        if (voiceEngine.isSpeakingNow) {
            voiceEngine.stop()
            toast("تم إيقاف المتحدث الصوتي")
            return
        }
        val wv = activeTab?.webView ?: return
        toast("جاري قراءة الصفحة صوتياً...")
        wv.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
            val text = runCatching { JSONArray("[$raw]").optString(0, "") }.getOrDefault("")
            if (text.length < 15) {
                toast("لا يوجد نص كافٍ للقراءة في هذه الصفحة")
            } else {
                voiceEngine.speak(text, ttsRate)
            }
        }
    }

    private fun startNativeDownload(url: String, ua: String?, disp: String?, mime: String?, customName: String) {
        runCatching {
            val fileName = customName.ifBlank { URLUtil.guessFileName(url, disp, mime) }
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                if (!mime.isNullOrBlank()) setMimeType(mime)
                if (!ua.isNullOrBlank()) addRequestHeader("User-Agent", ua)
                setTitle(fileName)
                setDescription("جاري التنزيل عبر متصفح مِحْوَر")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Mihwar/$fileName")
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(req)
            toast("بدأ تنزيل: $fileName")
            sendMihwarNotification("بدأ التنزيل", fileName)
        }.onFailure { toast("تعذر بدء التنزيل") }
    }

    private fun showPrivacyDialog() {
        val currentUrl = activeTab?.url.orEmpty()
        val host = runCatching { Uri.parse(currentUrl).host }.getOrNull().orEmpty()
        val isWhitelisted = AdBlockEngine.whitelist.contains(host)
        val items = listOf(
            if (AdBlockEngine.enabled) "إيقاف مانع الإعلانات مؤقتاً" else "تفعيل مانع الإعلانات",
            if (AdBlockEngine.strictPopupShield) "حظر النوافذ المنبثقة والتحويلات: مفعل" else "حظر النوافذ المنبثقة والتحويلات: متوقف",
            if (isWhitelisted) "إزالة $host من الاستثناءات" else "استثناء $host من الحجب"
        )
        showDarkSheet("درع مِحْوَر (${AdBlockEngine.blockedAds.get()} إعلان • ${AdBlockEngine.blockedTrackers.get()} متتبع)", items) { pick ->
            when {
                pick.contains("مانع الإعلانات") -> AdBlockEngine.enabled = !AdBlockEngine.enabled
                pick.contains("النوافذ المنبثقة") -> AdBlockEngine.strictPopupShield = !AdBlockEngine.strictPopupShield
                else -> if (host.isNotEmpty()) {
                    if (isWhitelisted) AdBlockEngine.whitelist.remove(host)
                    else AdBlockEngine.whitelist.add(host)
                }
            }
            activeTab?.webView?.reload()
        }
    }

    private fun showVideoAssistantMenu() {
        val wv = activeTab?.webView ?: return
        val items = listOf(
            "تشغيل صورة داخل صورة (PiP)",
            if (backgroundPlay) "تشغيل الصوت بالخلفية: مفعل" else "تشغيل الصوت بالخلفية: متوقف",
            "تحميل الوسائط المكتشفة (${sniffedMedia.size}) / إرسال لـ Seal",
            "تقديم الفيديو +10 ثوانٍ",
            "ترجيع الفيديو -10 ثوانٍ",
            "سرعة الفيديو 1.25x",
            "سرعة الفيديو 1.5x",
            "سرعة الفيديو 2.0x",
            "سرعة طبيعية 1.0x",
            "تبديل ملء الشاشة (Fit / Fill)"
        )
        showDarkSheet("مساعد الفيديو الاحترافي", items) { pick ->
            when {
                pick.contains("PiP") -> enterPipNow()
                pick.contains("بالخلفية") -> {
                    backgroundPlay = !backgroundPlay
                    toast(if (backgroundPlay) "تم تفعيل التشغيل بالخلفية" else "تم إيقاف التشغيل بالخلفية")
                }
                pick.contains("تحميل الوسائط") -> showMediaSnifferDialog()
                pick.contains("+10") -> wv.evaluateJavascript(VideoAssistantJs.seekByJs(10), null)
                pick.contains("-10") -> wv.evaluateJavascript(VideoAssistantJs.seekByJs(-10), null)
                pick.contains("1.25x") -> wv.evaluateJavascript(VideoAssistantJs.setPlaybackRateJs(1.25), null)
                pick.contains("1.5x") -> wv.evaluateJavascript(VideoAssistantJs.setPlaybackRateJs(1.5), null)
                pick.contains("2.0x") -> wv.evaluateJavascript(VideoAssistantJs.setPlaybackRateJs(2.0), null)
                pick.contains("1.0x") -> wv.evaluateJavascript(VideoAssistantJs.setPlaybackRateJs(1.0), null)
                pick.contains("Fit") -> wv.evaluateJavascript(VideoAssistantJs.toggleFitJs, null)
            }
        }
    }

    private fun showMediaSnifferDialog() {
        val list = sniffedMedia.toList()
        val currentUrl = activeTab?.url.orEmpty()
        val options = ArrayList<String>()
        options.add("مشاركة الرابط لتطبيق Seal (تحميل يوتيوب وتيك توك)")
        list.forEachIndexed { idx, u -> options.add("تحميل مباشر #${idx + 1}: ${u.take(44)}...") }
        showDarkSheet("تحميل الوسائط (${list.size} ملف مكتشف)", options) { pick ->
            if (pick.startsWith("مشاركة")) {
                shareText(currentUrl)
            } else {
                val idx = options.indexOf(pick) - 1
                if (idx in list.indices) startNativeDownload(list[idx], mobileChromeUA, null, "video/mp4", "")
            }
        }
    }

    private fun showQuickMenuSheet() {
        val tab = activeTab ?: return
        val wv = tab.webView
        val items = listOf(
            "العثور على الصفحة",
            "نسخ رابط الصفحة",
            "مشاركة الصفحة",
            "تقدم للصفحة التالية",
            "تثبيت الموقع في الرئيسية",
            "حفظ الصفحة في ذاكرة مِحْوَر",
            if (desktopMode) "العودة لعرض الجوال" else "موقع سطح المكتب (Desktop)",
            if (forceDarkWeb) "المواقع الداكنة الإجبارية: مفعل" else "المواقع الداكنة الإجبارية: متوقف",
            "طباعة / حفظ كـ PDF",
            "الصلاحيات والإشعارات",
            "سرعة المتحدث الصوتي: ${ttsRate}x (تبديل)",
            "حجم النص ($textZoom% -> +15%)",
            "إعادة حجم النص 100%",
            "تحديث الصفحة",
            "مسح الكوكيز والكاش"
        )
        showDarkSheet("قائمة مِحْوَر السريعة", items) { pick ->
            when {
                pick == "العثور على الصفحة" -> {
                    binding.findBar.visibility = View.VISIBLE
                    binding.etFindQuery.requestFocus()
                }
                pick == "نسخ رابط الصفحة" -> copyTextToClipboard(tab.url, "تم نسخ الرابط")
                pick == "مشاركة الصفحة" -> shareText(tab.url)
                pick == "تقدم للصفحة التالية" -> if (wv.canGoForward()) wv.goForward() else toast("لا توجد صفحة تالية")
                pick == "تثبيت الموقع في الرئيسية" -> {
                    val title = JSONObject.quote(tab.title)
                    val url = JSONObject.quote(tab.url)
                    binding.homeWebView.evaluateJavascript("window.__pinSiteToHome && window.__pinSiteToHome($title, $url)", null)
                    toast("تم تثبيت الموقع في الرئيسية")
                }
                pick == "حفظ الصفحة في ذاكرة مِحْوَر" -> {
                    val title = JSONObject.quote(tab.title)
                    val url = JSONObject.quote(tab.url)
                    binding.homeWebView.evaluateJavascript("window.__saveQuickMemoryItem && window.__saveQuickMemoryItem($title, $url)", null)
                    toast("تم حفظ الصفحة في ذاكرة مِحْوَر")
                }
                pick.contains("سطح المكتب") || pick.contains("الجوال") -> {
                    desktopMode = !desktopMode
                    wv.settings.userAgentString = if (desktopMode) desktopChromeUA else mobileChromeUA
                    wv.reload()
                }
                pick.contains("المواقع الداكنة") -> {
                    forceDarkWeb = !forceDarkWeb
                    memoryStore.save("force_dark_web", forceDarkWeb.toString())
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                        tabs.forEach { WebSettingsCompat.setAlgorithmicDarkeningAllowed(it.webView.settings, forceDarkWeb) }
                    }
                    wv.reload()
                }
                pick.contains("PDF") -> printCurrentPage()
                pick == "الصلاحيات والإشعارات" -> showPermissionsManagerDialog()
                pick.contains("سرعة المتحدث") -> {
                    ttsRate = when {
                        ttsRate < 1.0f -> 1.0f
                        ttsRate < 1.25f -> 1.25f
                        ttsRate < 1.5f -> 1.5f
                        else -> 0.85f
                    }
                    toast("سرعة المتحدث الصوتي: ${ttsRate}x")
                }
                pick.contains("+15%") -> {
                    textZoom = (textZoom + 15).coerceAtMost(175)
                    wv.settings.textZoom = textZoom
                }
                pick.contains("100%") -> {
                    textZoom = 100
                    wv.settings.textZoom = 100
                }
                pick == "تحديث الصفحة" -> wv.reload()
                pick == "مسح الكوكيز والكاش" -> {
                    CookieManager.getInstance().removeAllCookies(null)
                    wv.clearCache(true)
                    toast("تم مسح بيانات التصفح")
                }
            }
        }
    }

    private fun enterPipNow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterPictureInPictureMode(
                PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
            )
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        binding.liveBottomBar.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
    }

    override fun onPause() {
        super.onPause()
        AdBlockEngine.persistStats(memoryStore)
        CookieManager.getInstance().flush()
        if (!backgroundPlay) activeTab?.webView?.onPause()
    }

    override fun onResume() {
        super.onResume()
        activeTab?.webView?.onResume()
    }

    override fun onDestroy() {
        voiceEngine.shutdown()
        tabs.forEach {
            it.thumbnail?.recycle()
            it.webView.destroy()
        }
        tabs.clear()
        super.onDestroy()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    inner class TabGridAdapter(
        private val onSelect: (Int) -> Unit,
        private val onClose: (Int) -> Unit
    ) : RecyclerView.Adapter<TabGridAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvTitle: TextView = view.findViewById(R.id.tvCardTitle)
            val ivThumb: ImageView = view.findViewById(R.id.ivCardThumb)
            val btnClose: ImageButton = view.findViewById(R.id.btnCardClose)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_tab_card, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = tabs.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val tab = tabs[position]
            holder.tvTitle.text = if (tab.isSecret) "[سري] ${tab.title}" else tab.title
            if (tab.thumbnail != null && !tab.thumbnail!!.isRecycled) {
                holder.ivThumb.setImageBitmap(tab.thumbnail)
            } else {
                holder.ivThumb.setImageDrawable(null)
            }
            holder.itemView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onSelect(pos)
            }
            holder.btnClose.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onClose(pos)
            }
        }
    }
}
