package com.mihwar.browser

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.mihwar.browser.SheetUiKit.dp
import java.net.URLEncoder

enum class AssistTab {
    VOICE_TTS,
    LOCAL_SUMMARY,
    VIDEO_PRO
}

/**
 * Pure-Kotlin UI state resolver for «مساعد مِحْوَر» buttons (100% JVM-testable).
 */
object AssistUiStateResolver {
    data class TtsControlsState(
        val primaryLabel: String,
        val showStop: Boolean,
        val showInstallVoiceData: Boolean
    )

    fun resolveTtsControls(snap: TtsUiSnapshot): TtsControlsState {
        val primary = when (snap.status) {
            TtsPlaybackStatus.SPEAKING -> "إيقاف مؤقت"
            TtsPlaybackStatus.PAUSED -> "استئناف"
            else -> "استمع"
        }
        val showStop = snap.status == TtsPlaybackStatus.SPEAKING || snap.status == TtsPlaybackStatus.PAUSED
        val showInstall = !snap.ttsReady || !snap.arabicSupported
        return TtsControlsState(primary, showStop, showInstall)
    }
}

/**
 * Controller 5: Unified «مساعد مِحْوَر» controller combining Voice Search,
 * Pause/Resume/Stop TTS with progress & Arabic voice-data detection,
 * Honest Local Extractive Key-Points ("نقاط مستخلصة محليًا"), and Video Assistant PRO.
 */
class VoiceMediaController(
    private val context: Context,
    private val settingsController: SettingsController,
    private val downloadController: DownloadController,
    private val dataStore: BrowserDataStore,
    private val uiHost: BrowserUiHost,
    private val navigator: BrowserNavigator,
    onSpeakingStateChanged: (Boolean) -> Unit
) {
    private val voiceEngine = MihwarVoiceEngine(context) { speaking ->
        uiHost.runOnUi { onSpeakingStateChanged(speaking) }
    }

    var backgroundPlayEnabled: Boolean = false
        private set
    private var pendingVoiceSearchAfterPerm: Boolean = false
    private var mediaControlRegistered: Boolean = false

    private val mediaControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.getStringExtra(MihwarMediaService.EXTRA_CONTROL_CMD)) {
                "pause" -> if (voiceEngine.isSpeakingNow) voiceEngine.pause()
                "resume" -> if (voiceEngine.isPausedNow) voiceEngine.resume(settingsController.ttsRate)
                "stop" -> {
                    voiceEngine.stop()
                    backgroundPlayEnabled = false
                }
            }
        }
    }

    fun registerMediaControls() {
        if (mediaControlRegistered) return
        val filter = IntentFilter(MihwarMediaService.BROADCAST_MEDIA_CONTROL)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(mediaControlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(mediaControlReceiver, filter)
            }
            mediaControlRegistered = true
        }
    }

    fun speak(text: String): Boolean = voiceEngine.speak(text, settingsController.ttsRate)

    fun stopSpeaking() = voiceEngine.stop()

    fun onPageOrTabClosed() {
        // Prevent TTS memory/audio leak when user closes the page or tab while speaking
        if (voiceEngine.isSpeakingNow || voiceEngine.isPausedNow) {
            voiceEngine.stop()
        }
    }

    fun startVoiceSearch() {
        if (!uiHost.hasPermission(Manifest.permission.RECORD_AUDIO)) {
            pendingVoiceSearchAfterPerm = true
            uiHost.requestOsPermissions(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        launchVoiceRecognizerIntent()
    }

    fun onOsPermissionsResult(results: Map<String, Boolean>) {
        if (pendingVoiceSearchAfterPerm) {
            pendingVoiceSearchAfterPerm = false
            if (results[Manifest.permission.RECORD_AUDIO] == true ||
                uiHost.hasPermission(Manifest.permission.RECORD_AUDIO)
            ) {
                launchVoiceRecognizerIntent()
            } else {
                uiHost.showCalmFeedback("يلزم إذن الميكروفون للبحث الصوتي")
            }
        }
    }

    fun onVoiceRecognitionResult(spoken: String?) {
        if (!spoken.isNullOrBlank()) navigator.navigateInput(spoken)
    }

    private fun launchVoiceRecognizerIntent() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث الآن للبحث...")
        }
        if (!uiHost.launchVoiceIntent(intent)) {
            uiHost.showCalmFeedback("البحث الصوتي غير متوفر على هذا الجهاز")
        }
    }

    private fun openInstallTtsVoiceData() {
        val installIntent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
        val ok = runCatching { context.startActivity(installIntent); true }.getOrDefault(false)
        if (!ok) {
            runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                .onFailure { uiHost.showCalmFeedback("افتح إعدادات النظام لتثبيت بيانات الصوت العربي") }
        }
    }

    fun onActivityPause(isHomeVisible: Boolean, activeTab: MihwarTab?) {
        if (backgroundPlayEnabled && (!isHomeVisible || voiceEngine.isSpeakingNow)) {
            runCatching { MihwarMediaService.start(context, activeTab?.title ?: "مِحْوَر") }
        } else {
            activeTab?.webView?.onPause()
        }
    }

    fun onActivityResume(activeTab: MihwarTab?) {
        MihwarMediaService.stop(context)
        activeTab?.webView?.onResume()
    }

    fun shutdown() {
        if (mediaControlRegistered) {
            runCatching { context.unregisterReceiver(mediaControlReceiver) }
            mediaControlRegistered = false
        }
        MihwarMediaService.stop(context)
        voiceEngine.shutdown()
    }

    // ---------- UNIFIED «مساعد مِحْوَر» SHEET ----------
    fun showMihwarAssistSheet(
        initialTab: AssistTab = AssistTab.VOICE_TTS,
        isHomeVisible: Boolean,
        activeTab: MihwarTab?,
        decodeJsString: (String?) -> String,
        onToggleReaderMode: () -> Unit,
        onApplyAutoplayToAllTabs: () -> Unit
    ) {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, "مساعد مِحْوَر"))
        root.addView(SheetUiKit.sheetSubtitle(context, "البحث الصوتي • القراءة الصوتية • نقاط مستخلصة محليًا • مساعد الفيديو"))

        // Segmented top tabs
        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 10.dp(context) }
        }
        val contentScroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 350.dp(context))
        }
        val contentBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        contentScroll.addView(contentBox)

        var currentTab = initialTab
        val tabButtons = mutableMapOf<AssistTab, TextView>()

        fun styleTabs() {
            tabButtons.forEach { (tabKey, tv) ->
                val active = (tabKey == currentTab)
                tv.setBackgroundResource(if (active) R.drawable.bg_pill_bar else R.drawable.bg_menu_tile)
                if (active) tv.background.setTint(Color.parseColor("#E6C896"))
                tv.setTextColor(if (active) Color.parseColor("#0A0F1A") else Color.parseColor("#EDF1F7"))
                tv.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            }
        }

        fun renderSection() {
            voiceEngine.setSnapshotListener(null) // detach before rebuilding section
            contentBox.removeAllViews()
            styleTabs()
            when (currentTab) {
                AssistTab.VOICE_TTS -> renderVoiceAndTtsSection(contentBox, sheet, isHomeVisible, activeTab, decodeJsString)
                AssistTab.LOCAL_SUMMARY -> renderLocalSummarySection(contentBox, sheet, isHomeVisible, activeTab, decodeJsString, onToggleReaderMode)
                AssistTab.VIDEO_PRO -> renderVideoSection(contentBox, sheet, activeTab, onApplyAutoplayToAllTabs)
            }
        }

        val tabsMeta = listOf(
            AssistTab.VOICE_TTS to "الصوت والبحث",
            AssistTab.LOCAL_SUMMARY to "نقاط محلية",
            AssistTab.VIDEO_PRO to "الفيديو"
        )
        tabsMeta.forEach { (tabKey, label) ->
            val btn = TextView(context).apply {
                text = label
                textSize = 12.5f
                gravity = Gravity.CENTER
                setPadding(8.dp(context), 10.dp(context), 8.dp(context), 10.dp(context))
                minimumHeight = 42.dp(context)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = 3.dp(context); marginEnd = 3.dp(context)
                }
                setOnClickListener { currentTab = tabKey; renderSection() }
            }
            tabButtons[tabKey] = btn
            tabBar.addView(btn)
        }

        root.addView(tabBar)
        root.addView(contentScroll)

        sheet.setOnDismissListener { voiceEngine.setSnapshotListener(null) }
        renderSection()
        sheet.show()
    }

    private fun renderVoiceAndTtsSection(
        box: LinearLayout,
        sheet: com.google.android.material.bottomsheet.BottomSheetDialog,
        isHomeVisible: Boolean,
        activeTab: MihwarTab?,
        decodeJsString: (String?) -> String
    ) {
        box.addView(SheetUiKit.sheetButton(context, "بحث صوتي مباشر (عربي)", accent = true) {
            sheet.dismiss()
            startVoiceSearch()
        })

        val tvStatus = SheetUiKit.sheetSubtitle(context, voiceEngine.currentSnapshot().statusMessage).apply {
            setPadding(0, 10.dp(context), 0, 4.dp(context))
        }
        val pbReading = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 6.dp(context)).apply {
                bottomMargin = 8.dp(context)
            }
        }
        val btnInstallVoice = SheetUiKit.sheetButton(context, "تثبيت / تحديث بيانات الصوت العربي (TTS)") {
            openInstallTtsVoiceData()
        }

        val etSpeak = SheetUiKit.styledEditText(context, "اكتب نصاً للاستماع أو اضغط استمع لقراءة الصفحة...").apply {
            minLines = 2
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 6.dp(context) }
        }

        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8.dp(context) }
        }
        val btnPrimary = SheetUiKit.sheetButton(context, "استمع", accent = true) {
            val snap = voiceEngine.currentSnapshot()
            when (snap.status) {
                TtsPlaybackStatus.SPEAKING -> voiceEngine.pause()
                TtsPlaybackStatus.PAUSED -> voiceEngine.resume(settingsController.ttsRate)
                else -> {
                    val typed = etSpeak.text.toString().trim()
                    if (typed.isNotEmpty()) {
                        if (!speak(typed)) uiHost.showCalmFeedback("تعذّر تشغيل محرك النطق")
                    } else if (!isHomeVisible && activeTab?.webView != null) {
                        activeTab.webView?.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
                            val pageText = decodeJsString(raw)
                            uiHost.runOnUi {
                                if (!speak(pageText)) uiHost.showCalmFeedback("تعذّرت القراءة الصوتية للصفحة")
                            }
                        }
                    } else {
                        uiHost.showCalmFeedback("اكتب نصاً أو افتح صفحة ويب للاستماع")
                    }
                }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 4.dp(context) }
            gravity = Gravity.CENTER
        }
        val btnStop = SheetUiKit.sheetButton(context, "إيقاف") { stopSpeaking() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 4.dp(context) }
            gravity = Gravity.CENTER
        }
        controlsRow.addView(btnPrimary)
        controlsRow.addView(btnStop)

        val btnSpeed = SheetUiKit.sheetButton(context, "سرعة القراءة: ${String.format("%.1f", settingsController.ttsRate)}x") {
            val speeds = arrayOf("0.8x", "1.0x (طبيعي)", "1.25x", "1.5x", "1.8x")
            val vals = floatArrayOf(0.8f, 1.0f, 1.25f, 1.5f, 1.8f)
            AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("اختر سرعة القراءة الصوتية")
                .setItems(speeds) { _, i ->
                    settingsController.setTtsRate(vals[i])
                    voiceEngine.updateRate(vals[i])
                    uiHost.showCalmFeedback("سرعة القراءة: ${String.format("%.1f", vals[i])}x")
                }
                .show()
        }

        box.addView(tvStatus)
        box.addView(pbReading)
        box.addView(btnInstallVoice)
        box.addView(etSpeak)
        box.addView(controlsRow)
        box.addView(btnSpeed)

        voiceEngine.setSnapshotListener { snap ->
            uiHost.runOnUi {
                val ui = AssistUiStateResolver.resolveTtsControls(snap)
                tvStatus.text = snap.statusMessage
                pbReading.progress = snap.progressPercent
                btnPrimary.text = ui.primaryLabel
                btnStop.visibility = if (ui.showStop) View.VISIBLE else View.GONE
                btnInstallVoice.visibility = if (ui.showInstallVoiceData) View.VISIBLE else View.GONE
                btnSpeed.text = "سرعة القراءة: ${String.format("%.1f", settingsController.ttsRate)}x"
            }
        }
    }

    private fun renderLocalSummarySection(
        box: LinearLayout,
        sheet: com.google.android.material.bottomsheet.BottomSheetDialog,
        isHomeVisible: Boolean,
        activeTab: MihwarTab?,
        decodeJsString: (String?) -> String,
        onToggleReaderMode: () -> Unit
    ) {
        box.addView(SheetUiKit.sheetTitle(context, LocalSummarizer.HONEST_LABEL))
        if (isHomeVisible || activeTab == null || activeTab.webView == null) {
            box.addView(SheetUiKit.sheetSubtitle(context, "افتح صفحة ويب أولاً لاستخلاص النقاط محلياً أو تفعيل وضع القراءة."))
            return
        }
        box.addView(SheetUiKit.sheetSubtitle(context, activeTab.title))

        val tvKeywords = TextView(context).apply {
            setTextColor(Color.parseColor("#E6C896"))
            textSize = 12f
            visibility = View.GONE
            setPadding(0, 0, 0, 6.dp(context))
        }
        val tvOutput = TextView(context).apply {
            text = "اضغط «استخراج نقاط مستخلصة محليًا» لتحليل نص الصفحة على جهازك دون إرسال بيانات لأي خادم."
            setTextColor(Color.parseColor("#C7D2E5"))
            textSize = 13.5f
            setPadding(0, 4.dp(context), 0, 10.dp(context))
        }
        box.addView(tvKeywords)
        box.addView(tvOutput)

        var lastExtractedText = ""
        box.addView(SheetUiKit.sheetButton(context, "استخراج نقاط مستخلصة محليًا", accent = true) {
            tvOutput.text = "جاري التحليل المحلي للنص..."
            activeTab.webView?.evaluateJavascript(VideoAssistantJs.extractPageTextJs) { raw ->
                val result = LocalSummarizer.extractDetailed(decodeJsString(raw))
                lastExtractedText = result.formattedText
                uiHost.runOnUi {
                    if (result.keywords.isNotEmpty()) {
                        tvKeywords.text = "الكلمات المفتاحية: ${result.keywords.joinToString(" • ")}"
                        tvKeywords.visibility = View.VISIBLE
                    }
                    tvOutput.text = result.formattedText
                }
            }
        })
        box.addView(SheetUiKit.sheetButton(context, "استمع للنقاط المستخلصة") {
            if (lastExtractedText.isNotBlank()) speak(lastExtractedText)
            else uiHost.showCalmFeedback("استخرج النقاط أولاً للاستماع إليها")
        })
        box.addView(SheetUiKit.sheetButton(context, "وضع القراءة المريح (بدون تشتيت)") {
            onToggleReaderMode()
            sheet.dismiss()
        })
        box.addView(SheetUiKit.sheetButton(context, "ترجمة الصفحة للعربية") {
            if (activeTab.isSecret) {
                uiHost.showCalmFeedback("الوضع السري يمنع إرسال الرابط لخدمة ترجمة خارجية")
            } else {
                val encoded = URLEncoder.encode(activeTab.url, "UTF-8")
                navigator.openUrlInActiveOrNewTab("https://translate.google.com/translate?sl=auto&tl=ar&u=$encoded")
                sheet.dismiss()
            }
        })
        box.addView(SheetUiKit.sheetButton(context, "حفظ الصفحة في الذاكرة الشخصية") {
            if (activeTab.isSecret) {
                uiHost.showCalmFeedback("الوضع السري يمنع الحفظ في الذاكرة الدائمة")
            } else {
                dataStore.addNoteAsync(activeTab.title, activeTab.url) {
                    uiHost.runOnUi { uiHost.showCalmFeedback("تم الحفظ في الذاكرة الشخصية") }
                }
                sheet.dismiss()
            }
        })
        box.addView(SheetUiKit.sheetButton(context, "نسخ الرابط / مشاركة") {
            context.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, activeTab.title)
                        putExtra(Intent.EXTRA_TEXT, UrlResolver.stripTrackingParams(activeTab.url))
                    },
                    "مشاركة الرابط"
                )
            )
            sheet.dismiss()
        })
    }

    private fun renderVideoSection(
        box: LinearLayout,
        sheet: com.google.android.material.bottomsheet.BottomSheetDialog,
        tab: MihwarTab?,
        onApplyAutoplayToAllTabs: () -> Unit
    ) {
        box.addView(SheetUiKit.sheetSubtitle(context, "انقر مرتين يمين أو يسار أي فيديو للتقديم والترجيع 10 ثوانٍ"))
        val wv = tab?.webView
        box.addView(SheetUiKit.sheetButton(context, "تشغيل الفيديو في إطار عائم فوق أي تطبيق", accent = true) {
            sheet.dismiss()
            MihwarFloatingOverlayService.launchOrRequestPermission(context, tab?.url)
        })
        box.addView(SheetUiKit.sheetButton(context, "صورة داخل صورة (PiP)") {
            sheet.dismiss()
            uiHost.enterPipMode()
        })
        box.addView(
            SheetUiKit.sheetButton(
                context,
                if (backgroundPlayEnabled) "التشغيل بالخلفية (خيار مستقل): مفعّل"
                else "التشغيل بالخلفية (خيار مستقل): متوقف"
            ) {
                backgroundPlayEnabled = !backgroundPlayEnabled
                if (backgroundPlayEnabled) {
                    if (Build.VERSION.SDK_INT >= 33 && !uiHost.hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
                        uiHost.requestOsPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    }
                    wv?.evaluateJavascript(VideoAssistantJs.enableBackgroundVisibilityJs, null)
                } else {
                    MihwarMediaService.stop(context)
                }
                uiHost.showCalmFeedback(if (backgroundPlayEnabled) "تم تفعيل التشغيل بالخلفية" else "تم إيقاف التشغيل بالخلفية")
                sheet.dismiss()
            }
        )
        box.addView(
            SheetUiKit.sheetButton(
                context,
                if (settingsController.allowAutoplayMedia) "التشغيل التلقائي للوسائط: مسموح (Opt-in)"
                else "التشغيل التلقائي للوسائط: محظور افتراضياً (موصى به)"
            ) {
                val next = !settingsController.allowAutoplayMedia
                settingsController.setAllowAutoplayMedia(next)
                onApplyAutoplayToAllTabs()
                uiHost.showCalmFeedback(if (next) "تم السماح بالتشغيل التلقائي للوسائط" else "تم تفعيل حظر التشغيل التلقائي المفاجئ")
                sheet.dismiss()
            }
        )
        box.addView(SheetUiKit.sheetButton(context, "ترجيع -10 ثوانٍ / تقديم +10 / +30") {
            AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("التحكم بالوقت")
                .setItems(arrayOf("ترجيع -10 ثوانٍ", "تقديم +10 ثوانٍ", "تقديم +30 ثانية")) { _, i ->
                    wv?.evaluateJavascript(VideoAssistantJs.seekByJs(intArrayOf(-10, 10, 30)[i]), null)
                }
                .show()
        })
        box.addView(SheetUiKit.sheetButton(context, "تغيير سرعة الفيديو") {
            val speeds = arrayOf("0.75x", "1.0x", "1.25x", "1.5x", "2.0x")
            val vals = doubleArrayOf(0.75, 1.0, 1.25, 1.5, 2.0)
            AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("سرعة الفيديو")
                .setItems(speeds) { _, i -> wv?.evaluateJavascript(VideoAssistantJs.setPlaybackRateJs(vals[i]), null) }
                .show()
        })
        box.addView(SheetUiKit.sheetButton(context, "ملء الشاشة للفيديو") {
            wv?.evaluateJavascript("var v=document.querySelector('video'); if(v && v.requestFullscreen){ v.requestFullscreen().catch(function(){}); }", null)
            sheet.dismiss()
        })
        box.addView(SheetUiKit.sheetButton(context, "احتواء / تعبئة (Fit / Fill)") {
            wv?.evaluateJavascript(VideoAssistantJs.toggleFitJs, null)
        })
        box.addView(SheetUiKit.sheetButton(context, "تكرار الفيديو تلقائياً (Loop)") {
            wv?.evaluateJavascript(VideoAssistantJs.toggleLoopJs, null)
            uiHost.showCalmFeedback("تم تبديل التكرار التلقائي للفيديو")
        })
        box.addView(SheetUiKit.sheetButton(context, "مؤقت نوم للفيديو (إيقاف تلقائي)") {
            val labels = arrayOf("15 دقيقة", "30 دقيقة", "60 دقيقة")
            val mins = longArrayOf(15L, 30L, 60L)
            AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("مؤقت إيقاف الفيديو")
                .setItems(labels) { _, i ->
                    val delayMs = mins[i] * 60_000L
                    wv?.postDelayed({
                        wv.evaluateJavascript(VideoAssistantJs.pauseAllMediaJs, null)
                        MihwarMediaService.stop(context)
                    }, delayMs)
                    uiHost.showCalmFeedback("سيتم إيقاف الفيديو تلقائياً بعد ${labels[i]}")
                }
                .show()
        })
        box.addView(SheetUiKit.sheetButton(context, "كتم / تشغيل صوت الصفحة") {
            wv?.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){m.muted=!m.muted;});", null)
            uiHost.showCalmFeedback("تم تبديل كتم صوت الصفحة")
        })

        val mediaSnapshot = downloadController.recentSniffedMedia(3)
        if (mediaSnapshot.isNotEmpty()) {
            box.addView(SheetUiKit.sheetSubtitle(context, "وسائط ملتقطة (محققة الأصل):"))
            mediaSnapshot.forEach { mUrl ->
                box.addView(SheetUiKit.sheetButton(context, "تحميل وسائط: ${mUrl.takeLast(32)}") {
                    downloadController.startSmartDownload(
                        url = mUrl,
                        contentDisposition = null,
                        mimeType = downloadController.guessMimeFromUrl(mUrl),
                        userAgent = wv?.settings?.userAgentString,
                        refererUrl = tab?.url.orEmpty(),
                        isSecret = tab?.isSecret == true,
                        activeTab = tab
                    )
                    sheet.dismiss()
                })
            }
        }
        box.addView(SheetUiKit.sheetButton(context, "نسخ الرابط للتحميل عبر Seal APK") {
            val targetUrl = tab?.url.orEmpty()
            if (targetUrl.isNotBlank()) uiHost.copyToClipboard(targetUrl)
            navigator.openUrlInNewTab("https://github.com/JunkFood02/Seal/releases", secret = false)
            sheet.dismiss()
        })
    }
}
