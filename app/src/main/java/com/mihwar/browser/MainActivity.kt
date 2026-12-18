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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.TextWatcher
import android.util.Rational
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.FrameLayout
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
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.mihwar.browser.databinding.ActivityMainBinding
import org.json.JSONArray
import org.json.JSONObject

data class BrowserTab(
    val id: Long,
    val webView: WebView,
    var title: String = "تبويب جديد",
    var url: String = "",
    val isSecret: Boolean = false
)

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var memoryStore: MihwarMemoryStore
    private lateinit var voiceEngine: MihwarVoiceEngine

    private val tabs = ArrayList<BrowserTab>()
    private var activeTabIndex = -1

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

    private val channelId = "mihwar_alerts_v6"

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

        setupHomeWebView()
        setupLiveControls()
        setupBackNavigation()

        // Smart Pull-to-Refresh: NEVER steals scrolling unless page is at exact top!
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
                runOnUiThread { showTabSwitcherDialog() }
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
            javaScriptCanOpenWindowsAutomatically = true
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

        // Real-User Long-Press Context Menu on Links & Images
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
                    if (AdBlockEngine.shouldBlock(full, activeTab?.url.orEmpty())) {
                        throttledBadgeUpdate()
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
                        <style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#070B12;color:#F2ECE1;font-family:system-ui,sans-serif;padding:24px;text-align:center}
                        .box{max-width:340px;background:#121B2B;border:1px solid rgba(212,184,149,.25);border-radius:20px;padding:24px}
                        h2{margin:0 0 10px;font-size:18px;color:#D4B895}p{margin:0 0 18px;font-size:13px;color:#98A3B6;line-height:1.6}
                        button{background:#D4B895;color:#090E18;border:none;border-radius:12px;padding:11px 20px;font-size:13px;font-weight:700;cursor:pointer;width:100%}</style></head>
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

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val href = view?.hitTestResult?.extra
                if (!href.isNullOrBlank() && (href.startsWith("http://") || href.startsWith("https://"))) {
                    if (!AdBlockEngine.shouldBlock(href, activeTab?.url.orEmpty())) {
                        openLiveUrl(href, newTab = true, secret = activeTab?.isSecret ?: false)
                    }
                    return false
                }
                val tempWebView = WebView(this@MainActivity)
                tempWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                        val u = req?.url?.toString()
                        if (!u.isNullOrBlank() && !AdBlockEngine.shouldBlock(u, activeTab?.url.orEmpty())) {
                            openLiveUrl(u, newTab = true, secret = activeTab?.isSecret ?: false)
                        }
                        tempWebView.destroy()
                        return true
                    }
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                transport.webView = tempWebView
                resultMsg.sendToTarget()
                return true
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

        AlertDialog.Builder(this)
            .setTitle(url.take(52))
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "فتح في تبويب جديد" -> openLiveUrl(url, newTab = true, secret = false)
                    "فتح في الوضع السري" -> openLiveUrl(url, newTab = true, secret = true)
                    "نسخ الرابط" -> {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("URL", url))
                        toast("تم نسخ الرابط")
                    }
                    "تحميل الصورة" -> startNativeDownload(url, mobileChromeUA, null, "image/*", "")
                    "مشاركة الرابط" -> {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, url)
                        }
                        startActivity(Intent.createChooser(share, "مشاركة عبر"))
                    }
                }
            }.show()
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

    private fun showTabSwitcherDialog() {
        val items = ArrayList<String>()
        tabs.forEachIndexed { idx, t ->
            val prefix = if (t.isSecret) "[سري] " else ""
            val activeMark = if (idx == activeTabIndex && binding.liveWebContainer.visibility == View.VISIBLE) "• " else ""
            items.add("$activeMark$prefix${t.title.take(34)}")
        }
        items.add("+ تبويب جديد (الرئيسية)")
        items.add("+ تبويب سري جديد (Google)")
        if (tabs.isNotEmpty()) items.add("إغلاق التبويب الحالي")
        if (tabs.size > 1) items.add("إغلاق جميع التبويبات")

        AlertDialog.Builder(this)
            .setTitle("التبويبات المفتوحة (${tabs.size})")
            .setItems(items.toTypedArray()) { _, which ->
                when {
                    which < tabs.size -> switchToTab(which)
                    items[which] == "+ تبويب جديد (الرئيسية)" -> showFlagshipHome()
                    items[which] == "+ تبويب سري جديد (Google)" -> openLiveUrl("https://www.google.com", newTab = true, secret = true)
                    items[which] == "إغلاق التبويب الحالي" -> if (activeTabIndex in tabs.indices) closeTab(activeTabIndex)
                    items[which] == "إغلاق جميع التبويبات" -> {
                        while (tabs.isNotEmpty()) closeTab(0)
                    }
                }
            }.show()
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
        // Expand full URL on focus, show crisp domain when unfocused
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

        // Inline Find-in-Page controls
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
        binding.btnTabsLive.setOnClickListener { showTabSwitcherDialog() }
        binding.btnVoiceSearchLive.setOnClickListener { launchVoiceSearch() }
        binding.btnSpeakPage.setOnClickListener { toggleSpeakCurrentPage() }
        binding.btnCopyUrl.setOnClickListener {
            val url = activeTab?.url.orEmpty()
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("URL", url))
            toast("تم نسخ الرابط")
        }
        binding.btnShield.setOnClickListener { showPrivacyDialog() }
        binding.btnVideoAssist.setOnClickListener { showVideoAssistantMenu() }
        binding.btnMediaSniffer.setOnClickListener { showMediaSnifferDialog() }
        binding.btnMenu.setOnClickListener { showQuickMenuDialog() }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.fullscreenContainer.visibility == View.VISIBLE) {
                    customViewCallback?.onCustomViewHidden()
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

    private fun showPermissionsManagerDialog() {
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) hasPerm(Manifest.permission.POST_NOTIFICATIONS) else true
        val micOk = hasPerm(Manifest.permission.RECORD_AUDIO)
        val camOk = hasPerm(Manifest.permission.CAMERA)
        val locOk = hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)

        val items = arrayOf(
            "الإشعارات: ${if (notifOk) "مفعلة" else "اضغط للتفعيل"}",
            "الميكروفون (البحث الصوتي): ${if (micOk) "مفعل" else "اضغط للتفعيل"}",
            "الكاميرا (للمواقع): ${if (camOk) "مفعلة" else "اضغط للتفعيل"}",
            "الموقع الجغرافي: ${if (locOk) "مفعل" else "اضغط للتفعيل"}",
            "اختبار إشعار فوري الآن",
            "فتح إعدادات صلاحيات التطبيق في النظام"
        )
        AlertDialog.Builder(this)
            .setTitle("الصلاحيات والإشعارات")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        runtimePermissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    } else toast("الإشعارات مفعلة تلقائياً على هذا الإصدار")
                    1 -> runtimePermissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                    2 -> runtimePermissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                    3 -> runtimePermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    4 -> sendMihwarNotification("إشعار تجريبي من مِحْوَر", "نظام الإشعارات والصلاحيات يعمل بأعلى كفاءة.")
                    5 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                }
            }.show()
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
            val text = runCatching { JSONObject("{"t":$raw}").getString("t") }.getOrDefault("")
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
        val items = arrayOf(
            if (AdBlockEngine.enabled) "إيقاف مانع الإعلانات مؤقتاً" else "تفعيل مانع الإعلانات",
            if (isWhitelisted) "إزالة $host من الاستثناءات" else "استثناء $host من الحجب"
        )
        AlertDialog.Builder(this)
            .setTitle("درع مِحْوَر (${AdBlockEngine.blockedAds.get()} إعلان • ${AdBlockEngine.blockedTrackers.get()} متتبع)")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> AdBlockEngine.enabled = !AdBlockEngine.enabled
                    1 -> if (host.isNotEmpty()) {
                        if (isWhitelisted) AdBlockEngine.whitelist.remove(host)
                        else AdBlockEngine.whitelist.add(host)
                    }
                }
                activeTab?.webView?.reload()
            }.show()
    }

    private fun showVideoAssistantMenu() {
        val wv = activeTab?.webView ?: return
        val items = arrayOf(
            "تشغيل صورة داخل صورة (PiP)",
            if (backgroundPlay) "تشغيل الصوت بالخلفية: مفعل" else "تشغيل الصوت بالخلفية: متوقف",
            "تقديم الفيديو +10 ثوانٍ",
            "ترجيع الفيديو -10 ثوانٍ",
            "سرعة الفيديو 1.25x",
            "سرعة الفيديو 1.5x",
            "سرعة الفيديو 2.0x",
            "سرعة طبيعية 1.0x",
            "تبديل ملء الشاشة (Fit / Fill)"
        )
        AlertDialog.Builder(this)
            .setTitle("مساعد الفيديو الاحترافي")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> enterPipNow()
                    1 -> {
                        backgroundPlay = !backgroundPlay
                        toast(if (backgroundPlay) "تم تفعيل التشغيل بالخلفية" else "تم إيقاف التشغيل بالخلفية")
                    }
                    2 -> wv.evaluateJavascript(VideoAssistantJs.seekByJs(10), null)
                    3 -> wv.evaluateJavascript(VideoAssistantJs.seekByJs(-10), null)
                    4 -> wv.evaluateJavascript(VideoAssistantJs.setPlaybackRateJs(1.25), null)
                    5 -> wv.evaluateJavascript(VideoAssistantJs.setPlaybackRateJs(1.5), null)
                    6 -> wv.evaluateJavascript(VideoAssistantJs.setPlaybackRateJs(2.0), null)
                    7 -> wv.evaluateJavascript(VideoAssistantJs.setPlaybackRateJs(1.0), null)
                    8 -> wv.evaluateJavascript(VideoAssistantJs.toggleFitJs, null)
                }
            }.show()
    }

    private fun showMediaSnifferDialog() {
        val list = sniffedMedia.toList()
        val currentUrl = activeTab?.url.orEmpty()
        val options = ArrayList<String>()
        options.add("مشاركة الرابط لتطبيق Seal (تحميل يوتيوب وتيك توك)")
        list.forEachIndexed { idx, u -> options.add("تحميل مباشر #${idx + 1}: ${u.take(48)}...") }
        AlertDialog.Builder(this)
            .setTitle("تحميل الوسائط (${list.size} ملف مكتشف)")
            .setItems(options.toTypedArray()) { _, which ->
                if (which == 0) {
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, currentUrl)
                    }
                    startActivity(Intent.createChooser(share, "اختر تطبيق Seal أو مدير التنزيل"))
                } else {
                    startNativeDownload(list[which - 1], mobileChromeUA, null, "video/mp4", "")
                }
            }.show()
    }

    private fun showQuickMenuDialog() {
        val tab = activeTab ?: return
        val wv = tab.webView
        val items = arrayOf(
            "البحث داخل الصفحة",
            "تقدم للصفحة التالية (Forward)",
            "تثبيت الموقع في الرئيسية",
            "حفظ الصفحة في ذاكرة مِحْوَر",
            if (desktopMode) "العودة لعرض الجوال" else "طلب موقع سطح المكتب (Desktop)",
            if (forceDarkWeb) "الوضع الداكن الإجباري للمواقع: مفعل" else "الوضع الداكن الإجباري للمواقع: متوقف",
            "ترجمة الصفحة كاملة للعربية",
            "الصلاحيات والإشعارات",
            "سرعة المتحدث الصوتي: ${ttsRate}x (تبديل)",
            "تكبير الخط ($textZoom% -> +15%)",
            "إعادة حجم الخط 100%",
            "تحديث الصفحة",
            "مسح الكوكيز والكاش"
        )
        AlertDialog.Builder(this)
            .setTitle("القائمة السريعة")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        binding.findBar.visibility = View.VISIBLE
                        binding.etFindQuery.requestFocus()
                    }
                    1 -> if (wv.canGoForward()) wv.goForward() else toast("لا توجد صفحة تالية")
                    2 -> {
                        val title = JSONObject.quote(tab.title)
                        val url = JSONObject.quote(tab.url)
                        binding.homeWebView.evaluateJavascript(
                            "window.__pinSiteToHome && window.__pinSiteToHome($title, $url)",
                            null
                        )
                        toast("تم تثبيت الموقع في الرئيسية")
                    }
                    3 -> {
                        val title = JSONObject.quote(tab.title)
                        val url = JSONObject.quote(tab.url)
                        binding.homeWebView.evaluateJavascript(
                            "window.__saveQuickMemoryItem && window.__saveQuickMemoryItem($title, $url)",
                            null
                        )
                        toast("تم حفظ الصفحة في ذاكرة مِحْوَر")
                    }
                    4 -> {
                        desktopMode = !desktopMode
                        wv.settings.userAgentString = if (desktopMode) desktopChromeUA else mobileChromeUA
                        wv.reload()
                    }
                    5 -> {
                        forceDarkWeb = !forceDarkWeb
                        memoryStore.save("force_dark_web", forceDarkWeb.toString())
                        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                            tabs.forEach { WebSettingsCompat.setAlgorithmicDarkeningAllowed(it.webView.settings, forceDarkWeb) }
                        }
                        wv.reload()
                    }
                    6 -> openLiveUrl("https://translate.google.com/translate?sl=auto&tl=ar&u=${Uri.encode(tab.url)}", newTab = false, secret = tab.isSecret)
                    7 -> showPermissionsManagerDialog()
                    8 -> {
                        ttsRate = when {
                            ttsRate < 1.0f -> 1.0f
                            ttsRate < 1.25f -> 1.25f
                            ttsRate < 1.5f -> 1.5f
                            else -> 0.85f
                        }
                        toast("سرعة المتحدث الصوتي: ${ttsRate}x")
                    }
                    9 -> {
                        textZoom = (textZoom + 15).coerceAtMost(175)
                        wv.settings.textZoom = textZoom
                    }
                    10 -> {
                        textZoom = 100
                        wv.settings.textZoom = 100
                    }
                    11 -> wv.reload()
                    12 -> {
                        CookieManager.getInstance().removeAllCookies(null)
                        wv.clearCache(true)
                        toast("تم مسح بيانات التصفح")
                    }
                }
            }.show()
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
        tabs.forEach { it.webView.destroy() }
        tabs.clear()
        super.onDestroy()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
