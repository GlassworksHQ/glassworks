/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Inter
import kotlin.math.ceil

/**
 * A value a slider shows over the page while it's moved ([SliderBubble], [ThumbLabel]). It's drawn over the whole layer
 * the slider is in (the dashboard with its header, or the [MoreInfoSheet]), so neither the slider nor its card cuts it,
 * and what opens over that layer covers it too. It lives as a lightweight child [View] in the host's [ViewGroupOverlay]
 * so moving or redrawing it only updates its own RenderNode without invalidating the full-screen host or asking for a
 * layout pass. While it's there it stands where the slider is, also when the page scrolls under it: looked up before
 * each frame, and only then.
 */
internal abstract class SliderTip(protected val ctx: VitroCardContext, protected val slider: View, size: PageSize, private val fadeMs: Long) {
    protected val dp = ctx.dp
    protected val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ctx.theme.primaryTextColor
        val sizeCss = ctx.pageCssPx(size)
        textSize = sizeCss * dp
        typeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, sizeCss)
    }
    protected val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val at = RectF()
    protected var label = ""
        private set

    /** How far it's in: 0 gone, 1 there. */
    protected var shown = 0f
        private set
    private val view = TipView()
    private var host: ViewGroup? = null
    private var animator: ValueAnimator? = null
    private val fadeOut = Runnable { fade(0f) }
    private val from = IntArray(2)
    private val to = IntArray(2)
    private var drawnLabel: String? = null
    private var drawnExtra = 0

    /** Where the slider was in the window when it was last placed. */
    private val placed = IntArray(2)
    private val follow = ViewTreeObserver.OnPreDrawListener {
        host?.let { h ->
            slider.getLocationInWindow(from)
            if (!from.contentEquals(placed)) placeIn(h)
        }
        true
    }

    /** What it says while it's up, else null. */
    var showing: String? = null
        private set

    /** Whether any of it is drawn, fading out included. */
    val visible: Boolean get() = shown > 0f

    /** Its box in the layer's px, for the last time it was shown. */
    val box: RectF get() = RectF(at)

    /** Puts [at] in [host], for a slider whose left and top are [x] and [y] there, and answers what it draws on, px past the box. */
    protected abstract fun place(host: ViewGroup, x: Int, y: Int): Float

    protected abstract fun draw(canvas: Canvas)

    /** Extra draw-state version for subclasses whose rendering can change without [label] or size changing. */
    protected open fun drawVersion(): Int = 0

    protected fun reveal(value: String) {
        slider.removeCallbacks(fadeOut)
        val host = host ?: attach() ?: return
        label = value
        placeIn(host)
        if (showing == null) fade(1f)
        showing = value
    }

    private fun placeIn(host: ViewGroup) {
        slider.getLocationInWindow(from)
        from.copyInto(placed)
        host.getLocationInWindow(to)
        val past = place(host, from[0] - to[0], from[1] - to[1])
        val w = ceil(at.width() + 2f * past + 3f).toInt().coerceAtLeast(1)
        val h = ceil(at.height() + 2f * past + 3f).toInt().coerceAtLeast(1)
        val extra = drawVersion()
        val sizeChanged = w != view.width || h != view.height
        if (sizeChanged) view.layout(0, 0, w, h)
        view.translationX = at.left - past - 1f
        view.translationY = at.top - past - 1f
        if (sizeChanged || label != drawnLabel || extra != drawnExtra) {
            drawnLabel = label
            drawnExtra = extra
            view.invalidate()
        }
    }

    /** Takes it away: at once, or after [delayMs]. One already on its way out goes at once, or as it was going to. */
    fun hide(delayMs: Long = 0) {
        if (showing == null && (delayMs > 0 || !visible)) return
        slider.removeCallbacks(fadeOut)
        showing = null
        if (delayMs > 0) slider.postDelayed(fadeOut, delayMs) else fade(0f)
    }

    /** The slider left the screen, or its window did: it goes with it. */
    fun remove() {
        slider.removeCallbacks(fadeOut)
        animator?.cancel()
        animator = null
        showing = null
        shown = 0f
        detach()
    }

    private fun detach() {
        val h = host ?: return
        host = null
        h.overlay.remove(view)
        slider.viewTreeObserver.removeOnPreDrawListener(follow)
        view.layout(0, 0, 0, 0)
        drawnLabel = null
    }

    private fun attach(): ViewGroup? {
        var v: View = slider
        while (v !is MoreInfoSheet && v.parent !is VitroView) v = v.parent as? View ?: break
        return (v as? ViewGroup)?.also {
            host = it
            it.overlay.add(view)
            slider.viewTreeObserver.addOnPreDrawListener(follow)
        }
    }

    private fun fade(to: Float) {
        animator?.cancel()
        val from = shown
        animator = HaMotion.run(slider, fadeMs) { t ->
            shown = HaMotion.lerp(from, to, t)
            view.invalidate()
            if (t >= 1f && to == 0f) detach()
        }
    }

    private inner class TipView : View(ctx.context) {
        override fun onDraw(canvas: Canvas) {
            if (shown <= 0f) return
            canvas.save()
            canvas.translate(-translationX, -translationY)
            this@SliderTip.draw(canvas)
            canvas.restore()
        }
    }

    protected companion object {
        /** Whether a paint's shadow layer draws here: a hardware canvas draws none under a shape before Android 9. */
        fun shapeShadows(canvas: Canvas) = Platform.hasHardwareShapeShadows || !canvas.isHardwareAccelerated
    }
}

/** Caches formatted integer+unit strings (`%`, `K`) across repeated slider drag frames. */
internal class IntUnitText(private val unit: String) {
    private var lastValue = Int.MIN_VALUE
    private var lastLocale: FrontendLocale? = null
    private var lastText = ""

    fun of(value: Int): String {
        val loc = HaLocale.current
        if (value == lastValue && loc == lastLocale) return lastText
        return HaFormat.formatNumberWithUnit(value, unit).also { lastValue = value; lastLocale = loc; lastText = it }
    }
}
