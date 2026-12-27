/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.DialogShadow
import dev.glassworks.engine.vitro.cards.shadowCoverage
import dev.glassworks.engine.vitro.panels.nativePanel
import kotlin.math.ceil
import kotlin.math.roundToInt

/** HA 20261125.1 ha-drawer.ts:303–338 and ha-sidebar.ts:723–735, 831–845. */
internal class SidebarMotion(private val owner: VitroView, private val sidebar: DashboardSidebar) {
    var animator: ValueAnimator? = null
        private set
    val running get() = animator != null
    private var modal: Boolean? = null
    private var target = false
    private var progress = 0f
    private var opacity = 0f
    private var labels: List<View> = emptyList()
    private val clip = Rect()
    private var visibleWidth = 0
    private val rtl get() = owner.layoutDirection == View.LAYOUT_DIRECTION_RTL
    private var shadow: SidebarShadow? = null
    /** Wall clock for detecting a slow first frame before the slide begins; injectable in unit tests. */
    internal var uptimeMs: () -> Long = SystemClock::uptimeMillis

    fun bind(labels: List<View>, dark: Boolean) {
        this.labels = labels
        if (modal == true && shadow?.dark != dark) shadow = SidebarShadow(dark, owner.dp)
    }

    fun reset() {
        val old = animator
        animator = null
        old?.cancel()
        clearDock()
        modal = null
    }

    fun target(drawer: Boolean, show: Boolean, hidden: Boolean) {
        if (modal == drawer && target == show && (!hidden || !running)) return
        val animate = modal == drawer && !hidden && owner.isLaidOut && owner.isShown && AnimatorScale.animating(owner.context)
        val old = animator
        animator = null
        old?.cancel()
        modal = drawer
        target = show
        val to = if (show) 1f else 0f
        if (!animate) {
            if (old != null) clearDock()
            progress = to
            opacity = to
            return
        }

        // A second tap or Back starts from the frame on screen, including any label delay.
        val from = progress
        val labelFrom = opacity
        val delay = if (!drawer && show) 80L else 0L
        val ease = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
        val slide = if (drawer && !show) PathInterpolator(0.75f, 0f, 0.75f, 0.9f) else ease
        startClock(drawer, show, from, to, labelFrom, delay, ease, slide, allowRestart = true)
    }

    private fun startClock(
        drawer: Boolean,
        show: Boolean,
        from: Float,
        to: Float,
        labelFrom: Float,
        delay: Long,
        ease: PathInterpolator,
        slide: PathInterpolator,
        allowRestart: Boolean,
    ) {
        val clock = ValueAnimator.ofFloat(0f, 1f)
        val startedWallMs = uptimeMs()
        var firstTick = allowRestart
        animator = clock
        clock.duration = 250L + delay
        clock.interpolator = LinearInterpolator()
        clock.addUpdateListener {
            if (animator !== it) return@addUpdateListener
            if (firstTick && it.currentPlayTime > 0L) {
                firstTick = false
                // If frame-0 layout/draw stalled before the first choreographer tick (after start()'s synchronous t=0
                // update), re-anchor the slide once so it plays smoothly instead of jumping past its duration (#4784).
                if (it.currentPlayTime > FIRST_FRAME_STALL_MS && uptimeMs() - startedWallMs > FIRST_FRAME_STALL_MS) {
                    if (it.animatedFraction < 1f) {
                        it.currentPlayTime = 0L
                        return@addUpdateListener
                    }
                    // Elapsed exceeded the whole duration: replace with a fresh clock so this end doesn't settle early.
                    animator = null
                    it.cancel()
                    startClock(drawer, show, from, to, labelFrom, delay, ease, slide, allowRestart = false)
                    return@addUpdateListener
                }
            }
            val ms = it.animatedFraction * it.duration
            progress = from + (to - from) * slide.getInterpolation((ms / 250f).coerceAtMost(1f))
            opacity = labelFrom + (to - labelFrom) * ease.getInterpolation(((ms - delay) / 250f).coerceIn(0f, 1f))
            applyFrame()
        }
        clock.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animator !== animation) return
                animator = null
                if (!drawer) clearDock()
                if (!drawer || !show) sidebar.motionSettled()
            }
        })
        clock.start()
    }

    private fun shiftPage(offset: Float) {
        for (i in owner.insetViews.indices) owner.insetViews[i].translationX = offset
        owner.nativePanel?.translationX = offset
    }

    private fun clearDock() {
        sidebar.clipBounds = null
        sidebar.panelView?.clipBounds = null
        shiftPage(0f)
        clip.setEmpty()
    }

    fun outsideDock(x: Float): Boolean {
        if (modal != false || !running) return false
        return if (rtl) x < sidebar.width - visibleWidth else x >= visibleWidth
    }

    fun applyFrame() {
        val panel = sidebar.panelView ?: return
        if (modal == true) {
            // Web Awesome 3.14.0-ha.2 drawer.styles.js:171–238, show-drawer-from-start/end.
            panel.translationX = (if (rtl) 1f else -1f) * panel.width * (1f - progress)
            panel.alpha = progress
            sidebar.background.alpha = (255 * progress).roundToInt()
            sidebar.invalidate()
        } else if (running) {
            // Lay out the page beside the rail once. Reveal the expanded rows and slide the
            // page together until the final inset can be committed in a single layout.
            val rail = owner.px(56f)
            val offset = ((owner.px(256f) - rail) * progress).roundToInt()
            // The rail's edge is past the left inset it also reserves (#2208).
            val edge = rail + sidebar.safe.left + offset
            visibleWidth = edge
            shiftPage(if (rtl) -offset.toFloat() else offset.toFloat())
            clip.set(if (rtl) sidebar.width - edge else 0, 0, if (rtl) sidebar.width else edge, sidebar.height)
            sidebar.clipBounds = clip
            val inner = edge - owner.px(1f).coerceAtLeast(1)
            clip.set(if (rtl) panel.width - inner else 0, 0, if (rtl) panel.width else inner, panel.height)
            panel.clipBounds = clip
            for (i in labels.indices) labels[i].alpha = opacity
        }
    }

    fun drawShadow(canvas: Canvas) {
        if (modal == true) shadow?.draw(canvas, sidebar.panelView ?: return, rtl)
    }

    private companion object {
        /** Frame-0 delay past ~3 vsyncs counts as a stall and restarts the slide clock once. */
        const val FIRST_FRAME_STALL_MS = 48L
    }
}

/** The exposed vertical edge of --wa-shadow-l. Stretch a cached row down the full-height drawer. */
private class SidebarShadow(val dark: Boolean, dp: Float) {
    private val paint = Paint()
    private val bounds = Rect()
    private val strip: Bitmap

    init {
        val layers = DialogShadow.largeLayers(dark)
        val width = ceil(layers.maxOf { 2 * it.blur + it.spread } * dp).toInt()
        val opacity = DoubleArray(width)
        for (layer in layers) {
            val coverage = shadowCoverage(width, width - layer.spread * dp, layer.blur * dp / 2)
            for (i in opacity.indices) opacity[i] += (1 - opacity[i]) * layer.alpha * coverage[width - 1 - i]
        }
        strip = Bitmap.createBitmap(IntArray(width) { (opacity[it] * 255).roundToInt() shl 24 }, width, 1, Bitmap.Config.ARGB_8888)
    }

    fun draw(canvas: Canvas, panel: View, rtl: Boolean) {
        if (panel.alpha <= 0f) return
        paint.alpha = (panel.alpha * 255).roundToInt()
        bounds.set(0, 0, strip.width, panel.height)
        canvas.save()
        canvas.translate(if (rtl) panel.x else panel.x + panel.width, 0f)
        if (rtl) canvas.scale(-1f, 1f)
        canvas.drawBitmap(strip, null, bounds, paint)
        canvas.restore()
    }
}
