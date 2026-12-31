/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.view.animation.PathInterpolator
import kotlin.math.ceil

/**
 * One of the animations an animated Meteocon is made of (SMIL, all endless): [What.MOVE] and [What.TURN] replace the
 * element's `transform`, [What.FADE] is its `opacity` and [What.RUN] its `stroke-dashoffset`. [values] are eased from
 * one to the next at [times] (0 to 1), over [turnMs], as if it had begun [aheadMs] before the picture loaded.
 */
internal class MeteoconMotion(
    val what: What, private val values: List<FloatArray>, private val times: FloatArray, private val eases: List<PathInterpolator>,
    private val turnMs: Long, private val aheadMs: Long,
) {
    enum class What { MOVE, TURN, FADE, RUN }

    /** The value [ms] after the picture loaded, into [out]. */
    fun at(ms: Long, out: FloatArray): FloatArray {
        val part = Math.floorMod(ms + aheadMs, turnMs).toFloat() / turnMs
        var i = times.size - 2
        while (i > 0 && part < times[i]) i--
        val span = times[i + 1] - times[i]
        val raw = if (span <= 0f) 1f else ((part - times[i]) / span).coerceIn(0f, 1f)
        val f = eases.getOrNull(i)?.getInterpolation(raw) ?: raw
        val from = values[i]
        val to = values[i + 1]
        for (k in out.indices) {
            val a = from.getOrElse(k) { 0f }
            out[k] = a + (to.getOrElse(k) { 0f } - a) * f
        }
        return out
    }

    companion object {
        /** The motion of an `animate` or `animateTransform` element with these attributes; null for one Vitro doesn't know. */
        fun of(tag: String, a: Map<String, String>): MeteoconMotion? {
            val what = when {
                tag == "animateTransform" && a["type"] == "translate" -> What.MOVE
                tag == "animateTransform" && a["type"] == "rotate" -> What.TURN
                tag == "animate" && a["attributeName"] == "opacity" -> What.FADE
                tag == "animate" && a["attributeName"] == "stroke-dashoffset" -> What.RUN
                else -> return null
            }
            fun list(key: String) = a[key]?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            fun numbers(s: String): FloatArray? = s.split(Regex("[\\s,]+")).map { it.toFloatOrNull() ?: return null }.toFloatArray()
            fun ms(s: String?): Long? = s?.trim()?.removeSuffix("s")?.toDoubleOrNull()?.let { Math.round(it * 1000) }
            val values = list("values").map { numbers(it) ?: return null }
            val turn = ms(a["dur"]) ?: return null
            if (values.size < 2 || turn <= 0) return null
            val times = list("keyTimes").map { it.toFloatOrNull() ?: return null }.toFloatArray().takeIf { it.isNotEmpty() }
                ?: FloatArray(values.size) { it.toFloat() / (values.size - 1) }
            if (times.size != values.size) return null
            val eases = if (a["calcMode"] == "spline") list("keySplines").map { numbers(it)?.takeIf { n -> n.size == 4 } ?: return null }.map { PathInterpolator(it[0], it[1], it[2], it[3]) } else emptyList()
            return MeteoconMotion(what, values, times, eases, turn, -(ms(a["begin"]) ?: 0L))
        }
    }
}

/**
 * An animated Meteocon at one size, cut into parts that keep their shape: each is drawn once into a bitmap, with its
 * drop shadow, and a frame only moves, turns and fades those. Nothing is rasterized or blurred while it runs.
 */
internal class MeteoconFilm(private val parts: List<Part>, private val boxW: Float, private val boxH: Float) {
    /** What a frame draws, in px of the icon's box. */
    sealed class Part

    /** A still picture at ([left], [top]) and the drop shadow under it. */
    class Still(val picture: Bitmap, val left: Float, val top: Float, val shadow: Bitmap?, val shadowLeft: Float, val shadowTop: Float) : Part()

    /** A dashed line whose dashes run along it. */
    class Dashes(val path: Path, val color: Int, val width: Float, val cap: Paint.Cap, val dashes: FloatArray, val scale: Float, val run: MeteoconMotion?) : Part()

    /** [parts], moved by [motions], inside [mask] when it has one (what the mask covers shows). */
    class Moving(val parts: List<Part>, val motions: List<MeteoconMotion>, val scale: Float, val mask: List<Part>?) : Part()

    private val smooth = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val keep = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val v = FloatArray(3)
    /**
     * The scratch bitmap lies between whole px where the header's icon does: its px are blended there, as the other parts'
     * are. Without the anti-aliasing Skia puts a bitmap that is only moved on whole px, filter or not.
     */
    private val blend = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /**
     * One for the whole icon, as each has at most one masked part. With a second one, a hardware canvas, which draws a
     * bitmap only once the frame is recorded, would show the last one's picture in both places.
     */
    private var scratchBmp: Bitmap? = null
    private var scratchCanvas: Canvas? = null
    private var maskBmp: Bitmap? = null
    private var maskCanvas: Canvas? = null
    private var staticMasks: java.util.IdentityHashMap<List<Part>, Bitmap>? = null
    private var usingScratch = false

    private fun drawMaskedOnScratch(canvas: Canvas, p: Moving, ms: Long, alpha: Float) {
        val mask = p.mask ?: return
        val bw = ceil(boxW).toInt().coerceAtLeast(1)
        val bh = ceil(boxH).toInt().coerceAtLeast(1)
        val sb = scratchBmp ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { scratchBmp = it; scratchCanvas = Canvas(it) }
        val sc = scratchCanvas!!
        val inner = sc.save()
        val a = move(sc, p, ms) * alpha
        if (a <= 0f) {
            sc.restoreToCount(inner)
            return
        }
        sb.eraseColor(0)
        usingScratch = true
        try {
            draw(sc, p.parts, ms, a, shadow = true)
            draw(sc, p.parts, ms, a, shadow = false)
            sc.restoreToCount(inner)
            val mb = if (mask.all { it is Still }) {
                val map = staticMasks ?: java.util.IdentityHashMap<List<Part>, Bitmap>(2).also { staticMasks = it }
                map.getOrPut(mask) {
                    Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { draw(Canvas(it), mask, 0L, 1f, shadow = false) }
                }
            } else {
                val dyn = maskBmp ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { maskBmp = it; maskCanvas = Canvas(it) }
                dyn.eraseColor(0)
                draw(maskCanvas!!, mask, ms, 1f, shadow = false)
                dyn
            }
            sc.drawBitmap(mb, 0f, 0f, keep)
        } finally {
            usingScratch = false
        }
        canvas.drawBitmap(sb, 0f, 0f, blend)
    }

    /** Draws the frame [ms] after the picture loaded, its box at the canvas's origin. */
    fun draw(canvas: Canvas, ms: Long) {
        draw(canvas, parts, ms, 1f, shadow = true)
        val saved = canvas.save()
        canvas.clipRect(0f, 0f, boxW, boxH)
        draw(canvas, parts, ms, 1f, shadow = false)
        canvas.restoreToCount(saved)
    }

    private fun draw(canvas: Canvas, parts: List<Part>, ms: Long, alpha: Float, shadow: Boolean) {
        for (p in parts) when (p) {
            is Still -> if (!shadow) {
                smooth.alpha = Math.round(alpha * 255)
                canvas.drawBitmap(p.picture, p.left, p.top, smooth)
            } else if (p.shadow != null) {
                shade.alpha = Math.round(alpha * SHADOW)
                canvas.drawBitmap(p.shadow, p.shadowLeft, p.shadowTop, shade)
            }
            is Dashes -> dashes(canvas, p, ms, alpha, shadow)
            is Moving -> {
                val saved = canvas.save()
                if (p.mask != null) {
                    // Both at once: the shadow and the picture under one mask. Composite on a tiny reused
                    // software bitmap to avoid two GPU saveLayer FBO switches per masked moving element.
                    if (!shadow) {
                        if (!usingScratch) {
                            drawMaskedOnScratch(canvas, p, ms, alpha)
                        } else {
                            canvas.saveLayer(0f, 0f, boxW, boxH, null)
                            val inner = canvas.save()
                            val a = move(canvas, p, ms) * alpha
                            draw(canvas, p.parts, ms, a, shadow = true)
                            draw(canvas, p.parts, ms, a, shadow = false)
                            canvas.restoreToCount(inner)
                            canvas.saveLayer(0f, 0f, boxW, boxH, keep)
                            draw(canvas, p.mask, ms, 1f, shadow = false)
                        }
                    }
                } else {
                    val a = move(canvas, p, ms) * alpha
                    if (a > 0f) draw(canvas, p.parts, ms, a, shadow)
                }
                canvas.restoreToCount(saved)
            }
        }
    }

    /** Moves and turns the canvas as [p] stands at [ms]; the opacity it has then. */
    private fun move(canvas: Canvas, p: Moving, ms: Long): Float {
        var alpha = 1f
        for (m in p.motions) {
            m.at(ms, v)
            when (m.what) {
                MeteoconMotion.What.MOVE -> canvas.translate(v[0] * p.scale, v[1] * p.scale)
                MeteoconMotion.What.TURN -> canvas.rotate(v[0], v[1] * p.scale, v[2] * p.scale)
                MeteoconMotion.What.FADE -> alpha *= v[0].coerceIn(0f, 1f)
                MeteoconMotion.What.RUN -> Unit
            }
        }
        return alpha
    }

    private fun dashes(canvas: Canvas, p: Dashes, ms: Long, alpha: Float, shadow: Boolean) {
        line.strokeCap = p.cap
        line.pathEffect = DashPathEffect(p.dashes, p.run?.at(ms, v)?.get(0) ?: 0f)
        canvas.save()
        canvas.scale(p.scale, p.scale)
        // A blurred edge would cost a mask for each frame: a wider, fainter line stands for the shadow.
        line.color = if (shadow) android.graphics.Color.BLACK else p.color
        line.alpha = Math.round((if (shadow) SHADOW * 0.5f else line.alpha.toFloat()) * alpha)
        line.strokeWidth = p.width + if (shadow) 1.5f / p.scale else 0f
        canvas.drawPath(p.path, line)
        canvas.restore()
    }

    companion object {
        /** The card's `rgb(0 0 0 / 0.35)`. */
        const val SHADOW = 89f

        /** [draw]'s picture, [w] x [h] px at ([left], [top]), as a part; its shadow blurred by [blur] px when it has one. */
        fun still(left: Int, top: Int, w: Int, h: Int, blur: Float?, draw: (Canvas) -> Unit): Still {
            val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(picture).apply { translate(-left.toFloat(), -top.toFloat()) }.let(draw)
            val at = IntArray(2)
            val shadow = blur?.let { picture.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(it, BlurMaskFilter.Blur.NORMAL) }, at) }
            return Still(picture, left.toFloat(), top.toFloat(), shadow, (left + at[0]).toFloat(), (top + at[1]).toFloat())
        }
    }
}
