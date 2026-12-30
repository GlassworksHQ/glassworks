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
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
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
    private val rtl get() = sidebar.isRtl
    private var shadow: SidebarShadow? = null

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
        val clock = ValueAnimator.ofFloat(0f, 1f)
        animator = clock
        clock.duration = 250L + delay
        clock.interpolator = LinearInterpolator()
        clock.addUpdateListener {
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
            // The rail's edge is past the edge inset it also reserves (#2208, #5560).
            val edge = rail + sidebar.edgeSafe + offset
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

/**
 * Opens the modal drawer on an inward horizontal swipe from the leading screen edge (left in LTR, right in RTL),
 * respecting any camera cutout on that edge (#5560). Never interferes with taps, vertical scrolls, or non-edge drags.
 */
internal class SidebarEdgeSwipe(private val owner: VitroView, private val sidebar: DashboardSidebar) {
    private var tracking = false
    private var trackingRtl = false
    private var startX = 0f
    private var startY = 0f
    private var lastMove = 0L
    private var inward = 0f
    private var vertical = 0f

    fun onTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = false
                if (sidebar.open || sidebar.inset > 0 || sidebar.motion.running) return false
                if (owner.hideHeader && owner.header.hideSidebar) return false
                if (owner.sheetOpen || owner.header.menu.open) return false
                val w = owner.width
                if (w <= 0) return false
                val rtl = sidebar.isRtl
                val edgeZone = sidebar.edgeSafe + EDGE_SLOP_DP * owner.dp
                val atEdge = if (rtl) event.x >= w - edgeZone else event.x <= edgeZone
                if (!atEdge) return false
                tracking = true
                trackingRtl = rtl
                startX = event.x
                startY = event.y
                lastMove = event.downTime
                inward = 0f
                vertical = 0f
                return false
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                tracking = false
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false
                lastMove = event.eventTime
                val dy = kotlin.math.abs(event.y - startY)
                if (dy > vertical) vertical = dy
                inward = if (trackingRtl) startX - event.x else event.x - startX
                return false
            }
            MotionEvent.ACTION_UP -> {
                if (!tracking) return false
                tracking = false
                val duration = lastMove - event.downTime
                val quick = duration > 0 && event.eventTime - lastMove < 100 && inward / duration > 0.35f * owner.dp
                if (inward > vertical + 32f * owner.dp && (quick || inward > OPEN_DISTANCE_DP * owner.dp)) {
                    sidebar.toggle()
                    return true
                }
                return false
            }
            else -> return false
        }
    }

    private companion object {
        const val EDGE_SLOP_DP = 24f
        const val OPEN_DISTANCE_DP = 64f
    }
}

/** Places a page view's docked-sidebar margin on the sidebar's physical edge (right in RTL, left in LTR). */
internal fun View.applySidebarInset(owner: VitroView): Boolean {
    val lp = layoutParams as? FrameLayout.LayoutParams ?: return false
    return lp.applySidebarInset(owner)
}

/** Sets [leftMargin] or [rightMargin] to [owner]'s docked sidebar inset, clearing any relative margin. */
internal fun FrameLayout.LayoutParams.applySidebarInset(owner: VitroView): Boolean {
    val inset = owner.sidebar.inset
    val rtl = owner.sidebar.isRtl
    val left = if (rtl) 0 else inset
    val right = if (rtl) inset else 0
    if (leftMargin == left && rightMargin == right && !isMarginRelative) return false
    setMargins(left, topMargin, right, bottomMargin)
    return true
}

/** Horizontal safe-area padding for a panel beside a docked sidebar: 0 on the docked edge, [safe] on the free edge. */
internal fun View.sidebarSafeSides(safe: SafeArea): Pair<Int, Int> {
    val lp = layoutParams as? FrameLayout.LayoutParams
    val left = if ((lp?.leftMargin ?: 0) == 0) safe.left else 0
    val right = if ((lp?.rightMargin ?: 0) == 0) safe.right else 0
    return left to right
}
