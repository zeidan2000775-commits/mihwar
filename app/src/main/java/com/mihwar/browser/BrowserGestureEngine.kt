package com.mihwar.browser

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

enum class ChromeScrollAction {
    NONE,
    HIDE_CHROME,
    SHOW_CHROME
}

enum class HorizontalTabSwipe {
    NONE,
    NEXT_TAB,
    PREV_TAB
}

/**
 * Pure-Kotlin gesture & scroll-direction calibration engine.
 * - Swiping finger UP (page scrolls DOWN, scrollY increases) -> HIDE_CHROME cleanly.
 * - Swiping finger DOWN (page scrolls UP, scrollY decreases) -> SHOW_CHROME cleanly.
 * - Near top of page -> always SHOW_CHROME.
 * - Address-bar horizontal swipe switches tabs naturally (RTL-aware).
 * - Address-bar upward flick opens the Tab Tray.
 */
object BrowserGestureEngine {

    fun evaluateScrollChrome(
        scrollY: Int,
        oldScrollY: Int,
        minDeltaPx: Int = 24,
        topRevealThresholdPx: Int = 60
    ): ChromeScrollAction {
        if (scrollY <= topRevealThresholdPx) return ChromeScrollAction.SHOW_CHROME
        val delta = scrollY - oldScrollY
        return when {
            delta >= minDeltaPx -> ChromeScrollAction.HIDE_CHROME
            delta <= -minDeltaPx -> ChromeScrollAction.SHOW_CHROME
            else -> ChromeScrollAction.NONE
        }
    }

    fun classifyAddressBarSwipe(
        dx: Float,
        dy: Float,
        minSwipePx: Float = 84f,
        isRtl: Boolean = true
    ): HorizontalTabSwipe {
        if (abs(dx) < minSwipePx) return HorizontalTabSwipe.NONE
        if (abs(dx) < abs(dy) * 1.4f) return HorizontalTabSwipe.NONE
        return if (isRtl) {
            if (dx > 0f) HorizontalTabSwipe.NEXT_TAB else HorizontalTabSwipe.PREV_TAB
        } else {
            if (dx < 0f) HorizontalTabSwipe.NEXT_TAB else HorizontalTabSwipe.PREV_TAB
        }
    }

    fun isSwipeUpToOpenTabs(
        dx: Float,
        dy: Float,
        minSwipePx: Float = 72f
    ): Boolean {
        return dy <= -minSwipePx && abs(dy) >= abs(dx) * 1.3f
    }

    fun canPullToRefresh(scrollY: Int): Boolean = scrollY <= 2
}


class BrowserGestureBinder(
    private val addressBarRow: View,
    private val scrollMemory: ScrollPositionMemory
) {
    private var chromeHidden = false

    fun resetChromeVisible() {
        chromeHidden = false
        addressBarRow.translationY = 0f
        addressBarRow.alpha = 1f
        addressBarRow.visibility = View.VISIBLE
    }

    fun onWebScroll(tab: MihwarTab, scrollY: Int, oldScrollY: Int) {
        if (scrollY > 40 && scrollY % 120 < 24) {
            scrollMemory.recordScroll(tab.url, scrollY, tab.isSecret)
        }
        when (BrowserGestureEngine.evaluateScrollChrome(scrollY, oldScrollY)) {
            ChromeScrollAction.HIDE_CHROME -> if (!chromeHidden) {
                chromeHidden = true
                addressBarRow.animate()
                    .translationY(addressBarRow.height.toFloat())
                    .alpha(0f)
                    .setDuration(180)
                    .withEndAction { if (chromeHidden) addressBarRow.visibility = View.GONE }
                    .start()
            }
            ChromeScrollAction.SHOW_CHROME -> if (chromeHidden) {
                chromeHidden = false
                addressBarRow.visibility = View.VISIBLE
                addressBarRow.animate().translationY(0f).alpha(1f).setDuration(180).start()
            }
            ChromeScrollAction.NONE -> Unit
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attachAddressBarSwipes(
        isRtl: Boolean,
        onOpenTabs: () -> Unit,
        onNextTab: () -> Unit,
        onPrevTab: () -> Unit
    ) {
        var downX = 0f
        var downY = 0f
        addressBarRow.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; false }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (BrowserGestureEngine.isSwipeUpToOpenTabs(dx, dy)) {
                        onOpenTabs()
                        return@setOnTouchListener true
                    }
                    when (BrowserGestureEngine.classifyAddressBarSwipe(dx, dy, isRtl = isRtl)) {
                        HorizontalTabSwipe.NEXT_TAB -> onNextTab()
                        HorizontalTabSwipe.PREV_TAB -> onPrevTab()
                        HorizontalTabSwipe.NONE -> Unit
                    }
                    false
                }
                else -> false
            }
        }
    }
}
