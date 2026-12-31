/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MediaControlCardView as Player
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun EntityState.mediaNumber(key: String): Double? =
    (attributes[key] as? Number)?.toDouble()?.takeIf { it.isFinite() }

/** HA's MediaProgressController. Only the clock ticks, never a playback write to the entity store. */
internal class MediaPosition(private val ctx: VitroCardContext, seek: (Int) -> Unit) : LinearLayout(ctx.context) {
    private val referenceColor = if (ctx.theme.dark) 0xFFCCCCCC.toInt() else ctx.theme.secondaryTextColor
    private val current = cssLine(ctx, 10.5f * (ctx.pageSize(PageSize.M) / 14f), referenceColor).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
    private val end = cssLine(ctx, 10.5f * (ctx.pageSize(PageSize.M) / 14f), referenceColor).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    private var duration = 0.0
    private val slider = MediaSlider(ctx, volume = false) {
        clock.seek(it)
        seek(it)
    }
    private val clock: MediaClock = MediaClock(ctx) { value ->
        show(current, mediaTime(value.toInt().coerceAtLeast(0)))
        slider.bind(duration.toInt(), value.roundToInt())
    }

    init {
        orientation = VERTICAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        clipChildren = false
        // ha-slider expands the 4 px track's touch target by 14 px on each side without
        // moving the reference times underneath it.
        addView(slider, LayoutParams(MATCH_PARENT, ctx.px(32f)).apply {
            leftMargin = -slider.paddingLeft
            rightMargin = -slider.paddingRight
            bottomMargin = -ctx.px(EXTRA_TOUCH_DP)
        })
        // webawesome's slider.styles.js: `#references { margin-block-start: 0.5em }` of the slider's 12 px, then
        // more-info-media_player.ts's `.position-time { margin-top: 8px }` on a `line-height: 1` text (#4006).
        val times = LinearLayout(context).apply { clipChildren = false }
        times.addView(current, LayoutParams(0, lineBoxPx(ctx, 10.5f * (ctx.pageSize(PageSize.M) / 14f), 1f), 1f))
        times.addView(end, LayoutParams(0, lineBoxPx(ctx, 10.5f * (ctx.pageSize(PageSize.M) / 14f), 1f), 1f))
        addView(times, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(14f) })
    }

    fun bind(s: EntityState, seconds: Double) {
        duration = seconds
        slider.isEnabled = Player.isActive(s) && s.supports(Player.SEEK)
        slider.alpha = if (slider.isEnabled) 1f else 0.5f
        if (!slider.isEnabled) slider.cancelEdit()
        show(end, mediaTime(seconds.toInt()))
        clock.bind(s, seconds)
    }

    private fun show(text: TextView, time: String) {
        if (text.text.toString() == time) return
        text.text = time
        lineBox(ctx, text, 10.5f * (ctx.pageSize(PageSize.M) / 14f), 1f, gecko = true)
    }

    fun stop() {
        clock.stop()
        slider.cancelEdit()
    }

    companion object {
        const val EXTRA_TOUCH_DP = 14f
    }
}

/** HA's `formatMediaTime`. */
internal fun mediaTime(seconds: Int): String {
    fun pad(v: Int) = v.toString().padStart(2, '0')
    val hours = if (seconds >= 3600) pad(seconds / 3600) + ":" else ""
    return hours + pad(seconds / 60 % 60) + ":" + pad(seconds % 60)
}

/** Where a player is, second by second while it plays. A seek shows at once, until the player says so or five seconds passed. */
internal class MediaClock(private val ctx: VitroCardContext, private val show: (Double) -> Unit) {
    private var state: EntityState? = null
    private var duration = 0.0
    private var pending: Int? = null
    private var since = 0L
    private val tick = Runnable { refresh() }

    fun seek(seconds: Int) {
        pending = seconds
        since = ctx.now()
        refresh()
    }

    fun bind(s: EntityState, seconds: Double) {
        state = s
        duration = seconds
        refresh()
    }

    private fun refresh() {
        val s = state ?: return
        val reported = s.mediaNumber("media_position")
        val playing = s.state == "playing" && reported != null
        val now = ctx.now()
        var value = reported ?: 0.0
        if (playing) {
            val updated = EntityStore.parseTimestamp(s.attributes["media_position_updated_at"])
            if (updated > 0) value = (value + (now / 1000.0 - updated)).coerceAtLeast(0.0)
        }
        pending?.let {
            val elapsed = now - since
            val target = (it + if (playing) elapsed / 1000.0 else 0.0).coerceAtMost(duration)
            if (reported == null || elapsed > 5000 || abs(value - target) <= 2) pending = null else value = target
        }
        show(value)
        ctx.main.removeCallbacks(tick)
        if (playing) ctx.main.postDelayed(tick, 1000)
    }

    fun stop() {
        ctx.main.removeCallbacks(tick)
        state = null
        pending = null
    }
}

/**
 * ha-slider (size s), with SeekBar's range and accessibility. Position commits seconds on release. Volume follows
 * VolumeSliderController: a tap moves one step, a horizontal drag follows the finger, a scroll leaves it alone.
 */
internal class MediaSlider(
    private val ctx: VitroCardContext,
    private val volume: Boolean,
    private val commit: (Int) -> Unit,
) : SeekBar(ctx.context) {
    private val step = if (volume) 2 else 1
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var missingLevel = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    private var bound = 0
    private var key = 0
    private var from = 0
    private var touching = false
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private val sendInput = Runnable { if (touching && isEnabled) send(progress) }

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
        contentDescription = HaText.ui(if (volume) "ui.card.media_player.volume" else "ui.card.media_player.track_position")
        thumb = null
        background = null
        // Web Awesome centers the thumb on the track endpoint. Reserve its overhang inside
        // this view so that even the disabled slider's alpha layer includes the whole circle.
        val radius = ctx.px(8f)
        setPadding(radius, 0, radius, 0)
        setOnSeekBarChangeListener(object : OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser && isEnabled && key == 0 && !touching) send(snapped(value.toFloat()))
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }

    fun bind(limit: Int, value: Int, missing: Boolean = false) {
        missingLevel = missing
        if (max != limit) max = limit
        keyProgressIncrement = step
        bound = value.coerceIn(0, max)
        if (!touching && key == 0) progress = bound
    }

    private fun send(value: Int) {
        missingLevel = false
        bound = value
        progress = value
        sheetGuarded("action") { commit(value) }
    }

    fun cancelEdit() {
        ctx.main.removeCallbacks(sendInput)
        key = 0
        touching = false
        dragging = false
        progress = bound
        isPressed = false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (key == 0) from = progress
        val previous = key
        key = keyCode
        val moved = super.onKeyDown(keyCode, event)
        if (!moved) key = previous
        return moved
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (key == 0 || keyCode != key) return super.onKeyUp(keyCode, event)
        key = 0
        if (event.isCanceled || !isEnabled) cancelEdit() else if (progress != from) send(progress)
        return true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(gainFocus, direction, previous)
        if (!gainFocus && key != 0) cancelEdit()
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (!isEnabled) return false
        return when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> stepBy(step)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> stepBy(-step)
            else -> super.performAccessibilityAction(action, arguments)
        }
    }

    private fun snapped(value: Float) = ((value / step).roundToInt() * step).coerceIn(0, max)

    private fun stepBy(delta: Int): Boolean {
        val value = snapped(progress.toFloat() + delta)
        if (value == progress) return false
        send(value)
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (volume && isEnabled && event.actionMasked == MotionEvent.ACTION_SCROLL) {
            val amount = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (amount != 0f) return stepBy(if (amount > 0) step else -step)
        }
        return super.onGenericMotionEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility") // Adjustable range. TalkBack steps it through performAccessibilityAction.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val track = width - paddingLeft - paddingRight
        if (!isEnabled || track <= 0) return false
        val value = snapped(((event.x - paddingLeft) / track).coerceIn(0f, 1f) * max)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                from = progress
                touching = true
                dragging = false
                isPressed = true
            }
            MotionEvent.ACTION_MOVE -> if (touching) {
                val dx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                if (!dragging && dy > 10 * ctx.dp && dy > dx * 2) {
                    cancelEdit()
                    return false
                }
                if (!dragging && dx > 8 * ctx.dp) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    progress = value
                    // Mouse input debounces on the way to change. HA's touch path sends only on release.
                    if (volume && event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
                        ctx.main.removeCallbacks(sendInput)
                        ctx.main.postDelayed(sendInput, 100)
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> cancelEdit()
            MotionEvent.ACTION_UP -> if (touching) {
                ctx.main.removeCallbacks(sendInput)
                val final = if (!volume || dragging) value else snapped(from.toFloat() + if (value > from) step else -step)
                touching = false
                dragging = false
                isPressed = false
                send(final)
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val cy = height * .5f
        val start = paddingLeft.toFloat()
        val end = (width - paddingRight).toFloat()
        if (end <= start) return
        val x = start + (end - start) * (progress.toFloat() / max.coerceAtLeast(1))
        val r = 2 * ctx.dp
        paint.color = disabledColor(ctx)
        canvas.drawRoundRect(start, cy - r, end, cy + r, r, r, paint)
        paint.color = ctx.theme.primaryColor
        canvas.drawRoundRect(start, cy - r, x, cy + r, r, r, paint)
        // Number(undefined) leaves Web Awesome's thumb at its static position, with the left
        // edge at the track start. A reported zero centers the thumb on that same start.
        val center = if (missingLevel && !dragging && key == 0) start + 8 * ctx.dp else x
        canvas.drawCircle(center, cy, 8 * ctx.dp, paint)
    }
}
