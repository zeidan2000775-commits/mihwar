package com.mihwar.browser

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.CheckBox
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import com.mihwar.browser.SheetUiKit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Controller 7: Owns home quick-site shortcuts and all secondary bottom sheets
 * (One UI Icon Menu, Bookmarks, History, Memory Notes, Clear Data, Browsing Assist,
 * Add Quick Site, and Link Context Menu).
 */
class SheetControllers(
    private val context: Context,
    private val store: MihwarMemoryStore,
    private val dataStore: BrowserDataStore,
    private val settingsController: SettingsController,
    private val voiceMediaController: VoiceMediaController,
    private val downloadController: DownloadController,
    private val browserController: BrowserController,
    private val uiHost: BrowserUiHost,
    private val navigator: BrowserNavigator
) {
    val quickSites = ArrayList<QuickSite>()
    private val offlinePages = OfflinePagesManager(store)
    private val wgStore by lazy { WireGuardProfileStore(store, SecurePrefsStore(context)) }
    private val aiSkills by lazy { MihwarAiSkillsManager(store) }
    private val aiEvolution by lazy { MihwarAiEvolutionEngine(store) }
    private val tripleAi by lazy { MihwarTripleAiEngine(SecurePrefsStore(context), aiSkills, aiEvolution) }

    fun loadQuickSites() {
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
            quickSites.addAll(
                listOf(
                    QuickSite("Google", "https://www.google.com", "google"),
                    QuickSite("YouTube", "https://m.youtube.com", "youtube"),
                    QuickSite("ويكيبيديا", "https://ar.wikipedia.org", "globe"),
                    QuickSite("الترجمة", "https://translate.google.com", "translate"),
                    QuickSite("X", "https://x.com", "x"),
                    QuickSite("واتساب ويب", "https://web.whatsapp.com", "whatsapp"),
                    QuickSite("خرائط Google", "https://maps.google.com", "globe"),
                    QuickSite("أخبار Google", "https://news.google.com", "globe")
                )
            )
            saveQuickSites()
        }
        quickSites.add(QuickSite("إضافة", "", "add", isAddTile = true))
    }

    fun saveQuickSites() {
        val arr = JSONArray()
        quickSites.filter { !it.isAddTile }.forEach {
            arr.put(JSONObject().apply {
                put("t", it.title)
                put("u", it.url)
                put("i", it.iconKey)
            })
        }
        store.save("quick_sites_v9", arr.toString())
    }

    fun confirmRemoveQuickSite(site: QuickSite, onRemoved: () -> Unit) {
        if (site.isAddTile) return
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("حذف الاختصار")
            .setMessage("هل تريد إزالة \"${site.title}\" من الشاشة الرئيسية؟")
            .setPositiveButton("حذف") { _, _ ->
                quickSites.remove(site)
                saveQuickSites()
                onRemoved()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    fun pinCurrentPageToHome(tab: MihwarTab?, isHomeVisible: Boolean, onUpdated: () -> Unit) {
        if (tab == null || isHomeVisible || !tab.url.startsWith("http")) {
            uiHost.showToast("افتح موقعاً أولاً لتثبيته")
            return
        }
        if (tab.isSecret) {
            uiHost.showToast("الوضع السري يمنع التثبيت على الشاشة الرئيسية")
            return
        }
        quickSites.add((quickSites.size - 1).coerceAtLeast(0), QuickSite(tab.title.take(14), tab.url, guessIconKey(tab.url)))
        saveQuickSites()
        onUpdated()
        uiHost.showToast("تم تثبيت الموقع على الشاشة الرئيسية")
    }

    fun showOneUiIconMenuSheet(
        lastClosedTitle: String?,
        activeTab: MihwarTab?,
        allTabs: List<MihwarTab>,
        onQuickSitesChanged: () -> Unit,
        onApplyPrefs: (android.webkit.WebView, String, Boolean) -> Unit
    ) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, context.getString(R.string.menu_title)))
        root.addView(
            SheetUiKit.sheetButton(context, "مكتبة مِحْوَر الموحدة (الإشارات · السجل · الملاحظات)", accent = true) {
                sheet.dismiss()
                showMihwarLibrarySheet(activeTab, LibraryFilterTab.ALL)
            }
        )
        root.addView(
            SheetUiKit.sheetButton(context, "الوضع العائم (تشغيل مِحْوَر فوق أي تطبيق)") {
                sheet.dismiss()
                MihwarFloatingOverlayService.launchOrRequestPermission(context, activeTab?.url)
            }
        )
        val wgStatusLabel = if (MihwarWireGuardController.isConnected) {
            "VPN مشفّر متصل: ${MihwarWireGuardController.activeProfile?.countryLabel ?: "WireGuard"}"
        } else {
            "VPN تغيير الدول (WireGuard مشفّر وآمن)"
        }
        root.addView(
            SheetUiKit.sheetButton(context, "عقل مِحْوَر الثلاثي (3 ذكاء اصطناعي + مهارات + تدريب)", accent = true) {
                sheet.dismiss()
                showTripleAiStudioSheet(activeTab)
            }
        )
        root.addView(
            SheetUiKit.sheetButton(context, wgStatusLabel) {
                sheet.dismiss()
                showWireGuardVpnSheet()
            }
        )
        root.addView(
            SheetUiKit.sheetButton(context, "درع الأمن السيبراني + DNS الخاص") {
                sheet.dismiss()
                showCyberAndPrivacySheet(activeTab, allTabs, onApplyPrefs)
            }
        )
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (settingsController.eyeComfortEnabled) "فلتر حماية العين الليلي: مفعّل" else "فلتر حماية العين الليلي: متوقف"
            ) {
                val next = !settingsController.eyeComfortEnabled
                settingsController.setEyeComfort(next)
                uiHost.refreshAllBadges()
                uiHost.showCalmFeedback(if (next) "تم تفعيل فلتر حماية العين الدافئ" else "تم إيقاف فلتر حماية العين")
                sheet.dismiss()
            }
        )
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (settingsController.liteDataSaverEnabled) "وضع السرعة وتوفير البيانات (Lite): مفعّل" else "وضع السرعة وتوفير البيانات (Lite): متوقف"
            ) {
                val next = !settingsController.liteDataSaverEnabled
                settingsController.setLiteDataSaver(next)
                allTabs.forEach { t -> t.webView?.let { onApplyPrefs(it, t.currentPageHost, t.isSecret) } }
                uiHost.showCalmFeedback(if (next) "تم تفعيل وضع السرعة (إيقاف الصور الثقيلة)" else "تم استعادة تحميل الصور الطبيعي")
                sheet.dismiss()
            }
        )
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (AdBlockEngine.blockCookieBanners) "حجب نوافذ الكوكيز المزعجة: مفعّل" else "حجب نوافذ الكوكيز المزعجة: متوقف"
            ) {
                AdBlockEngine.blockCookieBanners = !AdBlockEngine.blockCookieBanners
                AdBlockEngine.persistConfig(store)
                if (AdBlockEngine.blockCookieBanners) activeTab?.webView?.evaluateJavascript(AdBlockEngine.cookieBannerBlockerJs, null)
                uiHost.showCalmFeedback(if (AdBlockEngine.blockCookieBanners) "تم تفعيل حجب نوافذ الكوكيز تلقائياً" else "تم إيقاف حجب نوافذ الكوكيز")
                sheet.dismiss()
            }
        )
        if (!navigator.isHomeVisible() && activeTab != null && !activeTab.isSecret && activeTab.url.startsWith("http")) {
            root.addView(
                SheetUiKit.sheetButton(context, "حفظ الصفحة للقراءة بدون إنترنت (Offline)") {
                    val wv = activeTab.webView
                    if (wv != null) {
                        offlinePages.saveWebViewArchive(context, wv, activeTab) { rec ->
                            uiHost.runOnUi {
                                uiHost.showCalmFeedback(
                                    if (rec != null) "تم حفظ الصفحة في مكتبة مِحْوَر للقراءة بدون إنترنت"
                                    else "تعذّر حفظ الصفحة حالياً"
                                )
                            }
                        }
                    }
                    sheet.dismiss()
                }
            )
        }

        if (!lastClosedTitle.isNullOrBlank()) {
            root.addView(
                SheetUiKit.sheetButton(context, "إعادة فتح آخر تبويب مغلق (${lastClosedTitle.take(28)})", accent = true) {
                    sheet.dismiss()
                    navigator.reopenLastClosedTab()
                }
            )
        }

        val grid = GridLayout(context).apply {
            columnCount = 3
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 6.dp(context) }
        }

        val tiles = listOf(
            Triple(R.drawable.ic_history, context.getString(R.string.menu_history)) { sheet.dismiss(); showMihwarLibrarySheet(activeTab, LibraryFilterTab.HISTORY) },
            Triple(R.drawable.ic_bookmark, context.getString(R.string.menu_bookmarks)) { sheet.dismiss(); showMihwarLibrarySheet(activeTab, LibraryFilterTab.BOOKMARKS) },
            Triple(R.drawable.ic_memory, context.getString(R.string.menu_memory)) { sheet.dismiss(); showMihwarLibrarySheet(activeTab, LibraryFilterTab.NOTES) },
            Triple(R.drawable.ic_download, context.getString(R.string.menu_downloads)) { sheet.dismiss(); downloadController.showDownloadsSheet() },
            Triple(R.drawable.ic_video, context.getString(R.string.menu_video)) {
                sheet.dismiss()
                voiceMediaController.showMihwarAssistSheet(
                    AssistTab.VIDEO_PRO, navigator.isHomeVisible(), activeTab, browserController::decodeJsString,
                    { browserController.toggleReaderMode(activeTab?.webView) },
                    { allTabs.forEach { t -> t.webView?.let { onApplyPrefs(it, t.currentPageHost, t.isSecret) } } }
                )
            },
            Triple(R.drawable.ic_add, context.getString(R.string.menu_pin)) {
                sheet.dismiss(); pinCurrentPageToHome(activeTab, navigator.isHomeVisible(), onQuickSitesChanged)
            },
            Triple(R.drawable.ic_search, context.getString(R.string.menu_find)) { sheet.dismiss(); uiHost.openFindInPage() },
            Triple(R.drawable.ic_desktop, context.getString(R.string.menu_zoom)) {
                sheet.dismiss(); settingsController.showTextZoomSheet(null, allTabs, activeTab, onApplyPrefs)
            },
            Triple(R.drawable.ic_speaker, context.getString(R.string.menu_speaker)) {
                sheet.dismiss()
                voiceMediaController.showMihwarAssistSheet(
                    AssistTab.VOICE_TTS, navigator.isHomeVisible(), activeTab, browserController::decodeJsString,
                    { browserController.toggleReaderMode(activeTab?.webView) },
                    { allTabs.forEach { t -> t.webView?.let { onApplyPrefs(it, t.currentPageHost, t.isSecret) } } }
                )
            },
            Triple(R.drawable.ic_print, context.getString(R.string.menu_print)) { sheet.dismiss(); browserController.printCurrentPage(activeTab) },
            Triple(R.drawable.ic_close, context.getString(R.string.menu_clear_data)) { sheet.dismiss(); showClearDataSheet(allTabs) },
            Triple(R.drawable.ic_shield, context.getString(R.string.menu_settings)) {
                sheet.dismiss(); settingsController.showSettingsAndSecuritySheet(allTabs, onApplyPrefs)
            }
        )

        for ((iconRes, label, action) in tiles) {
            val tile = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_menu_tile)
                setPadding(8.dp(context), 12.dp(context), 8.dp(context), 10.dp(context))
                minimumHeight = 76.dp(context)
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(5.dp(context), 5.dp(context), 5.dp(context), 5.dp(context))
                }
                setOnClickListener { action() }
            }
            tile.addView(ImageView(context).apply {
                setImageResource(iconRes)
                layoutParams = LinearLayout.LayoutParams(24.dp(context), 24.dp(context))
            })
            tile.addView(TextView(context).apply {
                text = label
                setTextColor(Color.parseColor("#EDF1F7"))
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(0, 6.dp(context), 0, 0)
            })
            grid.addView(tile)
        }
        root.addView(grid)
        sheet.show()
    }




    fun showTripleAiStudioSheet(activeTab: MihwarTab?) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, "عقل مِحْوَر الثلاثي (AI Agents Studio)"))
        val configured = tripleAi.configuredCount()
        val g1 = if (tripleAi.hasApiKey(AiProviderSlot.PRIMARY_1_GEMINI)) "✓" else "○"
        val g2 = if (tripleAi.hasApiKey(AiProviderSlot.PRIMARY_2_GROQ)) "✓" else "○"
        val g3 = if (tripleAi.hasApiKey(AiProviderSlot.BACKUP_3_OPENAI)) "✓" else "○"
        val rulesCount = aiSkills.listTrainingRules().size
        val lessonsCount = aiSkills.listStudyLessons().size
        root.addView(
            SheetUiKit.sheetSubtitle(
                context,
                "أساسي1 Gemini [$g1] · أساسي2 Groq [$g2] · احتياطي3 OpenAI [$g3] · قواعد:$rulesCount · دروس:$lessonsCount"
            )
        )

        var selectedMode = AiExecutionMode.SMART_AUTO
        var selectedSkill: MihwarAiSkill? = null // null = Auto-Skill Router
        var lastAiReply = ""

        // Top controls: Keys + Train/Study + New Chat
        val topRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        topRow.addView(SheetUiKit.sheetButton(context, "مفاتيح الـ3 ($configured/3)") {
            sheet.dismiss()
            showTripleAiKeysDialog(activeTab)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 4.dp(context) }
        })
        topRow.addView(SheetUiKit.sheetButton(context, "علّم ودرّس الذكاء") {
            sheet.dismiss()
            showAiTrainingDialog(activeTab)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 4.dp(context) }
        })
        topRow.addView(SheetUiKit.sheetButton(context, "محادثة جديدة") {
            tripleAi.clearConversation()
            uiHost.showCalmFeedback("تم بدء جلسة محادثة جديدة")
            sheet.dismiss()
            showTripleAiStudioSheet(activeTab)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f)
        })
        root.addView(topRow)
        val evoBtnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 6.dp(context)
            }
        }
        val evoTotal = aiEvolution.listAllEvolvedRules().size
        evoBtnRow.addView(SheetUiKit.sheetButton(context, "مختبر التطوير المتبادل بحدود آمنة (تحسينات: $evoTotal)") {
            sheet.dismiss()
            showAiEvolutionLabSheet(activeTab)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        root.addView(evoBtnRow)

        // Mode Selector Pills (Smart Auto | Council Consensus | Browser Agent)
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 8.dp(context)
            }
        }
        lateinit var renderModePills: () -> Unit
        renderModePills = {
            modeRow.removeAllViews()
            for (m in AiExecutionMode.values()) {
                val sel = m == selectedMode
                modeRow.addView(TextView(context).apply {
                    text = m.labelAr
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setPadding(8.dp(context), 7.dp(context), 8.dp(context), 7.dp(context))
                    setTextColor(Color.parseColor(if (sel) "#090C12" else "#EFECE6"))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 16.dp(context).toFloat()
                        setColor(Color.parseColor(if (sel) "#C9A96E" else "#162238"))
                        setStroke(1.dp(context), Color.parseColor(if (sel) "#C9A96E" else "#7D6342"))
                    }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = 4.dp(context)
                    }
                    setOnClickListener {
                        selectedMode = m
                        renderModePills()
                    }
                })
            }
        }
        renderModePills()
        root.addView(modeRow)

        // Skill Chips (Auto + 12 Built-in + Custom)
        val skillScroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 8.dp(context)
            }
        }
        val skillRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        skillScroll.addView(skillRow)
        root.addView(skillScroll)

        lateinit var renderSkillChips: () -> Unit
        renderSkillChips = {
            skillRow.removeAllViews()
            val items: List<Pair<MihwarAiSkill?, String>> = listOf(null to "اختيار تلقائي ذكي") +
                aiSkills.listAllSkills().map { it to it.title }
            for ((sk, label) in items) {
                val sel = sk?.id == selectedSkill?.id
                skillRow.addView(TextView(context).apply {
                    text = label
                    textSize = 11.5f
                    setPadding(11.dp(context), 6.dp(context), 11.dp(context), 6.dp(context))
                    setTextColor(Color.parseColor(if (sel) "#090C12" else "#EFECE6"))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 18.dp(context).toFloat()
                        setColor(Color.parseColor(if (sel) "#C9A96E" else "#2B3B55"))
                        setStroke(1.dp(context), Color.parseColor("#7D6342"))
                    }
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = 6.dp(context)
                    }
                    setOnClickListener {
                        selectedSkill = sk
                        renderSkillChips()
                    }
                })
            }
        }
        renderSkillChips()

        // Multi-turn Chat Transcript Box
        val outScroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 215.dp(context)).apply {
                topMargin = 8.dp(context)
            }
        }
        val tvReply = TextView(context).apply {
            setTextColor(Color.parseColor("#EFECE6"))
            textSize = 13f
            setBackgroundResource(R.drawable.bg_menu_tile)
            setPadding(12.dp(context), 12.dp(context), 12.dp(context), 12.dp(context))
        }
        outScroll.addView(tvReply)
        root.addView(outScroll)

        fun renderTranscript(statusLine: String? = null) {
            val hist = tripleAi.getConversationHistory()
            if (hist.isEmpty() && statusLine == null) {
                tvReply.text = "عقل مِحْوَر الثلاثي جاهز (12 مهارة + مجلس عقول + وكيل تنفيذي).\nاكتب سؤالك أو اضغط أحد الأزرار السريعة بالأسفل."
                return
            }
            val sb = StringBuilder()
            hist.forEach { msg ->
                if (msg.isUser) {
                    sb.append("أنت: ").append(msg.text).append("\n\n")
                } else {
                    if (msg.providerLabel.isNotBlank()) sb.append("[").append(msg.providerLabel).append("]\n")
                    sb.append(msg.text).append("\n\n")
                }
            }
            if (statusLine != null) sb.append(statusLine)
            tvReply.text = sb.toString().trim()
            outScroll.post { outScroll.fullScroll(View.FOCUS_DOWN) }
        }
        renderTranscript()

        val etPrompt = SheetUiKit.styledEditText(context, "اسأل، اطلب تنفيذ مهمة، أو قل له (تذكّر أن...)")
        root.addView(etPrompt)

        fun executeSafeAgentActions(actions: List<AiBrowserAction>): List<String> {
            val badges = ArrayList<String>()
            for (act in actions) {
                when (act.type) {
                    AiActionType.OPEN_URL -> {
                        if (MihwarAiBrowserAgent.isSafeHttpsUrl(act.argument)) {
                            navigator.openUrlInNewTab(act.argument, activeTab?.isSecret == true)
                            badges.add("✓ تم فتح الرابط الآمن")
                        }
                    }
                    AiActionType.SEARCH -> {
                        val encoded = URLEncoder.encode(act.argument, "UTF-8")
                        navigator.openUrlInNewTab("https://www.google.com/search?q=$encoded", activeTab?.isSecret == true)
                        badges.add("✓ تم البحث: ${act.argument.take(28)}")
                    }
                    AiActionType.SAVE_OFFLINE -> {
                        val wv = activeTab?.webView
                        if (wv != null && !navigator.isHomeVisible()) {
                            offlinePages.saveWebViewArchive(context, wv, activeTab) { rec ->
                                if (rec != null) uiHost.runOnUi { uiHost.showCalmFeedback("حفظ الوكيل الصفحة بدون إنترنت") }
                            }
                            badges.add("✓ حفظ الصفحة بدون إنترنت")
                        }
                    }
                    AiActionType.TOGGLE_READER -> {
                        browserController.toggleReaderMode(activeTab?.webView)
                        badges.add("✓ تم تبديل وضع القراءة")
                    }
                    AiActionType.TOGGLE_EYE_COMFORT -> {
                        val next = !settingsController.eyeComfortEnabled
                        settingsController.setEyeComfort(next)
                        activeTab?.webView?.let { settingsController.applySiteDisplayPrefs(it, activeTab.currentPageHost, activeTab.isSecret) }
                        badges.add(if (next) "✓ تفعيل راحة العين" else "✓ إيقاف راحة العين")
                    }
                    AiActionType.BOOKMARK -> {
                        val url = activeTab?.url.orEmpty()
                        if (url.startsWith("http")) {
                            val title = act.argument.ifBlank { activeTab?.title ?: url }
                            dataStore.toggleBookmarkAsync(title, url) {}
                            badges.add("✓ تم الحفظ في المفضلة")
                        }
                    }
                    AiActionType.SPEAK -> {
                        voiceMediaController.speak(act.argument)
                        badges.add("✓ بدأت القراءة الصوتية")
                    }
                    AiActionType.REMEMBER -> {
                        if (aiSkills.addTrainingRule(act.argument)) {
                            badges.add("✓ تعلّم وحفظ: ${act.argument.take(32)}")
                        }
                    }
                    AiActionType.HIGHLIGHT -> {
                        val js = MihwarAiBrowserAgent.buildHighlightKeywordJs(act.argument)
                        activeTab?.webView?.evaluateJavascript(js, null)
                        badges.add("✓ تظليل: ${act.argument.take(24)}")
                    }
                }
            }
            return badges
        }

        fun submitPrompt(overridePrompt: String? = null, overrideSkillId: String? = null) {
            val q = (overridePrompt ?: etPrompt.text.toString()).trim()
            val skill = if (overrideSkillId != null) {
                aiSkills.listAllSkills().firstOrNull { it.id == overrideSkillId }
            } else selectedSkill
            val isSecret = activeTab?.isSecret == true
            val modeNow = selectedMode
            etPrompt.setText("")
            renderTranscript("جارٍ التفكير عبر ${modeNow.labelAr}...")

            fun runWithPageText(pageText: String) {
                tripleAi.askAsync(q, pageText, skill, isSecret, preferredSlot = null, mode = modeNow) { res ->
                    uiHost.runOnUi {
                        lastAiReply = res.text
                        val executedBadges = executeSafeAgentActions(res.actions)
                        val meta = buildString {
                            append("[${res.answeredBy.roleAr}: ${res.answeredBy.labelAr} · ${res.latencyMs}ms]")
                            if (res.note.isNotBlank()) append(" • ${res.note}")
                            if (executedBadges.isNotEmpty()) append("\n").append(executedBadges.joinToString("  |  "))
                        }
                        renderTranscript(meta)
                    }
                }
            }

            val wv = activeTab?.webView
            if (!navigator.isHomeVisible() && wv != null && !isSecret) {
                wv.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
                    runWithPageText(browserController.decodeJsString(raw))
                }
            } else {
                runWithPageText("")
            }
        }

        // Quick 1-Tap Page Shortcuts
        val quickRow = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 6.dp(context)
            }
        }
        val quickBox = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val quickActions = listOf(
            Triple("لخّص الصفحة", "لخّص هذه الصفحة باحترافية", "summarize"),
            Triple("اشرح لي", "اشرح موضوع الصفحة بأبسط أسلوب", "tutor"),
            Triple("ترجم للعربي", "ترجم أهم ما في الصفحة للعربية", "translate"),
            Triple("افحص الأمان", "افحص أمان ومصداقية هذه الصفحة", "cyber_analyst"),
            Triple("اختبرني", "اصنع لي اختباراً سريعاً من هذه الصفحة", "quiz_master")
        )
        for ((lbl, promptTxt, skId) in quickActions) {
            quickBox.addView(TextView(context).apply {
                text = lbl
                textSize = 11.5f
                setTextColor(Color.parseColor("#C9A96E"))
                setPadding(10.dp(context), 5.dp(context), 10.dp(context), 5.dp(context))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 14.dp(context).toFloat()
                    setColor(Color.parseColor("#162238"))
                    setStroke(1.dp(context), Color.parseColor("#7D6342"))
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = 6.dp(context)
                }
                setOnClickListener { submitPrompt(promptTxt, skId) }
            })
        }
        quickRow.addView(quickBox)
        root.addView(quickRow)

        root.addView(SheetUiKit.sheetButton(context, "إرسال للذكاء الثلاثي", accent = true) {
            submitPrompt()
        })

        val actRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        actRow.addView(SheetUiKit.sheetButton(context, "استمع صوتياً") {
            if (lastAiReply.isNotBlank()) voiceMediaController.speak(lastAiReply)
            else uiHost.showCalmFeedback("أرسل سؤالاً أولاً للاستماع للإجابة")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 4.dp(context); topMargin = 4.dp(context) }
        })
        actRow.addView(SheetUiKit.sheetButton(context, "حفظ بالمكتبة") {
            if (lastAiReply.isNotBlank()) {
                dataStore.addNoteAsync(lastAiReply.take(2500), activeTab?.url.orEmpty()) {
                    uiHost.runOnUi { uiHost.showCalmFeedback("تم حفظ إجابة الذكاء في مكتبة مِحْوَر") }
                }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 4.dp(context); topMargin = 4.dp(context) }
        })
        root.addView(actRow)

        sheet.show()
    }

    private fun showTripleAiKeysDialog(activeTab: MihwarTab?) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp(context), 10.dp(context), 16.dp(context), 4.dp(context))
        }
        val etGemini = SheetUiKit.styledEditText(context, "مفتاح الأساسي 1: Gemini API Key (مجاني من AI Studio)")
        val etGroq = SheetUiKit.styledEditText(context, "مفتاح الأساسي 2: Groq API Key (مجاني من console.groq.com)")
        val etOpenAi = SheetUiKit.styledEditText(context, "مفتاح الاحتياطي 3: OpenAI API Key (sk-...)")
        val tvDiag = TextView(context).apply {
            text = "المفاتيح تُحفظ مشفّرة بالكامل عبر Android Keystore AES-256-GCM."
            setTextColor(Color.parseColor("#C8BFA8"))
            textSize = 12f
            setPadding(4.dp(context), 8.dp(context), 4.dp(context), 4.dp(context))
        }
        box.addView(etGemini); box.addView(etGroq); box.addView(etOpenAi); box.addView(tvDiag)

        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("مفاتيح الـ 3 ذكاء + اختبار الاتصال")
            .setView(box)
            .setPositiveButton("حفظ مشفّراً") { _, _ ->
                if (etGemini.text.isNotBlank()) tripleAi.saveApiKey(AiProviderSlot.PRIMARY_1_GEMINI, etGemini.text.toString())
                if (etGroq.text.isNotBlank()) tripleAi.saveApiKey(AiProviderSlot.PRIMARY_2_GROQ, etGroq.text.toString())
                if (etOpenAi.text.isNotBlank()) tripleAi.saveApiKey(AiProviderSlot.BACKUP_3_OPENAI, etOpenAi.text.toString())
                uiHost.showCalmFeedback("تم تشفير وحفظ مفاتيح الذكاء بأمان")
                showTripleAiStudioSheet(activeTab)
            }
            .setNeutralButton("اختبار المحركات الـ 3") { _, _ ->
                if (etGemini.text.isNotBlank()) tripleAi.saveApiKey(AiProviderSlot.PRIMARY_1_GEMINI, etGemini.text.toString())
                if (etGroq.text.isNotBlank()) tripleAi.saveApiKey(AiProviderSlot.PRIMARY_2_GROQ, etGroq.text.toString())
                if (etOpenAi.text.isNotBlank()) tripleAi.saveApiKey(AiProviderSlot.BACKUP_3_OPENAI, etOpenAi.text.toString())
                uiHost.showCalmFeedback("جارٍ فحص اتصال المحركات الـ 3...")
                tripleAi.testAllProvidersAsync { list ->
                    val report = list.joinToString("\n") { "${it.slot.roleAr} (${it.slot.labelAr}): ${it.statusAr}" }
                    uiHost.runOnUi {
                        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("نتيجة فحص المحركات الـ 3")
                            .setMessage(report)
                            .setPositiveButton("حسناً") { _, _ -> showTripleAiStudioSheet(activeTab) }
                            .show()
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showAiTrainingDialog(activeTab: MihwarTab?) {
        val scroll = ScrollView(context)
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp(context), 10.dp(context), 16.dp(context), 4.dp(context))
        }
        scroll.addView(box)

        val etRule = SheetUiKit.styledEditText(context, "1) قاعدة تدريب دائمة (مثال: اختصر دائماً في 5 نقاط بالعربي)")
        val etLessonTopic = SheetUiKit.styledEditText(context, "2) درّس الذكاء — عنوان الدرس أو المعلومة (اختياري)")
        val etLessonBody = SheetUiKit.styledEditText(context, "محتوى الدرس / ملاحظاتك الدراسية ليحفظها الذكاء")
        val etSkillTitle = SheetUiKit.styledEditText(context, "3) مهارة جديدة — اسم المهارة (اختياري)")
        val etSkillInst = SheetUiKit.styledEditText(context, "تعليمات المهارة الجديدة (اختياري)")
        val tvSummary = TextView(context).apply {
            text = "المحفوظ حالياً: ${aiSkills.listTrainingRules().size} قاعدة تدريب · ${aiSkills.listStudyLessons().size} درس معرفي · ${aiSkills.listCustomSkills().size} مهارة مخصصة"
            setTextColor(Color.parseColor("#C9A96E"))
            textSize = 12f
            setPadding(4.dp(context), 8.dp(context), 4.dp(context), 4.dp(context))
        }
        box.addView(etRule)
        box.addView(etLessonTopic)
        box.addView(etLessonBody)
        box.addView(etSkillTitle)
        box.addView(etSkillInst)
        box.addView(tvSummary)

        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("علّم ودرّب ودرّس عقل مِحْوَر")
            .setView(scroll)
            .setPositiveButton("حفظ التعليم") { _, _ ->
                var savedAny = false
                if (etRule.text.isNotBlank()) {
                    aiSkills.addTrainingRule(etRule.text.toString())
                    savedAny = true
                }
                if (etLessonTopic.text.isNotBlank() && etLessonBody.text.isNotBlank()) {
                    aiSkills.addStudyLesson(etLessonTopic.text.toString(), etLessonBody.text.toString())
                    savedAny = true
                }
                if (etSkillTitle.text.isNotBlank() && etSkillInst.text.isNotBlank()) {
                    aiSkills.addCustomSkill(etSkillTitle.text.toString(), etSkillInst.text.toString())
                    savedAny = true
                }
                if (savedAny) uiHost.showCalmFeedback("تم تحديث ذاكرة ومهارات عقل مِحْوَر")
                showTripleAiStudioSheet(activeTab)
            }
            .setNeutralButton("مسح التدريب والدروس") { _, _ ->
                aiSkills.clearTrainingRules()
                aiSkills.clearStudyLessons()
                uiHost.showCalmFeedback("تم مسح قواعد التدريب والدروس المخصصة")
                showTripleAiStudioSheet(activeTab)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showAiEvolutionLabSheet(activeTab: MihwarTab?) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, "مختبر التطوير المتبادل (بحدود آمنة)"))

        val usedToday = aiEvolution.getCyclesUsedToday()
        val maxToday = aiEvolution.getMaxDailyCycles()
        val g1Count = aiEvolution.listEvolvedRulesFor(AiProviderSlot.PRIMARY_1_GEMINI).size
        val g2Count = aiEvolution.listEvolvedRulesFor(AiProviderSlot.PRIMARY_2_GROQ).size
        val g3Count = aiEvolution.listEvolvedRulesFor(AiProviderSlot.BACKUP_3_OPENAI).size

        root.addView(
            SheetUiKit.sheetSubtitle(
                context,
                "الدورات اليوم: $usedToday/$maxToday · تحسينات Gemini: $g1Count/12 · Groq: $g2Count/12 · OpenAI: $g3Count/12"
            )
        )

        // Immutable Safety Constitution Banner
        val tvConstitution = TextView(context).apply {
            text = "الحدود الدستورية الصارمة (غير قابلة للتعديل من أي ذكاء):\n" +
                "• كل ذكاء يطوّر أسلوب وجودة الآخر فقط (Gemini ↔ Groq ↔ OpenAI).\n" +
                "• ممنوع المساس بالأمان، التبويب السري، المفاتيح، الـ VPN، أو أوامرك اليدوية.\n" +
                "• سقف يومي صارم ($maxToday دورات/يوم) + سقف 12 تحسيناً لكل ذكاء + تراجع فوري."
            setTextColor(Color.parseColor("#C8BFA8"))
            textSize = 11.5f
            setBackgroundResource(R.drawable.bg_menu_tile)
            setPadding(12.dp(context), 10.dp(context), 12.dp(context), 10.dp(context))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = 8.dp(context)
            }
        }
        root.addView(tvConstitution)

        val logScroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 185.dp(context)).apply {
                bottomMargin = 8.dp(context)
            }
        }
        val tvLog = TextView(context).apply {
            setTextColor(Color.parseColor("#EFECE6"))
            textSize = 12.5f
            setBackgroundResource(R.drawable.bg_menu_tile)
            setPadding(12.dp(context), 10.dp(context), 12.dp(context), 10.dp(context))
        }
        logScroll.addView(tvLog)
        root.addView(logScroll)

        fun renderEvolutionLog(headerLine: String? = null) {
            val rules = aiEvolution.listAllEvolvedRules()
            val audit = aiEvolution.listAuditLog()
            val sb = StringBuilder()
            if (headerLine != null) sb.append(headerLine).append("\n\n")
            if (rules.isEmpty() && audit.isEmpty()) {
                sb.append("لا توجد تحسينات متبادلة بعد — اضغط «تشغيل دورة تطوير متبادل» ليراجع كل ذكاء أداء الآخر ويطوّره ضمن الحدود.")
            } else {
                if (rules.isNotEmpty()) {
                    sb.append("التحسينات المعتمدة حالياً (${rules.size}):\n")
                    rules.takeLast(10).forEach { r ->
                        sb.append("• [${r.coachSlot.labelAr} → ${r.targetSlot.labelAr}]: ${r.ruleText}\n")
                    }
                    sb.append("\n")
                }
                val rejected = audit.filter { !it.accepted }.takeLast(4)
                if (rejected.isNotEmpty()) {
                    sb.append("اقتراحات رُفضت تلقائياً بواسطة حارس الحدود:\n")
                    rejected.forEach { e ->
                        sb.append("× ${e.proposedRule.take(60)} (${e.reasonAr})\n")
                    }
                }
            }
            tvLog.text = sb.toString().trim()
        }
        renderEvolutionLog()

        root.addView(SheetUiKit.sheetButton(context, "تشغيل دورة تطوير متبادل الآن (Gemini ↔ Groq ↔ OpenAI)", accent = true) {
            tvLog.text = "جارٍ تشغيل جلسة المراجعة والتطوير المتبادل تحت رقابة حارس الحدود..."
            tripleAi.runPeerEvolutionAsync(activeTab?.isSecret == true) { report ->
                uiHost.runOnUi {
                    renderEvolutionLog(report.summaryAr)
                    uiHost.showCalmFeedback(report.summaryAr)
                }
            }
        })

        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 6.dp(context)
            }
        }
        bottomRow.addView(SheetUiKit.sheetButton(context, "تراجع كامل (Rollback)") {
            aiEvolution.rollbackAllEvolution()
            uiHost.showCalmFeedback("تم مسح جميع تطويرات الذكاء وإعادة الضبط بأمان")
            renderEvolutionLog("تم التراجع الكامل — قواعدك اليدوية ودروسك محفوظة كما هي.")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 4.dp(context) }
        })
        bottomRow.addView(SheetUiKit.sheetButton(context, "رجوع لـ AI Studio") {
            sheet.dismiss()
            showTripleAiStudioSheet(activeTab)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 4.dp(context) }
        })
        root.addView(bottomRow)

        sheet.show()
    }

    fun showWireGuardVpnSheet() {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, "VPN تغيير الدول (WireGuard مشفّر)"))
        val connectedProfile = MihwarWireGuardController.activeProfile
        val statusText = if (MihwarWireGuardController.isConnected && connectedProfile != null) {
            "الحالة: متصل ومشفّر بالكامل — ${connectedProfile.countryLabel} (${connectedProfile.endpointHost})"
        } else {
            "الحالة: غير متصل — استورد ملف .conf رسمي (مثل Proton VPN المجاني) لتغيير دولتك بأمان."
        }
        root.addView(SheetUiKit.sheetSubtitle(context, statusText))

        if (MihwarWireGuardController.isConnected) {
            root.addView(SheetUiKit.sheetButton(context, "فصل اتصال الـ VPN الآن", accent = true) {
                MihwarWireGuardController.disconnect(context) {
                    uiHost.runOnUi { uiHost.showCalmFeedback("تم فصل اتصال WireGuard VPN") }
                }
                sheet.dismiss()
            })
        }

        root.addView(SheetUiKit.sheetButton(context, "إضافة دولة / خادم جديد (لصق إعداد .conf)", accent = !MihwarWireGuardController.isConnected) {
            sheet.dismiss()
            showImportWireGuardDialog()
        })

        val profiles = wgStore.listProfiles()
        if (profiles.isEmpty()) {
            root.addView(
                SheetUiKit.sheetSubtitle(
                    context,
                    "كيف تضيف دولاً مجاناً بأمان (0 ريال):\n" +
                        "1. افتح حسابك المجاني في Proton VPN → Downloads → WireGuard.\n" +
                        "2. نزّل ملف .conf لأي دولة مجانية (هولندا، أمريكا، اليابان، رومانيا، بولندا).\n" +
                        "3. انسخ نص الملف والصقه هنا؛ يُحفظ مفتاحك مشفّراً بـ Android Keystore AES-256-GCM."
                )
            )
        } else {
            root.addView(SheetUiKit.sheetSubtitle(context, "الدول والخوادم المحفوظة (مشفّرة محلياً):"))
            val scroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 240.dp(context))
            }
            val listBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            scroll.addView(listBox)
            root.addView(scroll)

            for (profile in profiles) {
                val isCurrent = MihwarWireGuardController.isConnected && connectedProfile?.id == profile.id
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_menu_tile)
                    setPadding(12.dp(context), 10.dp(context), 12.dp(context), 10.dp(context))
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = 8.dp(context)
                    }
                }
                card.addView(TextView(context).apply {
                    text = if (isCurrent) "${profile.countryLabel}  •  متصل الآن" else profile.countryLabel
                    setTextColor(Color.parseColor(if (isCurrent) "#6FD1A7" else "#EFECE6"))
                    textSize = 14f
                })
                card.addView(TextView(context).apply {
                    text = "الخادم: ${profile.endpointHost} (مشفّر AES-256-GCM)"
                    setTextColor(Color.parseColor("#C8BFA8"))
                    textSize = 11.5f
                    setPadding(0, 2.dp(context), 0, 6.dp(context))
                })
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(TextView(context).apply {
                    text = if (isCurrent) "فصل" else "اتصال بهذه الدولة"
                    setTextColor(Color.parseColor("#C9A96E"))
                    textSize = 13f
                    setPadding(0, 4.dp(context), 18.dp(context), 4.dp(context))
                    setOnClickListener {
                        if (isCurrent) {
                            MihwarWireGuardController.disconnect(context) {
                                uiHost.runOnUi { uiHost.showCalmFeedback("تم فصل اتصال VPN") }
                            }
                            sheet.dismiss()
                        } else {
                            val prep = MihwarWireGuardController.prepareVpnIntent(context)
                            if (prep != null) {
                                runCatching { context.startActivity(prep) }
                                uiHost.showToast("وافق على صلاحية VPN في أندرويد ثم اضغط اتصال مرة أخرى", long = true)
                            } else {
                                uiHost.showCalmFeedback("جارٍ الاتصال بـ ${profile.countryLabel}...")
                                MihwarWireGuardController.connect(context, profile, wgStore) { ok, msg ->
                                    uiHost.runOnUi { uiHost.showCalmFeedback(msg) }
                                }
                                sheet.dismiss()
                            }
                        }
                    }
                })
                row.addView(TextView(context).apply {
                    text = "حذف"
                    setTextColor(Color.parseColor("#E88383"))
                    textSize = 13f
                    setPadding(0, 4.dp(context), 8.dp(context), 4.dp(context))
                    setOnClickListener {
                        if (isCurrent) MihwarWireGuardController.disconnect(context)
                        wgStore.deleteProfile(profile.id)
                        sheet.dismiss()
                        showWireGuardVpnSheet()
                    }
                })
                card.addView(row)
                listBox.addView(card)
            }
        }
        sheet.show()
    }

    private fun showImportWireGuardDialog() {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp(context), 12.dp(context), 16.dp(context), 4.dp(context))
        }
        val etCountry = SheetUiKit.styledEditText(context, "اسم الدولة (مثال: هولندا — Proton)")
        val etConf = SheetUiKit.styledEditText(context, "الصق محتوى ملف .conf الكامل هنا ([Interface] ... [Peer] ...)").apply {
            minLines = 5
            maxLines = 8
        }
        box.addView(etCountry)
        box.addView(etConf)

        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("استيراد دولة WireGuard (مشفّر)")
            .setView(box)
            .setPositiveButton("حفظ مشفّراً") { _, _ ->
                val res = wgStore.importProfile(etCountry.text.toString(), etConf.text.toString())
                res.onSuccess { p ->
                    uiHost.showCalmFeedback("تم حفظ «${p.countryLabel}» مشفّراً في مخزن المفاتيح")
                    showWireGuardVpnSheet()
                }.onFailure { e ->
                    uiHost.showToast("ملف غير صالح: ${e.message}", long = true)
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    fun showCyberAndPrivacySheet(
        activeTab: MihwarTab?,
        allTabs: List<MihwarTab>,
        onApplyPrefs: (android.webkit.WebView, String, Boolean) -> Unit
    ) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, "درع الأمن السيبراني والخصوصية"))
        root.addView(SheetUiKit.sheetSubtitle(context, "حماية محلية: كشف التصيد، منع البصمة، وخوادم DNS اختيارية."))

        val riskSummary = activeTab?.url?.takeIf { it.startsWith("http") }?.let { u ->
            val r = CyberShieldEngine.inspectUrlRisk(u)
            when (r.level) {
                UrlRiskLevel.SAFE -> "فحص الصفحة الحالية: آمنة"
                UrlRiskLevel.CAUTION -> "فحص الصفحة الحالية: تنبيه — ${r.reasons.firstOrNull().orEmpty()}"
                UrlRiskLevel.HIGH_RISK -> "فحص الصفحة الحالية: خطر مرتفع — ${r.reasons.firstOrNull().orEmpty()}"
            }
        } ?: "فحص الصفحة الحالية: الشاشة الرئيسية"
        root.addView(SheetUiKit.sheetSubtitle(context, riskSummary))

        // 1. Local Private DNS VPN Toggle (AdGuard / Cloudflare / Quad9)
        val vpnLabel = if (MihwarPrivacyTunnel.localDnsVpnActive) {
            "إيقاف درع الـ VPN المحلي (${MihwarPrivacyTunnel.activeDnsProvider.labelAr})"
        } else {
            "تشغيل درع VPN المحلي للـ DNS المجاني (AdGuard / 1.1.1.1 / Quad9)"
        }
        root.addView(SheetUiKit.sheetButton(context, vpnLabel, accent = true) {
            if (MihwarPrivacyTunnel.localDnsVpnActive) {
                MihwarLocalDnsVpnService.stop(context)
                uiHost.showCalmFeedback("تم إيقاف درع الـ DNS المحلي")
                sheet.dismiss()
            } else {
                val providers = LocalDnsProvider.values()
                val names = providers.map { it.labelAr }.toTypedArray()
                AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("اختر خادم DNS الخاص المجاني")
                    .setItems(names) { _, idx ->
                        val chosen = providers[idx]
                        val prep = android.net.VpnService.prepare(context)
                        if (prep == null) {
                            MihwarLocalDnsVpnService.start(context, chosen)
                            uiHost.showCalmFeedback("تم تشغيل درع الـ DNS المحلي (${chosen.code.uppercase()})")
                        } else {
                            runCatching { context.startActivity(prep) }
                            uiHost.showToast("وافق على صلاحية VPN المحلية ثم أعد الضغط للتشغيل", long = true)
                        }
                        sheet.dismiss()
                    }
                    .show()
            }
        })

        // 2. Local Proxy Bridge (Orbot / Tor 127.0.0.1:8118)
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (MihwarPrivacyTunnel.localProxyEnabled) "جسر Tor/Orbot المحلي (127.0.0.1:8118): مفعّل"
                else "ربط جسر Tor/Orbot المحلي (لتغيير IP مجاناً)"
            ) {
                val target = if (MihwarPrivacyTunnel.localProxyEnabled) null else MihwarPrivacyTunnel.ORBOT_LOCAL_PROXY
                MihwarPrivacyTunnel.applyWebViewProxy(target) { ok ->
                    uiHost.runOnUi {
                        uiHost.showCalmFeedback(
                            if (!ok) "جهازك لا يدعم ProxyController في WebView"
                            else if (target != null) "تم توجيه مِحْوَر عبر جسر Orbot المحلي (تأكد من تشغيل Orbot)"
                            else "تم إيقاف الجسر والعودة للاتصال المباشر"
                        )
                    }
                }
                sheet.dismiss()
            }
        )

        // 3. Force desktop mode for the current site.
        if (activeTab != null && activeTab.url.startsWith("http")) {
            root.addView(SheetUiKit.sheetButton(context, "إعادة فتح هذا الموقع كمتصفح كمبيوتر (للمواقع الرافضة)") {
                settingsController.setSiteDesktopOverride(activeTab.currentPageHost, true)
                activeTab.webView?.let { wv ->
                    onApplyPrefs(wv, activeTab.currentPageHost, activeTab.isSecret)
                    wv.reload()
                }
                uiHost.showCalmFeedback("تم تحويل الموقع إلى وضع سطح المكتب المتوافق")
                sheet.dismiss()
            })
        }

        // 4. Anti-Fingerprinting Shield toggle
        root.addView(
            SheetUiKit.sheetButton(
                context,
                if (CyberShieldEngine.antiFingerprintEnabled) "منع بصمة المتصفح والتتبع العميق: مفعّل"
                else "منع بصمة المتصفح والتتبع العميق: متوقف"
            ) {
                CyberShieldEngine.antiFingerprintEnabled = !CyberShieldEngine.antiFingerprintEnabled
                CyberShieldEngine.persistConfig(store)
                uiHost.showCalmFeedback(if (CyberShieldEngine.antiFingerprintEnabled) "تم تفعيل درع منع البصمة" else "تم إيقاف درع منع البصمة")
                sheet.dismiss()
            }
        )

        sheet.show()
    }

    fun showMihwarLibrarySheet(curTab: MihwarTab?, initialTab: LibraryFilterTab = LibraryFilterTab.ALL) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, context.getString(R.string.menu_library)))
        root.addView(SheetUiKit.sheetSubtitle(context, "إشاراتك وسجلك وملاحظاتك في مكان واحد — تخزين محلي بالكامل بدون مزامنة إجبارية."))

        var selectedTab = initialTab
        var selectedTime = LibraryTimeFilter.ALL
        var searchQuery = ""
        val allMerged = ArrayList<LibraryItem>()

        // Quick action row for active web page
        if (!navigator.isHomeVisible() && curTab != null && !curTab.isSecret && curTab.url.startsWith("http")) {
            val quickRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            val btnBm = SheetUiKit.sheetButton(context, "حفظ كإشارة", accent = true) {
                dataStore.toggleBookmarkAsync(curTab.title, curTab.url) { saved ->
                    uiHost.runOnUi {
                        uiHost.showCalmFeedback(if (saved) "تم حفظ الإشارة في مكتبة مِحْوَر" else "تمت إزالة الإشارة")
                        sheet.dismiss()
                        showMihwarLibrarySheet(curTab, selectedTab)
                    }
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = 4.dp(context); topMargin = 4.dp(context)
                }
            }
            dataStore.isBookmarkedAsync(curTab.url) { isSaved ->
                uiHost.runOnUi { btnBm.text = if (isSaved) "إزالة الإشارة" else "حفظ كإشارة" }
            }
            val btnAddNote = SheetUiKit.sheetButton(context, "إضافة ملاحظة") {
                showQuickNoteDialog(curTab.url) {
                    sheet.dismiss()
                    showMihwarLibrarySheet(curTab, LibraryFilterTab.NOTES)
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = 4.dp(context); topMargin = 4.dp(context)
                }
            }
            quickRow.addView(btnBm)
            quickRow.addView(btnAddNote)
            root.addView(quickRow)
        }

        val etSearch = SheetUiKit.styledEditText(context, "ابحث فورياً في المكتبة (عنوان، رابط، ملاحظة)...")
        root.addView(etSearch)

        val typeChipScroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 8.dp(context)
            }
        }
        val typeChipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        typeChipScroll.addView(typeChipRow)
        root.addView(typeChipScroll)

        val timeChipScroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = 6.dp(context)
            }
        }
        val timeChipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        timeChipScroll.addView(timeChipRow)
        root.addView(timeChipScroll)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 310.dp(context)).apply {
                topMargin = 8.dp(context)
            }
        }
        val listBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listBox)
        root.addView(scroll)

        val fmt = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault())

        fun makeChip(label: String, selected: Boolean, onClick: () -> Unit): TextView = TextView(context).apply {
            text = label
            textSize = 12f
            setPadding(11.dp(context), 5.dp(context), 11.dp(context), 5.dp(context))
            setTextColor(Color.parseColor(if (selected) "#0B0F1A" else "#EDF1F7"))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 16.dp(context).toFloat()
                setColor(Color.parseColor(if (selected) "#E6C896" else "#131C30"))
                setStroke(1.dp(context), Color.parseColor(if (selected) "#E6C896" else "#24324D"))
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = 6.dp(context)
            }
            setOnClickListener { onClick() }
        }

        lateinit var renderAll: () -> Unit
        fun reloadFromRoom() {
            dataStore.loadUnifiedLibrarySnapshotAsync { bms, hist, notes ->
                uiHost.runOnUi {
                    allMerged.clear()
                    allMerged.addAll(MihwarLibraryEngine.mergeAll(bms, hist, notes, offlinePages.listPages()))
                    renderAll()
                }
            }
        }

        renderAll = {
            typeChipRow.removeAllViews()
            val counts = MihwarLibraryEngine.countByTab(allMerged)
            for (t in LibraryFilterTab.values()) {
                val c = counts[t] ?: 0
                val label = if (t == LibraryFilterTab.SAVED_PAGES) t.labelAr else "${t.labelAr} ($c)"
                typeChipRow.addView(makeChip(label, t == selectedTab) {
                    selectedTab = t
                    renderAll()
                })
            }

            timeChipRow.removeAllViews()
            for (tf in LibraryTimeFilter.values()) {
                timeChipRow.addView(makeChip(tf.labelAr, tf == selectedTime) {
                    selectedTime = tf
                    renderAll()
                })
            }

            listBox.removeAllViews()
            val filtered = MihwarLibraryEngine.filterItems(allMerged, selectedTab, selectedTime, searchQuery)
            if (filtered.isEmpty()) {
                val empty = MihwarLibraryEngine.emptyStateFor(selectedTab, selectedTime, searchQuery)
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setBackgroundResource(R.drawable.bg_menu_tile)
                    setPadding(16.dp(context), 22.dp(context), 16.dp(context), 22.dp(context))
                }
                card.addView(TextView(context).apply {
                    text = empty.title
                    setTextColor(Color.parseColor("#EDF1F7"))
                    textSize = 14.5f
                    gravity = Gravity.CENTER
                })
                card.addView(TextView(context).apply {
                    text = empty.subtitle
                    setTextColor(Color.parseColor("#9AA5BC"))
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setPadding(0, 6.dp(context), 0, 0)
                })
                listBox.addView(card)
            } else {
                filtered.take(120).forEach { item ->
                    val card = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundResource(R.drawable.bg_menu_tile)
                        setPadding(12.dp(context), 10.dp(context), 12.dp(context), 10.dp(context))
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = 7.dp(context)
                        }
                    }
                    val headerRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    headerRow.addView(TextView(context).apply {
                        text = item.type.labelAr
                        setTextColor(Color.parseColor(item.type.badgeHex))
                        textSize = 11f
                    })
                    headerRow.addView(TextView(context).apply {
                        text = " · ${fmt.format(Date(item.timestamp))}"
                        setTextColor(Color.parseColor("#7E8CA8"))
                        textSize = 11f
                    })
                    card.addView(headerRow)
                    card.addView(TextView(context).apply {
                        text = item.title
                        setTextColor(Color.parseColor("#EDF1F7"))
                        textSize = 13.5f
                        maxLines = 2
                        setPadding(0, 3.dp(context), 0, 2.dp(context))
                    })
                    card.addView(TextView(context).apply {
                        text = item.subtitle
                        setTextColor(Color.parseColor("#9AA5BC"))
                        textSize = 11.5f
                        maxLines = 1
                    })

                    val actions = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, 6.dp(context), 0, 0)
                    }
                    fun actionLink(label: String, colorHex: String, onTap: () -> Unit): TextView = TextView(context).apply {
                        text = label
                        setTextColor(Color.parseColor(colorHex))
                        textSize = 12f
                        setPadding(0, 4.dp(context), 14.dp(context), 4.dp(context))
                        setOnClickListener { onTap() }
                    }
                    if (item.url.startsWith("http") || item.url.startsWith("file://")) {
                        actions.addView(actionLink("فتح", "#E6C896") {
                            sheet.dismiss()
                            navigator.openUrlInActiveOrNewTab(item.url)
                        })
                    }
                    if (item.type == LibraryItemType.NOTE && item.noteId != null) {
                        actions.addView(actionLink("تحرير", "#5C9CFF") {
                            showEditNoteDialog(item.noteId, item.title) { reloadFromRoom() }
                        })
                    }
                    actions.addView(actionLink("مشاركة", "#34D399") {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, MihwarLibraryEngine.buildShareText(item))
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "مشاركة من مكتبة مِحْوَر"))
                    })
                    actions.addView(actionLink("حذف", "#F87171") {
                        when (item.type) {
                            LibraryItemType.BOOKMARK -> dataStore.deleteBookmarkAsync(item.url) { uiHost.runOnUi { reloadFromRoom() } }
                            LibraryItemType.HISTORY -> dataStore.deleteHistoryUrlAsync(item.url) { uiHost.runOnUi { reloadFromRoom() } }
                            LibraryItemType.NOTE -> item.noteId?.let { id -> dataStore.deleteNoteAsync(id) { uiHost.runOnUi { reloadFromRoom() } } }
                            LibraryItemType.OFFLINE_PAGE -> item.noteId?.let { id -> offlinePages.deletePage(id)?.let { java.io.File(it.filePath).delete() }; reloadFromRoom() }
                        }
                    })
                    card.addView(actions)
                    if (item.url.startsWith("http") || item.url.startsWith("file://")) {
                        card.setOnClickListener {
                            sheet.dismiss()
                            navigator.openUrlInActiveOrNewTab(item.url)
                        }
                    }
                    listBox.addView(card)
                }
            }
        }

        etSearch.addTextChangedListener(SheetUiKit.simpleWatcher { q ->
            searchQuery = q
            renderAll()
        })

        val exportRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        exportRow.addView(SheetUiKit.sheetButton(context, "تصدير الملاحظات") {
            dataStore.exportNotesTextAsync { txt ->
                uiHost.runOnUi {
                    if (txt.isBlank()) uiHost.showToast("لا توجد ملاحظات للتصدير")
                    else {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, txt)
                        }
                        context.startActivity(Intent.createChooser(intent, "تصدير ملاحظات مِحْوَر"))
                    }
                }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 4.dp(context); topMargin = 6.dp(context)
            }
        })
        exportRow.addView(SheetUiKit.sheetButton(context, "تصدير المكتبة JSON") {
            dataStore.exportNonSensitiveBackupJsonAsync { json ->
                uiHost.runOnUi {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_TEXT, json)
                    }
                    context.startActivity(Intent.createChooser(intent, "تصدير مكتبة مِحْوَر"))
                }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 4.dp(context); topMargin = 6.dp(context)
            }
        })
        root.addView(exportRow)

        reloadFromRoom()
        sheet.show()
    }

    private fun showQuickNoteDialog(pageUrl: String, onSaved: () -> Unit) {
        val et = SheetUiKit.styledEditText(context, "اكتب ملاحظتك هنا...")
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("ملاحظة جديدة")
            .setView(et)
            .setPositiveButton("حفظ") { _, _ ->
                val txt = et.text.toString().trim()
                if (txt.isNotEmpty()) {
                    dataStore.addNoteAsync(txt, pageUrl) { uiHost.runOnUi { onSaved() } }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showEditNoteDialog(noteId: Long, currentText: String, onUpdated: () -> Unit) {
        val et = SheetUiKit.styledEditText(context, "عدّل الملاحظة...").apply { setText(currentText) }
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("تحرير الملاحظة")
            .setView(et)
            .setPositiveButton("حفظ") { _, _ ->
                val txt = et.text.toString().trim()
                if (txt.isNotEmpty()) {
                    dataStore.updateNoteAsync(noteId, txt) { uiHost.runOnUi { onUpdated() } }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    fun showBookmarksSheet(curTab: MihwarTab?) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, context.getString(R.string.menu_bookmarks)))
        if (!navigator.isHomeVisible() && curTab != null && !curTab.isSecret && curTab.url.startsWith("http")) {
            val btnToggle = SheetUiKit.sheetButton(context, "حفظ / إزالة الصفحة الحالية", accent = true) {
                dataStore.toggleBookmarkAsync(curTab.title, curTab.url) {
                    uiHost.runOnUi { sheet.dismiss(); showBookmarksSheet(curTab) }
                }
            }
            root.addView(btnToggle)
            dataStore.isBookmarkedAsync(curTab.url) { isSaved ->
                uiHost.runOnUi {
                    btnToggle.text = if (isSaved) "إزالة الصفحة الحالية من الإشارات" else "حفظ الصفحة الحالية كإشارة مرجعية"
                }
            }
        }
        val etSearch = SheetUiKit.styledEditText(context, "ابحث في الإشارات المرجعية...")
        root.addView(etSearch)
        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 300.dp(context))
        }
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(box)
        root.addView(scroll)

        val loaded = mutableListOf<BookmarkItem>()
        var currentQuery = ""
        fun loadPage(query: String, offset: Int) {
            currentQuery = query
            dataStore.loadBookmarksPageAsync(query, BrowserDataStore.DEFAULT_PAGE_SIZE, offset) { page ->
                uiHost.runOnUi {
                    if (query != currentQuery) return@runOnUi
                    if (offset == 0) loaded.clear()
                    loaded.addAll(page.items)
                    box.removeAllViews()
                    if (loaded.isEmpty()) {
                        box.addView(SheetUiKit.sheetSubtitle(context, "لا توجد إشارات مرجعية مطابقة."))
                        return@runOnUi
                    }
                    loaded.forEach { b ->
                        box.addView(
                            SheetUiKit.deletableRow(
                                context,
                                "${b.title}\n${b.url.take(44)}",
                                onClick = { navigator.openUrlInActiveOrNewTab(b.url); sheet.dismiss() },
                                onDelete = {
                                    dataStore.deleteBookmarkAsync(b.url) { uiHost.runOnUi { loadPage(currentQuery, 0) } }
                                }
                            )
                        )
                    }
                    if (page.hasMore) {
                        box.addView(SheetUiKit.sheetButton(context, "تحميل المزيد (${loaded.size} / ${page.totalCount})") {
                            loadPage(currentQuery, loaded.size)
                        })
                    }
                }
            }
        }
        loadPage("", 0)
        etSearch.addTextChangedListener(SheetUiKit.simpleWatcher { loadPage(it, 0) })
        sheet.show()
    }

    fun showHistorySheet() {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, context.getString(R.string.menu_history)))
        val etSearch = SheetUiKit.styledEditText(context, "ابحث في سجل التصفح...")
        root.addView(etSearch)
        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 310.dp(context))
        }
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(box)
        root.addView(scroll)
        val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.getDefault())

        val loaded = mutableListOf<HistoryItem>()
        var currentQuery = ""
        fun loadPage(query: String, offset: Int) {
            currentQuery = query
            dataStore.loadHistoryPageAsync(query, BrowserDataStore.DEFAULT_PAGE_SIZE, offset) { page ->
                uiHost.runOnUi {
                    if (query != currentQuery) return@runOnUi
                    if (offset == 0) loaded.clear()
                    loaded.addAll(page.items)
                    box.removeAllViews()
                    if (loaded.isEmpty()) {
                        box.addView(SheetUiKit.sheetSubtitle(context, "السجل فارغ."))
                        return@runOnUi
                    }
                    loaded.forEach { h ->
                        val timeStr = if (h.visitedAt > 0) fmt.format(Date(h.visitedAt)) else ""
                        box.addView(
                            SheetUiKit.deletableRow(
                                context,
                                "${h.title}\n$timeStr • ${h.url.take(36)}",
                                onClick = { navigator.openUrlInActiveOrNewTab(h.url); sheet.dismiss() },
                                onDelete = {
                                    dataStore.deleteHistoryUrlAsync(h.url) { uiHost.runOnUi { loadPage(currentQuery, 0) } }
                                }
                            )
                        )
                    }
                    if (page.hasMore) {
                        box.addView(SheetUiKit.sheetButton(context, "تحميل المزيد (${loaded.size} / ${page.totalCount})") {
                            loadPage(currentQuery, loaded.size)
                        })
                    }
                }
            }
        }
        loadPage("", 0)
        etSearch.addTextChangedListener(SheetUiKit.simpleWatcher { loadPage(it, 0) })
        root.addView(SheetUiKit.sheetButton(context, "مسح سجل التصفح فقط") {
            dataStore.clearHistoryAsync { uiHost.runOnUi { uiHost.showToast("تم مسح سجل التصفح") } }
            sheet.dismiss()
        })
        sheet.show()
    }

    fun showMemorySheet() {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, context.getString(R.string.menu_memory)))
        root.addView(SheetUiKit.sheetSubtitle(context, "محفوظة محلياً في قاعدة بيانات Room — اضغط على أي ملاحظة لتعديلها أو فتح رابطها"))
        val etNote = SheetUiKit.styledEditText(context, "أضف ملاحظة جديدة...")
        root.addView(etNote)
        val etSearch = SheetUiKit.styledEditText(context, "ابحث في ملاحظاتك...").apply {
            (layoutParams as? LinearLayout.LayoutParams)?.topMargin = 10.dp(context)
        }
        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 240.dp(context))
        }
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(box)

        val loaded = mutableListOf<MemoryNoteItem>()
        var currentQuery = ""
        fun loadPage(query: String, offset: Int) {
            currentQuery = query
            dataStore.loadNotesPageAsync(query, BrowserDataStore.DEFAULT_PAGE_SIZE, offset) { page ->
                uiHost.runOnUi {
                    if (query != currentQuery) return@runOnUi
                    if (offset == 0) loaded.clear()
                    loaded.addAll(page.items)
                    box.removeAllViews()
                    if (loaded.isEmpty()) {
                        box.addView(SheetUiKit.sheetSubtitle(context, "لا توجد ملاحظات."))
                        return@runOnUi
                    }
                    loaded.forEach { n ->
                        val display = if (n.url.isNotBlank()) "${n.text}\n${n.url.take(40)}" else n.text
                        box.addView(
                            SheetUiKit.deletableRow(
                                context,
                                display,
                                onClick = { showNoteActionsDialog(n) { loadPage(currentQuery, 0) } },
                                onDelete = {
                                    dataStore.deleteNoteAsync(n.id) { uiHost.runOnUi { loadPage(currentQuery, 0) } }
                                }
                            )
                        )
                    }
                    if (page.hasMore) {
                        box.addView(SheetUiKit.sheetButton(context, "تحميل المزيد (${loaded.size} / ${page.totalCount})") {
                            loadPage(currentQuery, loaded.size)
                        })
                    }
                }
            }
        }

        root.addView(SheetUiKit.sheetButton(context, "حفظ الملاحظة", accent = true) {
            val txt = etNote.text.toString().trim()
            if (txt.isNotEmpty()) {
                etNote.setText("")
                dataStore.addNoteAsync(txt) {
                    uiHost.runOnUi {
                        uiHost.showToast("تم الحفظ في الذاكرة")
                        loadPage(currentQuery, 0)
                    }
                }
            }
        })
        root.addView(etSearch)
        root.addView(scroll)
        loadPage("", 0)
        etSearch.addTextChangedListener(SheetUiKit.simpleWatcher { loadPage(it, 0) })
        root.addView(SheetUiKit.sheetButton(context, "تصدير ومشاركة كل الملاحظات") {
            dataStore.exportNotesTextAsync { exported ->
                uiHost.runOnUi {
                    if (exported.isBlank()) {
                        uiHost.showToast("لا توجد ملاحظات للتصدير")
                    } else {
                        context.startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "ملاحظات متصفح مِحْوَر")
                                    putExtra(Intent.EXTRA_TEXT, exported)
                                },
                                "تصدير الملاحظات"
                            )
                        )
                    }
                }
            }
        })
        sheet.show()
    }

    private fun showNoteActionsDialog(note: MemoryNoteItem, onChanged: () -> Unit) {
        val actions = mutableListOf("تعديل الملاحظة", "قراءة صوتية (TTS)", "نسخ النص", "حذف")
        if (note.url.startsWith("http")) actions.add(0, "فتح الرابط")
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("خيارات الملاحظة")
            .setItems(actions.toTypedArray()) { _, idx ->
                when (actions[idx]) {
                    "فتح الرابط" -> navigator.openUrlInActiveOrNewTab(note.url)
                    "تعديل الملاحظة" -> {
                        val et = EditText(context).apply { setText(note.text) }
                        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("تعديل الملاحظة")
                            .setView(et)
                            .setPositiveButton("حفظ") { _, _ ->
                                val updated = et.text.toString().trim()
                                if (updated.isNotEmpty()) {
                                    dataStore.updateNoteAsync(note.id, updated) { uiHost.runOnUi { onChanged() } }
                                }
                            }
                            .setNegativeButton("إلغاء", null)
                            .show()
                    }
                    "قراءة صوتية (TTS)" -> voiceMediaController.speak(note.text)
                    "نسخ النص" -> uiHost.copyToClipboard(note.text)
                    "حذف" -> dataStore.deleteNoteAsync(note.id) { uiHost.runOnUi { onChanged() } }
                }
            }
            .show()
    }

    fun showClearDataSheet(allTabs: List<MihwarTab>) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, context.getString(R.string.menu_clear_data)))
        root.addView(SheetUiKit.sheetSubtitle(context, "اختر البيانات التي تريد مسحها بدقة:"))
        fun makeCheck(label: String, checked: Boolean) = CheckBox(context).apply {
            text = label
            isChecked = checked
            setTextColor(Color.parseColor("#EDF1F7"))
            textSize = 13.5f
            setPadding(8.dp(context), 10.dp(context), 8.dp(context), 10.dp(context))
        }
        val cbHistory = makeCheck("سجل التصفح", true)
        val cbCookies = makeCheck("ملفات التعريف (Cookies) وبيانات المواقع", false)
        val cbCache = makeCheck("ذاكرة التخزين المؤقت (Cache)", true)
        val cbStats = makeCheck("عدّاد الإعلانات المحجوبة", false)
        root.addView(cbHistory)
        root.addView(cbCookies)
        root.addView(cbCache)
        root.addView(cbStats)
        root.addView(SheetUiKit.sheetButton(context, "مسح البيانات المحددة", accent = true) {
            if (cbHistory.isChecked) dataStore.clearHistoryAsync()
            if (cbCookies.isChecked) {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
            }
            if (cbCache.isChecked) allTabs.forEach { it.webView?.clearCache(true) }
            if (cbStats.isChecked) {
                AdBlockEngine.resetStats(store)
                uiHost.refreshAllBadges()
            }
            uiHost.showToast("تم مسح البيانات المحددة")
            sheet.dismiss()
        })
        sheet.show()
    }

    fun showBrowsingAssistSheet(tab: MihwarTab?) {
        if (navigator.isHomeVisible() || tab == null || tab.webView == null) {
            uiHost.showToast("افتح صفحة ويب أولاً لاستخدام مساعد التصفح")
            return
        }
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, "استكشف معاً • مساعد التصفح"))
        root.addView(SheetUiKit.sheetSubtitle(context, tab.title))

        val tvOutput = TextView(context).apply {
            text = "اختر إجراءً للصفحة الحالية (وضع القراءة، استخلاص النقاط، ترجمة، قراءة صوتية، أو حفظ)."
            setTextColor(Color.parseColor("#C7D2E5"))
            textSize = 13.5f
            setPadding(0, 6.dp(context), 0, 12.dp(context))
        }
        root.addView(tvOutput)

        root.addView(SheetUiKit.sheetButton(context, "وضع القراءة المريح (بدون تشتيت)", accent = true) {
            browserController.toggleReaderMode(tab.webView)
            sheet.dismiss()
        })
        root.addView(SheetUiKit.sheetButton(context, "استخراج أبرز النقاط (محلي)") {
            tvOutput.text = "جاري تحليل النص واستخراج أبرز النقاط..."
            tab.webView?.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
                val summary = LocalSummarizer.extractKeyPoints(browserController.decodeJsString(raw))
                uiHost.runOnUi { tvOutput.text = summary }
            }
        })
        root.addView(SheetUiKit.sheetButton(context, "ترجمة الصفحة للعربية") {
            if (tab.isSecret) {
                uiHost.showToast("الوضع السري يمنع إرسال الرابط لخدمة ترجمة خارجية", long = true)
            } else {
                val encoded = URLEncoder.encode(tab.url, "UTF-8")
                navigator.openUrlInActiveOrNewTab("https://translate.google.com/translate?sl=auto&tl=ar&u=$encoded")
                sheet.dismiss()
            }
        })
        root.addView(SheetUiKit.sheetButton(context, "قراءة الصفحة كاملة بصوت واضح (TTS)") {
            tab.webView?.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
                val pageText = browserController.decodeJsString(raw)
                uiHost.runOnUi {
                    uiHost.showToast(
                        if (voiceMediaController.speak(pageText)) "بدأت القراءة الصوتية الكاملة"
                        else "تعذّرت القراءة الصوتية"
                    )
                }
            }
        })
        root.addView(SheetUiKit.sheetButton(context, "حفظ الصفحة في الذاكرة الشخصية") {
            if (tab.isSecret) {
                uiHost.showToast("الوضع السري يمنع الحفظ في الذاكرة الدائمة", long = true)
            } else {
                dataStore.addNoteAsync(tab.title, tab.url)
                uiHost.showToast("تم الحفظ في الذاكرة الشخصية")
                sheet.dismiss()
            }
        })
        root.addView(SheetUiKit.sheetButton(context, "نسخ الرابط / مشاركة") {
            context.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, tab.title)
                        putExtra(Intent.EXTRA_TEXT, tab.url)
                    },
                    "مشاركة الرابط"
                )
            )
            sheet.dismiss()
        })
        sheet.show()
    }

    fun showAddQuickSiteSheet(onAdded: () -> Unit) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, "إضافة موقع للشاشة الرئيسية"))
        val etName = SheetUiKit.styledEditText(context, "اسم الموقع (مثال: أمازون)")
        val etUrl = SheetUiKit.styledEditText(context, "الرابط (مثال: amazon.sa)").apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 10.dp(context) }
        }
        root.addView(etName)
        root.addView(etUrl)
        root.addView(SheetUiKit.sheetButton(context, "إضافة الأيقونة", accent = true) {
            val name = etName.text.toString().trim()
            val rawUrl = etUrl.text.toString().trim()
            if (name.isNotEmpty() && rawUrl.isNotEmpty()) {
                val url = if (rawUrl.startsWith("http")) rawUrl else "https://$rawUrl"
                quickSites.add((quickSites.size - 1).coerceAtLeast(0), QuickSite(name, url, guessIconKey(url)))
                saveQuickSites()
                onAdded()
                sheet.dismiss()
            }
        })
        sheet.show()
    }

    fun showLinkContextSheet(url: String, tab: MihwarTab?) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, "خيارات الرابط"))
        root.addView(SheetUiKit.sheetSubtitle(context, url.take(64)))
        root.addView(SheetUiKit.sheetButton(context, "فتح في تبويب جديد", accent = true) {
            navigator.openUrlInNewTab(url, false)
            sheet.dismiss()
        })
        root.addView(SheetUiKit.sheetButton(context, "فتح في تبويب سري معزول") {
            navigator.openUrlInNewTab(url, true)
            sheet.dismiss()
        })
        root.addView(SheetUiKit.sheetButton(context, "نسخ الرابط") {
            uiHost.copyToClipboard(url)
            sheet.dismiss()
        })
        root.addView(SheetUiKit.sheetButton(context, "تحميل الملف") {
            downloadController.startSmartDownload(
                url = url,
                contentDisposition = null,
                mimeType = downloadController.guessMimeFromUrl(url),
                userAgent = tab?.webView?.settings?.userAgentString,
                refererUrl = tab?.url.orEmpty(),
                isSecret = tab?.isSecret == true,
                activeTab = tab
            )
            sheet.dismiss()
        })
        sheet.show()
    }

    private fun guessIconKey(url: String): String {
        val u = url.lowercase()
        return when {
            u.contains("youtube") -> "youtube"
            u.contains("translate.google") || u.contains("google.com/translate") -> "translate"
            u.contains("google.") -> "google"
            u.contains("x.com") || u.contains("twitter") -> "x"
            u.contains("whatsapp") -> "whatsapp"
            u.contains("github") -> "github"
            u.contains("netlify") -> "netlify"
            u.contains("absher") -> "absher"
            u.contains("seal") -> "seal"
            else -> "globe"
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
                "youtube" -> R.drawable.ic_brand_youtube
                "google" -> R.drawable.ic_brand_google
                "x" -> R.drawable.ic_brand_x
                "whatsapp" -> R.drawable.ic_brand_whatsapp
                "github" -> R.drawable.ic_brand_github
                "netlify" -> R.drawable.ic_brand_netlify
                "absher" -> R.drawable.ic_brand_absher
                "translate" -> R.drawable.ic_brand_translate
                "seal" -> R.drawable.ic_brand_seal
                "add" -> R.drawable.ic_add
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
