/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.accessibility.AccessibilityNodeInfo
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.AdjustableAccess
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * HA's `hui-cover-tilt-position-card-feature` (`ha-control-slider` in `mode="cursor"`, `inverted`, 0..100):
 * - HA 2026.12 ([HaChange.COVER_TILT_GRADIENT]): `computeTiltGradient(stateObj)` using [CoverLogic.tiltOpenness],
 *   drawn `to left` in LTR and `to right` in RTL at opacity 0.6.
 * - HA 2026.10 / 2026.11: fixed `generateTiltSliderTrackBackgroundGradient()` drawn `to right` at opacity 0.6.
 */
internal fun TileCardView.buildCoverTiltPositionFeature(entityId: String): View {
    val ctx = cardContext
    val slider = CoverTiltPositionSlider(ctx) { pos ->
        val cur = ctx.store[entityId]
        if (cur == null || cur.state == "unavailable" || cur.domain != "cover" || !cur.supports(CoverFeatures.SET_TILT_POSITION)) {
            return@CoverTiltPositionSlider
        }
        ctx.callOptimistic(
            ctx.proposed(entityId, null, "current_tilt_position" to pos),
            "cover",
            "set_cover_tilt_position",
            JSONObject().put("entity_id", entityId).put("tilt_position", pos),
        )
    }
    featureBinders += { s ->
        val supported = s != null && s.domain == "cover" && s.supports(CoverFeatures.SET_TILT_POSITION)
        slider.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            val color = featureCssColor() ?: coverPositionColor(s)
            val modernGradient = HaRelease.has(HaChange.COVER_TILT_GRADIENT, ctx.haConfig())
            slider.contentDescription = HaDisplay.attributeName(s, "current_tilt_position")
            val raw = s.attributes["current_tilt_position"]
            // HA: `const percentage = stateObj.attributes.current_tilt_position ?? 0; Math.max(Math.round(percentage), 0)`
            // Non-numeric text yields NaN in JS; represent as null (no valid position) without sending anything.
            val rounded: Int? = if (raw == null) {
                0
            } else {
                jsFiniteNumber(raw)?.let { max(floor(it + 0.5).toInt(), 0).coerceAtMost(100) }
            }
            slider.bind(
                color = color,
                position = rounded,
                disabled = s.state == "unavailable",
                slats = if (modernGradient) modernTiltSlats(s) else LEGACY_TILT_SLATS,
                flipModernDirection = modernGradient,
            )
        }
    }
    return slider
}

private const val SLAT_COUNT = 24
private const val MIN_SLAT_WIDTH = 0.2f

/** HA 2026.12 `computeTiltGradient`: `(startFrac, endFrac)` for each of the 24 slats in `0..1`. */
internal fun modernTiltSlats(s: EntityState): FloatArray {
    val out = FloatArray(SLAT_COUNT * 2)
    for (i in 0 until SLAT_COUNT) {
        val tilt = ((i + 0.5) / SLAT_COUNT) * 100.0
        val closedness = 1.0 - CoverLogic.tiltOpenness(s, tilt) / 100.0
        val width = MIN_SLAT_WIDTH + (1.0 - MIN_SLAT_WIDTH) * closedness
        out[i * 2] = ((i + (1.0 - width) / 2.0) / SLAT_COUNT).toFloat()
        out[i * 2 + 1] = ((i + (1.0 + width) / 2.0) / SLAT_COUNT).toFloat()
    }
    return out
}

/** HA 2026.10 / 2026.11 `generateTiltSliderTrackBackgroundGradient`: fixed increasing slat widths. */
internal val LEGACY_TILT_SLATS: FloatArray = FloatArray(SLAT_COUNT * 2).also { out ->
    for (i in 0 until SLAT_COUNT) {
        val start = i.toDouble() / SLAT_COUNT
        val end = start + (i.toDouble() / (SLAT_COUNT * SLAT_COUNT)) * (1.0 - MIN_SLAT_WIDTH) + MIN_SLAT_WIDTH / SLAT_COUNT
        out[i * 2] = start.toFloat()
        out[i * 2 + 1] = end.toFloat()
    }
}

/**
 * Self-contained `ha-control-slider` in `mode="cursor"`, `inverted`, with the cover-tilt slat background.
 * Kept separate from `HaSlider.kt` so `HaSlider.kt` stays untouched.
 */
internal class CoverTiltPositionSlider(
    private val ctx: VitroCardContext,
    private val onCommit: (Int) -> Unit,
) : View(ctx.context), DragControl {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    // Hard-stop CSS linear-gradient slats sample per pixel center without edge anti-aliasing.
    private val slatPaint = Paint().apply { style = Paint.Style.FILL }
    private val cursor = ColorSliderCursor(ctx)
    private val round = RoundClip(this)
    private val bounds = RectF()
    private var trackStart = 0.0
    private var exactWidth = Double.NaN
    private val thickness get() = if (exactWidth.isNaN()) height.toFloat() else FEATURE_HEIGHT_CSS * ctx.dp

    fun setTrack(start: Double, span: Double) {
        if (trackStart == start && exactWidth == span) return
        trackStart = start
        exactWidth = span
        invalidate()
    }

    private var accentColor: Int = ctx.theme.activeColor("cover")
    private var slats: FloatArray = LEGACY_TILT_SLATS
    private var flipModernDirection: Boolean = true
    private var boundPosition: Int? = 0
    private var shownPosition: Int? = 0

    /** `ha-control-slider`: `_isVisuallyInverted()` is `inverted` (true) XOR `rtl`. */
    private val visuallyInverted: Boolean get() = !pageRtl(this)

    private fun posToTrackFraction(pos: Int?): Float {
        // In CSS, `NaN` is invalid so `var(--value, 0)` falls back to 0 (left edge).
        if (pos == null) return 0f
        val p = pos.coerceIn(0, 100) / 100f
        return if (visuallyInverted) 1f - p else p
    }

    private fun xToPosition(x: Float, w: Float): Int {
        val rawFrac = (x / w.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val pct = if (visuallyInverted) 1f - rawFrac else rawFrac
        return (pct * 100f).roundToInt().coerceIn(0, 100)
    }

    private val access = AdjustableAccess(
        min = { 0 },
        max = { 100 },
        step = { 1 },
        // ha-control-slider._handleKeyDown flips ArrowLeft/ArrowRight for RTL only, never for `inverted`.
        mirrored = { pageRtl(this) },
        value = { shownPosition ?: 0 },
        preview = { v ->
            shownPosition = v.coerceIn(0, 100)
            invalidate()
            VitroAccess.valueChanged(this)
        },
        commit = { v -> onCommit(v.coerceIn(0, 100)) },
        restore = {
            shownPosition = boundPosition
            invalidate()
        },
    )

    private val touch = SliderTouch(
        this,
        ctx.dp,
        slide = { x ->
            shownPosition = xToPosition(x, width.toFloat())
            showValue(ctx, x, HaFormat.formatNumberWithUnit(shownPosition, "%"), SliderBubble.Track.CURSOR)
            invalidate()
        },
        drop = { x ->
            val v = xToPosition(x, width.toFloat())
            shownPosition = v
            invalidate()
            onCommit(v)
            VitroAccess.valueChanged(this)
        },
        cancel = {
            shownPosition = boundPosition
            invalidate()
        },
        threshold = { SliderTouch.PAN },
    )

    init {
        SliderAccess.install(this)
        SliderAccess.lockSheet(this)
    }

    fun bind(
        color: Int,
        position: Int?,
        disabled: Boolean,
        slats: FloatArray,
        flipModernDirection: Boolean,
    ) {
        accentColor = color
        this.slats = slats
        this.flipModernDirection = flipModernDirection
        isEnabled = !disabled
        boundPosition = position
        if (!touch.sliding && !access.editing) {
            val changed = shownPosition != position
            shownPosition = position
            if (changed) VitroAccess.valueChanged(this)
        }
        invalidate()
    }

    /** Current displayed tilt position (0..100), or null when the entity reported non-numeric text. */
    val displayedPosition: Int? get() = shownPosition

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled) touch.stop()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        access.onInitialize(info)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (shownPosition == null && (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            return false
        }
        return access.perform(action, arguments) ?: super.performAccessibilityAction(action, arguments)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // HA's ha-control-slider gets NaN for non-numeric text positions and sends nothing on arrow keys.
        if (shownPosition == null) return super.onKeyDown(keyCode, event)
        return access.keyDown(keyCode) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        access.keyUp(event) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        touch.on(event)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        bounds.set(0f, 0f, w, h)
        canvas.save()
        round.clip(canvas, ctx.featureCorners(), ctx.dp)

        // 1. Track background: `--control-slider-background` at 20%.
        trackPaint.color = CardSurface.withAlpha(accentColor, 0.20f)
        canvas.drawRect(bounds, trackPaint)

        // 2. Slats overlay: `--control-slider-color` at 60%.
        // 2026.12: `linear-gradient(to left, ...)` in LTR and `to right` in RTL.
        // 2026.10 / 2026.11: `linear-gradient(to right, ...)` regardless of direction.
        slatPaint.color = CardSurface.withAlpha(accentColor, 0.60f)
        val rightToLeftGradient = flipModernDirection && !pageRtl(this)
        val origin = trackStart.toFloat()
        val track = if (exactWidth.isNaN()) w else exactWidth.toFloat()
        // At 1x WebRender scales the gradient line from a whole CSS-pixel source rectangle to the
        // fractional destination (nsCSSGradientRenderer::BuildWebRenderDisplayItems). Only the stops move.
        val source = track.roundToInt()
        val span = if (ctx.dp == 1f && source > 0) track * (track / source) else track
        var i = 0
        while (i + 1 < slats.size) {
            val s0 = slats[i]
            val s1 = slats[i + 1]
            val left = origin + if (rightToLeftGradient) span * (1f - s1) else span * s0
            val right = origin + if (rightToLeftGradient) span * (1f - s0) else span * s1
            canvas.drawRect(left, 0f, right, h, slatPaint)
            i += 2
        }

        // 3. Cursor: HA's `.slider-track-cursor` via ColorSliderCursor (blurred shadow, snapped edges, no inset shadow).
        cursor.draw(
            canvas,
            w,
            h,
            posToTrackFraction(shownPosition),
            trackStart = trackStart,
            exactWidth = if (exactWidth.isNaN()) w.toDouble() else exactWidth,
            thickness = thickness,
            drawInset = false,
        )
        canvas.restore()
    }
}
