/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout

/**
 * Black over everything while the screen sleeps with its backlight off ([ScreenPolicy.blackout], a frame's
 * [dev.glassworks.frame.SleepMode.BACKLIGHT_OFF]). It takes the touch that wakes the screen, so that touch never reaches
 * the page. A window of the page's own (a dialog) would lie over it and take that touch instead, so the page hears of the
 * dark first ([onDark]), and of the light only once the finger that woke the panel is up: nothing comes back under it, and
 * until then a second finger reaches nothing either.
 *
 * [onBlack] hears true once the black lies over the page and false right before it clears, whatever woke the panel and with the
 * finger still down or not, so the page can be up to date by the time anyone sees it.
 * Main thread.
 */
internal class BlackoutLayer(
    context: Context, private val wake: () -> Unit, private val onBlack: (Boolean) -> Unit, private val onDark: (Boolean) -> Unit,
) {
    private var on = false
    private var touched = false

    @SuppressLint("ClickableViewAccessibility")
    private val view = View(context).apply {
        setBackgroundColor(Color.BLACK)
        elevation = ELEVATION_DP * resources.displayMetrics.density
        visibility = View.GONE
        isClickable = true
        setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                touched = true
                wake()
            }
            true
        }
    }

    /** The view itself once it has joined the window: a picture of the screen leaves it out ([dev.glassworks.manage.ScreenPicture]). */
    fun cover(): View? = view.takeIf { it.parent != null }

    /**
     * Shows or hides it in [root]. It joins the window, on top, only at the first blackout, so a frame that never has one
     * (every SleepMode.LOCK frame) keeps its layers exactly as they were.
     */
    fun show(on: Boolean, root: ViewGroup) {
        val was = this.on
        this.on = on
        if (on) onDark(true)
        if (on && view.parent == null) root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (was && !on) onBlack(false)
        view.setBackgroundColor(if (on) Color.BLACK else Color.TRANSPARENT)
        // Awake with the finger still down: it stays there, clear, or a second finger would reach the page.
        view.visibility = if (on || touched) View.VISIBLE else View.GONE
        if (on && !was) onBlack(true)
        if (was && !on && !touched) onDark(false)
    }

    /** Every touch on the activity's window, once it's dealt with: the one that woke the panel may be over. */
    fun after(ev: MotionEvent) {
        if (!touched || ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL) return
        touched = false
        if (on) return
        view.visibility = View.GONE
        onDark(false)
    }

    private companion object {
        /** Above every layer, the camera's dot (30 dp) included. */
        const val ELEVATION_DP = 40f
    }
}
