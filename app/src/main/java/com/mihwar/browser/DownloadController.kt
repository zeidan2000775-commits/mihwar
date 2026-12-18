package com.mihwar.browser

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.mihwar.browser.SheetUiKit.dp
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.util.Collections

/**
 * Controller 4: Full In-App Downloads Center for Mihwar Browser (API 26-35).
 * - DownloadManager first with Cookie/Referer/User-Agent fidelity (cookies stripped in Secret Mode)
 * - Hardened Blob downloads via MihwarBridge (origin check, 15s window, 15MB cap, MIME & ext checks)
 * - Scoped Storage (MediaStore.Downloads) on Android 10+ and compatible Downloads dir on API 26-28
 * - Automatic duplicate filename numbering, APK/executable open warning/block, live progress polling
 * - One UI Dark Downloads Center BottomSheet with empty/loading/content states and calm Snackbar feedback
 */
class DownloadController(
    private val context: Context,
    private val dataStore: BrowserDataStore,
    private val settingsController: SettingsController,
    private val uiHost: BrowserUiHost,
    private val navigator: BrowserNavigator
) {
    private val sniffedMedia: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    private val mainHandler = Handler(Looper.getMainLooper())
    private var completionReceiverRegistered = false

    private val downloadCompleteReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val dmId = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
            if (dmId <= 0L) return
            syncDownloadManagerItem(dmId) { record ->
                if (record != null && record.status == DownloadStatus.COMPLETED) {
                    uiHost.runOnUi {
                        uiHost.showCalmFeedback(
                            message = "اكتمل التنزيل: ${record.fileName}",
                            actionLabel = "فتح"
                        ) { openDownloadedRecord(record) }
                    }
                }
            }
        }
    }

    fun registerCompletionObserver() {
        if (completionReceiverRegistered) return
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(downloadCompleteReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(downloadCompleteReceiver, filter)
            }
            completionReceiverRegistered = true
        }
    }

    fun unregisterCompletionObserver() {
        if (!completionReceiverRegistered) return
        runCatching { context.unregisterReceiver(downloadCompleteReceiver) }
        completionReceiverRegistered = false
    }

    fun recordSniffedMedia(url: String) {
        sniffedMedia.add(url)
    }

    fun recentSniffedMedia(limit: Int = 3): List<String> =
        synchronized(sniffedMedia) { sniffedMedia.toList().takeLast(limit) }

    fun guessMimeFromUrl(url: String): String {
        val ext = MimeTypeMap.getFileExtensionFromUrl(url)?.lowercase().orEmpty()
        if (ext == "m3u8") return "application/vnd.apple.mpegurl"
        if (ext == "mpd") return "application/dash+xml"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    fun startSmartDownload(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        userAgent: String? = null,
        refererUrl: String = "",
        isSecret: Boolean = false,
        activeTab: MihwarTab? = null
    ) {
        val low = url.lowercase()
        if (low.contains(".m3u8") || low.contains(".mpd")) {
            AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("بث فيديو مجزّأ (HLS/DASH)")
                .setMessage("هذا الرابط بث مجزّأ لا يدعمه مدير التنزيلات العادي مباشرة. يمكنك نسخه وتحميله عبر تطبيق Seal APK.")
                .setPositiveButton("نسخ الرابط وفتح Seal") { _, _ ->
                    uiHost.copyToClipboard(url)
                    navigator.openUrlInNewTab("https://github.com/JunkFood02/Seal/releases", secret = false)
                }
                .setNegativeButton("إلغاء", null)
                .show()
            return
        }

        val meta = DownloadHelper.resolveMeta(url, contentDisposition, mimeType, refererUrl)
        if (low.startsWith("blob:")) {
            activeTab?.lastBlobRequestAt = System.currentTimeMillis()
            activeTab?.webView?.let { wv ->
                uiHost.showCalmFeedback("جاري تجهيز ملف التحميل...")
                wv.evaluateJavascript(VideoAssistantJs.fetchBlobToBridgeJs(url, meta.fileName, meta.mimeType), null)
            }
            return
        }

        val effectiveUa = userAgent ?: settingsController.defaultUserAgent()
        // Resolve unique filename off main thread, then enqueue with DownloadManager
        dataStore.addDownloadAsync(
            fileName = meta.fileName,
            url = url,
            mimeType = meta.mimeType,
            sourceHost = meta.sourceHost,
            status = DownloadStatus.RUNNING,
            refererUrl = refererUrl,
            userAgent = effectiveUa,
            isSecretTab = isSecret
        ) { rowId ->
            val uniqueName = if (isSecret) meta.fileName else dataStore.resolveUniqueDownloadNameSync(meta.fileName)
            uiHost.runOnUi {
                enqueueSystemDownload(
                    rowId = rowId,
                    url = url,
                    fileName = uniqueName,
                    mimeType = meta.mimeType,
                    userAgent = effectiveUa,
                    refererUrl = refererUrl,
                    isSecret = isSecret
                )
            }
        }
    }

    private fun enqueueSystemDownload(
        rowId: Long,
        url: String,
        fileName: String,
        mimeType: String,
        userAgent: String,
        refererUrl: String,
        isSecret: Boolean
    ) {
        try {
            val req = DownloadManager.Request(Uri.parse(url))
            req.setTitle(fileName)
            req.setDescription("تحميل عبر مِحْوَر")
            req.setMimeType(mimeType)
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            req.addRequestHeader("User-Agent", userAgent)
            if (refererUrl.startsWith("http")) req.addRequestHeader("Referer", refererUrl)
            // Security: Never attach normal cookies to a Secret Mode download
            if (!isSecret) {
                val cookies = CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) req.addRequestHeader("Cookie", cookies)
            }
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val dmId = dm.enqueue(req)
            if (!isSecret && rowId > 0L) {
                // Re-insert/update with the assigned DownloadManager ID
                dataStore.deleteDownloadAsync(rowId) {
                    dataStore.addDownloadAsync(
                        fileName = fileName,
                        url = url,
                        mimeType = mimeType,
                        sourceHost = UrlResolver.extractHost(refererUrl).ifBlank { UrlResolver.extractHost(url) },
                        status = DownloadStatus.RUNNING,
                        systemDownloadId = dmId,
                        refererUrl = refererUrl,
                        userAgent = userAgent,
                        isSecretTab = false
                    )
                }
            }
            uiHost.showCalmFeedback(
                message = "بدأ التنزيل: $fileName",
                actionLabel = if (!isSecret) "مركز التنزيلات" else null
            ) { showDownloadsSheet() }
        } catch (_: Exception) {
            if (!isSecret && rowId > 0L) dataStore.updateDownloadStatusAsync(rowId, DownloadStatus.FAILED)
            uiHost.showCalmFeedback("تعذّر بدء التنزيل")
        }
    }

    private fun syncActiveDownloadsFromSystem(onUpdated: () -> Unit) {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dataStore.loadDownloadsPageAsync(BrowserDataStore.DEFAULT_PAGE_SIZE, 0) { page ->
            val active = page.items.filter {
                (it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.PAUSED) && it.systemDownloadId > 0L
            }
            var changed = false
            for (rec in active) {
                val cursor = runCatching { dm.query(DownloadManager.Query().setFilterById(rec.systemDownloadId)) }.getOrNull()
                cursor?.use { c ->
                    if (c.moveToFirst()) {
                        val dmStatus = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        val dlBytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        val totBytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        val mapped = DownloadHelper.mapDownloadManagerStatus(dmStatus)
                        val localUri = if (mapped == DownloadStatus.COMPLETED) {
                            runCatching { dm.getUriForDownloadedFile(rec.systemDownloadId)?.toString().orEmpty() }.getOrDefault("")
                        } else ""
                        dataStore.updateDownloadProgressAsync(rec.id, mapped, dlBytes, totBytes, localUri)
                        changed = true
                    }
                }
            }
            if (changed) onUpdated()
        }
    }

    private fun syncDownloadManagerItem(dmId: Long, onDone: (DownloadRecord?) -> Unit) {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dataStore.loadDownloadsPageAsync(100, 0) { page ->
            val rec = page.items.firstOrNull { it.systemDownloadId == dmId } ?: run { onDone(null); return@loadDownloadsPageAsync }
            val cursor = runCatching { dm.query(DownloadManager.Query().setFilterById(dmId)) }.getOrNull()
            cursor?.use { c ->
                if (c.moveToFirst()) {
                    val dmStatus = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val dlBytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val totBytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val mapped = DownloadHelper.mapDownloadManagerStatus(dmStatus)
                    val localUri = if (mapped == DownloadStatus.COMPLETED) {
                        runCatching { dm.getUriForDownloadedFile(dmId)?.toString().orEmpty() }.getOrDefault("")
                    } else ""
                    dataStore.updateDownloadProgressAsync(rec.id, mapped, dlBytes, totBytes, localUri) {
                        onDone(rec.copy(status = mapped, downloadedBytes = dlBytes, totalBytes = totBytes, localUri = localUri))
                    }
                    return@loadDownloadsPageAsync
                }
            }
            onDone(null)
        }
    }

    private fun cancelDownload(rec: DownloadRecord, onChanged: () -> Unit) {
        if (rec.systemDownloadId > 0L) {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            runCatching { dm.remove(rec.systemDownloadId) }
        }
        dataStore.updateDownloadStatusAsync(rec.id, DownloadStatus.CANCELED) {
            uiHost.runOnUi {
                uiHost.showCalmFeedback("تم إلغاء التنزيل: ${rec.fileName}")
                onChanged()
            }
        }
    }

    private fun retryDownload(rec: DownloadRecord, onDismiss: () -> Unit) {
        if (rec.url.startsWith("blob:")) {
            uiHost.showCalmFeedback("لا يمكن إعادة تنزيل ملفات blob بعد إغلاق الصفحة")
            return
        }
        onDismiss()
        dataStore.deleteDownloadAsync(rec.id)
        startSmartDownload(
            url = rec.url,
            contentDisposition = "attachment; filename=\"${rec.fileName}\"",
            mimeType = rec.mimeType,
            userAgent = rec.userAgent.ifBlank { null },
            refererUrl = rec.refererUrl,
            isSecret = false
        )
    }

    private fun openDownloadedRecord(rec: DownloadRecord) {
        if (DownloadHelper.isDangerousExtension(rec.fileName)) {
            if (settingsController.blockDangerousFileOpen) {
                uiHost.showCalmFeedback("تم حظر فتح ${rec.fileName} وفق إعدادات الأمان (ملف تنفيذي/APK)")
                return
            }
            AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("تحذير أمان قبل فتح الملف")
                .setMessage("الملف \"${rec.fileName}\" ذو امتداد قابل للتنفيذ أو التثبيت وقد يشكّل خطراً على جهازك إذا لم تثق بمصدره (${rec.sourceHost.ifBlank { "غير معروف" }}).\n\nهل تريد فتحه على مسؤوليتك؟")
                .setPositiveButton("فتح رغم التحذير") { _, _ -> launchFileViewer(rec) }
                .setNegativeButton("إلغاء", null)
                .show()
            return
        }
        launchFileViewer(rec)
    }

    private fun launchFileViewer(rec: DownloadRecord) {
        val targetUri: Uri? = when {
            rec.localUri.isNotBlank() -> runCatching { Uri.parse(rec.localUri) }.getOrNull()
            rec.systemDownloadId > 0L -> runCatching {
                (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager)
                    .getUriForDownloadedFile(rec.systemDownloadId)
            }.getOrNull()
            else -> null
        }
        if (targetUri != null) {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(targetUri, rec.mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val opened = runCatching { context.startActivity(viewIntent); true }.getOrDefault(false)
            if (opened) return
        }
        runCatching { context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }
            .onFailure { uiHost.showCalmFeedback("تعذّر فتح الملف؛ افتحه من مدير الملفات") }
    }

    fun showDownloadsSheet() {
        val (sheet, root) = SheetUiKit.createStyledSheet(context)
        root.addView(SheetUiKit.sheetTitle(context, "مركز التنزيلات"))
        root.addView(SheetUiKit.sheetSubtitle(context, "إدارة ومتابعة جميع تنزيلاتك بأمان مع فحص الامتدادات الخطرة"))
        root.addView(SheetUiKit.sheetButton(context, "فتح مجلد التنزيلات في النظام", accent = true) {
            runCatching { context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }
            sheet.dismiss()
        })

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 360.dp(context)).apply {
                topMargin = 8.dp(context)
            }
        }
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(box)
        root.addView(scroll)

        val loaded = mutableListOf<DownloadRecord>()
        var sheetOpen = true

        fun renderState(state: DownloadListUiState, totalCount: Int, hasMore: Boolean, reload: () -> Unit, loadMore: () -> Unit) {
            box.removeAllViews()
            when (state) {
                DownloadListUiState.LOADING -> {
                    box.addView(SheetUiKit.sheetSubtitle(context, "جاري تحميل سجل التنزيلات..."))
                }
                DownloadListUiState.ERROR -> {
                    box.addView(SheetUiKit.sheetSubtitle(context, "تعذّر قراءة سجل التنزيلات."))
                    box.addView(SheetUiKit.sheetButton(context, "إعادة المحاولة") { reload() })
                }
                DownloadListUiState.EMPTY -> {
                    val emptyCard = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setBackgroundResource(R.drawable.bg_menu_tile)
                        setPadding(20.dp(context), 28.dp(context), 20.dp(context), 28.dp(context))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = 10.dp(context) }
                    }
                    emptyCard.addView(ImageView(context).apply {
                        setImageResource(R.drawable.ic_download)
                        alpha = 0.65f
                        layoutParams = LinearLayout.LayoutParams(40.dp(context), 40.dp(context))
                    })
                    emptyCard.addView(TextView(context).apply {
                        text = "لا توجد تنزيلات بعد"
                        setTextColor(Color.parseColor("#EDF1F7"))
                        textSize = 15.5f
                        setTypeface(null, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        setPadding(0, 12.dp(context), 0, 4.dp(context))
                    })
                    emptyCard.addView(TextView(context).apply {
                        text = "ستظهر جميع ملفاتك المحمّلة هنا مع شريط التقدم وحالة التنزيل وخيارات الإلغاء وإعادة المحاولة."
                        setTextColor(Color.parseColor("#8896AE"))
                        textSize = 12.5f
                        gravity = Gravity.CENTER
                    })
                    box.addView(emptyCard)
                }
                DownloadListUiState.CONTENT -> {
                    loaded.forEach { rec ->
                        box.addView(buildDownloadCard(rec, onDismiss = { sheet.dismiss() }, onRefresh = reload))
                    }
                    if (hasMore) {
                        box.addView(SheetUiKit.sheetButton(context, "تحميل المزيد (${loaded.size} / $totalCount)") {
                            loadMore()
                        })
                    }
                }
            }
        }

        fun loadPage(offset: Int) {
            if (offset == 0 && loaded.isEmpty()) {
                renderState(DownloadListUiState.LOADING, 0, false, { loadPage(0) }, {})
            }
            dataStore.loadDownloadsPageAsync(BrowserDataStore.DEFAULT_PAGE_SIZE, offset) { page ->
                uiHost.runOnUi {
                    if (!sheetOpen) return@runOnUi
                    if (offset == 0) loaded.clear()
                    loaded.addAll(page.items)
                    val uiState = DownloadHelper.resolveUiState(isLoading = false, itemCount = loaded.size, hasError = false)
                    renderState(uiState, page.totalCount, page.hasMore, { loadPage(0) }, { loadPage(loaded.size) })
                }
            }
        }

        val poller = object : Runnable {
            override fun run() {
                if (!sheetOpen) return
                if (loaded.any { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.PAUSED }) {
                    syncActiveDownloadsFromSystem { loadPage(0) }
                }
                mainHandler.postDelayed(this, 1200L)
            }
        }
        sheet.setOnDismissListener {
            sheetOpen = false
            mainHandler.removeCallbacks(poller)
        }

        loadPage(0)
        syncActiveDownloadsFromSystem { loadPage(0) }
        mainHandler.postDelayed(poller, 1200L)
        sheet.show()
    }

    private fun buildDownloadCard(
        rec: DownloadRecord,
        onDismiss: () -> Unit,
        onRefresh: () -> Unit
    ): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_menu_tile)
            setPadding(14.dp(context), 12.dp(context), 14.dp(context), 12.dp(context))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8.dp(context) }
        }

        val statusColor = when (rec.status) {
            DownloadStatus.RUNNING -> Color.parseColor("#E6C896")
            DownloadStatus.PAUSED -> Color.parseColor("#F59E0B")
            DownloadStatus.COMPLETED -> Color.parseColor("#34D399")
            DownloadStatus.FAILED -> Color.parseColor("#F87171")
            DownloadStatus.CANCELED -> Color.parseColor("#94A3B8")
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = rec.fileName
            setTextColor(Color.parseColor("#EDF1F7"))
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(TextView(context).apply {
            text = rec.status.labelAr
            setTextColor(statusColor)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(8.dp(context), 0, 0, 0)
        })
        card.addView(header)

        val sizeText = when {
            rec.totalBytes > 0L && rec.status == DownloadStatus.RUNNING ->
                "${DownloadHelper.formatByteSize(rec.downloadedBytes)} / ${DownloadHelper.formatByteSize(rec.totalBytes)}"
            rec.totalBytes > 0L -> DownloadHelper.formatByteSize(rec.totalBytes)
            rec.downloadedBytes > 0L -> DownloadHelper.formatByteSize(rec.downloadedBytes)
            else -> "حجم غير معروف"
        }
        val hostText = rec.sourceHost.ifBlank { "مصدر محلي" }
        card.addView(TextView(context).apply {
            text = "$hostText  •  $sizeText"
            setTextColor(Color.parseColor("#8896AE"))
            textSize = 11.5f
            setPadding(0, 4.dp(context), 0, 6.dp(context))
        })

        // Progress Bar
        val pct = DownloadHelper.computeProgressPercent(rec.downloadedBytes, rec.totalBytes)
        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 6.dp(context)).apply {
                bottomMargin = 8.dp(context)
            }
            max = 100
            when (rec.status) {
                DownloadStatus.COMPLETED -> { isIndeterminate = false; progress = 100 }
                DownloadStatus.RUNNING -> {
                    if (pct >= 0) { isIndeterminate = false; progress = pct } else isIndeterminate = true
                }
                DownloadStatus.PAUSED -> { isIndeterminate = false; progress = pct.coerceAtLeast(0) }
                else -> { isIndeterminate = false; progress = 0 }
            }
        }
        card.addView(progressBar)

        // Action Buttons Row
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        fun actionChip(label: String, colorHex: String, onClick: () -> Unit) = TextView(context).apply {
            text = label
            setTextColor(Color.parseColor(colorHex))
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(12.dp(context), 8.dp(context), 12.dp(context), 8.dp(context))
            minimumHeight = 40.dp(context)
            gravity = Gravity.CENTER
            setOnClickListener { onClick() }
        }

        if (rec.status == DownloadStatus.RUNNING || rec.status == DownloadStatus.PAUSED) {
            actions.addView(actionChip("إلغاء", "#F87171") { cancelDownload(rec, onRefresh) })
        }
        if (rec.status == DownloadStatus.FAILED || rec.status == DownloadStatus.CANCELED) {
            actions.addView(actionChip("إعادة المحاولة", "#E6C896") { retryDownload(rec, onDismiss) })
        }
        if (rec.status == DownloadStatus.COMPLETED) {
            actions.addView(actionChip("فتح الملف", "#34D399") { openDownloadedRecord(rec) })
        }
        actions.addView(actionChip("حذف من السجل", "#94A3B8") {
            dataStore.deleteDownloadAsync(rec.id) {
                uiHost.runOnUi {
                    uiHost.showCalmFeedback("تم الحذف من سجل التنزيلات")
                    onRefresh()
                }
            }
        })
        card.addView(actions)
        return card
    }

    /**
     * Creates a hardened JS bridge bound strictly to a single tab for origin verification.
     */
    fun createJsBridge(boundTab: MihwarTab): Any = MihwarJsBridge(boundTab)

    inner class MihwarJsBridge(private val boundTab: MihwarTab) {
        @JavascriptInterface
        fun onMediaFound(callerOrigin: String, jsonList: String) {
            if (!SecurityGuard.isOriginMatching(callerOrigin, boundTab.url)) {
                SecurityGuard.logSecurityEvent("bridge_media_origin_rejected", boundTab.currentPageHost, boundTab.isSecret)
                return
            }
            try {
                val arr = JSONArray(jsonList)
                val limit = minOf(arr.length(), SecurityGuard.MAX_MEDIA_ITEMS_PER_CALL)
                for (i in 0 until limit) {
                    val item = arr.optString(i)
                    if (item.startsWith("https://") || item.startsWith("http://")) sniffedMedia.add(item)
                }
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun onBlobDownloaded(callerOrigin: String, dataUrl: String, mimeType: String, fileName: String) {
            // Security: Require a recent user-initiated blob download on this tab (15s window)
            if (System.currentTimeMillis() - boundTab.lastBlobRequestAt > 15_000L) {
                SecurityGuard.logSecurityEvent("bridge_blob_unsolicited_rejected", boundTab.currentPageHost, boundTab.isSecret)
                return
            }
            val check = SecurityGuard.validateBlobDownload(callerOrigin, boundTab.url, dataUrl, mimeType, fileName)
            if (!check.allowed) {
                SecurityGuard.logSecurityEvent("bridge_blob_${check.rejectReason}", boundTab.currentPageHost, boundTab.isSecret)
                uiHost.runOnUi { uiHost.showCalmFeedback("تم رفض تحميل غير آمن (${check.rejectReason})") }
                return
            }
            try {
                val base64Part = dataUrl.substringAfter("base64,", "")
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                if (bytes.size > SecurityGuard.MAX_BLOB_DECODED_BYTES) {
                    SecurityGuard.logSecurityEvent("bridge_blob_decoded_overflow", boundTab.currentPageHost, boundTab.isSecret)
                    return
                }
                val safeName = if (boundTab.isSecret) {
                    check.sanitizedFileName
                } else {
                    dataStore.resolveUniqueDownloadNameSync(check.sanitizedFileName)
                }
                var savedUriStr = ""
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    // Android 10+ Scoped Storage (MediaStore.Downloads) — zero storage permissions needed
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                        put(MediaStore.Downloads.MIME_TYPE, check.normalizedMime)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)?.let { uri ->
                        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        savedUriStr = uri.toString()
                    }
                } else {
                    // API 26-28 compatible Downloads path
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    dir.mkdirs()
                    val outFile = File(dir, safeName)
                    FileOutputStream(outFile).use { it.write(bytes) }
                    savedUriStr = Uri.fromFile(outFile).toString()
                }
                if (!boundTab.isSecret) {
                    dataStore.addDownloadAsync(
                        fileName = safeName,
                        url = "blob://local",
                        mimeType = check.normalizedMime,
                        sourceHost = boundTab.currentPageHost,
                        status = DownloadStatus.COMPLETED,
                        downloadedBytes = bytes.size.toLong(),
                        totalBytes = bytes.size.toLong(),
                        localUri = savedUriStr,
                        isSecretTab = false
                    )
                }
                boundTab.lastBlobRequestAt = 0L
                uiHost.runOnUi {
                    uiHost.showCalmFeedback(
                        message = "تم حفظ الملف: $safeName",
                        actionLabel = if (!boundTab.isSecret) "عرض" else null
                    ) { showDownloadsSheet() }
                }
            } catch (_: Exception) {
                uiHost.runOnUi { uiHost.showCalmFeedback("تعذّر حفظ الملف") }
            }
        }
    }
}
