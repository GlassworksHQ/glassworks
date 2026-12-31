/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.Log
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.CssRadiusReader
import dev.glassworks.engine.vitro.theme.ResolvedTheme

/**
 * A `border-radius` a theme sets: one to four lengths, from the top left clockwise. A percentage is of the box's width
 * across and of its height down, so its corners are only known once the box is.
 */
internal class CssCorners private constructor(
    /** Each in CSS px or `%`. */
    private val at: CssLength.Box,
    /** Written as several values, alike or not: none of CSS's functions takes such a variable. */
    private val list: Boolean = false,
    private val most: Float = Float.MAX_VALUE,
    private val down: CssLength.Box = at,
) {
    private val all = arrayOf(at.top, down.top, at.right, down.right, at.bottom, down.bottom, at.left, down.left)

    /** The one length every corner has, CSS px; null when they differ, or for a percentage. */
    val even: Float? = at.top.takeIf { !it.isPercent && all.all { c -> c == it } }?.amount?.coerceAtMost(most)

    /** Upper bound in CSS px for a cached shadow tile, unknown before layout with percentages. */
    fun maxFixed(): Float? = if (all.any { it.isPercent }) null else all.maxOf { it.amount }

    /** [even], or NaN: for a view's drawing, which boxes no number. */
    private val one = even ?: Float.NaN

    private var known: FloatArray? = null
    private var knownWidth = 0f
    private var knownHeight = 0f
    private var knownDp = 0f

    /**
     * The corners of a box of [w] by [h] px, as [Path.addRoundRect] takes them, made smaller together where they'd overlap.
     * The last box's are kept: a control draws in one size, frame after frame.
     */
    fun radii(w: Float, h: Float, dp: Float): FloatArray {
        known?.let { if (w == knownWidth && h == knownHeight && dp == knownDp) return it }
        val out = FloatArray(8) { i ->
            val c = all[i]
            minOf(most, if (c.isPercent) c.amount / 100f * (if (i % 2 == 0) w else h) / dp else c.amount) * dp
        }
        fun fit(room: Float, a: Int, b: Int) = (out[a] + out[b]).let { if (it > room) room / it else 1f }
        val scale = minOf(fit(w, 0, 2), fit(h, 3, 5), minOf(fit(w, 4, 6), fit(h, 7, 1)))
        if (scale < 1f) for (i in out.indices) out[i] *= scale
        known = out
        knownWidth = w
        knownHeight = h
        knownDp = dp
        return out
    }

    private var capped: CssCorners? = null

    /** `min(…, [css]px)`, as HA has it for parts of a control: square with several values, as for [alone]. */
    fun atMost(css: Float): CssCorners =
        capped?.takeIf { it.most == css } ?: (if (list) SQUARE else CssCorners(at, most = css)).also { capped = it }

    /** `calc(…)` of it, as HA's switch has it for its knob: a function takes no list, so with several values the box is square. */
    fun alone(): CssCorners = if (list) SQUARE else this

    private var mirror: CssCorners? = null

    /** These corners in a canvas that draws mirrored, where they have to stay as they are: CSS doesn't turn them in a right-to-left page. */
    fun flipped(): CssCorners =
        if (even != null) this else mirror ?: CssCorners(at.mirrored(), list, most, down.mirrored()).also { mirror = it }

    private fun CssLength.Box.mirrored() = CssLength.Box(right, top, left, bottom)

    /** These corners round [box]. Supply [into] to keep the path beyond this draw. */
    fun path(box: RectF, dp: Float, into: Path = scratch): Path = into.apply {
        rewind()
        add(this, box, dp)
    }

    /** Adds [box] with these corners to [path]. */
    fun add(path: Path, box: RectF, dp: Float) {
        val r = one * dp
        if (!r.isNaN()) path.addRoundRect(box, r, r, Path.Direction.CW) else path.addRoundRect(box, radii(box.width(), box.height(), dp), Path.Direction.CW)
    }

    /**
     * Whether [inner] lies completely inside [outer] rounded by these corners (neither past [outer]'s edges nor inside
     * any non-zero corner cutout). When true, intersecting [inner] with this rounded path is a no-op.
     */
    fun contains(inner: RectF, outer: RectF, dp: Float): Boolean =
        contains(inner, outer, radii(outer.width(), outer.height(), dp))

    /**
     * Content-edge corner radii (CSS Backgrounds & Borders §5.3): each outer corner radius minus its adjacent padding,
     * clamped to 0, and squared when either axis of a corner hits 0. Writes into [out] (length 8) and returns whether
     * any corner remains rounded.
     */
    fun insetRadii(w: Float, h: Float, dp: Float, pl: Float, pt: Float, pr: Float, pb: Float, out: FloatArray): Boolean {
        val r = radii(w, h, dp)
        fun pair(i: Int, dx: Float, dy: Float): Boolean {
            val rx = (r[i] - dx).coerceAtLeast(0f)
            val ry = (r[i + 1] - dy).coerceAtLeast(0f)
            if (rx == 0f || ry == 0f) {
                out[i] = 0f
                out[i + 1] = 0f
                return false
            }
            out[i] = rx
            out[i + 1] = ry
            return true
        }
        val tl = pair(0, pl, pt)
        val tr = pair(2, pr, pt)
        val br = pair(4, pr, pb)
        val bl = pair(6, pl, pb)
        return tl || tr || br || bl
    }

    private val scratch by lazy(LazyThreadSafetyMode.NONE) { Path() }

    /** Fills [box] with [paint]. */
    fun draw(canvas: Canvas, box: RectF, dp: Float, paint: Paint) {
        val r = one * dp
        if (!r.isNaN()) canvas.drawRoundRect(box, r, r, paint) else canvas.drawPath(path(box, dp), paint)
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is CssCorners && at == other.at && down == other.down && list == other.list && most == other.most)

    override fun hashCode(): Int {
        var r = at.hashCode()
        r = 31 * r + down.hashCode()
        r = 31 * r + list.hashCode()
        r = 31 * r + most.hashCode()
        return r
    }

    companion object {
        /** Whether [inner] lies completely inside [outer] rounded by [r] (8 radii from [radii] or [insetRadii]). */
        fun contains(inner: RectF, outer: RectF, r: FloatArray): Boolean {
            if (inner.left < outer.left || inner.top < outer.top || inner.right > outer.right || inner.bottom > outer.bottom) return false
            if (r[0] > 0f && r[1] > 0f && inner.left < outer.left + r[0] && inner.top < outer.top + r[1]) return false
            if (r[2] > 0f && r[3] > 0f && inner.right > outer.right - r[2] && inner.top < outer.top + r[3]) return false
            if (r[4] > 0f && r[5] > 0f && inner.right > outer.right - r[4] && inner.bottom > outer.bottom - r[5]) return false
            if (r[6] > 0f && r[7] > 0f && inner.left < outer.left + r[6] && inner.bottom > outer.bottom - r[7]) return false
            return true
        }

        fun of(css: Float): CssCorners = CssLength.Value(css, "px").let { CssCorners(CssLength.Box(it, it, it, it)) }

        val SQUARE = of(0f)

        /**
         * [value] as corners. One the browser can't read makes the box square there and here; null for one that only Vitro
         * can't ([CssRadiusReader]). [emCss] is the size of the text around it.
         */
        fun parse(value: String, emCss: Float): CssCorners? {
            val reader = CssRadiusReader(value, emCss)
            val v = reader.read() ?: return SQUARE
            if (reader.unread) return null
            val across = expand(v)
            return CssCorners(across, list = v.size > 1 || reader.heights != null, down = reader.heights?.let(::expand) ?: across)
        }

        private fun expand(v: List<CssLength.Value>) = when (v.size) {
            1 -> CssLength.Box(v[0], v[0], v[0], v[0])
            2 -> CssLength.Box(v[0], v[1], v[0], v[1])
            3 -> CssLength.Box(v[0], v[1], v[2], v[1])
            else -> CssLength.Box(v[0], v[1], v[2], v[3])
        }
    }
}

/**
 * The one radius, in CSS px, this theme's variable [name] gives all four corners. Null where the theme doesn't set it, and
 * for corners that differ or a percentage, which the log says once.
 */
internal fun ResolvedTheme.evenCorners(name: String): Float? {
    val value = vars[name] ?: return null
    return CssCorners.parse(value, em)?.even.also { if (it == null) UnreadCss.note(name, value) }
}

/** The values of a theme's variables that a browser reads and Vitro doesn't, each told to the log once: which ones to add. */
internal object UnreadCss {
    private val told = HashSet<String>()

    /** Whether this is the first time. */
    @Synchronized
    fun note(name: String, value: String): Boolean =
        (told.size < MOST && told.add("$name: ${value.take(LONG)}")).also { if (it) Log.i("Vitro", "theme: --$name isn't read: ${value.take(LONG)}") }

    private const val MOST = 50
    private const val LONG = 80
}
