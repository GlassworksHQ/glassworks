/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook

/**
 * A browser's loading bar: a slim strip of light that runs along the top edge while a page loads over one already on
 * screen. The [LoadingOverlay] covers the screen only while there is nothing to keep (the first load, sign-in, a page
 * that failed); a later page change keeps the page and shows this instead. MainActivity shows it a moment after the
 * page starts ([MainActivity.LOADING_BAR_DELAY_MS]), so a page that is ready at once shows nothing.
 *
 * It sits at the very top of the window, [HEIGHT_DP] tall: over the top edge of Home Assistant's toolbar, whose icons
 * and title sit lower, and under every panel layer. It never takes a touch, and has no words. Its light follows the home's accent.
 *
 * The light is one child moved by its translation, so a frame of the sweep redraws nothing, only moves a layer.
 */
class LoadingBar(context: Context) : FrameLayout(context) {

    var isShowing = false
        private set

    private val light = View(context)
    private val prefs by lazy { KioskPrefs(context) }
    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in KioskPrefs.THEME_KEYS) applyTheme()
    }

    private fun applyTheme() {
        val look = OverlayLook.now(context)
        fun band(color: Int) = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(transparent(color), color, color, color, transparent(color)))
        // The page can have any color along its top. Carry one pixel of contrasting glass
        // under the accent, both on the very same moving layer.
        light.background = LayerDrawable(arrayOf(band(look.glass), band(look.glassAccent))).apply {
            setLayerInset(1, 0, 0, 0, 1)
        }
    }

    private var sweep: ValueAnimator? = null

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(light, LayoutParams(0, -1))
        visibility = View.GONE
        alpha = 0f
    }

    // Never a touch: the page under it keeps every one, as if the bar weren't there.
    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        light.layoutParams = light.layoutParams.apply { width = (w * LIGHT_FRACTION).toInt() }
        if (isShowing && !Motion.animatorsOn(context)) light.translationX = w * (1f - LIGHT_FRACTION) / 2f
    }

    /** Fades in and starts the sweep (nothing changes if it's already up). */
    fun show() {
        if (isShowing) return
        applyTheme() // Pocket stores the home's colors separately from the preferences we listen to.
        isShowing = true
        animate().cancel()
        visibility = View.VISIBLE
        if (Motion.animatorsOn(context)) animate().alpha(1f).setDuration(FADE_IN_MS).start()
        else alpha = 1f
        startSweep()
    }

    /** Fades out, then stops the sweep: nothing runs while it's hidden. */
    fun hide() {
        if (!isShowing) return
        isShowing = false
        animate().cancel()
        if (!Motion.animatorsOn(context) || !isAttachedToWindow) {
            stopSweep()
            visibility = View.GONE
            alpha = 0f
            return
        }
        animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction {
            if (!isShowing) {
                visibility = View.GONE
                stopSweep()
            }
        }.start()
    }

    /** The sweep is running (tests). */
    val sweeping get() = sweep != null

    /** The sweep runs only while the bar is up and in a window: an activity that goes leaves no animator running. */
    private fun startSweep() {
        if (sweep != null || !isShowing || !isAttachedToWindow) return
        if (!Motion.animatorsOn(context)) {
            light.translationX = width * (1f - LIGHT_FRACTION) / 2f
            return
        }
        sweep = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SWEEP_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val w = width.toFloat()
                val lw = light.width.toFloat()
                // From just off the left edge to just off the right one.
                light.translationX = -lw + (w + lw) * (it.animatedValue as Float)
            }
            start()
        }
    }

    private fun stopSweep() {
        sweep?.cancel()
        sweep = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        prefs.registerListener(themeChanged)
        applyTheme()
        startSweep() // back in a window while still up
    }

    override fun onDetachedFromWindow() {
        prefs.unregisterListener(themeChanged)
        animate().cancel()
        stopSweep()
        visibility = if (isShowing) View.VISIBLE else View.GONE
        alpha = if (isShowing) 1f else 0f
        super.onDetachedFromWindow()
    }

    /** For the mock-ups: the light held at [p] of its sweep (0 off the left edge, 1 off the right). */
    fun previewAt(p: Float) {
        applyTheme()
        isShowing = true
        stopSweep()
        animate().cancel()
        visibility = View.VISIBLE
        alpha = 1f
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        val lw = (w * LIGHT_FRACTION)
        light.layoutParams = light.layoutParams.apply { width = lw.toInt() }
        light.translationX = -lw + (w + lw) * p
    }

    companion object {
        /** The bar's height: a browser's, thin enough to sit over the edge of Home Assistant's toolbar. */
        const val HEIGHT_DP = 3f
        /** The light's share of the width. */
        private const val LIGHT_FRACTION = 0.4f
        private const val SWEEP_MS = 1_400L
        private const val FADE_IN_MS = 150L
        private const val FADE_OUT_MS = 200L

        private fun transparent(c: Int) = c and 0x00FFFFFF
    }
}
