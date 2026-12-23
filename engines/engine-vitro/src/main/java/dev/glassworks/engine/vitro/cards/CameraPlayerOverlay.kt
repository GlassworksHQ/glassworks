/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.camera.CameraZoom
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** ha-camera-player.ts: the controls stay put while the poster and live stream move together. */
internal class CameraPlayerOverlay(
    private val ctx: VitroCardContext,
    private val badge: CameraStreamBadge,
    private val poster: View,
    private val stream: View,
    private val expand: (Boolean) -> Unit,
) : FrameLayout(ctx.context) {
    private val zoom = CameraZoom()
    private val inset = ctx.px(8f)
    private val buttonSize = ctx.px(40f)
    private var pictureWidth = 0f
    private var pictureHeight = 0f
    private var full = false
    private val fullscreen = control { setFullscreen(!full) }
    private val reset = control { resetZoom() }.apply {
        contentDescription = HaText.ui("ui.components.camera-player.reset_zoom")
        setIcon("mdi:magnify-minus-outline", Color.WHITE)
    }
    private val map = Minimap(ctx, zoom)
    private val group = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(map, LinearLayout.LayoutParams(0, 0).apply { marginEnd = inset })
        addView(reset, LinearLayout.LayoutParams(buttonSize, buttonSize))
        visibility = GONE
    }
    private val hint = cssText(ctx, 12f, Color.WHITE, dev.glassworks.ui.Inter.REGULAR).apply {
        text = HaText.ui("ui.components.camera-player.zoom_hint", "modifier" to "Ctrl")
        setPadding(ctx.px(12f), 0, ctx.px(12f), 0)
        gravity = Gravity.CENTER
        background = controlBackground(ctx, 999f)
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val hideHint = Runnable { hint.visibility = GONE }
    private val touch = CameraPictureGesture(ctx.dp, zoom, badge::toggle, ::refresh)

    init {
        VitroAccess.notAControl(this)
        addView(fullscreen, LayoutParams(buttonSize, buttonSize, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = inset
            bottomMargin = inset
        })
        addView(group, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            marginEnd = inset
            topMargin = inset
        })
        addView(hint, LayoutParams(LayoutParams.WRAP_CONTENT, ctx.px(28f), Gravity.TOP or Gravity.END).apply {
            marginEnd = inset
            topMargin = inset
        })
        updateButton()
        badge.onControls = { visible ->
            fullscreen.alpha = if (visible) 1f else 0f
            group.alpha = fullscreen.alpha
        }
        badge.holdControls = { hasFocus() || fullscreen.isHovered || reset.isHovered }
    }

    private fun control(action: () -> Unit) = MdiIconView(context).apply {
        glyphPx = ctx.px(22f).toFloat()
        background = controlBackground(ctx, 999f)
        isFocusable = true
        setOnGuardedClick { action() }
        onFocusChangeListener = OnFocusChangeListener { _, focused -> if (focused) badge.reveal() }
    }

    private fun updateButton() {
        fullscreen.setIcon(if (full) "mdi:fullscreen-exit" else "mdi:fullscreen", Color.WHITE)
        fullscreen.contentDescription = if (full) HaText.ui("ui.components.camera-player.exit_fullscreen")
            else HaText.ui("ui.components.camera-player.fullscreen")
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
        zoom.fit(width.toFloat(), height.toFloat(), pictureWidth, pictureHeight)
        refresh()
    }

    private fun resetZoom() {
        zoom.zoomAt(1f, 0f, 0f)
        badge.reveal()
        refresh()
    }

    private fun refresh() {
        for (view in arrayOf(poster, stream)) {
            view.pivotX = 0f
            view.pivotY = 0f
            view.scaleX = zoom.scale
            view.scaleY = zoom.scale
            view.translationX = zoom.x
            view.translationY = zoom.y
        }
        val zoomed = zoom.scale > 1f
        // `camera-player-zoomed`: a finger pans the picture then, not the sheet.
        setTag(dev.glassworks.engine.vitro.R.id.vitro_sheet_swipe_locked, zoomed)
        group.visibility = if (zoomed) VISIBLE else GONE
        if (zoomed) {
            map.fit()
            badge.reveal()
        }
    }

    // The transparent controls can still get keyboard focus, but touches pass through to the picture.
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = fullscreen.alpha == 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Keep the first finger on the picture even if it moves before the second lands.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        return touch.handle(event)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE) badge.reveal()
        return super.onHoverEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(event)
        removeCallbacks(hideHint)
        if (event.metaState and (android.view.KeyEvent.META_CTRL_ON or android.view.KeyEvent.META_META_ON) == 0) {
            badge.reveal()
            hint.visibility = VISIBLE
            postDelayed(hideHint, 1500)
            return false
        }
        hint.visibility = GONE
        val delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL).coerceIn(-1f, 1f)
        zoom.zoomAt(zoom.scale * kotlin.math.exp(0.25f * delta), event.x, event.y)
        refresh()
        return true
    }

    fun release(dismissing: Boolean) {
        removeCallbacks(hideHint)
        // A replacement body needs the header back. Keep it hidden through a fullscreen exit animation.
        if (full && !dismissing) expand(false)
    }
}

private fun controlBackground(ctx: VitroCardContext, radius: Float) = GradientDrawable().apply {
    cornerRadius = radius
    setColor(0x73000000)
    setStroke(ctx.px(1f), 0x26ffffff)
}

/** HA draws the picture in the same direction in every locale. */
private class Minimap(private val ctx: VitroCardContext, private val zoom: CameraZoom) : View(ctx.context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33ffffff }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * ctx.dp
    }

    init {
        background = controlBackground(ctx, ctx.px(8f).toFloat()).apply { setStroke(ctx.px(1f), 0x4dffffff) }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun fit() {
        val side = maxOf(zoom.pictureWidth, zoom.pictureHeight)
        if (side <= 0) return
        val w = ctx.px(64f * zoom.pictureWidth / side)
        val h = ctx.px(64f * zoom.pictureHeight / side)
        if (layoutParams.width != w || layoutParams.height != h) {
            layoutParams = layoutParams.apply { width = w; height = h }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val (x, y, w, h) = zoom.visiblePart()
        val r = 2f * ctx.dp
        val half = edge.strokeWidth / 2
        for (paint in arrayOf(fill, edge)) {
            canvas.drawRoundRect(x * width + half, y * height + half, (x + w) * width - half, (y + h) * height - half, r, r, paint)
        }
    }
}
