/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.widget.LinearLayout
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion

/**
 * One quiet line at the bottom, over the page: [words], and with an [act] a button for it. It goes by itself, or with a tap,
 * and everything around it works meanwhile.
 */
@SuppressLint("ViewConstructor")
internal class HomeWord(context: Context, words: String, private val act: Pair<String, () -> Unit>?, private val gone: () -> Unit) : LinearLayout(context) {
    private val ui = Glass(context)
    private val leave = Runnable { goAway() }
    private var leaving = false

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = ui.surface(24f, Glass.BG, ui.colors.bd)
        minimumHeight = ui.px(48f)
        setPadding(ui.px(20f), ui.px(6f), ui.px(if (act == null) 20f else 6f), ui.px(6f))
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        addView(ui.text(14.5f, weight = Inter.MEDIUM).apply { text = words; maxWidth = ui.px(260f) }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        act?.let { (label, then) ->
            addView(ui.ghost(label).apply { setOnClickListener { if (!early) { goAway(); then() } } }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = ui.px(14f) })
        }
        setOnClickListener { if (!early) goAway() }
    }

    /** A tap that was on its way to the page as this came up over it. */
    private val upSince = SystemClock.elapsedRealtime()
    private val early get() = act != null && SystemClock.elapsedRealtime() - upSince < LATE_TAP_MS

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(leave, if (act == null) SAYS_MS else OFFERS_MS)
        if (!Motion.animatorsOn(context)) return
        alpha = 0f
        translationY = ui.px(8f).toFloat()
        animate().alpha(1f).translationY(0f).setDuration(300).start()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(leave)
        super.onDetachedFromWindow()
    }

    fun goAway() {
        if (leaving) return
        leaving = true
        removeCallbacks(leave)
        if (!Motion.animatorsOn(context) || !isAttachedToWindow) return gone()
        animate().alpha(0f).setDuration(200).withEndAction(gone).start()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = leaving

    companion object {
        private const val SAYS_MS = 4_000L
        private const val OFFERS_MS = 10_000L

        /** A question that comes up where something else was takes no answer for as long: that tap was meant for what was there. */
        const val LATE_TAP_MS = 1_000L
    }
}
