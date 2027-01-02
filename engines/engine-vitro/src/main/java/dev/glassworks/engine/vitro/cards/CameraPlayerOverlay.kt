/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.camera.CameraZoom
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import kotlin.math.roundToInt

/** ha-camera-player.ts: the controls stay put while the poster and live stream move together. */
internal class CameraPlayerOverlay(
    private val ctx: VitroCardContext,
    private val badge: CameraStreamBadge,
    private val poster: View,
    private val stream: View,
    /** The exact place of the side its buttons are at, from the px it's drawn at ([MoreInfoHost.dialogEndFraction]). */
    private val endFraction: () -> Float,
    /** The mute button was pressed. */
    private val onMuted: (Boolean) -> Unit,
    private val expand: (Boolean) -> Unit,
) : FrameLayout(ctx.context) {
    private var hasPlayer: Boolean = HaRelease.has(HaChange.CAMERA_STREAM_STATE, ctx.haConfig())
    private val zoom = CameraZoom()
    private val inset = ctx.px(8f)
    private val border = ctx.px(1f).coerceAtLeast(1)

    /** `--ha-icon-button-size` and the `.control`'s border around it. */
    private val buttonSize = ctx.px(40f) + 2 * border
    private var pictureWidth = 0f
    private var pictureHeight = 0f
    private var full = false
    private var shown = true
    private var moving: android.animation.ValueAnimator? = null
    private val fullscreen = control { setFullscreen(!full) }
    private val sound = control { mute(!muted) }.apply { visibility = GONE }
    private var muted = false
    private val reset = control { resetZoom() }.apply {
        setIcon("mdi:magnify-minus-outline", Color.WHITE)
    }
    private val map = Minimap(ctx, zoom, endFraction)
    private val group = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(map, LinearLayout.LayoutParams(0, 0).apply { marginEnd = inset })
        addView(reset, LinearLayout.LayoutParams(buttonSize, buttonSize))
        visibility = GONE
    }
    private val hint = cssText(ctx, ctx.pageSize(PageSize.S), Color.WHITE, dev.glassworks.ui.Inter.MEDIUM).apply {
        setPadding(ctx.px(12f) + border, 0, ctx.px(12f) + border, 0)
        gravity = Gravity.CENTER
        background = controlBackground(999f, border, 0x26ffffff)
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val hideHint = Runnable { hint.visibility = GONE; alignRow() }
    private val touch = CameraPictureGesture(ctx.dp, zoom, badge::toggle, canZoom = { hasPlayer }) { held -> refresh(moves = !held) }

    init {
        VitroAccess.notAControl(this)
        addView(fullscreen, LayoutParams(buttonSize, buttonSize, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = inset
            bottomMargin = inset
        })
        addView(sound, LayoutParams(buttonSize, buttonSize, Gravity.BOTTOM or Gravity.START).apply {
            marginStart = inset
            bottomMargin = inset
        })
        updateSound()
        addView(group, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            marginEnd = inset
            topMargin = inset
        })
        addView(hint, LayoutParams(LayoutParams.WRAP_CONTENT, ctx.px(28f) + 2 * border, Gravity.TOP or Gravity.END).apply {
            marginEnd = inset
            topMargin = inset
        })
        updateButton()
        badge.onControls = { visible ->
            shown = visible
            fadeControl(fullscreen, visible, now = badge.captureHold)
            if (hasPlayer) fadeControl(group, visible, now = badge.captureHold)
            updateSound()
        }
        badge.holdControls = { hasFocus() || fullscreen.isHovered || (hasPlayer && reset.isHovered) || sound.isHovered }
        applyRelease()
    }

    /** Re-evaluates [HaChange.CAMERA_STREAM_STATE] when Home Assistant's config arrives or changes while open. */
    fun onReleaseChanged(config: JSONObject = ctx.haConfig()) {
        val now = HaRelease.has(HaChange.CAMERA_STREAM_STATE, config)
        updateSound()
        updateButton()
        if (now == hasPlayer) return
        hasPlayer = now
        applyRelease()
    }

    private fun applyRelease() {
        if (hasPlayer) {
            reset.contentDescription = HaText.ui("ui.components.camera-player.reset_zoom")
            hint.text = HaText.ui("ui.components.camera-player.zoom_hint", "modifier" to "Ctrl")
        } else {
            removeCallbacks(hideHint)
            hint.visibility = GONE
            zoom.zoomAt(1f, 0f, 0f)
            refresh(moves = false)
        }
        readInOrder()
    }

    /** As they are on HA's page: the badge after the picture, then the buttons, the mute button next to the fullscreen one. */
    private fun readInOrder() {
        for (v in arrayOf(badge, sound, fullscreen)) if (v.id == View.NO_ID) v.id = View.generateViewId()
        val after = if (hasPlayer) badge.id else View.NO_ID
        for (v in arrayOf(reset, sound, fullscreen)) v.accessibilityTraversalAfter = after
        sound.accessibilityTraversalBefore = fullscreen.id
    }

    private fun control(action: () -> Unit) = MdiIconView(context).apply {
        glyphPx = ctx.px(22f).toFloat()
        background = controlBackground(999f, border, 0x26ffffff)
        isFocusable = true
        setOnGuardedClick { action() }
        onFocusChangeListener = OnFocusChangeListener { _, focused -> if (focused) badge.reveal() }
    }

    /** Whether the stream has sound: there's a button for it then. */
    fun hasSound(has: Boolean) {
        sound.visibility = if (has || badge.captureShows) VISIBLE else GONE
    }

    private fun mute(on: Boolean) {
        muted = on
        updateSound()
        badge.reveal()
        onMuted(on)
    }

    /** `pinned` while it's muted, so it's clear there is sound. */
    private fun updateSound() {
        sound.setIcon(if (muted) "mdi:volume-off" else "mdi:volume-high", Color.WHITE)
        sound.contentDescription = if (muted) {
            HaText.ui("ui.components.camera-player.unmute").ifEmpty { HaText.ui("ui.card.media_player.media_volume_unmute") }
        } else {
            HaText.ui("ui.components.camera-player.mute").ifEmpty { HaText.ui("ui.card.media_player.media_volume_mute") }
        }
        fadeControl(sound, shown || muted, now = badge.captureHold)
    }

    private fun updateButton() {
        fullscreen.setIcon(if (full) "mdi:fullscreen-exit" else "mdi:fullscreen", Color.WHITE)
        fullscreen.contentDescription = if (full) {
            HaText.ui("ui.components.camera-player.exit_fullscreen").ifEmpty { HaText.ui("ui.components.yaml-editor.exit_fullscreen") }
        } else {
            HaText.ui("ui.components.camera-player.fullscreen").ifEmpty { HaText.ui("ui.components.yaml-editor.enter_fullscreen") }
        }
    }

    fun setFullscreen(enabled: Boolean) {
        if (full == enabled) return
        full = enabled
        updateButton()
        resetZoom()
        expand(full)
    }

    fun picture(w: Int, h: Int) {
        pictureWidth = w.toFloat()
        pictureHeight = h.toFloat()
        refit()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = refit()

    private fun refit() {
        if (width == 0 || height == 0) return
        // Gecko rounds an icon's own exact place, a half up: one in the middle of an odd px goes down, and to the right
        // unless the dialog's side is a little short of the px it's drawn at.
        for (v in arrayOf(fullscreen, reset)) v.setPadding(if (endFraction() < 0) 0 else 1, 1, 0, 0)
        // The other side of a dialog in the middle is as far off the other way.
        sound.setPadding(if (endFraction() > 0) 0 else 1, 1, 0, 0)
        zoom.fit(width.toFloat(), height.toFloat(), pictureWidth, pictureHeight)
        refresh()
    }

    private fun resetZoom() {
        zoom.zoomAt(1f, 0f, 0f)
        badge.reveal()
        refresh(moves = true)
    }

    /** `.row` (`align-items: center`): the badge is in the middle of what's across from it, which is taller. */
    private fun alignRow() {
        val across = when {
            group.visibility == VISIBLE -> maxOf(buttonSize, map.layoutParams.height)
            hint.visibility == VISIBLE -> hint.layoutParams.height
            else -> 0
        }
        badge.moveDown((across - badge.height).coerceAtLeast(0) / 2)
    }

    /** What two taps in the middle of the picture do, on a stream with sound, for the parity harness (`more_info_camera_zoom`, #2424). */
    internal fun zoomMiddle() {
        if (!hasPlayer) return
        zoom.zoomAt(2f, width / 2f, height / 2f)
        refresh()
        hasSound(true)
    }

    /** `ha-camera-stream`'s `transition: transform`: the picture [moves] to its new place, but follows a finger. */
    private fun refresh(moves: Boolean = false) {
        moving?.cancel()
        val from = floatArrayOf(stream.scaleX, stream.translationX, stream.translationY)
        val to = floatArrayOf(zoom.scale, zoom.x, zoom.y)
        fun place(t: Float) {
            fun at(i: Int) = HaMotion.lerp(from[i], to[i], t)
            for (view in arrayOf(poster, stream)) {
                view.pivotX = 0f
                view.pivotY = 0f
                view.scaleX = at(0)
                view.scaleY = at(0)
                view.translationX = at(1)
                view.translationY = at(2)
            }
        }
        moving = if (moves && !from.contentEquals(to)) HaMotion.run(this, FAST_MS, ::place)?.apply { interpolator = EASE_OUT } else { place(1f); null }
        val zoomed = zoom.scale > 1f
        // `camera-player-zoomed`: a finger pans the picture then, not the sheet.
        setTag(dev.glassworks.engine.vitro.R.id.vitro_sheet_swipe_locked, zoomed)
        group.visibility = if (zoomed) VISIBLE else GONE
        if (!zoomed) alignRow()
        if (zoomed) {
            map.fit(moves)
            alignRow()
            badge.reveal()
        }
    }

    // The transparent controls can still get keyboard focus, but touches pass through to the picture.
    // The mute button is there while it's muted, controls or not.
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = !shown &&
        !(muted && sound.visibility == VISIBLE && ev.x >= sound.left && ev.x < sound.right && ev.y >= sound.top && ev.y < sound.bottom)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Keep the first finger on the picture even if it moves before the second lands.
        if (hasPlayer && event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        return touch.handle(event)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE) badge.reveal()
        return super.onHoverEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (!hasPlayer || event.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(event)
        removeCallbacks(hideHint)
        if (event.metaState and (android.view.KeyEvent.META_CTRL_ON or android.view.KeyEvent.META_META_ON) == 0) {
            badge.reveal()
            hint.visibility = VISIBLE
            alignRow()
            postDelayed(hideHint, 1500)
            return false
        }
        hint.visibility = GONE
        // A wheel has no finger that holds the picture.
        val delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL).coerceIn(-1f, 1f)
        zoom.zoomAt(zoom.scale * kotlin.math.exp(0.25f * delta), event.x, event.y)
        refresh(moves = true)
        return true
    }

    fun release(dismissing: Boolean) {
        removeCallbacks(hideHint)
        moving?.cancel()
        // A replacement body needs the header back. Keep it hidden through a fullscreen exit animation.
        if (full && !dismissing) expand(false)
    }
}

private const val FAST_MS = 150L
private const val NORMAL_MS = 250L

/** CSS' `ease-out` and `ease-in-out`. */
private val EASE_OUT = PathInterpolator(0f, 0f, 0.58f, 1f)
private val EASE_IN_OUT = PathInterpolator(0.42f, 0f, 0.58f, 1f)

/** `.control` and the badge: `transition: opacity`. At once ([now]) for a picture of the page. */
internal fun fadeControl(view: View, visible: Boolean, now: Boolean) {
    val to = if (visible) 1f else 0f
    if (view.getTag(dev.glassworks.engine.vitro.R.id.vitro_control_fade).let { it == to } && !now) return
    view.setTag(dev.glassworks.engine.vitro.R.id.vitro_control_fade, to)
    view.animate().cancel()
    if (now || !view.isAttachedToWindow || !view.isShown) view.alpha = to
    else view.animate().alpha(to).setDuration(NORMAL_MS).interpolator = EASE_IN_OUT
}

private fun controlBackground(radius: Float, border: Int, edge: Int) = HaCardDrawable().apply {
    cornerRadius = radius
    setColor(0x73000000)
    setStroke(border, edge)
}

/** HA draws the picture in the same direction in every locale. */
private class Minimap(private val ctx: VitroCardContext, private val zoom: CameraZoom, private val fraction: () -> Float) : View(ctx.context) {
    private val border = ctx.px(1f).coerceAtLeast(1)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33ffffff }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        // Gecko draws a border's whole device pixels.
        strokeWidth = ctx.px(1.5f).coerceAtLeast(1).toFloat()
    }
    private var part = zoom.visiblePart()
    private var moving: android.animation.ValueAnimator? = null

    init {
        background = controlBackground(4f * ctx.dp, border, 0x4dffffff)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun fit(moves: Boolean) {
        val side = maxOf(zoom.pictureWidth, zoom.pictureHeight)
        if (side <= 0) return
        val w = ctx.px(64f * zoom.pictureWidth / side)
        val h = ctx.px(64f * zoom.pictureHeight / side)
        if (layoutParams.width != w || layoutParams.height != h) {
            layoutParams = layoutParams.apply { width = w; height = h }
        }
        moving?.cancel()
        val from = part
        val to = zoom.visiblePart()
        fun place(t: Float) {
            part = FloatArray(4) { HaMotion.lerp(from[it], to[it], t) }
            invalidate()
        }
        // It comes with its area in place.
        moving = if (moves && isShown) HaMotion.run(this, FAST_MS, ::place)?.apply { interpolator = EASE_OUT } else { place(1f); null }
    }

    override fun onDraw(canvas: Canvas) {
        // `.area` is placed in the map's padding box, inside its border.
        val (x, y, w, h) = part
        val across = width - 2f * border
        val down = height - 2f * border
        // Gecko puts a box's sides on whole pixels, from where they exactly are.
        val off = fraction()
        fun sideAt(share: Float) = (off + border + share * across).roundToInt().toFloat()
        fun levelAt(share: Float) = (border + share * down).roundToInt().toFloat()
        val area = RectF(sideAt(x), levelAt(y), sideAt(x + w), levelAt(y + h))
        val r = 2f * ctx.dp
        canvas.drawRoundRect(area, r, r, fill)
        val half = edge.strokeWidth / 2
        area.inset(half, half)
        canvas.drawRoundRect(area, r - half, r - half, edge)
    }
}
