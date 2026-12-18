/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.camera.CameraSlot
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.PlannedStream
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter

internal val CameraStreamKind.protocol: String get() = when (this) {
    CameraStreamKind.WEB_RTC -> "WebRTC"
    CameraStreamKind.HLS -> "HLS"
    CameraStreamKind.MJPEG -> "MJPEG"
}

/** HA 20261125.1 data/camera-streams.ts: only advertise an upgrade once the visible stream plays. */
internal data class CameraStatus(
    val type: CameraStreamKind? = null,
    val connecting: Boolean = true,
    val upgrading: CameraStreamKind? = null,
) {
    companion object {
        fun of(plan: List<PlannedStream>, slots: Map<CameraStreamKind, CameraSlot>, selected: CameraStreamKind?): CameraStatus {
            // A retained HLS player clears its output on resume. Wait for a picture from this run.
            val shown = selected?.takeIf { slots[it]?.drawing == true }
            val visible = plan.firstOrNull { it.visible }?.kind
            // LiveCameraFeed keeps the old MJPEG picture until video has a frame. The new player is still an upgrade.
            if (shown == CameraStreamKind.MJPEG && visible != shown) {
                return CameraStatus(shown, connecting = false, upgrading = visible?.takeIf { it in slots })
            }
            val playing = visible != null && shown == visible
            val upgrading = if (playing) plan.firstOrNull { !it.visible && it.kind in slots }?.kind else null
            return CameraStatus(visible, !playing, upgrading)
        }
    }
}

/** ha-camera-stream-badge and ha-camera-player's visibility rules. Only the foreground player mounts it. */
internal class CameraStreamBadge(
    private val ctx: VitroCardContext,
    private val supported: () -> List<CameraStreamKind>?,
) : LinearLayout(ctx.context, null, 0, R.style.VitroCameraStreamBadge) {
    private val border = ctx.px(1f).coerceAtLeast(1)
    private val pill = RectF()
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x73000000 }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = border.toFloat()
        color = 0x26ffffff
    }
    private val outline = GradientDrawable().apply {
        cornerRadius = 999f
        setStroke(ctx.px(2f), Color.WHITE)
    }
    private val dot = View(context)
    private val label = caption()
    private val next = caption()
    private val upgrade = LinearLayout(context)
    private var pulse: ObjectAnimator? = null
    private var dialog: Dialog? = null
    private var status = CameraStatus()
    var onControls: (Boolean) -> Unit = {}
    var holdControls: () -> Boolean = { false }
    private var controls = true
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val accessibilityChanged = AccessibilityManager.AccessibilityStateChangeListener { enabled ->
        if (enabled) reveal()
    }
    private val hide = Runnable {
        if (hasFocus() || isHovered || holdControls() || VitroAccess.wanted(context)) reveal() else {
            controls = false
            updateVisibility()
        }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        setWillNotDraw(false)
        val inset = ctx.px(8f) + border
        setPadding(inset, 0, inset, 0)
        addView(dot, LayoutParams(ctx.px(8f), ctx.px(8f)))
        addView(label, spaced())
        upgrade.gravity = Gravity.CENTER_VERTICAL
        upgrade.alpha = .7f
        upgrade.addView(View(context).apply { setBackgroundColor(0x4dffffff) }, border, ctx.px(14f))
        upgrade.addView(HaSpinner(ctx, 10f, small = true).apply { color = Color.WHITE },
            LayoutParams(ctx.px(10f), ctx.px(10f)).apply { marginStart = ctx.px(4f) })
        upgrade.addView(next, spaced())
        addView(upgrade, spaced())
        isFocusable = true
        setOnGuardedClick {
            if (dialog?.isShowing != true) {
                dialog = CameraStreamInfo(ctx, status, supported()).show()
                reveal()
            }
        }
        onFocusChangeListener = OnFocusChangeListener { _, focused ->
            if (focused) reveal()
            updateOutline()
        }
        render()
    }

    override fun onDraw(canvas: Canvas) {
        pill.set(0f, 0f, width.toFloat(), height.toFloat())
        val r = height / 2f
        // CSS paints the background under the translucent border too. GradientDrawable
        // insets its fill by half the stroke, making the hairline too bright.
        canvas.drawRoundRect(pill, r, r, tint)
        pill.inset(border / 2f, border / 2f)
        canvas.drawRoundRect(pill, pill.height() / 2, pill.height() / 2, edge)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed) updateOutline()
    }

    private fun updateOutline() {
        val layer = (parent as? ViewGroup)?.overlay ?: return
        if (!isFocused) return layer.remove(outline)
        val outside = ctx.px(2f) * 2 // 2px gap and 2px white outline, outside the button's clip.
        outline.setBounds(left - outside, top - outside, right + outside, bottom + outside)
        // setBounds invalidates the old area. The overlay ignores add() for a ring it already holds.
        outline.invalidateSelf()
        layer.add(outline)
    }

    // HA keeps the transparent badge in the focus order, but lets taps reach the picture underneath.
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean = alpha > 0f && super.onTouchEvent(event)

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS) reveal()
        return super.performAccessibilityAction(action, arguments)
    }

    override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(ctx.px(28f), MeasureSpec.EXACTLY))
    }

    private fun spaced() = LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.px(4f) }

    private fun caption() = TextView(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setTextColor(Color.WHITE)
        includeFontPadding = false
        setSingleLine()
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f * ctx.theme.fontScale)
        cssTypeface = VitroFonts.typeface(context, Inter.MEDIUM, 12f)
    }

    fun update(value: CameraStatus) {
        if (value == status) return
        val changed = value.type != status.type || value.connecting != status.connecting
        status = value
        render()
        if (changed) reveal() else updateVisibility()
    }

    private fun render() {
        val name = status.type?.protocol
        val faster = status.upgrading?.protocol
        val connecting = status.connecting || name == null
        label.text = if (connecting) HaText.ui("ui.components.camera-player.connecting") else name
        next.text = faster
        upgrade.visibility = if (faster == null) GONE else VISIBLE
        contentDescription = when {
            connecting -> HaText.ui("ui.components.camera-player.stream_info_connecting")
            faster != null -> HaText.ui("ui.components.camera-player.stream_info_upgrading", "type" to name, "upgrading" to faster)
            else -> HaText.ui("ui.components.camera-player.stream_info", "type" to name)
        }
        dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (connecting) 0xccffffff.toInt()
                else ThemeResolver.parseColor(ctx.theme.vars["ha-color-green-60"]) ?: 0xff00ac49.toInt())
        }
        updatePulse()
    }

    fun toggle() {
        if (!controls) return reveal()
        removeCallbacks(hide)
        controls = false
        updateVisibility()
    }

    /**
     * A device parity capture's hold (#2930, DeviceParityRun via CameraControlsHold): the controls hidden, as the
     * capture hides HA's (`_hideControls`) and holds its `_showControls` aside until it's over (#2940), so both sides
     * are captured settled whenever their last stream status change came. While it's on, nothing shows them: not a
     * status change, focus, accessibility or a d-pad. Off (the default, and everywhere outside a capture) changes
     * nothing; the next reveal shows them as before. Set only by the device parity harness: nothing under main/ sets it
     * (CameraTwoWayHandOffTest checks).
     */
    internal var captureHold = false
        set(value) {
            field = value
            if (!value) return
            removeCallbacks(hide)
            controls = false
            updateVisibility()
        }

    fun reveal() {
        // Held: the controls stay hidden, but the badge still follows its stream (shown while connecting, as HA's is).
        if (captureHold) return updateVisibility()
        controls = true
        updateVisibility()
        removeCallbacks(hide)
        if (isAttachedToWindow) postDelayed(hide, 3000L)
    }

    private fun updateVisibility() {
        onControls(controls)
        alpha = if (controls || status.connecting || status.upgrading != null) 1f else 0f
    }

    private fun updatePulse() {
        if (status.connecting && isAttachedToWindow && windowVisibility == VISIBLE && AnimatorScale.animating(context)) {
            if (pulse == null) pulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, .3f).apply {
                duration = 600L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        } else {
            pulse?.cancel()
            pulse = null
            dot.alpha = 1f
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updatePulse()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        accessibility?.addAccessibilityStateChangeListener(accessibilityChanged)
        updatePulse()
        reveal()
    }

    fun release() {
        (parent as? ViewGroup)?.overlay?.remove(outline)
        accessibility?.removeAccessibilityStateChangeListener(accessibilityChanged)
        removeCallbacks(hide)
        pulse?.cancel()
        pulse = null
        dialog?.dismiss()
        dialog = null
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }
}
