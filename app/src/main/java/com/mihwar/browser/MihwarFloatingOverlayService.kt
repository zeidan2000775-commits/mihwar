package com.mihwar.browser

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.mihwar.browser.SheetUiKit.dp
import kotlin.math.abs

/**
 * System-wide Floating Mini-Browser Overlay ("الوضع العائم").
 * Works over ANY app via SYSTEM_ALERT_WINDOW (TYPE_APPLICATION_OVERLAY):
 * - Collapses into a draggable Mihwar Logo bubble that remembers its position.
 * - Expands into a compact hardened WebView window with URL bar, Back, Reload,
 *   Open-in-Full-Mihwar, Minimize, and Close controls.
 */
class MihwarFloatingOverlayService : Service() {

    companion object {
        const val EXTRA_INITIAL_URL = "extra_initial_url"

        fun canDrawOverlays(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

        fun launchOrRequestPermission(context: Context, initialUrl: String?) {
            if (!canDrawOverlays(context)) {
                Toast.makeText(
                    context,
                    "فعّل خيار «الظهور فوق التطبيقات الأخرى» لتشغيل مِحْوَر فوق أي تطبيق",
                    Toast.LENGTH_LONG
                ).show()
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            }
            val svc = Intent(context, MihwarFloatingOverlayService::class.java).apply {
                if (!initialUrl.isNullOrBlank() && initialUrl.startsWith("http")) {
                    putExtra(EXTRA_INITIAL_URL, initialUrl)
                }
            }
            context.startService(svc)
        }
    }

    private lateinit var windowManager: WindowManager
    private lateinit var memory: ScrollPositionMemory
    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var panelView: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var floatingWebView: WebView? = null
    private var etFloatingUrl: EditText? = null
    private var currentUrl: String = "https://www.google.com"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        memory = ScrollPositionMemory(MihwarMemoryStore(this))
        currentUrl = memory.loadFloatingState().lastUrl
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val incoming = intent?.getStringExtra(EXTRA_INITIAL_URL)
        if (!incoming.isNullOrBlank() && incoming.startsWith("http")) {
            currentUrl = incoming
        }
        if (bubbleView == null && panelView == null) {
            showBubble()
        } else if (panelView != null) {
            floatingWebView?.loadUrl(currentUrl)
            etFloatingUrl?.setText(currentUrl)
        }
        return START_NOT_STICKY
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        removePanel()
        if (bubbleView != null) return

        val saved = memory.loadFloatingState()
        val params = WindowManager.LayoutParams(
            58.dp(this),
            58.dp(this),
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = saved.bubbleX
            y = saved.bubbleY
        }

        val bubble = ImageView(this).apply {
            setImageResource(R.drawable.ic_mihwar_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(4.dp(this@MihwarFloatingOverlayService), 4.dp(this@MihwarFloatingOverlayService), 4.dp(this@MihwarFloatingOverlayService), 4.dp(this@MihwarFloatingOverlayService))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#162238"))
                setStroke(2.dp(this@MihwarFloatingOverlayService), Color.parseColor("#C9A96E"))
            }
            elevation = 10f
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        bubble.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
                    runCatching { windowManager.updateViewLayout(bubble, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    memory.saveFloatingState(currentUrl, params.x, params.y)
                    if (!moved) showExpandedPanel()
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        bubbleParams = params
        runCatching { windowManager.addView(bubble, params) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showExpandedPanel() {
        removeBubble()
        if (panelView != null) return

        val dm = resources.displayMetrics
        val panelW = (dm.widthPixels * 0.92f).toInt()
        val panelH = (dm.heightPixels * 0.62f).toInt()

        val params = WindowManager.LayoutParams(
            panelW,
            panelH,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 18.dp(this@MihwarFloatingOverlayService).toFloat()
                setColor(Color.parseColor("#162238"))
                setStroke(1.5f.toInt().coerceAtLeast(2), Color.parseColor("#C9A96E"))
            }
            elevation = 16f
        }

        // Top Bar: Logo + URL/Search + Actions
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(10.dp(this@MihwarFloatingOverlayService), 8.dp(this@MihwarFloatingOverlayService), 8.dp(this@MihwarFloatingOverlayService), 8.dp(this@MihwarFloatingOverlayService))
            setBackgroundColor(Color.parseColor("#2B3B55"))
        }

        val etUrl = EditText(this).apply {
            setText(currentUrl)
            hint = "ابحث أو أدخل رابطاً..."
            setTextColor(Color.parseColor("#EFECE6"))
            setHintTextColor(Color.parseColor("#C8BFA8"))
            textSize = 13f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            background = GradientDrawable().apply {
                cornerRadius = 14.dp(this@MihwarFloatingOverlayService).toFloat()
                setColor(Color.parseColor("#090C12"))
            }
            setPadding(12.dp(this@MihwarFloatingOverlayService), 6.dp(this@MihwarFloatingOverlayService), 12.dp(this@MihwarFloatingOverlayService), 6.dp(this@MihwarFloatingOverlayService))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        etFloatingUrl = etUrl

        fun makeActionBtn(label: String, colorHex: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor(colorHex))
            textSize = 13f
            setPadding(9.dp(this@MihwarFloatingOverlayService), 6.dp(this@MihwarFloatingOverlayService), 9.dp(this@MihwarFloatingOverlayService), 6.dp(this@MihwarFloatingOverlayService))
            setOnClickListener { onClick() }
        }

        val wv = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#090C12"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.userAgentString = WebViewFactory.MOBILE_UA
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val u = request?.url?.toString() ?: return false
                    return !(u.startsWith("http://") || u.startsWith("https://"))
                }

                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): android.webkit.WebResourceResponse? {
                    val reqUrl = request?.url?.toString() ?: return null
                    val pageHost = UrlResolver.extractHost(currentUrl)
                    return if (AdBlockEngine.shouldBlockRequest(reqUrl, pageHost, request.isForMainFrame)) {
                        AdBlockEngine.emptyResponse()
                    } else null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank() && url.startsWith("http")) {
                        currentUrl = url
                        etUrl.setText(url)
                        val st = memory.loadFloatingState()
                        memory.saveFloatingState(url, st.bubbleX, st.bubbleY)
                        if (AdBlockEngine.enabled) view?.evaluateJavascript(AdBlockEngine.cosmeticAndSkipJs, null)
                        view?.evaluateJavascript(VideoAssistantJs.enableBackgroundVisibilityJs, null)
                    }
                }
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        floatingWebView = wv

        etUrl.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH) {
                val target = UrlResolver.resolveInput(v.text.toString(), SearchEngine.GOOGLE)
                if (target.startsWith("http")) {
                    currentUrl = target
                    wv.loadUrl(target)
                }
                true
            } else false
        }

        topBar.addView(makeActionBtn("رجوع", "#C8BFA8") { if (wv.canGoBack()) wv.goBack() })
        topBar.addView(etUrl)
        topBar.addView(makeActionBtn("تكبير", "#6BA8FF") {
            val openFull = Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl)).apply {
                setPackage(packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(openFull)
            showBubble()
        })
        var compactVideoMode = false
        topBar.addView(makeActionBtn("حجم", "#C8BFA8") {
            compactVideoMode = !compactVideoMode
            params.height = if (compactVideoMode) (dm.widthPixels * 9 / 16) + 56.dp(this) else (dm.heightPixels * 0.62f).toInt()
            runCatching { windowManager.updateViewLayout(root, params) }
        })
        topBar.addView(makeActionBtn("فقاعة", "#C9A96E") { showBubble() })
        topBar.addView(makeActionBtn("✕", "#F08A8A") { stopSelf() })

        root.addView(topBar)
        root.addView(wv)
        wv.loadUrl(currentUrl)

        panelView = root
        panelParams = params
        runCatching { windowManager.addView(root, params) }
    }

    private fun removeBubble() {
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        bubbleView = null
        bubbleParams = null
    }

    private fun removePanel() {
        floatingWebView?.let { WebViewFactory.destroyWebViewSafely(it) }
        floatingWebView = null
        etFloatingUrl = null
        panelView?.let { runCatching { windowManager.removeView(it) } }
        panelView = null
        panelParams = null
    }

    override fun onDestroy() {
        removePanel()
        removeBubble()
        super.onDestroy()
    }
}
