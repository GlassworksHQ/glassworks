/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.NinePatch
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.CssShadow
import dev.glassworks.platform.Platform
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One layer of a CSS `box-shadow`, its lengths in CSS px. */
internal data class BoxShadow(val dx: Float, val dy: Float, val blur: Float, val spread: Float, val color: Int) {
    /** An elevation has neither a ring round the card nor a color: its shade is a dark one. */
    val pastElevation: Boolean get() = spread > 0f || maxOf(Color.red(color), Color.green(color), Color.blue(color)) > DARK

    private companion object {
        const val DARK = 0x40
    }
}

/**
 * The `box-shadow` of a card nothing fills (#3533), or a dialog ([dev.glassworks.engine.vitro.cards.DialogShadow]), as CSS
 * draws it: only outside the border box, so nothing of it shows through the card or a fading dialog. An Android elevation
 * casts none there, for it's as strong as the card's fill. So the shape stays out of sight and only its shadow is drawn in
 * place.
 *
 * A card's blurred one, whose corners are [radiusPx] round, is worked out once, on a bitmap of its corners and a strip of each side, and every frame after
 * that only copies it ([Tile]), however wide the blur (#4391): a dashboard of soft shadows scrolls without blurring any. Cards
 * with the same shadow share one, for as long as one of them has it. A [small] one is kept outside [MOST_TOGETHER], as before
 * the wide ones were; a resizing box with [settle] draws in place until its size settles, and [lowMemory] drops all tiles.
 * A wide one is kept while all of them take at most [MOST_TOGETHER]: it takes the place of
 * those not drawn for a while ([RESTED_MS]), or is drawn in place.
 * A wide one of a single color, as nearly every shadow is, takes a byte a px. One that would take more than [MOST_BYTES] is kept layer
 * by layer, a wide one at a half or a quarter of its size ([soft]): a blur that wide has nothing finer in it, while a thin line
 * beside it stays sharp.
 *
 * The `inset` layers are drawn by one of their own ([inside], #4097): what's round a hole in the box, which the offset moves and the
 * spread makes smaller, inside the box alone.
 */
internal class BoxShadows(
    private val layers: List<BoxShadow>, private val dp: Float, radiusPx: Float? = Float.POSITIVE_INFINITY, private val soft: Boolean = false,
    private val inside: Boolean = false, private val keep: Boolean = false,
) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outside = Path()
    private val shape = Path()
    private val corners = FloatArray(8)

    /** One path per sharp layer. The style belongs to this BoxShadows, but the box and its radii can change in place. */
    private class Rings(layers: List<BoxShadow>) {
        private val bounds = RectF()
        private val last = FloatArray(8)
        val paths = Array(layers.size) { if (layers[it].blur == 0f) Path() else null }

        fun matches(box: RectF, radii: FloatArray): Boolean {
            if (box == bounds && radii.contentEquals(last)) return true
            bounds.set(box)
            radii.copyInto(last, endIndex = 8)
            return false
        }
    }

    private val rings = if (layers.any { it.blur == 0f }) Rings(layers) else null
    private val rect = RectF()

    /** How far past the box the shadows show, px. */
    internal val reach = layers.maxOfOrNull { l -> (l.spread + 1.5f * l.blur + maxOf(abs(l.dx), abs(l.dy))) * dp }?.let { (ceil(it).toInt() + 1).coerceAtLeast(0) } ?: 0

    /** How far past a corner's curve that corner is felt along a straight side, px. */
    private val cornerReach = maxOf(
        reach,
        layers.maxOfOrNull { l -> (1.5f * l.blur + maxOf(abs(l.dx), abs(l.dy)) + (-l.spread).coerceAtLeast(0f)) * dp }?.let { ceil(it).toInt() + 1 } ?: 0,
    )

    /** How far a tile goes past its box. */
    private val margin = if (inside) 0 else reach

    private val blurred = layers.any { it.blur > 0f }

    /** Below Android 9 a sharp one is copied too: a hardware canvas there cuts a path without smoothing its edge. */
    private val kept = (blurred || !Platform.hasHardwareShapeShadows) && radiusPx != Float.POSITIVE_INFINITY

    /**
     * Whether it shows on this panel's screen: Android has no blur of its own there before 9. A copy needs none, but what a wide
     * one costs on such a panel hasn't been measured, so only a small one shows there (#4418), or of several layers the sharp ones.
     */
    val shows: Boolean get() = Platform.hasHardwareShapeShadows || !blurred || small || softOnAnyCorner || sharp != null

    private fun smallAt(radius: Float) = kept && (2L * ceil(radius).toInt() + 2L * cornerReach + 2L * margin + 3).let { side -> side * side * 4 <= SMALL_BYTES }

    /** One whose bitmap takes at most [SMALL_BYTES] with four bytes a px. */
    private val small = radiusPx != null && smallAt(radiusPx)

    /** One with a small blur, round corners whose size only the card's says: a large bitmap is then the corners', not the blur's. */
    private val softOnAnyCorner = radiusPx == null && smallAt(0f)

    /** What shows of the layers where a panel can't blur all of them: those without a blur, if any is past the box's edge. */
    private val sharp: BoxShadows? = if (Platform.hasHardwareShapeShadows || !blurred) null
        else layers.filter { it.blur == 0f && (it.spread > 0f || it.dx != 0f || it.dy != 0f) }.takeIf { it.isNotEmpty() }?.let { BoxShadows(it, dp, radiusPx, inside = inside) }

    /**
     * The layers' one color, opaque, which a tile of nothing but alpha is painted in; null when they differ, and for a [small] one,
     * which is worked out and drawn as it was before the wide ones were kept too (#4391).
     */
    private val tint: Int? = if (small && !soft) null else layers.map { it.color or OPAQUE }.distinct().singleOrNull()

    /**
     * What a tile is copied with, unfiltered but for a [soft] one, which is drawn larger than it is. Said here, as a new Paint filters
     * bitmaps by itself from Android 10 on: with one, a page of small shadows scrolled worse than without, for the same picture (Shelly
     * Wall Display XL, 2026-12-25; why isn't known).
     */
    private val copy = Paint().apply { isFilterBitmap = soft }
    private val from = Rect()
    private val to = RectF()
    private var tile: Tile? = null

    /** The layers one by one, when they're too big together: each with how much smaller it's kept, 0 when even that is too big. */
    private var parts: List<Pair<BoxShadows, Int>>? = null
    private var partsRadius = -1f

    /** The bytes of the largest tile a card with corners of [radius] px needs. */
    private fun bytes(radius: Float): Long =
        (2L * (ceil(radius).toInt() + cornerReach + margin) + 1).let { it * it * if (tint != null) 1 else 4 }

    /** The bytes of the actual tile for a box clamped to [w] x [h] px. */
    private fun tileBytes(w: Int, h: Int): Long = (w + 2L * margin) * (h + 2L * margin) * if (tint != null) 1 else 4

    private fun partsFor(radius: Float): List<Pair<BoxShadows, Int>>? {
        if (soft || radius == partsRadius) return parts
        partsRadius = radius
        parts = if (bytes(radius) <= MOST_BYTES) null else run {
            // Single-color all-blurred shadows (such as dialogs at high density) keep one combined downscaled tile so
            // alpha < 1 copies directly without a saveLayerAlpha pass.
            if (tint != null && blurred) {
                for (by in intArrayOf(2, 4)) {
                    if (layers.all { it.blur * dp / 2f / by >= FINEST }) {
                        val combined = BoxShadows(layers, dp / by, radius / by, soft = true, inside = inside, keep = keep)
                        if (combined.bytes(radius / by) <= MOST_BYTES) return@run listOf(combined to by)
                    }
                }
            }
            layers.asReversed().map { l ->
                val alone = BoxShadows(listOf(l), dp, radius, inside = inside, keep = keep)
                if (alone.bytes(radius) <= MOST_BYTES) return@map alone to 1
                for (by in intArrayOf(2, 4)) {
                    val smaller = BoxShadows(listOf(l), dp / by, radius / by, soft = true, inside = inside, keep = keep)
                    if (l.blur * dp / 2f / by >= FINEST && smaller.bytes(radius / by) <= MOST_BYTES) return@map smaller to by
                }
                alone to 0
            }
        }
        return parts
    }

    private fun drawParts(canvas: Canvas, box: RectF, radii: FloatArray, parts: List<Pair<BoxShadows, Int>>, alpha: Float = 1f, filter: Boolean = false) {
        for ((part, by) in parts) {
            if (by == 0) part.paint(canvas, box, radii)
            if (by == 1) part.draw(canvas, box, radii, alpha = alpha, filter = filter)
            if (by <= 1) continue
            val saved = canvas.save()
            clip(canvas, box, radii)
            canvas.scale(by.toFloat(), by.toFloat())
            part.draw(canvas, RectF(box.left / by, box.top / by, box.right / by, box.bottom / by), FloatArray(8) { radii[it] / by }, alpha = alpha, filter = true)
            canvas.restoreToCount(saved)
        }
    }

    /** The size and corner radius a tile was last asked for ([draw]), and when the box changed them. */
    private var lastW = 0
    private var lastH = 0
    private var lastRadius = -1f
    private var changedAt = -SETTLED_MS

    /**
     * Around [box], whose corners are [radii] (x and y of each, clockwise from the top left). A box that has another size
     * than the last time may be growing or shrinking, with a tile of its own for each size: with [settle], the shadow is then drawn
     * in place until the size has stayed for [SETTLED_MS], and [settle] is asked to have it drawn once more after that.
     * [only] in there, when given, and nothing in [except]. With an [alpha] the copies are paler; a layer is only for what's painted.
     */
    fun draw(canvas: Canvas, box: RectF, radii: FloatArray, only: RectF? = null, except: List<RectF> = emptyList(), alpha: Float = 1f, filter: Boolean = false, settle: (() -> Unit)? = null) {
        if (reach == 0) return // smaller than the box, all of it is under it, or, inside, a hole larger than the box
        fade = alpha
        if (only == null && except.isEmpty()) return drawIn(canvas, box, radii, settle, null, filter)
        val all = RectF(box).apply { inset(-reach.toFloat(), -reach.toFloat()) }
        if (only != null && !all.intersect(only)) return
        drawIn(canvas, box, radii, settle, without(all, except), filter)
    }

    /** How strong it's drawn now ([draw]). */
    private var fade = 1f

    private fun drawIn(canvas: Canvas, box: RectF, radii: FloatArray, settle: (() -> Unit)?, parts: List<RectF>?, filter: Boolean) {
        if (parts == null || copies(canvas, box, radii, filter)) return copyOrPaint(canvas, box, radii, settle, parts, filter)
        // Not a copy, whose pieces are cut to size: cut by the canvas.
        faded(canvas, box) { cutTo(canvas, parts) { copyOrPaint(canvas, box, radii, settle, null, filter) } }
    }

    private fun paintIn(canvas: Canvas, box: RectF, radii: FloatArray, parts: List<RectF>?) = faded(canvas, box) {
        if (parts == null) paint(canvas, box, radii) else cutTo(canvas, parts) { paint(canvas, box, radii) }
    }

    /** What [draw] draws round [box], as pale as [fade] says, as one picture: on a layer no larger than the shadow. */
    private inline fun faded(canvas: Canvas, box: RectF, draw: () -> Unit) {
        val pale = fade
        if (pale >= 1f) return draw()
        fade = 1f
        val saved = canvas.saveLayerAlpha(box.left - reach, box.top - reach, box.right + reach, box.bottom + reach, (pale * 255f + 0.5f).toInt())
        draw()
        canvas.restoreToCount(saved)
        fade = pale
    }

    private inline fun cutTo(canvas: Canvas, parts: List<RectF>, draw: () -> Unit) {
        for (p in parts) {
            val saved = canvas.save()
            canvas.clipRect(p)
            draw()
            canvas.restoreToCount(saved)
        }
    }

    /**
     * How strong the shadow of a card at [box] is at most on another at [on], from 0 to 1: by its straight sides, whose blur is a
     * Gauss one, so a corner comes out a little stronger than it is.
     */
    fun strength(box: RectF, on: RectF): Float = layers.maxOfOrNull { l ->
        val by = l.spread * dp
        val sigma = (l.blur * dp / 2f).coerceAtLeast(0.01f)
        // How far [on] reaches into the shadow, or stays away from it.
        val x = minOf(on.right - (box.left + l.dx * dp - by), box.right + l.dx * dp + by - on.left)
        val y = minOf(on.bottom - (box.top + l.dy * dp - by), box.bottom + l.dy * dp + by - on.top)
        Color.alpha(l.color) / 255f * upTo(x / sigma) * upTo(y / sigma)
    } ?: 0f

    /** Pre-builds the shared clamped tile for uniform [radiusPx] corners so the first animation frame only copies. */
    fun warmUp(radiusPx: Float) {
        if (!kept || !blurred || !Platform.hasHardwareShapeShadows) return
        val radii = FloatArray(8) { radiusPx }
        val corner = ceil(radiusPx).toInt() + cornerReach
        val side = 2 * corner + 1
        if (tileBytes(side, side) > MOST_BYTES) {
            partsFor(radiusPx)?.forEach { (part, by) -> if (by > 0) part.warmUp(radiusPx / by) }
            return
        }
        val key = TileKey(layers, dp, soft, small && !soft, side, side, radii.toList(), inside)
        val cached = tile?.takeIf { !it.dropped && it.key == key }
        if (cached != null && tiles[key]?.get() === cached) return
        tile(key, must = true)?.also {
            it.lastDrawn = SystemClock.uptimeMillis()
            tile = it
        }
    }

    /** Whether the tile for [radiusPx] is already cached in [tiles] and not dropped. */
    fun hasTile(radiusPx: Float): Boolean {
        if (!kept || !blurred) return false
        val corner = ceil(radiusPx).toInt() + cornerReach
        val side = 2 * corner + 1
        if (tileBytes(side, side) > MOST_BYTES) {
            val p = partsFor(radiusPx) ?: return false
            return p.all { (part, by) -> by > 0 && part.hasTile(radiusPx / by) }
        }
        val key = TileKey(layers, dp, soft, small && !soft, side, side, List(8) { radiusPx }, inside)
        return tiles[key]?.get()?.dropped == false
    }

    private fun copyOrPaint(canvas: Canvas, box: RectF, radii: FloatArray, settle: (() -> Unit)?, parts: List<RectF>?, filter: Boolean) {
        if (box.isEmpty) return
        val live = live(canvas)
        if (!live && !fits(radii)) {
            if (!blurred) return paintIn(canvas, box, radii, parts)
            sharp?.let { it.fade = fade; it.copyOrPaint(canvas, box, radii, null, parts, filter) }
            return
        }
        // At a fraction of a px an unfiltered copy would be moved to whole ones.
        if (!kept || live && !blurred || live && !soft && !filter && !(whole(box.left) && whole(box.top) && whole(box.right) && whole(box.bottom))) return paintIn(canvas, box, radii, parts)
        val maxRadius = radii.max()
        val corner = ceil(maxRadius).toInt() + cornerReach
        val w = min(box.width().roundToInt().coerceAtLeast(1), 2 * corner + 1)
        val h = min(box.height().roundToInt().coerceAtLeast(1), 2 * corner + 1)
        val now = SystemClock.uptimeMillis()
        val changed = lastW != 0 && (w != lastW || h != lastH || maxRadius != lastRadius)
        if (changed) changedAt = now
        lastW = w
        lastH = h
        lastRadius = maxRadius
        if (live && !soft && settle != null && now - changedAt < SETTLED_MS) {
            if (changed) settle()
            return paintIn(canvas, box, radii, parts)
        }
        if (tileBytes(w, h) > MOST_BYTES) partsFor(radii.max())?.let { p ->
            return if (p.size == 1 && p[0].second > 0) drawParts(canvas, box, radii, p, fade, filter)
            else faded(canvas, box) { drawParts(canvas, box, radii, p, 1f, filter) }
        }
        val t = tile?.takeIf { !it.dropped && it.key.width == w && it.key.height == h && it.key.radii == radii.asList() }
            ?: tile(TileKey(layers, dp, soft, small && !soft, w, h, radii.toList(), inside), must = !live || small || keep)?.also { tile = it }
            ?: return paintIn(canvas, box, radii, parts)
        t.lastDrawn = now
        val bitmap = t.bitmap ?: return
        copy.isFilterBitmap = soft || filter
        copy.color = tint ?: OPAQUE
        if (fade < 1f) copy.alpha = (fade * 255f + 0.5f).toInt()
        val with = if (tint == null && !soft && !filter && fade >= 1f) null else copy
        // The middle px of a side stands for all of it: what's past the corners is the same along it.
        val midX = margin + w / 2
        val midY = margin + h / 2
        if (patches && !inside && tint == null && !soft) return patch(canvas, t.patch(midX, midY) ?: return, box, with, parts)
        val right = box.right - (w - w / 2 - 1)
        val bottom = box.bottom - (h - h / 2 - 1)
        for (row in 0..2) for (col in 0..2) {
            // The middle is under the card, and an inset shadow only gets there in a card too small for its reach.
            if (row == 1 && col == 1 && (!inside || w == 2 * corner + 1 && h == 2 * corner + 1)) continue
            when (col) {
                0 -> { from.left = 0; from.right = midX; to.left = box.left - margin; to.right = box.left + w / 2 }
                1 -> { from.left = midX; from.right = midX + 1; to.left = box.left + w / 2; to.right = right }
                else -> { from.left = midX + 1; from.right = bitmap.width; to.left = right; to.right = box.right + margin }
            }
            when (row) {
                0 -> { from.top = 0; from.bottom = midY; to.top = box.top - margin; to.bottom = box.top + h / 2 }
                1 -> { from.top = midY; from.bottom = midY + 1; to.top = box.top + h / 2; to.bottom = bottom }
                else -> { from.top = midY + 1; from.bottom = bitmap.height; to.top = bottom; to.bottom = box.bottom + margin }
            }
            if (!from.isEmpty && !to.isEmpty) copy(canvas, bitmap, with, parts)
        }
    }

    /** The same as the copies below in one step, for each of [parts] or for all of it. */
    private fun patch(canvas: Canvas, patch: NinePatch, box: RectF, with: Paint?, parts: List<RectF>?) {
        to.set(box.left - reach, box.top - reach, box.right + reach, box.bottom + reach)
        patch.paint = with
        if (parts == null) return patch.draw(canvas, to)
        for (p in parts) {
            if (!RectF.intersects(p, to) || box.contains(p)) continue
            val saved = canvas.save()
            canvas.clipRect(p)
            patch.draw(canvas, to)
            canvas.restoreToCount(saved)
        }
    }

    /** Copies [from] of [bitmap] to [to], or what of that is in [parts]. */
    private fun copy(canvas: Canvas, bitmap: Bitmap, with: Paint?, parts: List<RectF>?) {
        if (parts == null) return canvas.drawBitmap(bitmap, from, to, with)
        for (p in parts) {
            val part = RectF(to)
            if (!part.intersect(p)) continue
            // A piece one px wide is stretched; the others are as large as their place, and never past the picture, however that's rounded.
            val src = Rect(from)
            if (from.width() > 1) { src.left += (part.left - to.left).roundToInt(); src.right = src.left + part.width().roundToInt() }
            if (from.height() > 1) { src.top += (part.top - to.top).roundToInt(); src.bottom = src.top + part.height().roundToInt() }
            if (src.intersect(from)) canvas.drawBitmap(bitmap, src, part, with)
        }
    }

    /** Whether [canvas] can draw any shadow in place, however it's blurred. */
    private fun live(canvas: Canvas) = Platform.hasHardwareShapeShadows || !canvas.isHardwareAccelerated

    /** Whether one with corners of [radii] is copied on a panel that can't blur it in place. */
    private fun fits(radii: FloatArray) = small || softOnAnyCorner && bytes(radii.max()) <= MOST_BYTES

    /** Whether [draw] copies a tile without falling back to [paintIn]. */
    private fun copies(canvas: Canvas, box: RectF, radii: FloatArray, filter: Boolean): Boolean {
        val corner = ceil(radii.max()).toInt() + cornerReach
        val w = min(box.width().roundToInt().coerceAtLeast(1), 2 * corner + 1)
        val h = min(box.height().roundToInt().coerceAtLeast(1), 2 * corner + 1)
        return kept && !soft && (filter || whole(box.left) && whole(box.top) && whole(box.right) && whole(box.bottom)) &&
            (tileBytes(w, h) <= MOST_BYTES || partsFor(radii.max()) == null) &&
            (if (live(canvas)) blurred else fits(radii))
    }

    private fun whole(px: Float) = px == floor(px)

    /** The one cards share for [key], or a new one; null when there's no room for it, unless it [must] be, or no memory. */
    private fun tile(key: TileKey, must: Boolean): Tile? {
        tiles[key]?.get()?.let { return it }
        val (w, h) = key.width + 2 * margin to key.height + 2 * margin
        val now = SystemClock.uptimeMillis()
        if (now < noneBefore || !roomFor(w * h * if (tint != null) 1 else 4) && !must) return null
        val bitmap = try {
            val work = bitmapOf(w, h, if (tint != null) Bitmap.Config.ALPHA_8 else Bitmap.Config.ARGB_8888)
            paint(Canvas(work), RectF(margin.toFloat(), margin.toFloat(), (margin + key.width).toFloat(), (margin + key.height).toFloat()), key.radii.toFloatArray())
            // One that could still change is held for each copy of it in every frame by HWUI, and a page has thousands ([CardShadows]).
            work.copy(work.config!!, false)?.also { work.recycle() } ?: work
        } catch (_: OutOfMemoryError) {
            // Drawn in place, it needs none. Not tried again in every frame. Below Android 9 a hardware canvas blurs nothing: it's missing until then.
            noneBefore = now + NO_MEMORY_MS
            return null
        }
        bitmap.prepareToDraw()
        made++
        return Tile(key, bitmap).also { tiles[key] = WeakReference(it) }
    }

    /**
     * What a [Tile] is of: the shadow, and the box it's round, no longer or taller than its corners need. [small] says whether it has its
     * colors or only alpha ([tint]): cards of one size can differ in that, as it goes by the radius they ask for, not the one drawn.
     */
    internal data class TileKey(val layers: List<BoxShadow>, val dp: Float, val soft: Boolean, val small: Boolean, val width: Int, val height: Int, val radii: List<Float>, val inside: Boolean = false)

    /** The shadow round a box of [key]'s size, with nothing inside it, unless it's [soft]: what's drawn cuts that. */
    internal class Tile(val key: TileKey, bitmap: Bitmap) {
        var bitmap: Bitmap? = bitmap
            private set
        val dropped: Boolean get() = bitmap == null

        /** When a card last recorded it ([SystemClock.uptimeMillis]). */
        var lastDrawn = 0L

        /** Gives the bitmap up. A card that still has it makes another when it's next drawn. */
        fun drop() {
            bitmap = null
            patch = null
        }

        private var patch: NinePatch? = null

        /** The bitmap as one that stretches at the px [midX] and [midY], with nothing in the middle. */
        fun patch(midX: Int, midY: Int): NinePatch? = patch ?: bitmap?.let { b ->
            b.density = Bitmap.DENSITY_NONE // else it's scaled to the canvas's
            NinePatch(b, chunk(midX, midY)).also { patch = it }
        }

        /** What aapt makes of a nine-patch's frame (Res_png_9patch): where it stretches, and that only the middle of its nine parts is empty. */
        private fun chunk(midX: Int, midY: Int): ByteArray = ByteBuffer.allocate(84).order(ByteOrder.nativeOrder()).apply {
            put(1).put(2).put(2).put(9)
            repeat(7) { putInt(0) } // where the lists are, worked out as it's read, and no padding
            putInt(midX).putInt(midX + 1).putInt(midY).putInt(midY + 1)
            for (part in 0 until 9) putInt(if (part == 4) 0 else 1) // empty, or of no one color
        }.array()
    }

    /** Works the shadows out and paints them. */
    internal fun paint(canvas: Canvas, box: RectF, radii: FloatArray) {
        // The first layer is on top.
        val same = rings?.matches(box, radii) == true
        for (index in layers.lastIndex downTo 0) {
            val l = layers[index]
            val ring = rings?.paths?.get(index)
            if (ring != null) {
                paint.color = l.color
                paint.clearShadowLayer()
                if (same) {
                    canvas.drawPath(ring, paint)
                    continue
                }
                ring.rewind()
            }
            if (inside) {
                paintInside(canvas, box, radii, l, ring)
                continue
            }
            val spread = l.spread * dp
            val dx = l.dx * dp
            val dy = l.dy * dp
            // A CSS blur radius is twice the deviation; Android's shadow radius r is a deviation of 0.57735 r + 0.5.
            val sigma = (l.blur * dp / 2f).let { if (canvas.isHardwareAccelerated || small && !soft || !kept || radii.all { r -> r + spread <= 0f }) it else softwareSigma(it) }
            if (sigma > 0f) {
                rect.set(box)
                rect.inset(-spread, -spread)
                if (rect.isEmpty) continue
                rect.offset(-AWAY, 0f)
                paint.color = Color.BLACK
                paint.setShadowLayer(((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.1f), AWAY + dx, dy, l.color)
            } else {
                // GeckoView snaps the two edges separately. At 1.5x a 3 px ring reaches 4 px up and 5 down.
                rect.set(
                    floor(box.left + dx - spread + 0.5f), floor(box.top + dy - spread + 0.5f),
                    floor(box.right + dx + spread + 0.5f), floor(box.bottom + dy + spread + 0.5f),
                )
                if (rect.isEmpty) continue
            }
            shape.reset()
            for (i in corners.indices) corners[i] = spreadRadius(radii[i], spread)
            shape.addRoundRect(rect, corners, Path.Direction.CW)
            drawLayer(canvas, box, radii, ring)
        }
    }

    /** An `inset` layer: all but a hole the size of [box]. */
    private fun paintInside(canvas: Canvas, box: RectF, radii: FloatArray, l: BoxShadow, ring: Path?) {
        val spread = l.spread * dp
        val sigma = (l.blur * dp / 2f).let { if (canvas.isHardwareAccelerated) it else softwareSigma(it) }
        // A sharp edge moves by whole px, as the panel's browser has it: 1 px at 1.5x is 2 at the top and 1 at the bottom.
        val dx = if (sigma > 0f) l.dx * dp else floor(l.dx * dp + 0.5f)
        val dy = if (sigma > 0f) l.dy * dp else floor(l.dy * dp + 0.5f)
        val away = if (sigma > 0f) AWAY else 0f
        shape.reset()
        // Far enough past the box, and past a hole that a negative spread makes larger than it, that the outer edge's own blur doesn't show in it.
        val past = 3f * l.blur * dp + abs(dx) + abs(dy) + (-spread).coerceAtLeast(0f) + 2f
        shape.addRect(box.left - past - away, box.top - past, box.right + past - away, box.bottom + past, Path.Direction.CW)
        rect.set(box)
        rect.inset(spread, spread)
        rect.offset(if (sigma > 0f) -away else dx, if (sigma > 0f) 0f else dy)
        if (rect.width() > 0f && rect.height() > 0f) {
            for (i in corners.indices) corners[i] = if (spread < 0f) spreadRadius(radii[i], -spread) else (radii[i] - spread).coerceAtLeast(0f)
            shape.addRoundRect(rect, corners, Path.Direction.CCW)
        }
        if (sigma > 0f) {
            paint.color = Color.BLACK
            paint.setShadowLayer(((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.1f), away + dx, dy, l.color)
        }
        drawLayer(canvas, box, radii, ring)
    }

    /** Draw both edges of a sharp ring in one path. A hardware clip leaves steps along the card's corners. */
    private fun drawLayer(canvas: Canvas, box: RectF, radii: FloatArray, ring: Path?) {
        if (ring != null) {
            outside.reset()
            outside.fillType = Path.FillType.WINDING
            outside.addRoundRect(box, radii, Path.Direction.CW)
            // An offset ring can cross the card. Cut it only when preparing this geometry.
            if (ring.op(shape, outside, if (inside) Path.Op.INTERSECT else Path.Op.DIFFERENCE)) canvas.drawPath(ring, paint)
            return
        }
        val saved = canvas.save()
        if (!soft) clip(canvas, box, radii)
        canvas.drawPath(shape, paint)
        canvas.restoreToCount(saved)
    }

    /** Leaves only what's outside the box, or [inside] it. */
    private fun clip(canvas: Canvas, box: RectF, radii: FloatArray) {
        outside.reset()
        outside.addRoundRect(box, radii, Path.Direction.CW)
        outside.fillType = if (inside) Path.FillType.WINDING else Path.FillType.INVERSE_WINDING
        canvas.clipPath(outside)
    }

    companion object {
        /** What's left of [all] when [cuts] are taken out, in pieces that don't overlap. */
        internal fun without(all: RectF, cuts: List<RectF>): List<RectF> = cuts.fold(listOf(all)) { left, cut -> left.flatMap { it.without(cut) } }

        private fun RectF.without(cut: RectF): List<RectF> {
            if (!RectF.intersects(this, cut)) return listOf(this)
            val (t, b) = maxOf(top, cut.top) to minOf(bottom, cut.bottom)
            return listOf(RectF(left, top, right, t), RectF(left, b, right, bottom), RectF(left, t, cut.left, b), RectF(cut.right, t, right, b)).filterNot { it.isEmpty }
        }

        /** The most one tile takes. */
        private const val MOST_BYTES = 512L * 1024

        /** The most all of them take. */
        internal const val MOST_TOGETHER = 6L * 1024 * 1024

        /** [MOST_TOGETHER], or a test's. */
        internal var mostTogether = MOST_TOGETHER

        /**
         * How long after it was last drawn a tile can be dropped for another. Drawn means recorded: a card that stands still, or only
         * scrolls, isn't. Its tile can go while it's on screen, which does no harm: what's recorded keeps the bitmap until the card is
         * drawn again. Until then more than [MOST_TOGETHER] can be held.
         */
        internal const val RESTED_MS = 60_000L

        /** How long after its last change a box's size counts as final ([draw]). */
        internal const val SETTLED_MS = 100L

        /** How long after there was no memory for a tile none is tried. */
        internal const val NO_MEMORY_MS = 10_000L
        internal var noneBefore = 0L

        /** Makes a tile's bitmap, or a test's stand-in. */
        internal var bitmapOf: (Int, Int, Bitmap.Config) -> Bitmap = { w, h, config -> Bitmap.createBitmap(w, h, config) }

        /** The most a [small] one takes. */
        private const val SMALL_BYTES = 256 * 1024L

        /** The least deviation, px, a tile kept smaller still shows as a blur when it's drawn at its size. */
        private const val FINEST = 3f

        /** The shadows cards have now, for the next card with the same one. The cards hold them. */
        internal val tiles = HashMap<TileKey, WeakReference<Tile>>()

        /** Drops every cached shadow tile on low memory; live views rebuild on their next draw. */
        internal fun lowMemory() {
            for (ref in tiles.values) ref.get()?.drop()
            tiles.clear()
        }

        /**
         * Whether [bytes] more fit, once the tiles drawn longest ago are dropped. Never one drawn within [RESTED_MS]: a view with
         * more of them than fit would drop and make them in a circle while it scrolls.
         */
        private fun roomFor(bytes: Int): Boolean {
            tiles.values.removeAll { it.get()?.dropped != false }
            val held = tiles.values.mapNotNull { it.get() }
            var most = held.sumOf { (it.bitmap?.byteCount ?: 0).toLong() } + bytes
            val rested = SystemClock.uptimeMillis() - RESTED_MS
            for (t in held.filter { it.lastDrawn < rested }.sortedBy { it.lastDrawn }) {
                if (most <= mostTogether) break
                most -= t.bitmap?.byteCount ?: 0
                t.drop()
                tiles.remove(t.key)
            }
            return most <= mostTogether
        }

        /**
         * Whether a kept shadow is drawn as one nine-patch and not as up to eight copies: below Android 10, where a page's shadows have no
         * recording of their own ([CardShadows]) and the render thread goes through all of them for whatever changes on the screen.
         */
        internal var patches = !Platform.hasRenderNode

        /** How many were worked out so far (for tests). */
        internal var made = 0
            private set

        private const val OPAQUE = 0xFF shl 24

        /** The share of a Gauss curve up to [x] deviations: a logistic one, at most 0.01 off. */
        private fun upTo(x: Float): Float = 1f / (1f + kotlin.math.exp(-1.702f * x))

        /** Further than any screen is wide. */
        private const val AWAY = 10_000f

        /**
         * What to ask a software canvas for to get a blur of [sigma] on round corners. Skia blurs those with three box blurs
         * (SkMaskBlurFilter), as wide as the deviation says but in whole px, which comes out up to 9 % narrower or wider than
         * asked: this takes the box whose three passes come nearest to [sigma]. Under 2 px it blurs exactly.
         */
        internal fun softwareSigma(sigma: Float): Float {
            if (sigma < 2f) return sigma
            // The deviation of three passes of an odd box, or of an even one's two and a box one wider.
            fun real(box: Int): Float = sqrt(if (box % 2 == 1) (box * box - 1) / 4f else (2f * (box * box - 1) + box * (box + 2)) / 12f)
            val near = (2 * sigma).roundToInt()
            return (near - 1..near + 1).minBy { abs(real(it) - sigma) } / BOX_PER_SIGMA
        }

        /** Skia's box for a deviation of 1: 3/4 of the square root of 2 pi. */
        private const val BOX_PER_SIGMA = 1.87997f

        /** A corner of the shadow's shape (CSS Backgrounds 3, §6.1.1): a square one stays square, a small one grows less. */
        private fun spreadRadius(r: Float, spread: Float): Float = when {
            spread <= 0f || r >= spread -> (r + spread).coerceAtLeast(0f)
            else -> (1f - r / spread).let { r + spread * (1f - it * it * it) }
        }

        /** A length no panel's screen has room for says no more than this one, and is safe to reckon with. */
        private fun far(px: Float) = px.coerceIn(-FARTHEST, FARTHEST)
        private const val FARTHEST = 4_000f

        /** The outer layers of [css] that show, or the [inset] ones, or null when it isn't one Vitro reads. A color left out is [currentColor], and an em is [em] px, or not read where that's NaN: the font size isn't known. */
        fun parse(css: String?, currentColor: Int, inset: Boolean = false, em: Float = CssLength.HA_ROOT_FONT_PX): List<BoxShadow>? =
            CssShadow.read(css, em)?.mapNotNull { l ->
                val color = l.color ?: currentColor
                val (dx, dy) = l.lengths
                if (Color.alpha(color) == 0 || l.inset != inset) null
                else BoxShadow(far(dx), far(dy), far(l.lengths.getOrElse(2) { 0f }), far(l.lengths.getOrElse(3) { 0f }), color)
            }
    }
}

/**
 * The card's `box-shadow`, [css]: [elevationDp] while something fills the card, else drawn round its corners of [radiusDp]
 * ([BoxShadows]), at the card's own place among its neighbours, as CSS paints it. One the card sets itself ([own]) is
 * drawn over a fill too where an elevation can't look like it ([BoxShadow.pastElevation]): a ring, a glow. [insets]: its `inset`
 * layers are drawn too, inside the card's border. [em]: the card's font size, CSS px.
 */
internal fun CardSurface.castShadow(elevationDp: Float, css: String?, radiusDp: Float, currentColor: Int, dp: Float, own: Boolean = false, insets: Boolean = false, corners: SurfaceCorners? = null, em: Float = CssLength.HA_ROOT_FONT_PX) {
    // What it stands on takes it again before the next frame ([CardShadows]): till then the card keeps its layer.
    val elsewhere = shadowSurface?.shadowElsewhere == true
    shadowSurface?.shadowElsewhere = false
    val was = drawsShadow
    val past = elsewhere || was || elevation > 0f
    val layers = if (elevationDp > 0f) BoxShadows.parse(css, currentColor, em = em)?.takeIf { it.isNotEmpty() } else null
    val within = if (insets) BoxShadows.parse(css, currentColor, inset = true, em = em)?.takeIf { it.isNotEmpty() } else null
    if (background == null && (layers != null || within != null)) background = HaCardDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = radiusDp * dp }
    setCorners(corners)
    // Keep the surface when a button-card puts its picture over it. The pane and the card share its one shadow.
    if (corners != null && layers != null) corners.caster = borderSurface ?: HaCardDrawable().apply { surfaceCorners = corners }
    // Percentage corners need the tile size from layout.
    val radius = if (corners == null) radiusDp * dp else corners.css.maxFixed()?.times(dp)
    shadowSurface?.let { surface ->
        surface.boxShadows = layers?.let { BoxShadows(it, dp, radius) }
        if (own && layers?.any { it.pastElevation } == true) surface.drawOpaqueBoxShadows = true
    }
    // Over gradients, too, on the surface that has the border.
    borderSurface?.insetShadows = within?.let { BoxShadows(it, dp, radius, inside = true) }
    elevation = if (drawsShadow || layers != null && (background as? HaCardDrawable)?.seeThrough == true) 0f else elevationDp * dp
    val now = drawsShadow || elevation > 0f
    if (past != now) {
        // What a row or a hardware layer would cut ([LayerPool.spillsPastCard]): Android's own shadow too.
        if (layerType == View.LAYER_TYPE_HARDWARE && now) setLayerType(View.LAYER_TYPE_NONE, null)
        layerHostSpillChanged()
    }
    if (was != drawsShadow) requestLayout()
}

/** Draws [HaCardDrawable.boxShadows] directly even on an opaque fill (e.g. a sections view's footer). */
internal fun CardSurface.drawOpaqueBoxShadow() {
    val bg = background as? HaCardDrawable ?: return
    if (bg.drawOpaqueBoxShadows) return
    val was = drawsShadow
    bg.drawOpaqueBoxShadows = true
    if (drawsShadow) {
        elevation = 0f
        if (layerType == View.LAYER_TYPE_HARDWARE) setLayerType(View.LAYER_TYPE_NONE, null)
        if (!was) layerHostSpillChanged()
    }
    bg.invalidateSelf()
}

/** Whether the card draws its shadow itself, past its edges ([BoxShadows]). */
internal val CardSurface.drawsShadow: Boolean get() = shadowSurface?.drawsShadow == true

internal val CardSurface.shadowSurface: HaCardDrawable? get() = surfaceCorners?.caster ?: background as? HaCardDrawable

/** Whether anything of the card shows past its edges: its content ([CardSurface.contentSpills]) or its shadow. */
internal val CardSurface.paintsPastEdges: Boolean get() = contentSpills || drawsShadow

/** How many px past its bounds the card's own shadow reaches, 0 when it casts none itself. */
internal val CardSurface.shadowReachPx: Int
    get() = maxOf(
        if (drawsShadow) shadowSurface?.boxShadows?.reach ?: 0 else 0,
        if (elevation > 0f) ceil(elevation * 3f).toInt() else 0,
    )

/**
 * Draws the card's content ([draw]). A shadow the card draws itself is past the outline Android would clip the whole card
 * to, so then only the content is clipped to it, where it reaches the corners ([clips]).
 */
internal inline fun CardSurface.insideShadow(canvas: Canvas, clips: () -> Boolean, draw: () -> Unit) {
    val corners = surfaceCorners
    if (!clipsWithPath || corners != null && contentSpills || !clips()) return draw()
    val saved = canvas.save()
    if (corners != null) corners.clip(canvas, this) else (background as? HaCardDrawable)?.clip(canvas)
    draw()
    canvas.restoreToCount(saved)
}
