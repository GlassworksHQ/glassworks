/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.camera.CameraMicrophone.State
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * more-info-camera.ts:175–226, 335–394. The player stays audible while the user talks. [probe] is the parity harness's
 * microphone ([probeMicrophone]).
 */
internal class CameraTalkRow(
    private val ctx: VitroCardContext,
    private val probe: (State, Float) -> Unit = { _, _ -> },
    private val toggle: () -> Unit,
) : FrameLayout(ctx.context) {
    /** more-info-camera.ts: two 16 px paddings around a 40 px button. */
    companion object { const val HEIGHT_DP = 72f }

    private val animateMeter = AnimatorScale.animating(context)
    private val waveColor = dev.glassworks.engine.vitro.theme.ThemeResolver.parseColor(ctx.theme.vars["ha-color-fill-primary-loud-resting"]) ?: 0xFF009AC7.toInt()
    private val start = HaButton(ctx, accent = false, filled = true).apply {
        setLabel(HaText.ui("ui.dialogs.more_info_control.camera.start_talking"))
        setStartIcon("mdi:microphone-off")
    }
    private val stop = HaButton(ctx, accent = true).apply {
        setLabel(HaText.ui("ui.dialogs.more_info_control.camera.stop_talking"))
        setStartIcon("mdi:microphone")
    }
    val button get() = if (stop.visibility == VISIBLE) stop else start
    var onError: (String) -> Unit = {}
    private var state: State? = null
    private var enabled = false
    val waves: View = object : View(ctx.context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val animate = animateMeter
        private var since = 0L
        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            if (visibility == VISIBLE) since = SystemClock.uptimeMillis()
        }
        override fun onDraw(canvas: Canvas) {
            fill.color = waveColor
            val elapsed = SystemClock.uptimeMillis() - since
            for (i in 0..1) {
                val delay = i * 700L
                if (animate && elapsed < delay) continue
                val t = ((elapsed - delay) % 1400L) / 1400f
                val scale = if (animate) 1f - (1f - t) * (1f - t) else .5f
                val dx = stop.width * (if (animate) .075f * scale else .04f)
                val dy = stop.height * .3f * scale
                fill.alpha = if (animate) (102 * (1 - scale)).toInt() else 255
                canvas.drawRoundRect(stop.left - dx, stop.top - dy, stop.right + dx, stop.bottom + dy, 999f, 999f, fill)
                if (!animate) break
            }
            if (animate) postInvalidateOnAnimation()
        }
    }

    init {
        minimumHeight = ctx.px(HEIGHT_DP)
        addView(waves, LayoutParams(LayoutParams.MATCH_PARENT, ctx.px(HEIGHT_DP)))
        for (b in listOf(start, stop)) {
            b.setOnClickListener { toggle() }
            addView(b, LayoutParams(WRAP_CONTENT, ctx.px(40f), Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginStart = ctx.px(16f)
                marginEnd = ctx.px(16f)
            })
        }
        update(State.OFF, 0f, false, false)
    }

    /**
     * The parity harness's microphone (#2880): the sheet draws [state] at [level] on a WebRTC stream, through the calls
     * a talking player makes (MoreInfoCamera's `peer` and `render`), as HA's side is sent `ha-camera-player`'s events.
     * Never CameraTalk: no permission, no Assist hand-over, no recorder.
     */
    internal fun probeMicrophone(state: State, level: Float) = probe(state, level)

    fun update(state: State, level: Float, webRtc: Boolean, unavailable: Boolean) {
        val canStart = webRtc && !unavailable && state != State.DENIED
        val talking = state == State.CONNECTING || state == State.ON
        if (state == State.ON) {
            if (animateMeter) waves.animate().alpha(level).setDuration(150).start()
            else waves.alpha = level
        }
        if (this.state == state && enabled == canStart) return
        val focused = button.isFocused
        this.state = state
        enabled = canStart
        waves.visibility = if (state == State.ON) VISIBLE else GONE
        stop.visibility = if (talking) VISIBLE else GONE
        start.visibility = if (talking) GONE else VISIBLE
        stop.setState(enabled = true, loading = false)
        if (state == State.CONNECTING) stop.setStartSpinner() else stop.setStartIcon("mdi:microphone")
        start.setState(enabled = canStart, loading = false)
        val reason = when {
            state == State.DENIED -> HaText.ui("ui.dialogs.more_info_control.camera.app_microphone_error.microphone_denied")
            state == State.FAILED -> HaText.ui("ui.dialogs.more_info_control.camera.app_microphone_error.connection_failed")
            !webRtc -> HaText.ui("ui.dialogs.more_info_control.camera.microphone_webrtc_only")
            else -> null
        }
        contentDescription = if (talking) null else reason
        if (reason != null && (state == State.DENIED || state == State.FAILED)) onError(reason)
        if (focused) button.requestFocus()
    }
}
