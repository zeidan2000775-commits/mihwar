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
                    allMerged.addAll(MihwarLibraryEngine.mergeAll(bms, hist, notes))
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
                    if (item.url.startsWith("http")) {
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
                        }
                    })
                    card.addView(actions)
                    if (item.url.startsWith("http")) {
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
