package com.mihwar.browser

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.View
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AlertDialog
import org.json.JSONArray
import java.net.URLDecoder

/**
 * Controller 1: Owns WebViewClient, WebChromeClient, site/OS permission flows,
 * SSL/cleartext enforcement, Reader Mode, printing, and JS string decoding.
 */
class BrowserController(
    private val context: Context,
    private val store: MihwarMemoryStore,
    private val sitePerms: SitePermissionsManager,
    private val dataStore: BrowserDataStore,
    private val settingsController: SettingsController,
    private val downloadController: DownloadController,
    private val uiHost: BrowserUiHost,
    private val navigator: BrowserNavigator,
    private val activeTabProvider: () -> MihwarTab?,
    private val saveSessionCallback: () -> Unit,
    private val isBackgroundPlayEnabled: () -> Boolean
) {
    companion object {
        fun classifyWebError(errorCode: Int): Pair<String, String> = when (errorCode) {
            WebViewClient.ERROR_HOST_LOOKUP -> "تعذّر العثور على الخادم (DNS)" to "تحقق من اتصالك بالإنترنت أو من صحة عنوان الموقع."
            WebViewClient.ERROR_TIMEOUT -> "انتهت مهلة الاتصال" to "استغرق الخادم وقتاً طويلاً للاستجابة. حاول مجدداً."
            WebViewClient.ERROR_CONNECT -> "تعذّر الاتصال بالخادم" to "الخادم رفض الاتصال أو غير متاح حالياً."
            WebViewClient.ERROR_REDIRECT_LOOP -> "تحويلات متكررة أكثر من اللازم" to "الصفحة دخلت في حلقة إعادة توجيه."
            else -> "تعذّر تحميل الصفحة" to "تحقق من الاتصال بالشبكة وحاول إعادة التحميل."
        }

        fun extractIntentFallbackUrl(intentUrl: String): String? {
            val marker = "S.browser_fallback_url="
            val idx = intentUrl.indexOf(marker)
            if (idx == -1) return null
            val encoded = intentUrl.substring(idx + marker.length).substringBefore(";")
            return runCatching { URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8") }.getOrNull()
        }
    }

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var pendingApprovedWebResources: List<String> = emptyList()
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private val scrollMemory = ScrollPositionMemory(store)
    var pendingFailedUrl: String? = null
        private set

    fun createWebViewClient(tab: MihwarTab): WebViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            val req = request ?: return null
            val reqUrl = req.url?.toString() ?: return null
            val low = reqUrl.lowercase()
            if (low.contains(".m3u8") || low.contains(".mp4") || low.contains(".mpd")) {
                downloadController.recordSniffedMedia(reqUrl)
            }
            if (CyberShieldEngine.isCryptoMinerUrl(reqUrl) || AdBlockEngine.shouldBlockRequest(reqUrl, tab.currentPageHost, req.isForMainFrame)) {
                uiHost.throttledBadgeRefresh()
                return AdBlockEngine.emptyResponse()
            }
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val uri = request?.url ?: return false
            val urlStr = uri.toString()
            val scheme = uri.scheme?.lowercase() ?: return false

            if (scheme == "http" || scheme == "https") {
                // Security: enforce strict cleartext policy (HTTPS only in prod; localhost/10.0.2.2 in debug)
                if (scheme == "http" && !SecurityGuard.isCleartextAllowed(urlStr, uiHost.isDebuggableBuild())) {
                    SecurityGuard.logSecurityEvent("cleartext_blocked", uri.host, tab.isSecret)
                    pendingFailedUrl = urlStr
                    uiHost.runOnUi {
                        uiHost.showNativeErrorOverlay(
                            "تم حظر الاتصال غير المشفّر (HTTP)",
                            "يمنع مِحْوَر الاتصالات غير المشفّرة (HTTP) افتراضياً لحماية بياناتك. جرّب فتح الموقع عبر HTTPS.",
                            urlStr
                        )
                    }
                    return true
                }
                if (CyberShieldEngine.phishingGuardEnabled) {
                    val risk = CyberShieldEngine.inspectUrlRisk(urlStr)
                    if (risk.level == UrlRiskLevel.HIGH_RISK) {
                        pendingFailedUrl = urlStr
                        uiHost.runOnUi {
                            uiHost.showNativeErrorOverlay(
                                "تحذير أمني سيبراني — موقع مشبوه",
                                risk.reasons.joinToString(" • "),
                                urlStr
                            )
                        }
                        return true
                    }
                }
                if (AdBlockEngine.isSuspiciousRedirect(urlStr, tab.currentPageHost)) {
                    uiHost.throttledBadgeRefresh()
                    uiHost.runOnUi { uiHost.showToast("الدرع حجب تحويلاً إعلانياً") }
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
                    uiHost.throttledBadgeRefresh()
                    uiHost.runOnUi { uiHost.showToast("تم منع الخروج إلى تطبيق خارجي") }
                }
                return true
            }

            if (scheme in setOf("tel", "mailto", "sms", "smsto", "geo", "whatsapp", "tg", "market")) {
                uiHost.runOnUi { confirmExternalAppLaunch(scheme, uri) }
                return true
            }
            return true
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            if (!url.isNullOrBlank() && url.startsWith("http")) {
                tab.url = url
                val host = UrlResolver.extractHost(url)
                tab.currentPageHost = host
                view?.let { settingsController.applySiteDisplayPrefs(it, host, tab.isSecret) }
                if (activeTabProvider()?.id == tab.id) {
                    uiHost.hideErrorOverlay()
                    uiHost.updateAddressBar(url)
                    uiHost.updateSecurityIndicator(url)
                    uiHost.updateNavButtons()
                }
            }
        }

        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
            super.doUpdateVisitedHistory(view, url, isReload)
            if (!url.isNullOrBlank() && url.startsWith("http")) {
                tab.url = url
                tab.currentPageHost = UrlResolver.extractHost(url)
                if (activeTabProvider()?.id == tab.id) {
                    uiHost.updateAddressBar(url)
                    uiHost.updateSecurityIndicator(url)
                    uiHost.updateNavButtons()
                }
            }
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            uiHost.setRefreshing(false)
            uiHost.updateProgress(100)
            if (!url.isNullOrBlank() && url.startsWith("http")) {
                tab.url = url
                tab.currentPageHost = UrlResolver.extractHost(url)
                tab.title = view?.title?.takeIf { it.isNotBlank() } ?: tab.currentPageHost.ifBlank { url }
                if (activeTabProvider()?.id == tab.id) {
                    uiHost.updateAddressBar(url)
                    uiHost.updateSecurityIndicator(url)
                    uiHost.updateNavButtons()
                }
                dataStore.addHistoryAsync(tab.isSecret, tab.title, url)
                saveSessionCallback()
                uiHost.notifyTabsChanged()
                val savedY = scrollMemory.getSavedScroll(url, tab.isSecret)
                if (savedY > 0) view?.postDelayed({ view.scrollTo(0, savedY) }, 220L)
            }
            if (AdBlockEngine.enabled && !AdBlockEngine.isWhitelisted(tab.currentPageHost)) {
                view?.evaluateJavascript(AdBlockEngine.cosmeticAndSkipJs, null)
                if (AdBlockEngine.blockCookieBanners) view?.evaluateJavascript(AdBlockEngine.cookieBannerBlockerJs, null)
            }
            if (CyberShieldEngine.antiFingerprintEnabled) {
                view?.evaluateJavascript(CyberShieldEngine.antiFingerprintJs, null)
            }
            view?.evaluateJavascript(VideoAssistantJs.injectScript, null)
            if (isBackgroundPlayEnabled()) {
                view?.evaluateJavascript(VideoAssistantJs.enableBackgroundVisibilityJs, null)
            }
            AdBlockEngine.persistStats(store)
            uiHost.refreshAllBadges()
        }

        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            if (request?.isForMainFrame == true) {
                val failedUrl = request.url?.toString() ?: tab.url
                pendingFailedUrl = failedUrl
                val (title, desc) = classifyWebError(error?.errorCode ?: ERROR_UNKNOWN)
                uiHost.runOnUi {
                    if (activeTabProvider()?.id == tab.id) uiHost.showNativeErrorOverlay(title, desc, failedUrl)
                }
            }
        }

        // Security: STRICT SSL rejection — always cancel immediately and show local warning overlay (no bypass)
        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
            handler?.cancel()
            val failedUrl = error?.url ?: tab.url
            pendingFailedUrl = failedUrl
            val host = UrlResolver.extractHost(failedUrl).ifBlank { "هذا الموقع" }
            SecurityGuard.logSecurityEvent("ssl_error_rejected", host, tab.isSecret)
            val reason = when (error?.primaryError) {
                SslError.SSL_EXPIRED -> "شهادة الأمان منتهية الصلاحية ولا يمكن التحقق من هوية الموقع."
                SslError.SSL_IDMISMATCH -> "شهادة الأمان لا تطابق اسم النطاق ($host) مما قد يشير إلى محاولة انتحال."
                SslError.SSL_UNTRUSTED -> "جهة إصدار شهادة الأمان غير موثوقة في النظام."
                SslError.SSL_NOTYETVALID -> "شهادة الأمان غير صالحة بعد."
                else -> "توجد مشكلة خطيرة في شهادة الأمان (SSL/TLS) لهذا الموقع."
            }
            uiHost.runOnUi {
                if (activeTabProvider()?.id == tab.id) {
                    uiHost.showNativeErrorOverlay(
                        "تم حظر الاتصال — خطأ شهادة أمان (SSL/TLS)",
                        "$reason\n\nتم رفض الاتصال تلقائياً لحماية خصوصيتك ولا يُسمح بتجاوز هذا التحذير.",
                        failedUrl
                    )
                }
            }
        }
    }

    fun createWebChromeClient(tab: MihwarTab): WebChromeClient = object : WebChromeClient() {
        override fun getDefaultVideoPoster(): Bitmap =
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.parseColor("#05080F")) }

        override fun onReceivedTitle(view: WebView?, title: String?) {
            if (!title.isNullOrBlank()) {
                tab.title = title
                uiHost.notifyTabsChanged()
            }
        }

        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            if (!navigator.isHomeVisible()) uiHost.updateProgress(newProgress)
        }

        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: android.os.Message?
        ): Boolean {
            if (AdBlockEngine.strictPopupShield && !isUserGesture) {
                AdBlockEngine.blockedAds.incrementAndGet()
                uiHost.throttledBadgeRefresh()
                return false
            }
            val href = view?.hitTestResult?.extra
            if (!href.isNullOrBlank() && href.startsWith("http")) {
                if (AdBlockEngine.isSuspiciousRedirect(href, tab.currentPageHost)) {
                    uiHost.throttledBadgeRefresh()
                    return false
                }
                navigator.openUrlInNewTab(href, secret = tab.isSecret)
                return false
            }
            return false
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            uiHost.onFullscreenShow(view, callback)
        }

        override fun onHideCustomView() {
            uiHost.onFullscreenHide()
        }

        override fun onShowFileChooser(
            wv: WebView?,
            cb: ValueCallback<Array<Uri>>?,
            params: FileChooserParams?
        ): Boolean {
            filePathCallback?.onReceiveValue(null)
            filePathCallback = cb
            val intent = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply { type = "*/*" }
            val launched = uiHost.launchFileChooser(intent)
            if (!launched) filePathCallback = null
            return launched
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            val req = request ?: return
            val origin = req.origin?.host?.lowercase().orEmpty()
            val requested = req.resources.filter {
                it == PermissionRequest.RESOURCE_VIDEO_CAPTURE || it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
            }
            if (requested.isEmpty()) {
                req.deny()
                return
            }

            val types = requested.map {
                if (it == PermissionRequest.RESOURCE_VIDEO_CAPTURE) SitePermissionType.CAMERA
                else SitePermissionType.MICROPHONE
            }
            if (types.any { sitePerms.getDecision(origin, it) == PermissionDecision.DENY }) {
                req.deny()
                return
            }
            if (!tab.isSecret && types.all { sitePerms.getDecision(origin, it) == PermissionDecision.ALLOW }) {
                grantSiteWebResourcesAfterOsCheck(req, requested)
                return
            }

            val labels = types.joinToString(" و") { if (it == SitePermissionType.CAMERA) "الكاميرا" else "الميكروفون" }
            uiHost.runOnUi {
                var responded = false
                val builder = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("طلب صلاحية من موقع")
                    .setMessage("يحتاج الموقع ($origin) الآن إلى الوصول لـ $labels لإتمام الميزة التي تستخدمها.\n\nمِحْوَر لا يمنح أي موقع هذه الصلاحية إلا بموافقتك الصريحة.")
                    .setPositiveButton("السماح هذه المرة") { _, _ ->
                        responded = true
                        grantSiteWebResourcesAfterOsCheck(req, requested)
                    }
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

        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?
        ) {
            val host = UrlResolver.extractHost(origin).ifBlank { origin.orEmpty() }
            val saved = if (tab.isSecret) null else sitePerms.getDecision(host, SitePermissionType.GEOLOCATION)
            if (saved == PermissionDecision.DENY) {
                callback?.invoke(origin, false, false)
                return
            }
            if (saved == PermissionDecision.ALLOW) {
                grantGeoAfterOsCheck(origin, callback)
                return
            }
            uiHost.runOnUi {
                var responded = false
                val builder = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("طلب الموقع الجغرافي")
                    .setMessage("يحتاج الموقع ($host) الآن إلى موقعك الجغرافي لعرض نتائج أو خدمات قريبة منك.\n\nيمكنك الرفض أو السماح لهذه المرة فقط.")
                    .setPositiveButton("السماح هذه المرة") { _, _ ->
                        responded = true
                        grantGeoAfterOsCheck(origin, callback)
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
                        grantGeoAfterOsCheck(origin, callback)
                    }
                }
                builder.show()
            }
        }
    }

    fun onOsPermissionsResult(results: Map<String, Boolean>) {
        pendingWebPermissionRequest?.let { req ->
            val granted = mutableListOf<String>()
            for (res in pendingApprovedWebResources) {
                when (res) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                        if (results[Manifest.permission.CAMERA] == true || uiHost.hasPermission(Manifest.permission.CAMERA)) {
                            granted.add(res)
                        }
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                        if (results[Manifest.permission.RECORD_AUDIO] == true || uiHost.hasPermission(Manifest.permission.RECORD_AUDIO)) {
                            granted.add(res)
                        }
                }
            }
            if (granted.isNotEmpty()) req.grant(granted.toTypedArray()) else req.deny()
            pendingWebPermissionRequest = null
            pendingApprovedWebResources = emptyList()
        }
        pendingGeoCallback?.let { cb ->
            val ok = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                results[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
                uiHost.hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            cb.invoke(pendingGeoOrigin, ok, false)
            pendingGeoCallback = null
            pendingGeoOrigin = null
        }
    }

    fun onFileChooserResult(resultCode: Int, data: Intent?) {
        val uris = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }

    fun toggleReaderMode(wv: WebView?) {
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

    fun printCurrentPage(tab: MihwarTab?) {
        val wv = tab?.webView ?: return
        val pm = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        pm.print("Mihwar PDF", wv.createPrintDocumentAdapter(tab.title.ifBlank { "Mihwar_Page" }), PrintAttributes.Builder().build())
    }

    fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try {
            JSONArray("[$raw]").optString(0, "")
        } catch (_: Exception) {
            raw.trim('"')
        }
    }

    private fun grantGeoAfterOsCheck(origin: String?, callback: GeolocationPermissions.Callback?) {
        if (uiHost.hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            callback?.invoke(origin, true, false)
        } else {
            pendingGeoOrigin = origin
            pendingGeoCallback = callback
            uiHost.requestOsPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    private fun grantSiteWebResourcesAfterOsCheck(req: PermissionRequest, approvedResources: List<String>) {
        val neededOs = mutableListOf<String>()
        if (approvedResources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) &&
            !uiHost.hasPermission(Manifest.permission.CAMERA)
        ) {
            neededOs.add(Manifest.permission.CAMERA)
        }
        if (approvedResources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
            !uiHost.hasPermission(Manifest.permission.RECORD_AUDIO)
        ) {
            neededOs.add(Manifest.permission.RECORD_AUDIO)
        }
        if (neededOs.isEmpty()) {
            req.grant(approvedResources.toTypedArray())
        } else {
            pendingWebPermissionRequest = req
            pendingApprovedWebResources = approvedResources
            uiHost.requestOsPermissions(neededOs.toTypedArray())
        }
    }

    private fun confirmExternalAppLaunch(scheme: String, uri: Uri) {
        val label = when (scheme) {
            "tel" -> "تطبيق الاتصال"
            "mailto" -> "تطبيق البريد الإلكتروني"
            "sms", "smsto" -> "تطبيق الرسائل"
            "geo" -> "تطبيق الخرائط"
            "whatsapp" -> "واتساب"
            "tg" -> "تيليجرام"
            "market" -> "متجر التطبيقات"
            else -> "تطبيق خارجي"
        }
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("فتح رابط خارجي")
            .setMessage("هل تريد فتح هذا الرابط في $label؟\n\n${uri.toString().take(80)}")
            .setPositiveButton("فتح") { _, _ ->
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: Exception) {
                    uiHost.showToast("لا يوجد تطبيق مثبّت لفتح هذا الرابط ($scheme)")
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}
