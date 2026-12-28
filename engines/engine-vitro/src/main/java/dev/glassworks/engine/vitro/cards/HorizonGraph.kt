/* SPDX-License-Identifier: MIT
 * Adapted from rejuvenate/lovelace-horizon-card v1.5.3 for Vitro's native Android views.
 * Copyright (c) 2021 AitorDB, (c) 2023 rejuvenate/lovelace-horizon-card.
 * See THIRD-PARTY-NOTICES.md and LICENSES/MIT-horizon-card.txt. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import dev.glassworks.engine.vitro.theme.CssColor4
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt

/** HorizonCardGraph's 550 by 150 SVG. Static sky lines and curve are cached once per size, theme and solar day. */
internal class HorizonGraph(context: Context, private val dark: Boolean, private var flip: Boolean) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val curve = Path()
    private val night = Path()
    private val arrow = Path().apply {
        moveTo(535f, 79f)
        lineTo(545f, 84f)
        lineTo(535f, 89f)
    }
    private val light = Path()
    private val accents = if (dark) 0xff464646.toInt() else 0xffd7d7d7.toInt()
    private val shade = if (dark) 0xff272727.toInt() else 0xffeeeeee.toInt()
    private var track: HorizonTrack? = null
    private var skyBitmap: Bitmap? = null
    private var skyTrack: HorizonTrack? = null
    private var skyW = 0
    private var skyH = 0
    internal var skyBuilds = 0
        private set
    internal val cachedBytes: Int get() = skyBitmap?.allocationByteCount ?: 0
    private var sunX = 0f
    private var sunY = 0f
    private var moonX = 0f
    private var moonY = 0f
    private var moonAngle = 0f
    private var spotsAngle = 0f
    private var lit = -1f
    private var sunColor = 0
    private var moonColor = 0

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun prepare(day: HorizonTrack) {
        track = day
        val scale = day.scale.toFloat()
        val low = 146 * scale
        val high = 20 * scale
        curve.reset()
        curve.moveTo(5f, low)
        curve.cubicTo(103.334f, low, 176.666f, high, 275f, high)
        curve.cubicTo(373.334f, high, 446.666f, low, 545f, low)
        night.set(curve)
        night.lineTo(545f, 0f)
        night.lineTo(0f, 0f)
        night.close()
    }

    private fun phase(fraction: Float) {
        lit = fraction
        light.reset()
        light.arcTo(-14f, -14f, 14f, 14f, 180f, 180f, true)
        val h = abs(14 - 28 * fraction)
        if (h == 0f) light.lineTo(-14f, 0f)
        else light.arcTo(-14f, -h, 14f, h, 0f, if (fraction > .5f) 180f else -180f, false)
        light.close()
    }

    fun setFlip(next: Boolean) {
        if (flip == next) return
        flip = next
        releaseCache()
        invalidate()
    }

    fun releaseCache() {
        skyBitmap?.recycle()
        skyBitmap = null
        skyTrack = null
        skyW = 0
        skyH = 0
    }

    override fun onDetachedFromWindow() {
        releaseCache()
        super.onDetachedFromWindow()
    }

    private fun ensureSky(day: HorizonTrack): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val existing = skyBitmap
        if (existing != null && !existing.isRecycled && skyW == width && skyH == height && skyTrack === day) return existing
        existing?.recycle()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val scale = width / 550f
        c.scale(scale, scale)
        if (flip) c.scale(-1f, 1f, 275f, 75f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = accents
        val rise = day.riseX.toFloat()
        val set = day.setX.toFloat()
        c.drawLine(rise, 3f, rise, 72f, paint)
        c.drawLine(set, 3f, set, 72f, paint)
        c.drawLine(5f, 84f, 545f, 84f, paint)
        c.drawPath(arrow, paint)
        c.save()
        c.translate(0f, 84f - day.horizon.toFloat())
        c.drawPath(curve, paint)
        c.restore()
        skyBitmap = bmp
        skyTrack = day
        skyW = width
        skyH = height
        skyBuilds++
        return bmp
    }

    /** Returns true when a visible pixel changed and the view was invalidated. */
    fun update(day: HorizonTrack, now: Long, pos: HorizonPosition): Boolean {
        val sun = day.sun(now)
        val moon = day.moon(pos, flip)
        fun reduction(min: Int, max: Int, altitude: Double, amount: Int) =
            (1.0 - ((altitude - min) / (max - min)).coerceIn(0.0, 1.0)) * amount
        val solar = CssColor4.hslToArgb(
            255,
            44.0 - reduction(-10, 10, pos.sunAltitude, 15),
            (93.0 - reduction(-23, 10, pos.sunAltitude, 50)) / 100.0,
            (67.0 - reduction(-10, 10, pos.sunAltitude, 12)) / 100.0,
        )
        val lunar = CssColor4.hslToArgb(
            255,
            52.0,
            ((if (dark) 80.0 else 77.0) - reduction(-33, 10, pos.moonAltitude, 60)) / 100.0,
            ((if (dark) 74.0 else 57.0) - (if (dark) 1.0 else -1.0) * reduction(-10, 0, pos.moonAltitude, 15)) / 100.0,
        )
        // Compare on the display's pixel grid; keep subpixel positions for drawing.
        val pixels = width / 550.0
        fun same(a: Float, b: Double) = (a * pixels).roundToInt() == (b * pixels).roundToInt()
        fun sameAngle(a: Float, b: Double) = (a * PI / 180.0 * 14.0 * pixels).roundToInt() == (b * PI / 180.0 * 14.0 * pixels).roundToInt()
        val fraction = pos.lit.toFloat()
        if (width > 0 && day === track && solar == sunColor && lunar == moonColor &&
            same(sunX, sun.x) && same(sunY, sun.y) && same(moonX, moon.x) && same(moonY, moon.y) &&
            same(lit * 28, pos.lit * 28) && sameAngle(moonAngle, pos.lightAngle) && sameAngle(spotsAngle, pos.rotation)) return false
        if (day !== track) prepare(day)
        if (fraction != lit) phase(fraction)
        sunX = sun.x.toFloat()
        sunY = sun.y.toFloat()
        moonX = moon.x.toFloat()
        moonY = moon.y.toFloat()
        moonAngle = pos.lightAngle.toFloat()
        spotsAngle = pos.rotation.toFloat()
        sunColor = solar
        moonColor = lunar
        invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val day = track ?: return
        val sky = ensureSky(day) ?: return
        canvas.drawBitmap(sky, 0f, 0f, null)
        val scale = width / 550f
        canvas.save()
        canvas.scale(scale, scale)
        canvas.save()
        if (flip) canvas.scale(-1f, 1f, 275f, 75f)
        val horizon = day.horizon.toFloat()
        canvas.save()
        canvas.translate(0f, 84f - horizon)
        paint.style = Paint.Style.FILL
        canvas.save()
        canvas.clipRect(5f, horizon, sunX, 150f)
        paint.color = 0xff393b78.toInt()
        canvas.drawPath(night, paint)
        canvas.restore()
        canvas.save()
        canvas.clipRect(day.riseX.toFloat(), 0f, sunX, horizon)
        paint.color = 0xff8ebeeb.toInt()
        canvas.drawPath(curve, paint)
        canvas.restore()
        canvas.restore()
        // Redraw the horizon segment over the fills, matching HorizonCardGraph's SVG paint order.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = accents
        canvas.drawLine(5f, 84f, sunX, 84f, paint)
        if (sunX >= 535f) canvas.drawPath(arrow, paint)
        paint.style = Paint.Style.FILL
        paint.color = sunColor
        canvas.drawCircle(sunX, sunY + 84f - horizon, 17f, paint)
        canvas.restore()
        canvas.translate(moonX, moonY)
        paint.style = Paint.Style.FILL
        paint.color = shade
        canvas.drawCircle(0f, 0f, 14f, paint)
        canvas.rotate(moonAngle)
        paint.color = moonColor
        canvas.drawPath(light, paint)
        canvas.rotate(spotsAngle - moonAngle)
        paint.color = 0x1aaaaaaa
        canvas.drawCircle(-3.5f, -5.25f, 14f / 3, paint)
        canvas.drawCircle(5.25f, -7f, 3.5f, paint)
        canvas.drawCircle(-3.5f, 3.5f, 3.5f, paint)
        canvas.drawCircle(7f, 0f, 2.8f, paint)
        canvas.restore()
    }
}
