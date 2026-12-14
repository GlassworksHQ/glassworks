/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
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
) : LinearLayout(ctx.context) {
    private val dot = View(context)
    private val label = caption()
    private val next = caption()
    private val upgrade = LinearLayout(context)
    private var pulse: ObjectAnimator? = null
    private var dialog: Dialog? = null
    private var status = CameraStatus()
    private var controls = true
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val accessibilityChanged = AccessibilityManager.AccessibilityStateChangeListener { enabled ->
        if (enabled) reveal()
    }
    private val hide = Runnable {
        if (hasFocus() || isHovered || VitroAccess.wanted(context)) reveal() else {
            controls = false
            updateVisibility()
        }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = 999f
            setColor(0x73000000)
            setStroke(ctx.px(1f), 0x26ffffff)
        }
        val inset = ctx.px(9f)
        setPadding(inset, 0, inset, 0)
        addView(dot, LayoutParams(ctx.px(8f), ctx.px(8f)))
        addView(label, spaced())
        upgrade.gravity = Gravity.CENTER_VERTICAL
        upgrade.alpha = .7f
        upgrade.addView(View(context).apply { setBackgroundColor(0x4dffffff) }, ctx.px(1f), ctx.px(14f))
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
        onFocusChangeListener = OnFocusChangeListener { _, focused -> if (focused) reveal() }
        render()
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

    private fun reveal() {
        controls = true
        updateVisibility()
        removeCallbacks(hide)
        if (isAttachedToWindow) postDelayed(hide, 3000L)
    }

    private fun updateVisibility() {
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
