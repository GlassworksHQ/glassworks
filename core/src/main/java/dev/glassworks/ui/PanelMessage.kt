/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.edge.EdgeLights
import dev.glassworks.settings.CoreSettings
import dev.glassworks.ui.halo.HaloMath

internal fun Activity.showVitroOffNotice(prefs: KioskPrefs) {
    if (!prefs.vitroOffNoticePending) return
    Log.w("Glassworks", "Vitro: turned off after the app crashed at start; this start uses the browser engine")
    panelMessage(CoreSettings.VITRO_OFF_NOTICE) { prefs.takeVitroOffNotice() }
}

/** One message above the panel's own screens, even when the settings menu covers the dashboard. */
fun Activity.panelMessage(words: String, short: Boolean = false, onShown: () -> Unit = {}) {
    val content = findViewById<FrameLayout>(android.R.id.content)
    val root = content.getChildAt(0) as? FrameLayout ?: content
    var edge: EdgeLights? = null
    for (i in root.childCount - 1 downTo 0) {
        when (val child = root.getChildAt(i)) {
            is PanelMessage -> root.removeView(child)
            is EdgeLights -> edge = child
        }
    }
    val message = PanelMessage(this, edge, words, if (short) 2000L else 3500L, onShown)
    root.addView(message, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        leftMargin = message.gap
        rightMargin = message.gap
        bottomMargin = 2 * message.gap
    })
}

private const val ENTER_MS = 260L

private class PanelMessage(
    activity: Activity, private val edge: EdgeLights?, words: String, private val duration: Long, private val onShown: () -> Unit,
) : TextView(activity), ViewTreeObserver.OnPreDrawListener {
    private val dp = resources.displayMetrics.density
    val gap = (12 * dp).toInt()
    private val slide = 8 * dp
    private var first = true

    init {
        val look = OverlayLook.now(activity)
        background = GlassPill.quiet(look, 32 * dp)
        gravity = Gravity.CENTER
        minHeight = (46 * dp).toInt()
        maxWidth = (640 * dp).toInt()
        // Let the full Wi-Fi instructions grow past two lines on narrow screens and at large text sizes.
        setPadding(2 * gap, (10 * dp).toInt(), 2 * gap, (10 * dp).toInt())
        textSize = 15f
        typeface = Inter.typeface(activity, Inter.MEDIUM, 15f)
        includeFontPadding = false
        setTextColor(look.glassInk)
        text = words
        elevation = 28 * dp
        outlineProvider = null
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onPreDraw(): Boolean {
        // Follow a dragged timer and the measured audio surface (including its non-touch version).
        val floor = (parent as View).height - 2 * gap
        val limit = edge?.aboveAudio(floor, gap) ?: floor
        val target = HaloMath.bottom(limit.toFloat(), 0f, left.toFloat(), width.toFloat(), height.toFloat(),
            edge?.dockBounds, gap.toFloat()).toInt()
        val offset = maxOf(height, target) - bottom
        if (offset != 0) offsetTopAndBottom(offset)
        if (first) {
            first = false
            // Still transparent now. A restart during the fade must not count the message as seen.
            postDelayed(shown, ENTER_MS)
            announceForAccessibility(text)
            if (Motion.animatorsOn(context)) {
                translationY = slide
                alpha = 0f
                animate().translationY(0f).alpha(1f).setDuration(ENTER_MS).setInterpolator(PathInterpolator(.2f, .8f, .2f, 1f)).start()
            }
            postDelayed(hide, duration)
        }
        return true
    }

    private val shown = Runnable { onShown() }

    private val hide = Runnable {
        if (Motion.animatorsOn(context)) {
            animate().translationY(slide).alpha(0f).setDuration(180).withEndAction(::remove).start()
        } else remove()
    }

    private fun remove() = (parent as? FrameLayout)?.removeView(this)

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        removeCallbacks(shown)
        removeCallbacks(hide)
        animate().cancel()
        super.onDetachedFromWindow()
    }
}
