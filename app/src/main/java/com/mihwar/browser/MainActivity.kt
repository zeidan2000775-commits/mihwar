package com.mihwar.browser

import android.app.KeyguardManager
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.util.Rational
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.webkit.WebViewFeature
import com.google.android.material.snackbar.Snackbar
import com.mihwar.browser.databinding.ActivityMainBinding

/**
 * Single-Activity Coordinator for Mihwar Browser (XML Views + ViewBinding).
 * Delegates all browser, tab, security, download, voice/media, shield, sheet,
 * and settings responsibilities to focused controllers with zero circular dependencies.
 */
class MainActivity : AppCompatActivity(), BrowserUiHost, BrowserNavigator {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: MihwarMemoryStore
    private lateinit var dataStore: BrowserDataStore
    private lateinit var sitePerms: SitePermissionsManager
    private lateinit var tabManager: TabManager

    private lateinit var settingsController: SettingsController
    private lateinit var downloadController: DownloadController
    private lateinit var shieldController: ShieldController
    private lateinit var voiceMediaController: VoiceMediaController
    private lateinit var browserController: BrowserController
    private lateinit var tabController: TabController
    private lateinit var sheetControllers: SheetControllers

    private lateinit var quickAdapter: QuickIconAdapter
    private lateinit var tabTrayPresenter: TabTrayPresenter

    private var customFullscreenView: View? = null
    private var customFullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var pendingSecretAction: (() -> Unit)? = null
    private var lastBackPressAt = 0L
    private lateinit var gestureBinder: BrowserGestureBinder

    private val deviceAuthLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == RESULT_OK) {
                settingsController.secretUnlockedSession = true
                pendingSecretAction?.invoke()
            } else showToast("تم إلغاء التحقق للوضع السري")
            pendingSecretAction = null
        }

    private val osPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            voiceMediaController.onOsPermissionsResult(results)
            browserController.onOsPermissionsResult(results)
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            browserController.onFileChooserResult(res.resultCode, res.data)
        }

    private val voiceLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            voiceMediaController.onVoiceRecognitionResult(spoken)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initControllers()
        setupSystemBarsAndInsets()
        setupNativeHomeGrid()
        setupTabSwitcherGrid()
        setupControls()
        setupErrorOverlay()
        setupDoubleSwipeBackGuard()

        tabController.restorePersistedTabs(savedInstanceState)
        handleIncomingIntent(intent)
        refreshAllBadges()
        updateNavButtons()
    }

    private fun initControllers() {
        store = MihwarMemoryStore(this)
        val secureStore = SecurePrefsStore(this).apply { migrateLegacySecretLockFlag(store) }
        val db = MihwarDatabase.getInstance(this)
        dataStore = BrowserDataStore(db, store).apply { runMigrationAsync() }
        sitePerms = SitePermissionsManager(store)
        tabManager = TabManager(store)
        gestureBinder = BrowserGestureBinder(binding.addressBarRow, ScrollPositionMemory(store))

        settingsController = SettingsController(this, store, secureStore, sitePerms, dataStore, this).apply { loadAll() }
        shieldController = ShieldController(this, store, this).apply { loadPersisted() }; CyberShieldEngine.loadPersisted(store)
        downloadController = DownloadController(this, dataStore, settingsController, this, this).apply { registerCompletionObserver() }
        voiceMediaController = VoiceMediaController(this, settingsController, downloadController, dataStore, this, this) { speaking ->
            binding.btnSpeakPage.alpha = if (speaking) 1.0f else 0.85f
        }.apply { registerMediaControls() }
        browserController = BrowserController(
            this, store, sitePerms, dataStore, settingsController, downloadController, this, this,
            activeTabProvider = { tabManager.activeTab() },
            saveSessionCallback = { tabManager.saveSession(tabController.isHomeVisible) },
            isBackgroundPlayEnabled = { voiceMediaController.backgroundPlayEnabled }
        )
        tabController = TabController(
            tabManager, settingsController, this, binding.webViewHost,
            onShowHome = { showNativeHome() },
            onShowWeb = { showWebContainer() },
            webViewCreator = { tab ->
                WebViewFactory.createWebView(
                    context = this,
                    tab = tab,
                    initialPolicy = settingsController.resolveSitePolicy(tab.currentPageHost, tab.isSecret),
                    webViewClient = browserController.createWebViewClient(tab),
                    webChromeClient = browserController.createWebChromeClient(tab),
                    jsBridge = downloadController.createJsBridge(tab),
                    onLongClickUrl = ::showLinkContextMenu,
                    onDownloadRequest = { url, ua, cd, mime ->
                        downloadController.startSmartDownload(url, cd, mime, ua, tab.url, tab.isSecret, tab)
                    },
                    onScrollChanged = { scrollY, oldScrollY ->
                        gestureBinder.onWebScroll(tab, scrollY, oldScrollY)
                    }
                )
            }
        )
        sheetControllers = SheetControllers(
            this, store, dataStore, settingsController, voiceMediaController, downloadController, browserController, this, this
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        tabController.saveInstanceState(outState)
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
            hideErrorOverlay()
            val tab = tabController.activeTab()
            val retryUrl = browserController.pendingFailedUrl ?: tab?.url
            if (tab != null && !retryUrl.isNullOrBlank()) tabController.ensureTabWebView(tab).loadUrl(retryUrl)
        }
        binding.btnErrorHome.setOnClickListener { hideErrorOverlay(); showNativeHome() }
    }

    private fun setupNativeHomeGrid() {
        sheetControllers.loadQuickSites()
        quickAdapter = QuickIconAdapter(
            items = sheetControllers.quickSites,
            onClick = { site ->
                if (site.isAddTile) sheetControllers.showAddQuickSiteSheet { quickAdapter.notifyDataSetChanged() }
                else openUrlInActiveOrNewTab(site.url)
            },
            onLongClick = { site -> sheetControllers.confirmRemoveQuickSite(site) { quickAdapter.notifyDataSetChanged() } }
        )
        binding.rvQuickIcons.layoutManager = GridLayoutManager(this, 4)
        binding.rvQuickIcons.adapter = quickAdapter
    }

    private fun setupTabSwitcherGrid() {
        tabTrayPresenter = TabTrayPresenter(
            context = this,
            binding = binding,
            tabController = tabController,
            uiHost = this,
            onCloseSingleTab = ::closeTab,
            onCloseAllConfirmed = {
                voiceMediaController.onPageOrTabClosed()
                val restorable = tabController.closeAllTabs()
                if (restorable > 0) {
                    showCalmFeedback("تم إغلاق التبويبات ($restorable)", "تراجع") {
                        val restored = tabController.undoCloseAllTabs()
                        if (restored > 0) showCalmFeedback("تمت استعادة $restored تبويبات")
                    }
                }
            },
            onShowHome = ::showNativeHome,
            onOpenSecretTab = { openUrlInNewTab("https://www.google.com", secret = true) }
        ).apply { bind() }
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

        binding.btnHomeVoice.setOnClickListener { voiceMediaController.startVoiceSearch() }
        binding.btnVoiceSearchLive.setOnClickListener { voiceMediaController.startVoiceSearch() }
        binding.btnHomeSecret.setOnClickListener { openUrlInNewTab("https://www.google.com", secret = true) }
        binding.btnHomeBookmarks.setOnClickListener { sheetControllers.showMihwarLibrarySheet(tabController.activeTab(), LibraryFilterTab.ALL) }
        binding.btnSiteSecurity.setOnClickListener {
            settingsController.showSiteInfoAndSettingsSheet(tabController.activeTab(), settingsController::applySiteDisplayPrefs)
        }
        binding.btnShield.setOnClickListener { shieldController.showShieldSheet(tabController.isHomeVisible, tabController.activeTab()) }
        binding.btnSpeakPage.setOnClickListener { openMihwarAssist(AssistTab.VOICE_TTS) }
        binding.btnBack.setOnClickListener {
            if (!tabController.isHomeVisible) {
                val wv = tabController.activeTab()?.webView
                if (wv != null && wv.canGoBack()) wv.goBack() else showNativeHome()
            }
        }
        binding.btnForward.setOnClickListener {
            val wv = tabController.activeTab()?.webView
            if (!tabController.isHomeVisible && wv != null && wv.canGoForward()) wv.goForward()
        }
        binding.btnHome.setOnClickListener { showNativeHome() }
        binding.btnBrowsingAssist.setOnClickListener { openMihwarAssist(AssistTab.LOCAL_SUMMARY) }
        binding.btnTabsLive.setOnClickListener { openTabSwitcher() }
        binding.btnMenu.setOnClickListener {
            sheetControllers.showOneUiIconMenuSheet(
                tabController.lifecycleState.peekLastClosedTitle(),
                tabController.activeTab(),
                tabManager.tabs,
                { quickAdapter.notifyDataSetChanged() },
                settingsController::applySiteDisplayPrefs
            )
        }

        binding.swipeRefresh.setColorSchemeColors(Color.parseColor("#C9A96E"))
        binding.swipeRefresh.setProgressBackgroundColorSchemeColor(Color.parseColor("#2B3B55"))
        gestureBinder.attachAddressBarSwipes(resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL, ::openTabSwitcher, { if (tabManager.tabs.size > 1) switchToTab((tabManager.activeIndex + 1) % tabManager.tabs.size) }, { if (tabManager.tabs.size > 1) switchToTab((tabManager.activeIndex - 1 + tabManager.tabs.size) % tabManager.tabs.size) })
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            val wv = tabController.activeTab()?.webView ?: return@setOnChildScrollUpCallback false
            wv.canScrollVertically(-1) || !BrowserGestureEngine.canPullToRefresh(wv.scrollY)
        }
        binding.swipeRefresh.setOnRefreshListener {
            tabController.activeTab()?.webView?.reload() ?: run { binding.swipeRefresh.isRefreshing = false }
        }



        binding.etFindQuery.addTextChangedListener(SheetUiKit.simpleWatcher { tabController.activeTab()?.webView?.findAllAsync(it) })
        binding.btnFindNext.setOnClickListener { tabController.activeTab()?.webView?.findNext(true) }
        binding.btnFindPrev.setOnClickListener { tabController.activeTab()?.webView?.findNext(false) }
        binding.btnFindClose.setOnClickListener {
            tabController.activeTab()?.webView?.clearMatches(); binding.etFindQuery.setText(""); binding.findBar.visibility = View.GONE
        }
    }

    private fun setupDoubleSwipeBackGuard() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customFullscreenView != null) { tabController.activeTab()?.webView?.webChromeClient?.onHideCustomView(); return }
                if (binding.tabSwitcherOverlay.visibility == View.VISIBLE) { binding.tabSwitcherOverlay.visibility = View.GONE; return }
                if (binding.findBar.visibility == View.VISIBLE) { binding.findBar.visibility = View.GONE; tabController.activeTab()?.webView?.clearMatches(); return }
                if (binding.errorOverlay.visibility == View.VISIBLE) { hideErrorOverlay(); showNativeHome(); return }
                if (!tabController.isHomeVisible) {
                    val wv = tabController.activeTab()?.webView
                    if (wv != null && wv.canGoBack()) { wv.goBack(); return }
                    showNativeHome(); return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressAt < 2000L) { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                else { lastBackPressAt = now; showToast("اسحب مرة أخرى للخروج من مِحْوَر") }
            }
        })
    }

    private fun openMihwarAssist(tab: AssistTab) {
        val active = tabController.activeTab()
        voiceMediaController.showMihwarAssistSheet(
            initialTab = tab,
            isHomeVisible = tabController.isHomeVisible,
            activeTab = active,
            decodeJsString = browserController::decodeJsString,
            onToggleReaderMode = { browserController.toggleReaderMode(active?.webView) },
            onApplyAutoplayToAllTabs = { tabManager.tabs.forEach { t -> t.webView?.let { settingsController.applySiteDisplayPrefs(it, t.currentPageHost, t.isSecret) } } }
        )
    }

    // ---------- BrowserNavigator ----------
    override fun isHomeVisible(): Boolean = tabController.isHomeVisible
    override fun navigateInput(raw: String) {
        val target = UrlResolver.resolveInput(raw, settingsController.searchEngine)
        if (target.isNotEmpty()) openUrlInActiveOrNewTab(target)
    }
    override fun openUrlInActiveOrNewTab(url: String) = tabController.openUrlInActiveOrNewTab(url)
    override fun openUrlInNewTab(url: String, secret: Boolean) = tabController.openUrlInNewTab(url, secret)
    override fun switchToTab(index: Int) = tabController.switchToTab(index)
    override fun reopenLastClosedTab() = tabController.reopenLastClosedTab()
    override fun closeTab(index: Int) {
        if (index == tabManager.activeIndex) voiceMediaController.onPageOrTabClosed()
        tabController.closeTab(index) { binding.tabSwitcherOverlay.visibility = View.GONE }
        if (::tabTrayPresenter.isInitialized) tabTrayPresenter.refresh()
    }
    override fun openTabSwitcher() = tabTrayPresenter.open()
    override fun showNativeHome() {
        binding.errorOverlay.visibility = View.GONE
        binding.nativeHomeScroll.visibility = View.VISIBLE
        binding.swipeRefresh.visibility = View.GONE
        binding.addressBarRow.visibility = View.GONE
        binding.findBar.visibility = View.GONE
        binding.progressBar.visibility = View.GONE
        binding.tvSecretBanner.visibility = View.GONE
        tabController.setHomeVisibleState(true)
        refreshAllBadges(); updateNavButtons()
    }
    override fun showWebContainer() {
        binding.nativeHomeScroll.visibility = View.GONE
        binding.swipeRefresh.visibility = View.VISIBLE
        gestureBinder.resetChromeVisible()
        tabController.setHomeVisibleState(false)
        refreshAllBadges(); updateNavButtons()
    }

    // ---------- BrowserUiHost ----------
    override fun isDebuggableBuild(): Boolean = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    override fun runOnUi(block: () -> Unit) = runOnUiThread(block)
    override fun showToast(message: String, long: Boolean) = Toast.makeText(this, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    override fun showCalmFeedback(message: String, actionLabel: String?, onAction: (() -> Unit)?) {
        val sb = Snackbar.make(binding.rootContainer, message, Snackbar.LENGTH_SHORT)
        sb.setBackgroundTint(Color.parseColor("#2B3B55"))
        sb.setTextColor(Color.parseColor("#EFECE6"))
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            sb.setActionTextColor(Color.parseColor("#C9A96E"))
            sb.setAction(actionLabel) { onAction() }
        }
        sb.show()
    }
    override fun copyToClipboard(text: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Mihwar", text))
        showToast("تم النسخ")
    }
    override fun openAppSettings() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    override fun hasPermission(permission: String): Boolean = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    override fun requestOsPermissions(permissions: Array<String>) = osPermissionLauncher.launch(permissions)
    override fun launchFileChooser(intent: Intent): Boolean = runCatching { fileChooserLauncher.launch(intent); true }.getOrDefault(false)
    override fun launchVoiceIntent(intent: Intent): Boolean = runCatching { voiceLauncher.launch(intent); true }.getOrDefault(false)
    override fun throttledBadgeRefresh() = shieldController.throttledRefresh { refreshAllBadges() }
    override fun updateAddressBar(url: String) = binding.etAddress.setText(url)
    override fun setRefreshing(refreshing: Boolean) { binding.swipeRefresh.isRefreshing = refreshing }
    override fun notifyTabsChanged() { if (::tabTrayPresenter.isInitialized) tabTrayPresenter.refresh() }
    override fun hideErrorOverlay() { binding.errorOverlay.visibility = View.GONE }
    override fun showLinkContextMenu(url: String) = sheetControllers.showLinkContextSheet(url, tabController.activeTab())
    override fun updateProgress(progress: Int) {
        binding.progressBar.visibility = if (progress in 1..99) View.VISIBLE else View.GONE
        binding.progressBar.progress = progress
    }
    override fun updateSecurityIndicator(url: String) =
        binding.btnSiteSecurity.setImageResource(if (url.lowercase().startsWith("https://")) R.drawable.ic_https_ok else R.drawable.ic_http_warn)
    override fun updateSecretBanner(isSecret: Boolean) {
        if (isSecret) {
            val multiProfileOk = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
            binding.tvSecretBanner.text = getString(if (multiProfileOk) R.string.secret_banner_isolated else R.string.secret_banner_partial)
            binding.tvSecretBanner.visibility = View.VISIBLE
        } else binding.tvSecretBanner.visibility = View.GONE
    }
    override fun showNativeErrorOverlay(title: String, desc: String, failedUrl: String) {
        binding.tvErrorTitle.text = title; binding.tvErrorDesc.text = desc; binding.tvErrorUrl.text = failedUrl
        binding.errorOverlay.visibility = View.VISIBLE
    }
    override fun refreshAllBadges() {
        binding.tvBlockedBadge.text = shieldController.totalBlocked().toString()
        binding.tvTabCountLive.text = tabManager.tabs.size.toString()
        binding.tvHomeShieldSummary.text = shieldController.homeSummaryText()
        binding.viewEyeComfortOverlay.visibility = if (settingsController.eyeComfortEnabled) View.VISIBLE else View.GONE
    }
    override fun updateNavButtons() {
        val wv = tabController.activeTab()?.webView
        val canBack = !tabController.isHomeVisible
        val canForward = !tabController.isHomeVisible && (wv?.canGoForward() == true)
        binding.btnBack.isEnabled = canBack; binding.btnBack.alpha = if (canBack) 1.0f else 0.35f
        binding.btnForward.isEnabled = canForward; binding.btnForward.alpha = if (canForward) 1.0f else 0.35f
    }
    override fun runWithSecretGuard(action: () -> Unit) {
        if (!settingsController.secretLockEnabled || settingsController.secretUnlockedSession) { action(); return }
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        @Suppress("DEPRECATION")
        val authIntent = if (km?.isDeviceSecure == true) km.createConfirmDeviceCredentialIntent("قفل الوضع السري — مِحْوَر", "تحقق من هويتك للدخول إلى التبويبات السرية") else null
        if (authIntent != null) { pendingSecretAction = action; deviceAuthLauncher.launch(authIntent) } else action()
    }
    override fun onFullscreenShow(view: View?, callback: WebChromeClient.CustomViewCallback?) {
        if (customFullscreenView != null) { callback?.onCustomViewHidden(); return }
        customFullscreenView = view; customFullscreenCallback = callback
        binding.fullscreenContainer.addView(view); binding.fullscreenContainer.visibility = View.VISIBLE
    }
    override fun onFullscreenHide() {
        customFullscreenView?.let { binding.fullscreenContainer.removeView(it) }
        customFullscreenView = null; customFullscreenCallback?.onCustomViewHidden(); customFullscreenCallback = null
        binding.fullscreenContainer.visibility = View.GONE
    }
    override fun openFindInPage() {
        if (tabController.isHomeVisible) { showToast("افتح صفحة ويب أولاً"); return }
        binding.findBar.visibility = View.VISIBLE; binding.etFindQuery.requestFocus()
    }
    override fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (customFullscreenView == null) {
                tabController.activeTab()?.webView?.evaluateJavascript(
                    "var v=document.querySelector('video'); if(v && v.requestFullscreen){ v.requestFullscreen().catch(function(){}); }", null
                )
            }
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::tabTrayPresenter.isInitialized) tabTrayPresenter.applyResponsiveGridLayout()
    }
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        binding.bottomChrome.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        binding.tvSecretBanner.visibility =
            if (isInPictureInPictureMode || tabController.activeTab()?.isSecret != true || tabController.isHomeVisible) View.GONE else View.VISIBLE
        binding.findBar.visibility = View.GONE
    }
    private fun hideKeyboard(v: View) = (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
    override fun onPause() {
        super.onPause()
        tabManager.saveSession(tabController.isHomeVisible)
        shieldController.persistStats()
        voiceMediaController.onActivityPause(tabController.isHomeVisible, tabController.activeTab())
    }
    override fun onResume() { super.onResume(); voiceMediaController.onActivityResume(tabController.activeTab()) }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) tabController.evictInactive(maxKeepLive = 1)
    }
    override fun onDestroy() {
        downloadController.unregisterCompletionObserver()
        voiceMediaController.shutdown()
        tabController.destroyAllOnActivityDestroy()
        super.onDestroy()
    }
}
