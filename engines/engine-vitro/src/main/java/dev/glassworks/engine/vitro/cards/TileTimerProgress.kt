/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ProgressBar
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayers
import dev.glassworks.engine.vitro.ui.OnScreenWatch
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.roundToInt

internal fun TileCardView.buildTimerProgress() = TileTimerProgress(cardContext).also { bar ->
    bar.pause(paused)
    featurePausers += bar::pause
    featureBinders += { state -> bar.bind(state?.takeIf { it.domain == "timer" }, featureColor(state)) }
}

/** hui-timer-progress-card-feature. The rounding is only for TalkBack. The bar uses fractional seconds. */
internal class TileTimerProgress(private val ctx: VitroCardContext) : FrameLayout(ctx.context) {
    private val fill = View(context)
    private val clip = RoundClip(this)
    private val screen = OnScreenWatch(this) { refresh() }
    private val tick = PausableTimer(ctx.main) { refresh() }
    private var state: EntityState? = null
    private var total = 0.0
    private var track = 0
    private var paused = false
    private var windowShown = false
    private var ratio = 0.0
    internal val ticking get() = tick.isPosted

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        addView(fill, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun bind(timer: EntityState?, color: Int) {
        state = timer
        visibility = if (timer == null) GONE else VISIBLE
        contentDescription = (timer?.attributes?.get("friendly_name") as? String)?.ifEmpty { null } ?: timer?.entityId
        total = (timer?.attributes?.get("duration") as? String)?.let(HaStateDisplay::durationToSeconds) ?: 0.0
        track = CardSurface.withAlpha(color, Color.alpha(color) * .2f / 255f)
        fill.setBackgroundColor(color)
        refresh()
        invalidate()
    }

    private fun refresh() {
        tick.cancel()
        fill.animate().cancel()
        val timer = state ?: return
        val left = HaStateDisplay.timerRemaining(timer, ctx.now()) ?: 0.0
        fun fraction(seconds: Double): Double =
            if (timer.state == "idle" || !total.isFinite() || total == 0.0 || !seconds.isFinite()) 0.0
            else (seconds / total).coerceIn(0.0, 1.0)
        val previous = ratio
        ratio = fraction(left)
        fill.scaleX = ratio.toFloat()
        if (timer.state != "active" || paused || !windowShown || !isAttachedToWindow || !isShown || !screen.onScreen) return
        tick.schedule(1000)
        // HA aims one second ahead only while shrinking. On small panels keep just the one-second clock.
        if (ratio <= previous && ratio > 0 && isHardwareAccelerated && !HaMotion.settling && !Attention.away() &&
            CardLayers.forDevice(context) == CardLayers.ALL && AnimatorScale.animating(context)) {
            fill.animate().scaleX(fraction(left - 1).toFloat()).setInterpolator(LinearInterpolator()).setDuration(1000).start()
        }
    }

    fun pause(value: Boolean) {
        paused = value
        refresh()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        windowShown = windowVisibility == VISIBLE
        screen.attach()
        screen.follow()
        refresh()
    }

    override fun onDetachedFromWindow() {
        windowShown = false
        tick.cancel()
        fill.animate().cancel()
        screen.detach()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isAttachedToWindow) return
        screen.follow()
        refresh()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowShown = visibility == VISIBLE
        refresh()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed && isAttachedToWindow) screen.follow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fill.pivotX = if (pageRtl(this)) w.toFloat() else 0f
    }

    override fun dispatchDraw(canvas: Canvas) {
        clip.clip(canvas, ctx.featureCorners(), ctx.dp)
        canvas.drawColor(track)
        super.dispatchDraw(canvas)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = ProgressBar::class.java.name
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0f, 100f, (ratio * 100).roundToInt().toFloat(),
        )
    }
}
