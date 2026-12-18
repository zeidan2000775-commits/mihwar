package com.mihwar.browser

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.webkit.WebChromeClient
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog

data class QuickSite(
    val title: String,
    val url: String,
    val iconKey: String,
    val isAddTile: Boolean = false
)

/**
 * Small navigation contract exposed by MainActivity to decouple controllers
 * without circular references.
 */
interface BrowserNavigator {
    fun isHomeVisible(): Boolean
    fun showNativeHome()
    fun showWebContainer()
    fun navigateInput(raw: String)
    fun openUrlInActiveOrNewTab(url: String)
    fun openUrlInNewTab(url: String, secret: Boolean)
    fun openTabSwitcher()
    fun switchToTab(index: Int)
    fun closeTab(index: Int)
    fun reopenLastClosedTab()
}

/**
 * Small UI/Activity host contract for toasts, launchers, overlays, and chrome updates.
 */
interface BrowserUiHost {
    fun isDebuggableBuild(): Boolean
    fun runOnUi(block: () -> Unit)
    fun showToast(message: String, long: Boolean = false)
    fun showCalmFeedback(message: String, actionLabel: String? = null, onAction: (() -> Unit)? = null)
    fun copyToClipboard(text: String)
    fun openAppSettings()
    fun hasPermission(permission: String): Boolean
    fun requestOsPermissions(permissions: Array<String>)
    fun launchFileChooser(intent: Intent): Boolean
    fun launchVoiceIntent(intent: Intent): Boolean
    fun runWithSecretGuard(action: () -> Unit)
    fun refreshAllBadges()
    fun throttledBadgeRefresh()
    fun updateNavButtons()
    fun updateSecurityIndicator(url: String)
    fun showNativeErrorOverlay(title: String, desc: String, failedUrl: String)
    fun hideErrorOverlay()
    fun updateAddressBar(url: String)
    fun updateSecretBanner(isSecret: Boolean)
    fun setRefreshing(refreshing: Boolean)
    fun updateProgress(progress: Int)
    fun notifyTabsChanged()
    fun onFullscreenShow(view: View?, callback: WebChromeClient.CustomViewCallback?)
    fun onFullscreenHide()
    fun enterPipMode()
    fun openFindInPage()
    fun showLinkContextMenu(url: String)
}

/**
 * Shared One UI 7 dp-scaled bottom sheet UI builders used across controllers.
 */
object SheetUiKit {
    fun Int.dp(ctx: Context): Int = (this * ctx.resources.displayMetrics.density).toInt()

    fun createStyledSheet(ctx: Context): Pair<BottomSheetDialog, LinearLayout> {
        val sheet = BottomSheetDialog(ctx, R.style.Theme_Mihwar_BottomSheet)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_sheet_dark)
            setPadding(20.dp(ctx), 12.dp(ctx), 20.dp(ctx), 22.dp(ctx))
        }
        val handle = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(42.dp(ctx), 4.dp(ctx)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = 14.dp(ctx)
            }
            setBackgroundColor(Color.parseColor("#334466"))
        }
        root.addView(handle)
        sheet.setContentView(root)
        return sheet to root
    }

    fun sheetTitle(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(Color.parseColor("#EDF1F7"))
        textSize = 17.5f
        setTypeface(null, Typeface.BOLD)
        setPadding(0, 0, 0, 6.dp(ctx))
    }

    fun sheetSubtitle(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(Color.parseColor("#8896AE"))
        textSize = 12.5f
        setPadding(0, 0, 0, 10.dp(ctx))
    }

    fun sheetButton(ctx: Context, label: String, accent: Boolean = false, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            setTextColor(if (accent) Color.parseColor("#0A0F1A") else Color.parseColor("#EDF1F7"))
            textSize = 13.5f
            setTypeface(null, if (accent) Typeface.BOLD else Typeface.NORMAL)
            setBackgroundResource(if (accent) R.drawable.bg_pill_bar else R.drawable.bg_menu_tile)
            if (accent) background.setTint(Color.parseColor("#E6C896"))
            setPadding(16.dp(ctx), 13.dp(ctx), 16.dp(ctx), 13.dp(ctx))
            minimumHeight = 48.dp(ctx)
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8.dp(ctx) }
            setOnClickListener { onClick() }
        }

    fun styledEditText(ctx: Context, hintText: String): EditText = EditText(ctx).apply {
        hint = hintText
        setHintTextColor(Color.parseColor("#8896AE"))
        setTextColor(Color.parseColor("#EDF1F7"))
        textSize = 13.5f
        setBackgroundResource(R.drawable.bg_pill_bar)
        setPadding(16.dp(ctx), 12.dp(ctx), 16.dp(ctx), 12.dp(ctx))
        minimumHeight = 48.dp(ctx)
    }

    fun deletableRow(ctx: Context, label: String, onClick: () -> Unit, onDelete: () -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_menu_tile)
            setPadding(12.dp(ctx), 10.dp(ctx), 6.dp(ctx), 10.dp(ctx))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8.dp(ctx) }
            addView(TextView(ctx).apply {
                text = label
                setTextColor(Color.parseColor("#EDF1F7"))
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { onClick() }
            })
            addView(ImageButton(ctx).apply {
                setImageResource(R.drawable.ic_close)
                background = null
                contentDescription = "حذف"
                layoutParams = LinearLayout.LayoutParams(48.dp(ctx), 48.dp(ctx))
                setOnClickListener { onDelete() }
            })
        }

    fun simpleWatcher(onChange: (String) -> Unit): TextWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            onChange(s?.toString().orEmpty())
        }
        override fun afterTextChanged(s: Editable?) {}
    }
}
