/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.theme.Themes

/**
 * The one shared full-screen stage for overlays that take the panel for a moment: Assist, finished timers, and future
 * full-screen takeovers (calls, critical alerts).
 *
 * The theme's own ground rises over the dashboard as a soft veil, one lamp ([Uplight]) sits at the bottom edge, and
 * the caller's words and controls stand in [content]. On light homes the lamp bakes and draws no glow: only a crisp
 * 2 px accent line and a subtle 4–6% bottom tint in the theme's accent.
 *
 * Colors and neutral fallbacks come from [LampLight.forOverlay] (the single overlay color rule); callers may also pass
 * an explicit [LampLight] to [applyTheme]. Main thread only.
 */
class OverlayStage(context: Context, veilKind: Veil = Veil.ASSIST) : FrameLayout(context) {

    /** How strongly the theme's ground rises over the dashboard. */
    enum class Veil {
        /** Assist: the top of the dashboard breathes faintly through (44% -> 100% by 56%). */
        ASSIST,
        /** Finished timers, calls, and critical alerts: full opaque ground rise (90% -> 100% by 62%). */
        FULL,
    }

    /** Theme-derived stage colors verified for WCAG contrast on the theme's own ground. */
    class StageLook(val palette: Themes.Palette, val light: LampLight = LampLight.forOverlay(palette)) {
        val isLight = !palette.darkGround
        val ground = palette.ground
        val overlay = OverlayLook(palette)
        val glass = overlay.glass
        val ink = OverlayLook.readableOn(overlay.glassInk, ground, 4.5)
        val raised = Themes.mix(glass, ink, 0.08f)
        val mu = OverlayLook.readableOn(Themes.mix(ink, ground, 0.35f), ground, 4.5)
        val hint = OverlayLook.readableOn(Themes.mix(ink, ground, 0.28f), ground, 5.5)
        val edge = OverlayLook.withAlpha(ink, 0.16f)
        val edgeStrong = OverlayLook.withAlpha(ink, if (isLight) 0.20f else 0.18f)
        val track = OverlayLook.withAlpha(ink, if (isLight) 0.11f else 0.13f)
        val rose = if (isLight) DEEP_ROSE else ROSE
        val primaryBg = ink
        val primaryFg = glass
        val dayLineA: Int
        val dayLineB: Int

        init {
            val pair = lineColors(palette, ground)
            dayLineA = pair.first
            dayLineB = pair.second
        }
    }

    private val veil = VeilView(context, veilKind)

    /** The single shared lamp at the bottom edge. Reuses [Uplight]'s baking, sketching, and caching. */
    val lamp = Uplight(context)

    /** Caller places words and buttons here, above the veil and the lamp. */
    val content = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
    }

    /** The stage's resolved look now. */
    var look: StageLook = StageLook(Themes.DEFAULT.palette)
        private set

    private var presence = 1f
    private var lampScaleY = 0.72f
    private var lampGlowAlpha = 1f
    private var lampSlitAlpha = 1f
    private var lampSlitFrac = 1f
    private var lampBarAlpha = 1f

    private val maxLampScaleY: Float
        get() = when (veilKind) {
            Veil.ASSIST -> MAX_ASSIST_SCALE_Y
            Veil.FULL -> MAX_FULL_SCALE_Y
        }

    var veilKind: Veil = veilKind
        set(v) {
            if (field == v) return
            field = v
            veil.kind = v
            if (width > 0 && height > 0) syncLampBounds(width, height)
        }

    init {
        clipChildren = false
        clipToPadding = false
        addView(veil, LayoutParams(-1, -1))
        addView(lamp, LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        addView(content, LayoutParams(-1, -1))
        applyLook(look)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w > 0 && h > 0) syncLampBounds(w, h)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Sizes [lamp] to only the foot strip it can draw so live frames don't dirty the whole screen. */
    private fun syncLampBounds(stageW: Int, stageH: Int) {
        lamp.stageSize(stageW, stageH)
        val wantW = lamp.stageViewWidth(stageW, stageH)
        val wantH = lamp.stageViewHeight(stageW, stageH, maxLampScaleY)
        val lp = lamp.layoutParams as LayoutParams
        if (lp.width != wantW || lp.height != wantH || lp.gravity != (Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)) {
            lp.width = wantW
            lp.height = wantH
            lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            lamp.layoutParams = lp
        }
    }

    /**
     * Applies [palette] to the veil and bottom lamp. Uses [LampLight.forOverlay] by default, or an explicit [light]
     * when a caller supplies one.
     */
    fun applyTheme(palette: Themes.Palette, light: LampLight = LampLight.forOverlay(palette)): StageLook {
        val next = StageLook(palette, light)
        if (next.palette == look.palette && next.light == look.light) return look
        look = next
        applyLook(next)
        return next
    }

    private fun applyLook(l: StageLook) {
        veil.look = l
        lamp.stage(
            color = l.light,
            lightMode = l.isLight,
            dayA = l.dayLineA,
            dayB = l.dayLineB,
            trackColor = l.track,
        )
        if (width > 0 && height > 0) syncLampBounds(width, height)
        syncLamp()
    }

    /** Sets the lamp's vertical reach, glow alpha, slit alpha, slit lit fraction, and bar alpha. Zero allocations. */
    fun setLamp(
        scaleY: Float,
        glowAlpha: Float,
        slitAlpha: Float = 1f,
        slitFrac: Float = 1f,
        barAlpha: Float = 1f,
    ) {
        lampScaleY = scaleY
        lampGlowAlpha = glowAlpha
        lampSlitAlpha = slitAlpha
        lampSlitFrac = slitFrac
        lampBarAlpha = barAlpha
        syncLamp()
    }

    /** Sets the stage's overall visibility presence (0..1) without allocating an offscreen layer for [lamp]. */
    fun setPresence(v: Float) {
        val p = v.coerceIn(0f, 1f)
        if (p == presence) return
        presence = p
        veil.alpha = p
        content.alpha = p
        syncLamp()
    }

    /** Marks the words lying over the bottom lamp so a bright theme's light never washes out text contrast. */
    fun setTextOver(left: Float, right: Float, bottom: Float) {
        lamp.over = if (right > left && bottom > 0f) Uplight.Over(left, right, bottom, look.ink) else null
    }

    /** Clears any text-over constraint on the lamp. */
    fun clearTextOver() {
        lamp.over = null
    }

    /** Releases baked lamp bitmaps while the overlay is hidden so idle memory stays at zero. */
    fun releaseLamp() = lamp.release()

    /** Bytes currently held by the stage's lamp bitmaps (for tests and memory measurements). */
    val lampBytes: Int get() = lamp.keeps

    private fun syncLamp() {
        lamp.stageState(
            scaleY = lampScaleY,
            glowAlpha = lampGlowAlpha * presence,
            slitAlpha = lampSlitAlpha * presence,
            slitFrac = lampSlitFrac,
            barAlpha = lampBarAlpha,
        )
    }

    /**
     * Rising theme-ground veil. Caches its vertical [LinearGradient]s per size and look so steady-state frames
     * allocate nothing.
     */
    private class VeilView(context: Context, kind: Veil) : View(context) {
        var kind: Veil = kind
            set(v) { if (field != v) { field = v; dirty = true; invalidate() } }
        var look: StageLook? = null
            set(v) { field = v; dirty = true; invalidate() }

        private val groundPaint = Paint()
        private val tintPaint = Paint()
        private var dirty = true

        override fun hasOverlappingRendering() = false

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            dirty = true
        }

        private fun rebuild(h: Float) {
            dirty = false
            val l = look ?: return
            val g = l.ground
            val opaque = g or 0xff000000.toInt()
            if (!l.isLight) {
                groundPaint.shader = when (kind) {
                    Veil.ASSIST -> LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(OverlayLook.withAlpha(g, 0.44f), OverlayLook.withAlpha(g, 0.86f), OverlayLook.withAlpha(g, 0.99f), opaque, opaque),
                        floatArrayOf(0f, 0.27f, 0.44f, 0.56f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    Veil.FULL -> LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(OverlayLook.withAlpha(g, 0.90f), OverlayLook.withAlpha(g, 0.97f), opaque, opaque),
                        floatArrayOf(0f, 0.38f, 0.62f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                tintPaint.shader = null
            } else {
                // Light home: rising theme ground plus a subtle 4-6% bottom accent tint, zero glow.
                groundPaint.shader = when (kind) {
                    Veil.ASSIST -> LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(OverlayLook.withAlpha(g, 0.44f), OverlayLook.withAlpha(g, 0.86f), OverlayLook.withAlpha(g, 0.99f), opaque, opaque),
                        floatArrayOf(0f, 0.27f, 0.44f, 0.56f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    Veil.FULL -> LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(OverlayLook.withAlpha(g, 0.90f), OverlayLook.withAlpha(g, 0.985f), opaque, opaque),
                        floatArrayOf(0f, 0.26f, 0.48f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                }
                val tintA = OverlayLook.withAlpha(l.dayLineA, 0.055f)
                val tintB = OverlayLook.withAlpha(l.dayLineB, 0.032f)
                val midStop = if (kind == Veil.FULL) 0.34f else 0.28f
                val endStop = if (kind == Veil.FULL) 0.66f else 0.56f
                tintPaint.shader = LinearGradient(
                    0f, h, 0f, 0f,
                    intArrayOf(tintA, tintB, Color.TRANSPARENT),
                    floatArrayOf(0f, midStop, endStop),
                    Shader.TileMode.CLAMP,
                )
            }
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            if (dirty) rebuild(h)
            if (groundPaint.shader != null) c.drawRect(0f, 0f, w, h, groundPaint)
            if (tintPaint.shader != null) c.drawRect(0f, 0f, w, h, tintPaint)
        }
    }

    companion object {
        private const val ROSE = 0xfffb7185.toInt()
        private const val DEEP_ROSE = 0xffe11d48.toInt()
        private const val MAX_ASSIST_SCALE_Y = 0.84f
        private const val MAX_FULL_SCALE_Y = 0.88f

        /**
         * Two contrast-verified accent colors on [surface] (used for the light-mode 2 px accent line and quiet timer
         * progress bars). Home Assistant's palette is already harmonized by `KioskPrefs.overlayHaTheme`, so custom
         * themes keep both colors the user picked.
         */
        fun lineColors(palette: Themes.Palette, surface: Int): Pair<Int, Int> =
            OverlayLook.readableOn(palette.a, surface, 3.0) to OverlayLook.readableOn(palette.b, surface, 3.0)
    }
}
