/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import dev.glassworks.ui.Dither
import dev.glassworks.ui.LineIcon
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.UplightMath
import dev.glassworks.ui.UplightThrow
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max

/**
 * How setup's stage draws glass: a clear plate, a lit one, a ring of light, the lamp's light on its way up (#1878). It all takes its light from
 * below, in one [SetupLight]. What a frame needs is made once for a light and only moved after that; there's no blur.
 */
internal class StagePaint {
    /**
     * Where a plate is: its top edge, its left edge, the corner they start from, and its corners as parts of the edges. All
     * numbers, so any place blends into any other. Pixels.
     */
    class Pose {
        val v = FloatArray(8)

        fun set(from: Pose) = apply { from.v.copyInto(v) }

        /** Lying back, its middle at [cx], [cy], [side] units long. */
        fun lie(cx: Float, cy: Float, u: Float, side: Float = SIDE, r: Float = .15f) = apply {
            val a = side * u
            v[0] = COS30 * a; v[1] = a / 2; v[2] = -COS30 * a; v[3] = a / 2; v[4] = cx; v[5] = cy - a / 2; v[6] = r; v[7] = r
        }

        /** Front on, its middle at [cx], [cy]. */
        fun stand(cx: Float, cy: Float, w: Float, h: Float, r: Float) = apply {
            v[0] = w; v[1] = 0f; v[2] = 0f; v[3] = h; v[4] = cx - w / 2; v[5] = cy - h / 2; v[6] = r / w; v[7] = r / h
        }

        /** Larger by [k] around its own middle. */
        fun grow(k: Float) = apply {
            val x = midX; val y = midY
            for (i in 0..3) v[i] *= k
            v[4] = x + (v[4] - x) * k
            v[5] = y + (v[5] - y) * k
        }

        fun lift(px: Float) = apply { v[5] -= px }

        /** On the curve from [a] to [b] that bends towards [via]. */
        fun bend(a: Pose, via: Pose, b: Pose, t: Float) = apply {
            for (i in v.indices) { val p = mix(a.v[i], via.v[i], t); v[i] = mix(p, mix(via.v[i], b.v[i], t), t) }
        }

        /** Turned on its upright axis by [t] of a half turn, front on: only as wide as is seen of it. */
        fun turn(t: Float) = apply {
            val c = cos(PI.toFloat() * t)
            val k = kotlin.math.abs(c).coerceAtLeast(.012f)
            val shear = (if (t < .5f) 1 else -1) * (1 - k) * v[3] * .048f
            v[4] += (1 - k) * v[0] / 2
            v[5] -= shear / 2
            v[0] *= k
            v[1] = shear
            v[6] /= k.coerceAtLeast(.2f)
        }

        val midX get() = v[4] + (v[0] + v[2]) / 2
        val midY get() = v[5] + (v[1] + v[3]) / 2
        val top get() = minOf(minOf(v[5], v[5] + v[1]), minOf(v[5] + v[3], v[5] + v[1] + v[3]))
        val bottom get() = maxOf(maxOf(v[5], v[5] + v[1]), maxOf(v[5] + v[3], v[5] + v[1] + v[3]))

        /** Takes a square of [w] by [h] to it. */
        fun into(m: Matrix, scratch: FloatArray, w: Float = 1f, h: Float = 1f) {
            scratch[0] = v[0] / w; scratch[1] = v[2] / h; scratch[2] = v[4]
            scratch[3] = v[1] / w; scratch[4] = v[3] / h; scratch[5] = v[5]
            scratch[6] = 0f; scratch[7] = 0f; scratch[8] = 1f
            m.setValues(scratch)
        }
    }

    /** What's made for one light. A turn from one light to another makes a few of these on the way. */
    class Tones(val light: SetupLight) {
        /** The light's first color, half white: the rims and the rings. */
        val pale = SetupLight.mix(light.a, Color.WHITE, .55f)
        private val air = SetupLight.mix(light.a, Color.WHITE, .45f)
        private val nearWhite = SetupLight.mix(light.a, Color.WHITE, .82f)
        val chip = SetupLight.mix(light.middle, Color.WHITE, .80f)
        /** The lamp's own light, on its way up ([Shaft]) and where it lands: the home's first color, never a mix with its second. */
        private val lamp = if (light == SetupLight.BRAND) light.a else UplightThrow.colors(light.a, light.middle, light.b).a
        val shaft = down(intArrayOf(SetupLight.mix(lamp, Color.WHITE, .30f), SetupLight.mix(lamp, Color.WHITE, .62f)))
        val lands = SetupLight.mix(lamp, Color.WHITE, .30f).let { round(intArrayOf(fade(SetupLight.mix(lamp, Color.WHITE, .75f), .62f), fade(it, .22f), fade(it, 0f)), floatArrayOf(0f, .5f, 1f)) }

        private val three = intArrayOf(light.a, light.middle, light.b)
        val lying = LinearGradient(-.18f, .68f, 1.18f, .32f, three, floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        val standing = LinearGradient(0f, 0f, 1f, 1f, three, floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)

        /** Light inside the glass, from the lamp at its near corner. */
        val inside = round(intArrayOf(fade(SetupLight.mix(air, Color.WHITE, .4f), .85f), fade(air, .26f), fade(air, 0f)), floatArrayOf(0f, .42f, 1f))
        val insideClear = round(intArrayOf(pale, fade(pale, .29f), fade(pale, 0f)), floatArrayOf(0f, .45f, 1f))

        // From the top of a plate to its foot.
        val rimLying = down(intArrayOf(fade(Color.WHITE, .92f), fade(nearWhite, .40f), fade(nearWhite, .62f)))
        val rimStanding = down(intArrayOf(fade(Color.WHITE, .42f), fade(nearWhite, .30f), fade(nearWhite, .62f)))
        val foot = down(intArrayOf(fade(pale, 0f), fade(pale, 0f), pale))
        val side = down(intArrayOf(fade(pale, 0f), pale))
        val ring = down(intArrayOf(fade(SetupLight.mix(light.b, Color.WHITE, .2f), .16f), fade(pale, .34f), pale))
        val glow = round(intArrayOf(fade(light.middle, .75f), fade(light.middle, .36f), fade(light.middle, .09f), fade(light.middle, 0f)), floatArrayOf(0f, .35f, .7f, 1f))
        val sideDark = SetupLight.mix(light.middle, 0xFF12131A.toInt(), .30f)

        private fun round(c: IntArray, at: FloatArray) = RadialGradient(0f, 0f, 1f, c, at, Shader.TileMode.CLAMP)
        private fun down(c: IntArray) = LinearGradient(0f, 0f, 0f, 1f, c, null, Shader.TileMode.CLAMP)
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true; xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val m = Matrix()
    private val scratch = FloatArray(9)

    // The room's light on glass, which has no color.
    private val sheen = whites(floatArrayOf(.50f, .14f, 0f), floatArrayOf(0f, .5f, 1f))
    private val faint = whites(floatArrayOf(.10f, 0f), floatArrayOf(0f, 1f))
    private val glint = LinearGradient(.46f, 0f, .74f, -.075f, IntArray(8) { fade(Color.WHITE, GLINT[it]) }, GLINT_AT, Shader.TileMode.CLAMP)
    private val edgeClear = LinearGradient(0f, 0f, 0f, 1f, intArrayOf(fade(0xFFECF2FF.toInt(), .44f), fade(0xFFD6E0F4.toInt(), .20f), fade(0xFFD6E0F4.toInt(), .20f)), null, Shader.TileMode.CLAMP)
    private val band = LinearGradient(-.34f, 0f, 0f, -.09f, IntArray(8) { fade(Color.WHITE, BAND[it]) }, BAND_AT, Shader.TileMode.CLAMP)

    private fun whites(a: FloatArray, at: FloatArray) = RadialGradient(0f, 0f, 1f, IntArray(a.size) { fade(Color.WHITE, a[it]) }, at, Shader.TileMode.CLAMP)

    private fun part(a: Float) = (a * 255f + .5f).toInt().coerceIn(0, 255)

    private fun outline(p: Pose, dy: Float = 0f) {
        val v = p.v
        val rx = v[6]; val ry = v[7]
        val kx = rx * ROUND; val ky = ry * ROUND
        fun x(s: Float, t: Float) = v[4] + s * v[0] + t * v[2]
        fun y(s: Float, t: Float) = v[5] + dy + s * v[1] + t * v[3]
        fun to(s: Float, t: Float) = path.lineTo(x(s, t), y(s, t))
        fun curve(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) = path.cubicTo(x(a, b), y(a, b), x(c, d), y(c, d), x(e, f), y(e, f))
        path.rewind()
        path.moveTo(x(rx, 0f), y(rx, 0f))
        to(1 - rx, 0f); curve(1 - kx, 0f, 1f, ky, 1f, ry)
        to(1f, 1 - ry); curve(1f, 1 - ky, 1 - kx, 1f, 1 - rx, 1f)
        to(rx, 1f); curve(kx, 1f, 0f, 1 - ky, 0f, 1 - ry)
        to(0f, ry); curve(0f, ky, kx, 0f, rx, 0f)
        path.close()
    }

    /** [shader], made for a plate of 1 by 1, on the plate [p]; [cx] to [r]: moved and sized there first. */
    private fun on(p: Pose, shader: Shader, cx: Float = 0f, cy: Float = 0f, r: Float = 1f): Shader {
        p.into(m, scratch)
        if (r != 1f || cx != 0f || cy != 0f) { m.preTranslate(cx, cy); m.preScale(r, r) }
        shader.setLocalMatrix(m)
        return shader
    }

    /** [shader], made from 0 down to 1, from [top] to [bottom]. */
    private fun down(shader: Shader, top: Float, bottom: Float): Shader {
        m.setScale(1f, (bottom - top).coerceAtLeast(1f)); m.postTranslate(0f, top)
        shader.setLocalMatrix(m)
        return shader
    }

    private fun Canvas.fill(shader: Shader?, a: Float, color: Int = Color.BLACK) {
        if (a <= .003f) return
        fill.shader = shader
        fill.color = if (shader == null) color else Color.BLACK
        fill.alpha = part(a * if (shader == null) Color.alpha(color) / 255f else 1f)
        drawPath(path, fill)
    }

    private fun Canvas.stroke(shader: Shader?, a: Float, width: Float, color: Int = Color.WHITE) {
        if (a <= .003f) return
        line.shader = shader
        line.color = color
        line.alpha = part(a * Color.alpha(color) / 255f)
        line.strokeWidth = width
        drawPath(path, line)
    }

    /** How thick a plate is: what's seen of its side, under its near edges. [dark]: what it's filled with; clear glass is only its edge there. */
    private fun side(c: Canvas, p: Pose, a: Float, u: Float, dark: Int?, t: Tones, low: Float) {
        val d = THICK * u
        val v = p.v
        val foot = v[5] + v[1] + v[3] + d
        val half = v[5] + (v[1] + v[3]) * .45f
        outline(p, d)
        if (dark != null) { c.fill(null, a * .92f, dark); c.fill(down(t.side, half, foot), a * (.24f + .30f * low)) }
        c.stroke(down(t.side, half, foot), a * (.30f + .55f * low), .42f * u)
    }

    /** A plate with nothing in it yet: clear glass, with what's behind it showing through. [low]: how much light reaches it from below; [wave] passes. */
    fun clear(c: Canvas, p: Pose, a: Float, u: Float, low: Float, wave: Float, t: Tones) {
        if (a <= .004f) return
        side(c, p, a * .85f, u, null, t, low * .8f)
        outline(p)
        c.fill(null, a * .20f, 0xFF0C0E15.toInt())
        c.fill(on(p, t.insideClear, 1.05f, 1.05f, 1.15f), a * (.75f + .25f * wave) * (.34f + .16f * low))
        c.fill(on(p, faint, .26f, .14f, .60f), a)
        c.fill(on(p, glint), a)
        c.stroke(null, a * .11f, 1.5f * u, 0xFFC4CEE2.toInt())
        val v = p.v
        c.stroke(down(edgeClear, v[5], v[5] + v[1] + v[3]), a, .62f * u)
        c.stroke(down(t.foot, v[5], v[5] + v[1] + v[3]), a * (.24f + .42f * low), .62f * u)
        c.stroke(null, a * .38f * wave, .62f * u)
    }

    /** How a lit plate is: [lit] how brightly, [low] from below, [flash] white over it, [sweep] a band of light that crosses once, [standing] 0 lying to 1 front on. */
    class Glass(@JvmField var a: Float = 1f, @JvmField var lit: Float = 1f, @JvmField var low: Float = .6f, @JvmField var flash: Float = 0f, @JvmField var sweep: Float = -1f, @JvmField var standing: Float = 0f)

    fun glass(c: Canvas, p: Pose, g: Glass, u: Float, t: Tones) {
        val a = g.a
        if (a <= .003f) return
        val st = g.standing
        if (st < 1f) side(c, p, a * (1 - st), u, t.sideDark, t, g.low)
        outline(p)
        c.fill(null, a * mix(.90f, 1f, st), 0xFF12131A.toInt())
        c.fill(on(p, if (st > .5f) t.standing else t.lying), a * .95f * g.lit)
        c.fill(on(p, sheen, .30f, .15f, .66f), a * mix(.34f, 1f, g.lit))
        c.fill(on(p, t.inside, mix(1.04f, .5f, st), mix(1.04f, 1.14f, st), .95f), a * g.low * .55f)
        if (g.sweep in 0f..1f) c.fill(on(p, band, mix(-.35f, 1.6f, g.sweep), 0f, 1f), a * kotlin.math.sin(PI.toFloat() * g.sweep) * .9f)
        c.fill(null, a * g.flash, Color.WHITE)
        rim(c, p, a, st, u, g.low, t)
    }

    /** The bright edge of a lit plate. */
    fun rim(c: Canvas, p: Pose, a: Float, st: Float, u: Float, low: Float, t: Tones) {
        if (a <= .003f) return
        outline(p)
        val top = p.top; val bottom = p.bottom
        c.stroke(down(if (st > .5f) t.rimStanding else t.rimLying, top, bottom), a, 1.15f * u)
        c.stroke(down(t.foot, top, bottom), a * .38f * low, 1.15f * u)
    }

    /** Where a plate was, while it's up there. */
    fun mark(c: Canvas, p: Pose, a: Float, u: Float) { outline(p); c.stroke(null, a, 1.02f * u, 0xFFF4F4F5.toInt()) }

    /** Over what's on [p]: a band of light at [sweep], and white at [flash]. */
    fun over(c: Canvas, p: Pose, sweep: Float, flash: Float) {
        if (sweep !in 0f..1f && flash <= 0f) return
        outline(p)
        if (sweep in 0f..1f) c.fill(on(p, passing, mix(-.4f, 1.5f, sweep), 0f, 1f), kotlin.math.sin(PI.toFloat() * sweep))
        c.fill(null, flash, Color.WHITE)
    }

    private val passing = LinearGradient(-.3f, 0f, 0f, .12f, intArrayOf(0x00FFFFFF, fade(Color.WHITE, .34f), 0x00FFFFFF), floatArrayOf(0f, .7f, 1f), Shader.TileMode.CLAMP)

    /** A small piece of glass in the air. */
    fun bit(c: Canvas, p: Pose, a: Float, color: Int, dp: Float) {
        outline(p)
        c.fill(null, a * .62f, color)
        c.stroke(null, a * .75f, 1.2f * dp)
    }

    /** A ring over the floor. A slow panel draws one line of it ([plain]), else it has two soft ones under it. */
    fun ring(c: Canvas, p: Pose, a: Float, u: Float, t: Tones, plain: Boolean) {
        if (a <= .004f) return
        outline(p)
        val ink = down(t.ring, p.top, p.bottom)
        if (!plain) { c.stroke(ink, a * .09f, 5.76f * u); c.stroke(ink, a * .17f, 2.45f * u) }
        c.stroke(ink, a * .90f, .83f * u)
    }

    /** Light around a point, added to what's there. */
    fun glow(c: Canvas, x: Float, y: Float, rx: Float, ry: Float, a: Float, t: Tones) {
        if (a <= .003f) return
        m.setScale(rx, ry); m.postTranslate(x, y)
        t.glow.setLocalMatrix(m)
        light.shader = t.glow
        light.alpha = part(a)
        c.drawOval(x - rx, y - ry, x + rx, y + ry, light)
    }

    /** The picture of [bitmap] on the plate [p], cut to its corners. */
    fun picture(c: Canvas, p: Pose, bitmap: Bitmap, a: Float) {
        if (a <= .003f) return
        val s = shaders.getOrPut(bitmap) { BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        p.into(m, scratch, bitmap.width.toFloat(), bitmap.height.toFloat())
        s.setLocalMatrix(m)
        outline(p)
        shown.shader = s
        shown.alpha = part(a)
        c.drawPath(path, shown)
    }

    /** [bitmap] on the plate [p], for one that's drawn anew all the time. */
    fun page(c: Canvas, p: Pose, bitmap: Bitmap, a: Float) {
        if (a <= .003f) return
        outline(p)
        p.into(m, scratch, bitmap.width.toFloat(), bitmap.height.toFloat())
        c.save()
        c.clipPath(path)
        shown.shader = null
        shown.alpha = part(a)
        c.drawBitmap(bitmap, m, shown)
        c.restore()
    }

    private val shown = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shaders = java.util.WeakHashMap<Bitmap, BitmapShader>()

    /**
     * The lamp's light on its way up to what's held over it: widest and faintest where it lands, with no edges. One small
     * picture of how much there is, for a lamp [long] and something [wide], stretched to its place. Off the main thread.
     */
    class Shaft(val long: Float, val wide: Float) {
        /** Half the picture's width, as it was for those two. */
        private val half = max(wide * .66f, long * .70f)

        fun fits(long: Float, wide: Float) = kotlin.math.abs(this.long - long) < 1f && kotlin.math.abs(this.wide - wide) < 1f

        val picture: Bitmap = Bitmap.createBitmap(COLUMNS, ROWS, Bitmap.Config.ALPHA_8).apply {
            val row = IntArray(COLUMNS)
            val fall = UplightMath.falloffTable
            val d = Dither()
            for (j in 0 until ROWS) {
                val v = 1f - (j + .5f) / ROWS
                val w = mix(long * .60f, wide * .64f, smooth(v))
                val most = SHAFT * mix(1f, .52f, v) * smooth(v * 5f)
                for (i in 0 until COLUMNS) {
                    val r = kotlin.math.abs((i + .5f) / COLUMNS * 2f - 1f) * half / w
                    row[i] = if (r < 1f) d.quantize(255f * most * fall[(r * (fall.size - 1)).toInt()]) shl 24 else 0
                }
                setPixels(row, 0, COLUMNS, 0, j, COLUMNS, 1)
            }
        }

        fun halfAt(long: Float, wide: Float) = max(wide * .66f, long * .70f)

        private companion object { const val COLUMNS = 112; const val ROWS = 96; const val SHAFT = .42f }
    }

    /** [s], from a line [long] pixels long at [y] up to [bottom], the lower edge of something [wide] around [x]. */
    fun shaft(c: Canvas, s: Shaft, x: Float, bottom: Float, wide: Float, y: Float, long: Float, dp: Float, a: Float, t: Tones) {
        if (y - bottom < 20 * dp) return
        val half = s.halfAt(long, wide)
        m.setScale(1f, s.picture.height.toFloat())
        t.shaft.setLocalMatrix(m)
        shaftInk.shader = t.shaft
        shaftInk.alpha = part(a)
        c.save()
        c.translate(x - half, bottom)
        c.scale(2 * half / s.picture.width, (y - bottom) / s.picture.height)
        c.drawBitmap(s.picture, 0f, 0f, shaftInk)
        c.restore()
        // It lands on the underside.
        m.setScale(wide * .52f, 11 * dp)
        m.postTranslate(x, bottom + dp)
        t.lands.setLocalMatrix(m)
        fill.shader = t.lands
        fill.alpha = part(a)
        c.drawRect(x - wide * .52f, bottom - 10 * dp, x + wide * .52f, bottom + 12 * dp, fill)
        fill.shader = null
    }

    private val shaftInk = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** A small tile on a plate: its shadow [thick] under it, and [icon] lying on it, drawn for a square of 24. */
    fun chip(c: Canvas, p: Pose, a: Float, u: Float, t: Tones, icon: LineIcon.Tinted) {
        if (a <= .01f) return
        outline(p, 2.6f * u)
        c.fill(null, a * .45f, 0xFF0B0C12.toInt())
        outline(p)
        c.fill(null, a, t.chip)
        c.stroke(null, a * .8f, .5f * u)
        p.into(m, scratch, 24f, 24f)
        c.save()
        c.concat(m)
        c.translate(4.08f, 4.08f)
        c.scale(.66f, .66f)
        icon.color = fade(0xFF22242E.toInt(), a * .86f)
        icon.setBounds(0, 0, 24, 24)
        icon.draw(c)
        c.restore()
    }

    companion object {
        const val SIDE = 60f
        val COS30 = cos(PI / 6).toFloat()
        private const val ROUND = .4477f
        private const val THICK = 1.9f
        private val GLINT = floatArrayOf(0f, .034f, .034f, 0f, 0f, .026f, .026f, 0f)
        private val GLINT_AT = floatArrayOf(0f, .30f, .62f, .66f, .80f, .84f, .94f, 1f)
        private val BAND = floatArrayOf(0f, .30f, .40f, 0f, 0f, .28f, .28f, 0f)
        private val BAND_AT = floatArrayOf(0f, .3f, .72f, .76f, .86f, .89f, .97f, 1f)

        fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
        fun smooth(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        fun fade(c: Int, a: Float) = SetupLight.fade(c, a)
    }
}
