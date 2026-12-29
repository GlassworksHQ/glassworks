/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import dev.glassworks.engine.vitro.ui.NO_OPTIONAL_LIGATURES
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.optionalLigaturesMatter
import dev.glassworks.engine.vitro.ui.primaryMetrics
import java.util.IdentityHashMap
import kotlin.math.ceil
import kotlin.math.floor

/** GeckoView keeps optional ligatures off in the chart canvas too. Keep kerning and the normal shaping cache. */
internal fun Paint.chartFont(text: String, bold: Boolean) {
    cssTypeface = VitroFonts.system(if (bold) 700 else 400)
    val features = if (optionalLigaturesMatter(text, typeface)) NO_OPTIONAL_LIGATURES else null
    if (fontFeatureSettings != features) fontFeatureSettings = features
}

internal fun Paint.setLabel(t: ChartScene.Text) {
    chartFont(t.text, t.bold)
    textSize = t.size
    color = t.color
    textAlign = t.align
    style = if (t.border > 0f) Paint.Style.STROKE else Paint.Style.FILL
    strokeWidth = t.border
}

internal class StretchedLabel(val bitmap: android.graphics.Bitmap, val x: Int, val y: Int)

/**
 * A stretched scene starts with the preceding scene's unchanged labels, even if other charts have since filled
 * the shared cache. The label thread alone uses the cache and publishes a complete, immutable index in one swap.
 */
internal class ChartLabels(private val density: Float, private val sx: Float, private val sy: Float) {
    /** While a time window moves, the same lettering can stand in at a different position. */
    private data class Lettering(
        val text: String, val align: Paint.Align, val color: Int, val bold: Boolean, val size: Float, val border: Float,
    )

    private data class Key(val lettering: Lettering, val x: Float, val cy: Float, val sx: Float, val sy: Float) {
        constructor(t: ChartScene.Text, sx: Float, sy: Float) :
            this(Lettering(t.drawn, t.align, t.color, t.bold, t.size, t.border), t.x, t.cy, sx, sy)

        fun baseline(density: Float) = ChartView.baselineY(cy, lettering.size, density) * sy
    }

    private class Index {
        val byText = IdentityHashMap<ChartScene.Text, StretchedLabel>()
        val byValue = HashMap<Key, StretchedLabel>()

        fun keep(text: ChartScene.Text, key: Key, label: StretchedLabel) {
            byText[text] = label
            byValue[key] = label
        }
    }

    @Volatile private var visible = Index()
    val forFrame: Map<ChartScene.Text, StretchedLabel> get() = visible.byText
    @Volatile var failed = false
        private set

    // Cancelling also releases the view while this job is queued behind others.
    @Volatile private var ready: ((Int) -> Unit)? = null

    fun cancel() {
        ready = null
    }

    fun prepare(scene: ChartScene, previous: ChartLabels?, onScreen: Boolean, done: (Int) -> Unit) {
        val old = previous?.visible
        val kept = visible
        val keys = LinkedHashMap<ChartScene.Text, Key>()
        var moving: Map<Lettering, Map.Entry<Key, StretchedLabel>>? = null
        var missing = false
        for (item in scene.order) {
            // Includes the borders drawn behind the words, which aren't in scene.texts.
            if (item !is ChartScene.Text || item.text.isEmpty()) continue
            val key = Key(item, sx, sy)
            keys[item] = key
            val label = old?.byValue?.get(key)
            if (label != null) {
                kept.keep(item, key, label)
                continue
            }
            missing = true
            if (old == null) continue
            if (moving == null) moving = old.byValue.entries.associateBy { it.key.lettering }
            val (from, source) = moving[key.lettering] ?: continue
            // Always move from the last finished raster. Two refreshes before the worker finishes must not
            // accumulate rounding error or turn a temporary translation into a hit for the exact position.
            val dx = Math.round((key.x * sx - from.x * from.sx) * density)
            val dy = Math.round((key.baseline(density) - from.baseline(density)) * density)
            kept.byText[item] = StretchedLabel(source.bitmap, source.x + dx, source.y + dy)
            kept.byValue[from] = source
        }
        if (!missing) return
        ready = done
        val cache = shared?.takeIf { it.density == density } ?: Cache(density).also { shared = it }
        GraphWork.render(onScreen, failed = { ready = null; failed = true }) {
            if (ready == null) return@render
            val complete = Index()
            val made = make(keys, cache, complete)
            if (ready == null) return@render
            visible = complete
            main.post {
                ready?.invoke(made)
                ready = null
            }
        }
    }

    private fun make(keys: Map<ChartScene.Text, Key>, cache: Cache, complete: Index): Int {
        var made = 0
        val kept = visible.byValue
        var scratch: LabelScratch? = null
        try {
            for ((text, key) in keys) {
                if (ready == null) break
                val label = kept[key] ?: complete.byValue[key] ?: cache.get(key) ?: run {
                    val work = scratch ?: LabelScratch().also { scratch = it }
                    rasterize(text, sx, sy, work)?.also {
                        cache.put(key, it)
                        made++
                    }
                }
                if (label != null) complete.keep(text, key, label)
            }
        } finally {
            scratch?.source?.recycle()
        }
        return made
    }

    private class Cache(val density: Float) : LruCache<Key, StretchedLabel>(1024 * 1024) {
        override fun sizeOf(key: Key, value: StretchedLabel): Int = value.bitmap.allocationByteCount
    }

    companion object {
        private val main = Handler(Looper.getMainLooper())
        private var shared: Cache? = null
        internal var bitmapOf: (Int, Int, Bitmap.Config) -> Bitmap = { w, h, config -> Bitmap.createBitmap(w, h, config) }

        /** On the main thread. An in-flight job can only fill the retired cache. Never recycle a displayed bitmap. */
        fun drop() {
            shared = null
        }
    }

    /** What [rasterize] draws a label into and reads it back from, grown to the largest label of a scene. */
    private class LabelScratch {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var source: android.graphics.Bitmap? = null
        var src = IntArray(0)
        var out = IntArray(0)

        /** Each stretched column's sample: the bitmap column at or left of it, and how far past that ([rasterize]). */
        var columns = IntArray(0)
        var columnFractions = FloatArray(0)

        fun source(w: Int, h: Int): android.graphics.Bitmap {
            val b = source
            if (b != null && b.width >= w && b.height >= h) return b.also { it.eraseColor(0) }
            // Its size first: a recycled bitmap has none to ask for.
            val width = maxOf(w, b?.width ?: 0)
            val height = maxOf(h, b?.height ?: 0)
            b?.recycle()
            return bitmapOf(width, height, Bitmap.Config.ARGB_8888)
                .also { source = it }
        }
    }

    /**
     * [t] drawn on the chart bitmap's grid, then stretched by [sx] and [sy] with bilinear filtering, as GeckoView shows
     * the canvas' bitmap: each device px samples the bitmap at its center, `(i + 0.5) / s - 0.5` bitmap px. Done here,
     * not by drawing the bitmap scaled with a filtering paint, because Skia draws a scaled bitmap whose bounds round to
     * its own size unfiltered, as a sprite (`SkTreatAsSprite`): a label 80 px wide near the canvas' start moves 0.004 px
     * and would stay sharp where GeckoView's whole 958 px bitmap is filtered. A label is one color, so only its coverage
     * (alpha) is resampled. Device px, from the chart's origin.
     */
    private fun rasterize(t: ChartScene.Text, sx: Float, sy: Float, scratch: LabelScratch): StretchedLabel? {
        val textPaint = scratch.paint
        textPaint.setLabel(t)
        val text = t.drawn
        if (text.isEmpty()) return null
        val by = ChartView.baselineY(t.cy, t.size, density)
        val width = textPaint.measureText(text)
        val start = when (t.align) { Paint.Align.CENTER -> t.x - width / 2f; Paint.Align.RIGHT -> t.x - width; else -> t.x }
        val fm = textPaint.primaryMetrics()
        // Room for overhangs past the advances (an italic or a "j"'s hook) and for the filter's neighbor on each side.
        val pad = 2 + ceil(t.size * density * 0.25f).toInt()
        val x0 = floor(start * density).toInt() - pad
        val y0 = floor((by + fm.top) * density).toInt() - pad
        val x1 = ceil((start + width) * density).toInt() + pad
        val y1 = ceil((by + fm.bottom) * density).toInt() + pad
        if (x1 <= x0 || y1 <= y0) return null
        val sw = x1 - x0
        val sh = y1 - y0
        // Drawn into the scratch bitmap's top-left corner (cleared), and read back from there.
        val c = Canvas(scratch.source(sw, sh))
        // The same transform as the unstretched path's, moved by whole px: the same glyphs on the same grid.
        c.translate(-x0.toFloat(), -y0.toFloat())
        c.scale(density, density)
        c.drawText(text, t.x, by, textPaint)
        if (scratch.src.size < sw * sh) scratch.src = IntArray(sw * sh)
        val px = scratch.src
        scratch.source!!.getPixels(px, 0, sw, 0, 0, sw, sh)
        val dx0 = floor(x0 * sx).toInt()
        val dy0 = floor(y0 * sy).toInt()
        val dw = ceil((x0 + sw) * sx).toInt() - dx0
        val dh = ceil((y0 + sh) * sy).toInt() - dy0
        if (scratch.out.size < dw * dh) scratch.out = IntArray(dw * dh)
        val out = scratch.out
        val rgb = t.color and 0xFFFFFF
        fun alpha(x: Int, y: Int): Float = if (x < 0 || y < 0 || x >= sw || y >= sh) 0f else (px[y * sw + x] ushr 24).toFloat()
        // A column's sample is the same on every row: worked out once a column, by the same arithmetic.
        if (scratch.columns.size < dw) {
            scratch.columns = IntArray(dw)
            scratch.columnFractions = FloatArray(dw)
        }
        val cols = scratch.columns
        val colFractions = scratch.columnFractions
        for (i in 0 until dw) {
            val u = (dx0 + i + 0.5f) / sx - 0.5f - x0
            val iu = floor(u).toInt()
            cols[i] = iu
            colFractions[i] = u - iu
        }
        for (j in 0 until dh) {
            val v = (dy0 + j + 0.5f) / sy - 0.5f - y0
            val iv = floor(v).toInt()
            val fv = v - iv
            for (i in 0 until dw) {
                val iu = cols[i]
                val fu = colFractions[i]
                val a = (alpha(iu, iv) * (1 - fu) + alpha(iu + 1, iv) * fu) * (1 - fv) +
                    (alpha(iu, iv + 1) * (1 - fu) + alpha(iu + 1, iv + 1) * fu) * fv
                val ai = Math.round(a).coerceIn(0, 255)
                out[j * dw + i] = if (ai == 0) 0 else (ai shl 24) or rgb
            }
        }
        val bitmap = android.graphics.Bitmap.createBitmap(out, dw, dh, android.graphics.Bitmap.Config.ARGB_8888)
        return StretchedLabel(bitmap, dx0, dy0)
    }
}
