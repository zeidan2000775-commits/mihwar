package com.mihwar.browser

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mihwar.browser.SheetUiKit.dp
import com.mihwar.browser.databinding.ActivityMainBinding

/**
 * Presents the upgraded Tab Tray overlay:
 * - Responsive GridLayoutManager for portrait, landscape & tablets
 * - Live search inside open tabs
 * - Simple tab group filter chips (الكل، العمل، الشخصي، قراءة، فيديو، سري)
 * - Color-coded visual accents & strong visual isolation for Secret tabs
 * - Recently closed bar with one-tap Restore
 * - Close All confirmation dialog + Undo Snackbar
 */
class TabTrayPresenter(
    private val context: Context,
    private val binding: ActivityMainBinding,
    private val tabController: TabController,
    private val uiHost: BrowserUiHost,
    private val onCloseSingleTab: (Int) -> Unit,
    private val onCloseAllConfirmed: () -> Unit,
    private val onShowHome: () -> Unit,
    private val onOpenSecretTab: () -> Unit
) {
    private var currentFilter: TabTrayFilter = TabTrayFilter.ALL
    private var currentQuery: String = ""
    private val displayedTabs = ArrayList<IndexedTab>()
    private lateinit var adapter: FilteredTabGridAdapter

    fun bind() {
        adapter = FilteredTabGridAdapter(
            items = displayedTabs,
            isActive = { originalIdx ->
                originalIdx == tabController.tabManager.activeIndex && !tabController.isHomeVisible
            },
            onSelect = { originalIdx ->
                binding.tabSwitcherOverlay.visibility = View.GONE
                tabController.switchToTab(originalIdx)
            },
            onClose = { originalIdx ->
                onCloseSingleTab(originalIdx)
                refresh()
            },
            onPickGroup = { originalIdx, tab ->
                if (!tab.isSecret) showGroupPickerDialog(originalIdx, tab)
            }
        )
        applyResponsiveGridLayout()
        binding.rvTabsGrid.adapter = adapter

        binding.etTabSearch.addTextChangedListener(SheetUiKit.simpleWatcher { q ->
            currentQuery = q
            refresh()
        })

        binding.btnRestoreRecentTab.setOnClickListener {
            binding.tabSwitcherOverlay.visibility = View.GONE
            tabController.reopenLastClosedTab()
        }

        binding.btnCloseTabOverlay.setOnClickListener {
            binding.tabSwitcherOverlay.visibility = View.GONE
        }
        binding.btnCloseAllTabs.setOnClickListener {
            confirmCloseAllTabs()
        }
        binding.btnNewTabFromGrid.setOnClickListener {
            binding.tabSwitcherOverlay.visibility = View.GONE
            onShowHome()
        }
        binding.btnSecretTabFromGrid.setOnClickListener {
            binding.tabSwitcherOverlay.visibility = View.GONE
            onOpenSecretTab()
        }
    }

    fun applyResponsiveGridLayout() {
        val cfg = context.resources.configuration
        val isLandscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
        val span = TabTrayEngine.computeGridSpanCount(cfg.screenWidthDp, isLandscape)
        val existing = binding.rvTabsGrid.layoutManager as? GridLayoutManager
        if (existing == null || existing.spanCount != span) {
            binding.rvTabsGrid.layoutManager = GridLayoutManager(context, span)
        }
    }

    fun open() {
        applyResponsiveGridLayout()
        refresh()
        binding.tabSwitcherOverlay.visibility = View.VISIBLE
    }

    fun refresh() {
        val allTabs = tabController.tabManager.tabs
        val secretCount = allTabs.count { it.isSecret }
        val titleBase = context.getString(R.string.tabs_title)
        binding.tvTabsHeaderTitle.text = if (secretCount > 0) {
            "$titleBase (${allTabs.size} · سري $secretCount)"
        } else {
            "$titleBase (${allTabs.size})"
        }

        rebuildGroupFilterChips(allTabs)

        displayedTabs.clear()
        displayedTabs.addAll(TabTrayEngine.filterTabs(allTabs, currentQuery, currentFilter))
        adapter.notifyDataSetChanged()

        binding.tvTabsEmptyState.visibility = if (displayedTabs.isEmpty()) View.VISIBLE else View.GONE

        val lastClosedTitle = tabController.lifecycleState.peekLastClosedTitle()
        val recentCount = tabController.lifecycleState.recentlyClosedRecords.size
        if (!lastClosedTitle.isNullOrBlank() && recentCount > 0) {
            binding.recentClosedBar.visibility = View.VISIBLE
            binding.tvRecentClosedSummary.text = "مغلق مؤخراً ($recentCount): ${lastClosedTitle.take(28)}"
        } else {
            binding.recentClosedBar.visibility = View.GONE
        }
    }

    private fun rebuildGroupFilterChips(allTabs: List<MihwarTab>) {
        val row = binding.tabGroupFilterRow
        row.removeAllViews()
        for (filter in TabTrayFilter.values()) {
            val count = TabTrayEngine.filterTabs(allTabs, "", filter).size
            val selected = filter == currentFilter
            val chip = TextView(context).apply {
                text = if (count > 0) "${filter.labelAr} ($count)" else filter.labelAr
                textSize = 12f
                setPadding(12.dp(context), 6.dp(context), 12.dp(context), 6.dp(context))
                val accentHex = when {
                    filter.secretOnly -> TabTrayEngine.SECRET_ACCENT_HEX
                    filter.group != null -> filter.group.accentHex
                    else -> "#E6C896"
                }
                setTextColor(
                    if (selected) Color.parseColor("#0B0F1A")
                    else if (filter.secretOnly) Color.parseColor(TabTrayEngine.SECRET_ACCENT_HEX)
                    else Color.parseColor("#EDF1F7")
                )
                background = GradientDrawable().apply {
                    cornerRadius = 18.dp(context).toFloat()
                    setColor(if (selected) Color.parseColor(accentHex) else Color.parseColor("#131C30"))
                    setStroke(1.dp(context), Color.parseColor(if (selected) accentHex else "#24324D"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 6.dp(context) }
                setOnClickListener {
                    currentFilter = filter
                    refresh()
                }
            }
            row.addView(chip)
        }
    }

    private fun showGroupPickerDialog(originalIndex: Int, tab: MihwarTab) {
        val groups = TabGroup.values()
        val labels = groups.map { it.labelAr }.toTypedArray()
        val checked = groups.indexOf(tab.group).coerceAtLeast(0)
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("مجموعة التبويب")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                tabController.assignTabGroup(originalIndex, groups[which])
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun confirmCloseAllTabs() {
        val total = tabController.tabManager.tabs.size
        if (total == 0) {
            binding.tabSwitcherOverlay.visibility = View.GONE
            return
        }
        val secretCount = tabController.tabManager.tabs.count { it.isSecret }
        val msg = if (secretCount > 0) {
            "سيتم إغلاق جميع التبويبات ($total) ومسح بيانات التبويبات السرية ($secretCount) نهائياً. يمكنك التراجع لاستعادة التبويبات العادية فقط."
        } else {
            "هل تريد إغلاق جميع التبويبات المفتوحة ($total)؟ يمكنك التراجع فوراً بعد الإغلاق."
        }
        AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("إغلاق جميع التبويبات؟")
            .setMessage(msg)
            .setPositiveButton("إغلاق الكل") { _, _ ->
                binding.tabSwitcherOverlay.visibility = View.GONE
                onCloseAllConfirmed()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}

private class FilteredTabGridAdapter(
    private val items: List<IndexedTab>,
    private val isActive: (Int) -> Boolean,
    private val onSelect: (Int) -> Unit,
    private val onClose: (Int) -> Unit,
    private val onPickGroup: (Int, MihwarTab) -> Unit
) : RecyclerView.Adapter<FilteredTabGridAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val root: LinearLayout = v.findViewById(R.id.tabCardRoot)
        val accentBar: View = v.findViewById(R.id.viewTabAccentBar)
        val badge: TextView = v.findViewById(R.id.tvTabCardBadge)
        val groupChip: TextView = v.findViewById(R.id.tvTabGroupChip)
        val title: TextView = v.findViewById(R.id.tvTabCardTitle)
        val url: TextView = v.findViewById(R.id.tvTabCardUrl)
        val close: ImageButton = v.findViewById(R.id.btnCloseTabCard)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_tab_card, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        val tab = entry.tab
        val active = isActive(entry.originalIndex)
        val accentHex = TabTrayEngine.tabAccentColorHex(tab)
        val accentColor = Color.parseColor(accentHex)

        holder.accentBar.setBackgroundColor(accentColor)
        holder.title.text = tab.title.ifBlank { "تبويب جديد" }
        holder.url.text = if (tab.isSecret) "جلسة سرية معزولة" else tab.url.removePrefix("https://").removePrefix("http://")

        holder.badge.text = when {
            tab.isSecret -> "سري معزول"
            active -> "نشط الآن"
            else -> "تبويب"
        }
        holder.badge.setTextColor(
            when {
                tab.isSecret -> Color.parseColor(TabTrayEngine.SECRET_ACCENT_HEX)
                active -> Color.parseColor("#E6C896")
                else -> Color.parseColor("#9AA5BC")
            }
        )

        if (tab.isSecret) {
            holder.groupChip.text = "محمي"
            holder.groupChip.setTextColor(Color.parseColor("#E9D5FF"))
            holder.groupChip.setOnClickListener(null)
        } else {
            holder.groupChip.text = tab.group.labelAr
            holder.groupChip.setTextColor(accentColor)
            holder.groupChip.setOnClickListener { onPickGroup(entry.originalIndex, tab) }
        }

        val bgHex = when {
            tab.isSecret -> TabTrayEngine.SECRET_CARD_BG_HEX
            active -> TabTrayEngine.ACTIVE_CARD_BG_HEX
            else -> TabTrayEngine.NORMAL_CARD_BG_HEX
        }
        val strokeHex = when {
            tab.isSecret -> TabTrayEngine.SECRET_ACCENT_HEX
            active -> "#E6C896"
            else -> "#23314A"
        }
        holder.root.background = GradientDrawable().apply {
            cornerRadius = 14f * holder.root.resources.displayMetrics.density
            setColor(Color.parseColor(bgHex))
            setStroke((if (tab.isSecret || active) 2 else 1) * holder.root.resources.displayMetrics.density.toInt(), Color.parseColor(strokeHex))
        }

        holder.itemView.setOnClickListener { onSelect(entry.originalIndex) }
        holder.close.setOnClickListener { onClose(entry.originalIndex) }
    }
}
