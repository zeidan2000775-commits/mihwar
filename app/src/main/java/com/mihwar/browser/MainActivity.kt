package com.mihwar.browser

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Rational
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewAssetLoader
import com.mihwar.browser.databinding.ActivityMainBinding
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val homeAssetLoader by lazy {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
    }
    private var currentLiveUrl: String = ""
    private var desktopMode = false
    private var backgroundPlay = true
    private var textZoom = 100
    private val sniffedMedia = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private val desktopUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupHomeFlagshipWebView()
        setupLiveBrowserWebView()
        setupLiveControls()
        setupBackNavigation()

        val incomingUrl = intent?.dataString
        if (!incomingUrl.isNullOrBlank()) {
            openLiveUrl(incomingUrl)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupHomeFlagshipWebView() {
        val hwv = binding.homeWebView
        hwv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        hwv.addJavascriptInterface(object {
            @JavascriptInterface
            fun openUrl(url: String) {
                runOnUiThread {
                    if (isTrustedHomeOrigin()) openLiveUrl(url)
                }
            }

            @JavascriptInterface
            fun downloadUrl(url: String, fileName: String) {
                runOnUiThread {
                    if (isTrustedHomeOrigin()) startNativeDownload(url, null, null, null, fileName)
                }
            }
        }, "MihwarNative")

        hwv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest
            ): WebResourceResponse? = homeAssetLoader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest
            ): Boolean {
                val uri = request.url
                return when (uri.scheme?.lowercase()) {
                    "http", "https" -> { openLiveUrl(uri.toString()); true }
                    else -> true
                }
            }
        }
        hwv.webChromeClient = WebChromeClient()
        hwv.loadUrl("https://appassets.androidplatform.net/assets/mihwar_home.html")
    }

    private fun isTrustedHomeOrigin(): Boolean {
        val uri = runCatching { Uri.parse(binding.homeWebView.url ?: "") }.getOrNull() ?: return false
        return uri.scheme == "https" && uri.host == "appassets.androidplatform.net"
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupLiveBrowserWebView() {
        val wv = binding.liveWebView
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        wv.addJavascriptInterface(object {
            @JavascriptInterface
            fun onMediaFound(jsonList: String) {
                runCatching {
                    val arr = JSONArray(jsonList)
                    runOnUiThread {
                        for (i in 0 until minOf(arr.length(), 100)) {
                            val mediaUrl = arr.optString(i)
                            val uri = Uri.parse(mediaUrl)
                            if ((uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrBlank()) {
                                if (sniffedMedia.size < 100) sniffedMedia.add(mediaUrl)
                            }
                        }
                    }
                }
            }
        }, "MihwarBridge")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return super.shouldInterceptRequest(view, request)
                if (reqUrl.contains(".mp4") || reqUrl.contains(".m3u8") || reqUrl.contains(".mp3")) {
                    sniffedMedia.add(reqUrl)
                }
                if (AdBlockEngine.shouldBlock(reqUrl, currentLiveUrl)) {
                    runOnUiThread { updateBlockedBadges() }
                    return AdBlockEngine.emptyResponse()
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                binding.swipeRefresh.isRefreshing = false
                binding.progressBar.visibility = View.GONE
                val current = url ?: return
                currentLiveUrl = current
                binding.etAddress.setText(current)
                view?.evaluateJavascript(AdBlockEngine.cosmeticAndSkipJs, null)
                view?.evaluateJavascript(VideoAssistantJs.injectScript, null)
                updateBlockedBadges()
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                binding.progressBar.progress = newProgress
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                customView = view
                customViewCallback = callback
                binding.fullscreenContainer.apply {
                    removeAllViews()
                    addView(view)
                    visibility = View.VISIBLE
                }
            }

            override fun onHideCustomView() {
                binding.fullscreenContainer.removeAllViews()
                binding.fullscreenContainer.visibility = View.GONE
                customViewCallback?.onCustomViewHidden()
                customView = null
            }
        }

        wv.setDownloadListener { url, ua, disp, mime, _ ->
            startNativeDownload(url, ua, disp, mime, "")
        }

        binding.swipeRefresh.setOnRefreshListener { wv.reload() }
    }

    private fun setupLiveControls() {
        binding.etAddress.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                openLiveUrl(binding.etAddress.text.toString())
                true
            } else false
        }

        binding.btnBack.setOnClickListener {
            if (binding.liveWebView.canGoBack()) binding.liveWebView.goBack() else showFlagshipHome()
        }
        binding.btnHome.setOnClickListener { showFlagshipHome() }
        binding.btnCopyUrl.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("URL", currentLiveUrl))
            toast("تم نسخ الرابط")
        }
        binding.btnShield.setOnClickListener { showPrivacyDialog() }
        binding.btnAssist.setOnClickListener { runBrowsingAssist() }
        binding.btnVideoAssist.setOnClickListener { showVideoAssistantMenu() }
        binding.btnMediaSniffer.setOnClickListener { showMediaSnifferDialog() }
        binding.btnMenu.setOnClickListener { showQuickMenuDialog() }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.fullscreenContainer.visibility == View.VISIBLE) {
                    customViewCallback?.onCustomViewHidden()
                } else if (binding.liveWebContainer.visibility == View.VISIBLE) {
                    if (binding.liveWebView.canGoBack()) binding.liveWebView.goBack()
                    else showFlagshipHome()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun openLiveUrl(raw: String) {
        val q = raw.trim()
        if (q.isEmpty()) return
        sniffedMedia.clear()
        val url = when {
            q.startsWith("http://") || q.startsWith("https://") -> q
            q.contains(".") && !q.contains(" ") -> "https://$q"
            else -> "https://www.google.com/search?q=${Uri.encode(q)}"
        }
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return
        if ((parsed.scheme != "http" && parsed.scheme != "https") || parsed.host.isNullOrBlank()) {
            toast("الرابط غير صالح")
            return
        }
        currentLiveUrl = url
        binding.etAddress.setText(url)
        binding.liveWebContainer.visibility = View.VISIBLE
        binding.liveWebView.loadUrl(url)
    }

    private fun showFlagshipHome() {
        binding.liveWebContainer.visibility = View.GONE
        updateBlockedBadges()
    }

    private fun updateBlockedBadges() {
        val total = AdBlockEngine.blockedAds + AdBlockEngine.blockedTrackers
        binding.tvBlockedBadge.text = total.toString()
        binding.homeWebView.evaluateJavascript(
            "window.__syncNativeStats && window.__syncNativeStats(${AdBlockEngine.blockedAds}, ${AdBlockEngine.blockedTrackers})",
            null
        )
    }

    private fun startNativeDownload(url: String, ua: String?, disp: String?, mime: String?, customName: String) {
        val parsedUrl = runCatching { Uri.parse(url) }.getOrNull()
        if (parsedUrl == null || (parsedUrl.scheme != "http" && parsedUrl.scheme != "https") || parsedUrl.host.isNullOrBlank()) {
            toast("رابط التنزيل غير صالح")
            return
        }
        runCatching {
            val requestedName = customName.ifBlank { URLUtil.guessFileName(url, disp, mime) }
            val fileName = requestedName.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("[\\\\:*?\"<>|]"), "_").take(180).ifBlank { "download" }
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                if (!mime.isNullOrBlank()) setMimeType(mime)
                if (!ua.isNullOrBlank()) addRequestHeader("User-Agent", ua)
                setTitle(fileName)
                setDescription("جاري التنزيل عبر متصفح مِحْوَر")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Mihwar/$fileName")
            }
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            toast("بدأ التنزيل في Downloads/Mihwar")
        }.onFailure {
            toast("تعذر التنزيل المباشر — استخدم مشاركة الرابط لتطبيق Seal")
        }
    }

    private fun showVideoAssistantMenu() {
        val opts = arrayOf(
            "تقديم +10 ثوانٍ", "رجوع -10 ثوانٍ", "تسريع 1.5x", "تسريع 2.0x",
            "سرعة عادية 1.0x", "تبديل مقاس الفيديو", "نافذة عائمة (PiP)",
            "التشغيل في الخلفية (${if (backgroundPlay) "مفعّل" else "متوقف"})"
        )
        AlertDialog.Builder(this)
            .setTitle("مساعد الفيديو — مِحْوَر")
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> runVideoJs("skip", "10")
                    1 -> runVideoJs("skip", "-10")
                    2 -> runVideoJs("speed", "1.5")
                    3 -> runVideoJs("speed", "2.0")
                    4 -> runVideoJs("speed", "1.0")
                    5 -> runVideoJs("fit", "0")
                    6 -> enterPipIfSupported()
                    7 -> { backgroundPlay = !backgroundPlay; toast(if (backgroundPlay) "تم تفعيل التشغيل الخلفي" else "تم إيقاف التشغيل الخلفي") }
                }
            }.show()
    }

    private fun runVideoJs(action: String, value: String) {
        binding.liveWebView.evaluateJavascript("window.__mihwarVideoAction && window.__mihwarVideoAction('$action', $value)") { res ->
            toast(res?.removeSurrounding("\"")?.replace("\\\"", "\"") ?: "تم")
        }
    }

    private fun enterPipIfSupported() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        } else toast("النافذة العائمة تتطلب أندرويد 8 أو أحدث")
    }

    private fun showMediaSnifferDialog() {
        val items = mutableListOf("مشاركة الرابط لتطبيق Seal (ليوتيوب وتيك توك)")
        synchronized(sniffedMedia) { items.addAll(sniffedMedia.toList()) }
        AlertDialog.Builder(this)
            .setTitle("مكتشف الوسائط (${sniffedMedia.size})")
            .setItems(items.toTypedArray()) { _, idx ->
                if (idx == 0) {
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, currentLiveUrl)
                    }
                    startActivity(Intent.createChooser(share, "أرسل الرابط إلى Seal"))
                } else startNativeDownload(items[idx], null, null, "video/mp4", "")
            }.show()
    }

    private fun runBrowsingAssist() {
        binding.liveWebView.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
            runCatching {
                val obj = JSONObject(JSONObject("{\"v\":$raw}").getString("v"))
                val arr = obj.optJSONArray("paragraphs")
                val sb = StringBuilder()
                if (arr != null && arr.length() > 0) {
                    for (i in 0 until minOf(4, arr.length())) sb.append("- ").append(arr.getString(i).take(160)).append("\n\n")
                } else sb.append("افتح مقالاً نصياً لتلخيصه محلياً.")
                AlertDialog.Builder(this)
                    .setTitle("مقتطفات من الصفحة")
                    .setMessage(sb.toString())
                    .setPositiveButton("ترجمة الصفحة للعربية") { _, _ ->
                        binding.liveWebView.loadUrl("https://translate.google.com/translate?sl=auto&tl=ar&u=${Uri.encode(currentLiveUrl)}")
                    }
                    .setNegativeButton("إغلاق", null)
                    .show()
            }.onFailure { toast("افتح صفحة ويب أولاً") }
        }
    }

    private fun showPrivacyDialog() {
        val host = runCatching { Uri.parse(currentLiveUrl).host }.getOrNull() ?: ""
        val opts = arrayOf(
            "حاجب الإعلانات: ${if (AdBlockEngine.enabled) "مفعّل" else "متوقف"}",
            if (host.isNotEmpty()) "استثناء هذا الموقع ($host)" else "لا يوجد موقع حالي",
            "نسخ AdGuard DNS للجوال بالكامل"
        )
        AlertDialog.Builder(this)
            .setTitle("درع الخصوصية")
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> { AdBlockEngine.enabled = !AdBlockEngine.enabled; toast("تم تحديث الحاجب") }
                    1 -> if (host.isNotEmpty()) { AdBlockEngine.whitelist.add(host); binding.liveWebView.reload(); toast("تم استثناء $host") }
                    2 -> {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("DNS", "dns.adguard-dns.com"))
                        toast("تم نسخ dns.adguard-dns.com")
                    }
                }
            }.show()
    }

    private fun showQuickMenuDialog() {
        val opts = arrayOf(
            "وضع سطح المكتب: ${if (desktopMode) "مفعّل" else "جوال"}",
            "تكبير الخط (+15%)", "تصغير الخط (-15%)",
            "مسح الكوكيز وبيانات التصفح",
            "العودة لواجهة مِحْوَر الرئيسية"
        )
        AlertDialog.Builder(this)
            .setTitle("القائمة السريعة")
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> {
                        desktopMode = !desktopMode
                        binding.liveWebView.settings.userAgentString = if (desktopMode) desktopUserAgent else null
                        binding.liveWebView.reload()
                        toast(if (desktopMode) "وضع سطح المكتب" else "وضع الجوال")
                    }
                    1 -> { textZoom = (textZoom + 15).coerceAtMost(180); binding.liveWebView.settings.textZoom = textZoom; toast("$textZoom%") }
                    2 -> { textZoom = (textZoom - 15).coerceAtLeast(70); binding.liveWebView.settings.textZoom = textZoom; toast("$textZoom%") }
                    3 -> { CookieManager.getInstance().removeAllCookies(null); binding.liveWebView.clearCache(true); binding.liveWebView.clearHistory(); toast("تم المسح") }
                    4 -> showFlagshipHome()
                }
            }.show()
    }

    override fun onPause() {
        super.onPause()
        if (!backgroundPlay) binding.liveWebView.onPause()
    }

    override fun onResume() {
        super.onResume()
        binding.liveWebView.onResume()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        binding.liveBottomBar.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
