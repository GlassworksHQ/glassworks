/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.ui.AdjustableAccess
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import java.math.BigDecimal
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * `ha-slider` (Web Awesome's slider, `size="s"`): a rounded track in `--disabled-color` (4 px, or `--ha-slider-track-size`), the
 * indicator in `--primary-color` (or `--ha-slider-indicator-color`) from the start to the value, and a 16 px thumb in `--primary-color` centered on the value (the
 * view reaches 8 px past the track on both sides for it). Dragging moves it in steps; letting go sends the value
 * (`set_value`, as HA's `change` event does). Disabled (unavailable), it's drawn at half opacity and doesn't move.
 */
@SuppressLint("ViewConstructor")
internal class HaRowSlider(
    private val ctx: VitroCardContext,
    /** A finger that goes up or down across it scrolls the page, and moves and sends nothing. Otherwise a touch is the slider's at once. */
    private val scrolls: Boolean = false,
    /** Its steps count from 0 whatever its minimum, as Web Awesome's do (`clampAndRoundToStep`): 7, 10, 15 from 7 by 5. */
    private val stepsFromZero: Boolean = false,
    private val onCommit: (Double) -> Unit,
) : View(ctx.context), DragControl {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private var lo = 0.0
    private var hi = 100.0
    private var step = 1.0
    private var bound = 0.0
    /** The entity has no number (`Number("unavailable")`): the thumb has no place on the track, and stands inside its start. */
    private var noValue = false
    /** The value shown: HA's, or the one being dragged or keyed in. */
    var value = 0.0
        private set
    private var dragging = false
    private var disabled = false

    /** The number over the thumb while it's dragged, or has a keyboard's focus. */
    internal val tip = ThumbLabel(ctx, this)

    /** Something is over the page: a finger still down under it brings no number back. */
    private var covered = false

    private fun showTip() {
        if (!covered && isShown) tip.show(value, thumbX())
    }

    /** A new number, or a new place for it, while the label is up. */
    private fun renewTip() {
        if (tip.showing != null) showTip()
    }

    fun bind(s: EntityState?, label: String) {
        lo = EntityRowControls.numberAttr(s, "min") ?: 0.0
        hi = EntityRowControls.numberAttr(s, "max") ?: 100.0
        step = EntityRowControls.numberAttr(s, "step")?.takeIf { it > 0.0 } ?: 1.0
        disabled = s == null || s.state == "unavailable"
        val number = s?.state?.toDoubleOrNull()?.takeIf { it.isFinite() }
        noValue = number == null
        bound = number ?: lo
        contentDescription = label
        isEnabled = !disabled
        alpha = if (disabled) 0.5f else 1f
        if (disabled) stop()
        if (!dragging && !access.editing) {
            value = bound
            invalidate()
            renewTip()
        }
    }

    /** Shows [at] between [min] and [max]: what the slider's owner read, not an entity's own number. [said] is a value in words, for TalkBack. */
    fun show(min: Double, max: Double, step: Double, at: Double, label: String, said: (Double) -> String) {
        lo = min; hi = max(min, max); this.step = step; words = said
        contentDescription = label
        val next = at.coerceIn(lo, hi)
        // The value it was let go at stays until Home Assistant has another (lit sets `.value` only as it changes).
        val news = next != bound || value !in lo..hi
        bound = next
        if (news && !dragging && !access.editing) value = next
        invalidate()
        renewTip()
    }
    private var words: ((Double) -> String)? = null

    /** The edit in hand is over, and sends nothing. */
    fun stop() {
        tip.hide()
        stopKeys()
        if (finger < 0) return
        finger = -1
        if (dragging) parent?.requestDisallowInterceptTouchEvent(false)
        dragging = false
        value = bound
        invalidate()
    }
    fun stopKeys() { if (access.editing) access.cancel() }

    /** `colorize`: the track's colors from its left on every page, with nothing filled over them. */
    var gradient: IntArray? = null
        set(v) { field = v; shaderWidth = -1f; invalidate() }
    private var shader: android.graphics.Shader? = null
    private var shaderWidth = -1f

    // With [stepsFromZero]: the minimum, each multiple of the step between the two, the maximum. Keys and TalkBack count
    // in Int, so in a range of more steps than that each of theirs is [stride] of the slider's. A finger doesn't count.
    private val firstMultiple: Long get() = kotlin.math.floor(lo / step + 1e-6).toLong() + 1
    private val multiples: Long get() = max(0L, kotlin.math.ceil(hi / step - 1e-6).toLong() - firstMultiple)
    private val stride: Long get() = multiples / (Int.MAX_VALUE - 1) + 1

    private val steps: Int get() = if (hi <= lo) 0 else if (stepsFromZero) ((multiples + stride - 1) / stride + 1).toInt() else max(0, ((hi - lo) / step).roundToInt())
    private fun index(v: Double): Int = when {
        !stepsFromZero -> ((v - lo) / step).roundToInt().coerceIn(0, steps)
        v <= lo -> 0
        v >= hi -> steps
        // Nearest among the multiples; the two ends where rounding passes them.
        else -> kotlin.math.floor((kotlin.math.floor(v / step + 0.5).toLong() - firstMultiple).toDouble() / stride + 1).toLong().coerceIn(0, steps.toLong()).toInt()
    }
    /** Where a finger puts it: `Math.round(value / step) * step`, between the two ends. */
    private fun nearest(v: Double): Double = if (stepsFromZero) snap(kotlin.math.floor(v / step + 0.5) * step) else at(index(v))
    private fun at(i: Int): Double = when {
        !stepsFromZero -> snap(lo + i * step)
        i <= 0 -> lo
        i >= steps -> hi
        else -> snap((firstMultiple + (i - 1) * stride) * step)
    }

    /** The value at step [i], rounded as the slider's decimal steps would be (`0.1 + 0.2` is `0.3`). */
    private fun snap(v: Double): Double {
        // The step's decimals and the minimum's: `min: 0.5` with `step: 1` moves through 0.5, 1.5, 2.5.
        fun scale(d: Double) = BigDecimal(d.toString()).stripTrailingZeros().scale().coerceAtLeast(0)
        val decimals = if (stepsFromZero) scale(step) else maxOf(scale(step), scale(lo))
        return BigDecimal(v).setScale(decimals, java.math.RoundingMode.HALF_UP).toDouble().coerceIn(min(lo, hi), max(lo, hi))
    }

    private val fraction: Float get() = if (hi > lo) ((value - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f) else 0f

    private var thumb = 0
    private var indicator = 0

    // ha-slider sets three independent colors. Keep CSS resolution out of drag frames.
    private fun updateColors() {
        val primary = ctx.colorOverride("primary-color") ?: ctx.theme.primaryColor
        thumb = ctx.componentInk("ha-slider-thumb-color") ?: primary
        indicator = ctx.componentInk("ha-slider-indicator-color") ?: primary
        trackPaint.color = ctx.componentInk("ha-slider-track-color")
            ?: ctx.colorOverride("disabled-color") ?: ctx.theme.color("disabled-color")
    }

    init {
        SliderAccess.install(this)
        updateColors()
        ctx.onColors(this) {
            updateColors()
            invalidate()
        }
    }

    private val trackCss = ctx.cssVarSize("ha-slider-track-size") ?: 4f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = 8f * ctx.dp
        val left = inset
        val right = width - inset
        val track = trackCss * ctx.dp
        val cy = height / 2f
        val radius = track / 2f
        fillPaint.color = indicator
        rect.set(left, cy - track / 2f, right, cy + track / 2f)
        val colors = gradient
        if (colors != null && shaderWidth != right - left) {
            shaderWidth = right - left
            shader = android.graphics.LinearGradient(left, 0f, right, 0f, colors, null, android.graphics.Shader.TileMode.CLAMP)
        }
        trackPaint.shader = if (colors == null) null else shader
        canvas.drawRoundRect(rect, radius, radius, trackPaint)
        // Web Awesome's indicator runs from the inline start: from the right in a right-to-left page.
        val rtl = pageRtl(this)
        val x = thumbX()
        if (rtl) rect.set(x, cy - track / 2f, right, cy + track / 2f) else rect.set(left, cy - track / 2f, x, cy + track / 2f)
        if (colors == null) canvas.drawRoundRect(rect, radius, radius, fillPaint)
        fillPaint.color = thumb
        canvas.drawCircle(x, cy, 8f * ctx.dp, fillPaint)
    }

    /** The thumb's middle, px from the view's left. */
    private fun thumbX(): Float {
        val inset = 8f * ctx.dp
        val along = if (noValue && value == bound && !dragging) inset else (width - 2 * inset) * fraction
        return if (pageRtl(this)) width - inset - along else inset + along
    }

    private fun dragTo(x: Float) {
        val inset = 8f * ctx.dp
        val along = if (pageRtl(this)) width - x else x
        val f = ((along - inset) / max(1f, width - 2 * inset)).coerceIn(0f, 1f)
        value = nearest(lo + f * (hi - lo))
        invalidate()
        if (dragging) showTip()
    }

    /** The finger that moves it, or may, by its pointer id; -1 with none. */
    private var finger = -1
    private var downX = 0f
    private var downY = 0f

    private fun take() {
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun letGo(x: Float) {
        dragTo(x)
        tip.hide()
        dragging = false
        finger = -1
        parent?.requestDisallowInterceptTouchEvent(false)
        if (value != bound || noValue) onCommit(value)
        VitroAccess.valueChanged(this)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (disabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finger = event.getPointerId(0)
                downX = event.x; downY = event.y
                if (!scrolls) { take(); dragTo(event.x) }
            }
            MotionEvent.ACTION_MOVE -> {
                val i = event.findPointerIndex(finger)
                if (i < 0) return true
                val across = kotlin.math.abs(event.getX(i) - downX)
                val along = kotlin.math.abs(event.getY(i) - downY)
                if (!dragging && along > SCROLL * ctx.dp && along >= across) finger = -1
                else if (!dragging && across > SLIDE * ctx.dp && across > along) take()
                if (dragging) dragTo(event.getX(i))
            }
            // Lifted, or lifted before another one. Not moved, it's a tap: the slider goes there.
            MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == finger) letGo(event.getX(event.actionIndex))
            MotionEvent.ACTION_UP -> if (event.getPointerId(0) == finger) letGo(event.x)
            MotionEvent.ACTION_CANCEL -> stop()
        }
        return true
    }

    /** TalkBack and keys move it by the entity's steps; TalkBack reads the value as HA formats a number. */
    private val access = AdjustableAccess(
        min = { 0 }, max = { steps }, step = { 1 },
        value = { index(value) },
        preview = { i -> value = at(i); invalidate(); renewTip(); VitroAccess.valueChanged(this) },
        commit = { i -> if (at(i) != bound || noValue) onCommit(at(i)) },
        restore = { value = bound; invalidate(); renewTip() },
        valueText = { i -> words?.invoke(at(i)) ?: HaFormat.formatNumber(at(i)) },
        // Drawn from the right in a right-to-left page, so its arrow keys swap too, as Web Awesome's do there.
        mirrored = { pageRtl(this) },
    )

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (!disabled) access.onInitialize(info)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean =
        (if (disabled) null else access.perform(action, arguments)) ?: super.performAccessibilityAction(action, arguments)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        (!disabled && access.keyDown(keyCode)) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        (!disabled && access.keyUp(event)) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
        // A finger's touch takes no focus here; a keyboard's shows the number, as `:focus` does in HA.
        if (gainFocus && !isInTouchMode && !disabled) showTip() else if (!gainFocus) tip.hide()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        renewTip()
    }

    /** A dialog, or another app, came over the page. */
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        covered = !hasWindowFocus
        if (covered) tip.hide()
    }

    /** Its view was hidden and kept, for another one: no detach and no cancelled touch says so. */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isShown) tip.remove()
    }

    /** The screen went off, or the page is no longer shown. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) tip.remove()
    }

    override fun onDetachedFromWindow() {
        tip.remove()
        super.onDetachedFromWindow()
    }

    private companion object {
        /** How far a finger goes before it slides or scrolls, CSS px. */
        const val SLIDE = 4f
        const val SCROLL = 8f
    }
}
