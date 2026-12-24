/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import dev.glassworks.platform.Platform
import java.text.Bidi
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Where GeckoView cuts a one-line text with `text-overflow: ellipsis` (MPL-2.0 logic, ported; no code copied), so
 * Vitro's one-line texts keep the characters HA's page keeps. Android's ellipsis decides with float widths, a box of
 * whole px and a "…" whose width `Paint.measureText` rounds up (15 px for 14 px Roboto at 1.5, where Gecko reserves
 * 14.15), so it often keeps one character less than GeckoView, and sometimes shows whole a text GeckoView cuts.
 * #1379 (vitro-gecko-text-advances.md) has the measurements.
 *
 * Gecko works in app units, 60 a CSS px ([appUnitsPerDevPx] a device px). Files and lines at FIREFOX_159_0_RELEASE:
 *  - The font size FreeType gets is in 26.6 fixed point (gfxFT2FontBase.cpp:54-61, `FT_Set_Char_Size`), and each
 *    glyph's unhinted advance is rounded to an app unit (gfxHarfBuzzShaper.cpp:1700-1702). [advances] does the same
 *    with Android's own unhinted glyph widths.
 *  - `letter-spacing` resolves to whole app units once (nsTextFrame.cpp:1959-1973, `ResolveLetterSpacing`), and goes
 *    after each cluster (nsTextFrame.cpp:4118-4143, `GetSpacingInternal`: model 0, `layout.css.letter-spacing.model`'s
 *    default outside Nightly, StaticPrefList.yaml:11183-11189). [advances] adds it so, to glyphs measured without it.
 *  - A line is cut when it ends past the content box by a single app unit (TextOverflow.cpp:539-544,
 *    `lineRect.IEnd > contentArea.IEnd`; only a box that can scroll sideways gets a device px of slack, :529-537).
 *  - The "…" takes its shaped width (TextOverflow.cpp:954-980, `Marker::SetupString` with `MakeEllipsisTextRun`), in
 *    the block's font with no letter spacing.
 *  - A text keeps each cluster whose end is at or before the content edge less the marker (nsTextFrame.cpp:7634-7689,
 *    `MeasureCharClippedText`: `nextAdvance > maxAdvance` stops it).
 *  - When no character is left before the marker, Gecko drops the marker and clips the text at its box instead
 *    (TextOverflow.cpp:602-640, the `retryEmptyLine` pass): [CLIP].
 *  - With no `text-overflow` at all, nothing is cut: the box clips the whole line ([clipEdge], [GeckoCutText.clip]).
 *
 * docs/research/vitro-gecko-text-cut.md has the device run's cases this was checked on.
 *
 * Android still draws the glyphs where it places them; only the choice of what's kept follows Gecko.
 *
 * Since 2026-12-03 a one-line label is cut by Android's own ellipsis instead ([NativeCut]: [GeckoCutText], the entities
 * row's name, the glance card's lines), a character or two off Gecko's at most, at a fraction of the cost. This port
 * still decides where a text wraps and how many lines it takes ([GeckoWrap]), and cuts the lines it breaks, since it
 * has measured them already: that sets a card's height.
 */
internal object GeckoTextCut {
    const val ELLIPSIS = "…"

    /** [keep]'s answer for a text that fits its box: no cut. */
    const val WHOLE = Int.MAX_VALUE

    /** [keep]'s answer for a box too narrow for one character and the "…": the text, clipped, with no marker. */
    const val CLIP = -1

    /** Gecko's app units per CSS px. */
    private const val APP_UNITS_PER_CSS_PX = 60

    /** App units per device px at [density] (nsDeviceContext: `NSToIntRound(AppUnitsPerCSSPixel() / scale)`). */
    fun appUnitsPerDevPx(density: Float): Int = max(1, (APP_UNITS_PER_CSS_PX / density).roundToInt())

    /** [px] (device px) in app units, the nearest, as a fractional CSS box lands in Gecko's layout. */
    fun toAppUnits(px: Float, au: Int): Long = Math.round(px.toDouble() * au)

    /**
     * Where Gecko clips a line in a [box] device px wide box with `overflow: hidden` and no marker, in device px: the
     * box in whole app units, as its frames hold it. Gecko makes such a box a scroll container and clips what's in
     * it at the scroll port, the box inside its border (ScrollContainerFrame.cpp:566-577 `GetScrollPortMargin`,
     * :847-853 `SetScrollPort`, :4063-4065 and :4121-4125, `ClipContainingBlockDescendants` with that rect), and
     * a block whose `text-overflow` is `clip`, the initial value, gets no marker (TextOverflow.cpp:839-850,
     * `CanHaveOverflowMarkers`, and :809-814: `text-overflow` is a reset property, read off the block itself, so an
     * ellipsis on a flex container or a parent block never reaches the text's own block). The whole line is laid out
     * and drawn; the clip cuts it, through a glyph if it falls there.
     */
    fun clipEdge(box: Float, density: Float): Float {
        val au = appUnitsPerDevPx(density)
        return toAppUnits(box, au).toFloat() / au
    }

    /** The size FreeType sets for [px] (device px): 26.6 fixed point, `floor(px * 64 + 0.5) / 64`. */
    fun freetypeSize(px: Float): Float = (floor(px * 64.0 + 0.5) / 64.0).toFloat()

    /**
     * [text]'s advances in app units, one per char (0 for a char inside a cluster), as Gecko measures them with
     * [paint]'s font: at the 26.6 size, each glyph's advance rounded to an app unit, and [paint]'s letter spacing,
     * rounded to an app unit once, after each cluster ([letterSpacing]). Android spreads the spacing in float px over
     * each glyph (half before, half after) and rounds nothing: HA's card header's `-0.012em` at 24 px is -17 app units
     * a character in Gecko, -17.28 in Android's sum.
     */
    fun advances(text: CharSequence, paint: Paint, au: Int): IntArray {
        val n = text.length
        if (n == 0) return IntArray(0)
        // The glyphs alone: the spacing is added as Gecko adds it, below.
        val p = measuring(paint, text).apply { letterSpacing = 0f }
        val w = FloatArray(n)
        p.getTextWidths(text, 0, n, w)
        val spacing = letterSpacing(paint, au)
        return IntArray(n) {
            val glyph = floor(au * w[it].toDouble() / MEASURE_SCALE + 0.5).toInt()
            if (w[it] != 0f) glyph + spacing else glyph
        }
    }

    /**
     * [paint]'s letter spacing in app units, as Gecko resolves a computed `letter-spacing` (`NSToCoordRound`): the em
     * of the font size (not the 26.6 size FreeType draws at), rounded once.
     */
    fun letterSpacing(paint: Paint, au: Int): Int = floor(paint.letterSpacing.toDouble() * paint.textSize * au + 0.5).toInt()

    /**
     * The "…" in app units: shaped in [paint]'s font at the 26.6 size, with no letter spacing. Shaped once per font,
     * size, features and density ([MeasureKey]): every row of a card asks for the same one at every layout.
     */
    fun markerWidth(paint: Paint, au: Int): Int {
        val key = MeasureKey.of(paint, au, ELLIPSIS)
        synchronized(markers) { markers[key] }?.let { return it }
        val p = measuring(paint, ELLIPSIS).apply { letterSpacing = 0f }
        val w = FloatArray(1)
        p.getTextWidths(ELLIPSIS, 0, 1, w)
        val width = floor(au * w[0].toDouble() / MEASURE_SCALE + 0.5).toInt()
        synchronized(markers) { markers[key] = width }
        return width
    }

    /** [markerWidth]'s answers, by what decides them. A dashboard has a handful of fonts and sizes. */
    private val markers = lru<MeasureKey, Int>(64)

    /**
     * [advances], kept for the last few hundred texts and paints asked: for a text that comes back again and again in
     * the same font, as a clock's digits do at every tick (00 to 59, the hours, "AM"). The same answer as [advances],
     * as an array of its own (the caller may change it).
     */
    fun cachedAdvances(text: CharSequence, paint: Paint, au: Int): IntArray {
        val key = MeasureKey.of(paint, au, text.toString())
        synchronized(advanceCache) { advanceCache[key] }?.let { return it.copyOf() }
        val adv = advances(text, paint, au)
        synchronized(advanceCache) { advanceCache[key] = adv.copyOf() }
        return adv
    }

    private val advanceCache = lru<MeasureKey, IntArray>(256)

    private fun <K, V> lru(max: Int): LinkedHashMap<K, V> = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > max
    }

    /**
     * How much of [text] GeckoView shows on one line [box] device px wide, drawn with [paint] at [density]: [WHOLE]
     * when it fits, [CLIP] when not one visible character fits before the "…", else how many chars stay before it.
     */
    fun keep(text: CharSequence, paint: Paint, box: Float, density: Float): Int {
        val au = appUnitsPerDevPx(density)
        // Cached: NativeCut asks again for the same narrow labels at every layout (its two edges).
        val adv = cachedAdvances(text, paint, au)
        return keep(text, adv, toAppUnits(box, au), markerWidth(paint, au))
    }

    /**
     * Gecko clips the visual left edge in an RTL menu. For an embedded English run that
     * keeps its suffix. Pick whole clusters from the right, then let Android shape those
     * characters in their original logical order, with the marker in the RTL paragraph.
     * If none has ink, Gecko clips the original line without a marker.
     */
    fun rtlPrefix(text: CharSequence, paint: Paint, box: Float, density: Float): String = visualPrefix(text, paint, box, density, rtl = true)

    /**
     * [rtlPrefix]'s mirror for a left-to-right line that holds right-to-left text (#3045). Gecko's ellipsis hides what
     * sits at the line's end edge, its right, so it keeps the clusters that fit from the visual left: for a Hebrew name
     * in a left-to-right page, its last letters ("…ורת המטבח" of "מנורת המטבח" is drawn "ורת המטבח…"). They come back in
     * logical order, for a left-to-right paragraph to lay out before the "…"; "" when none with ink fits.
     */
    fun ltrPrefix(text: CharSequence, paint: Paint, box: Float, density: Float): String = visualPrefix(text, paint, box, density, rtl = false)

    /**
     * How a left-to-right line with right-to-left text that doesn't fit [box] px is cut (#3045): the [Cut] keep and the
     * clusters [ltrPrefix] keeps before the "…". [logicalKeep] is the cut made from the logical start ([NativeCut.keep]),
     * and [bareKeep] the keep for a line none of which fits.
     */
    fun ltrCut(text: CharSequence, paint: Paint, box: Float, density: Float, logicalKeep: Int, bareKeep: Int): Pair<Int, String?> {
        val au = appUnitsPerDevPx(density)
        return ltrCut(text, cachedAdvances(text, paint, au), toAppUnits(box, au) - markerWidth(paint, au), logicalKeep, bareKeep)
    }

    /**
     * [ltrCut] on advances already in app units ([widths], one per char of [text]) and the [room] the marker leaves.
     * Whether a "…" shows is the visual start's call: when no cluster with ink fits from the left, Gecko clips the line
     * bare ([bareKeep]), however narrow the logical first letter (#3035 review).
     */
    internal fun ltrCut(text: CharSequence, widths: IntArray, room: Long, logicalKeep: Int, bareKeep: Int): Pair<Int, String?> {
        // A line that fits whole isn't cut.
        if (logicalKeep == WHOLE) return WHOLE to null
        val prefix = visualPrefix(text, widths, room, rtl = false)
        return if (prefix.isNotEmpty()) 0 to prefix else bareKeep to null
    }

    private fun visualPrefix(text: CharSequence, paint: Paint, box: Float, density: Float, rtl: Boolean): String {
        val au = appUnitsPerDevPx(density)
        return visualPrefix(text, cachedAdvances(text, paint, au), toAppUnits(box, au) - markerWidth(paint, au), rtl)
    }

    /**
     * [rtlPrefix] and [ltrPrefix] on advances already in app units ([widths], one per char of [text]) and the [room] the
     * marker leaves, in a right-to-left ([rtl]) or left-to-right paragraph: whole clusters from the paragraph's visual
     * start, in their logical order.
     */
    internal fun visualPrefix(text: CharSequence, widths: IntArray, room: Long, rtl: Boolean): String {
        val bidi = Bidi(text.toString(), if (rtl) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT)
        val clusters = widths.indices.filter { it == 0 || widths[it] != 0 || text[it].isWhitespace() }
        val order = Array(clusters.size) { it }
        val levels = ByteArray(order.size) { bidi.getLevelAt(clusters[it]).toByte() }
        Bidi.reorderVisually(levels, 0, order, 0, order.size)
        var left = room
        val kept = BooleanArray(order.size)
        for (visual in if (rtl) order.indices.reversed() else order.indices) {
            val index = order[visual]
            left -= widths[clusters[index]]
            if (left < 0) break
            kept[index] = true
        }
        if (clusters.indices.none { kept[it] && inks(text[clusters[it]]) }) return ""
        // The level of the paragraph's other direction: a run of it the cut starts in keeps that direction.
        val other = if (rtl) 0 else 1
        return buildString {
            for (i in clusters.indices) if (kept[i]) {
                // Preserve the direction of the remaining piece, even if the cut removed its strong letter on the
                // cut side ("Turbo 2" becomes " 2" in a right-to-left menu).
                if (i > 0 && !kept[i - 1] && levels[i].toInt() % 2 == other) append(if (rtl) '\u200e' else '\u200f')
                append(text, clusters[i], clusters.getOrNull(i + 1) ?: text.length)
            }
        }
    }

    /** Whether [c] shows: not a space, nor a zero-width format character (a direction mark), which fit but show nothing. */
    private fun inks(c: Char): Boolean = !c.isWhitespace() && Character.getType(c) != Character.FORMAT.toInt()

    /** Whether [text] holds a right-to-left letter (Hebrew, Arabic and the like, Adlam's outside the BMP too). */
    fun hasRtl(text: CharSequence): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val d = Character.getDirectionality(cp)
            if (d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /** [keep] on advances already in app units ([adv], one per char of [text]), the box and the marker too. */
    fun keep(text: CharSequence, adv: IntArray, box: Long, marker: Int): Int {
        var total = 0L
        for (a in adv) total += a
        if (total <= box) return WHOLE
        return keepBefore(text, adv, box - marker)
    }

    /**
     * The chars a `-webkit-line-clamp` ellipsis keeps on its line: those that end before [box] less the [marker], even
     * when the whole line fits the box, since the clamp puts its "…" after the line's last character whatever its
     * width (TextOverflow.cpp's block ellipsis, `mBlockEllipsisLine`). It never answers [CLIP] or [WHOLE]: a line with
     * no room for a character is the "…" alone (0).
     */
    fun keepForClamp(text: CharSequence, adv: IntArray, box: Long, marker: Int): Int {
        val kept = keepBefore(text, adv, box - marker)
        return if (kept == CLIP) 0 else kept
    }

    /** The chars of [text] whose clusters end at or before [limit] app units, or [CLIP] when none shows ink. */
    private fun keepBefore(text: CharSequence, adv: IntArray, limit: Long): Int {
        var end = 0
        var x = 0L
        var visible = false
        while (end < text.length) {
            // A cluster: the char with its advance and every char after it the shaper gave none (a surrogate's low
            // half, a combining mark), as GetClusterLength walks clusters.
            var next = end + 1
            while (next < text.length && adv[next] == 0 && !Character.isWhitespace(text[next])) next++
            var w = 0L
            for (i in end until next) w += adv[i]
            if (x + w > limit) break
            x += w
            for (i in end until next) if (!Character.isWhitespace(text[i])) visible = true
            end = next
        }
        return if (visible) end else CLIP
    }

    /**
     * [paint] at [MEASURE_SCALE] times the 26.6 size: Android's glyph widths come truncated to 1/256 px, which moves an
     * advance across half an app unit now and then (#1379: 222 of 280 strings exact on Android's widths), and an
     * unhinted advance scales with the size, so measuring larger and dividing gives the font's own advance.
     */
    private fun measuring(paint: Paint, text: CharSequence): TextPaint = scratch.get()!!.apply {
        // A copy of [paint] in a paint this thread keeps for it: a TextPaint copied for every text and every "…" made
        // and freed a native paint each time.
        set(paint)
        textSize = freetypeSize(paint.textSize) * MEASURE_SCALE
        // The ligatures stay as the text draws them: off under any letter spacing ([cssFontFeatures]), with or
        // without the spacing on this copy, where they could join a pair of [text] ([optionalLigaturesMatter]: with
        // none to join, the plain settings measure the same and keep minikin's cache). With none, the text's own.
        if (paint.letterSpacing != 0f && optionalLigaturesMatter(text, paint.typeface)) {
            fontFeatureSettings = cssFontFeatures(paint.fontFeatureSettings, paint.letterSpacing)
        }
    }

    private const val MEASURE_SCALE = 32f

    /** [measuring]'s paint, one a thread (the main thread, in practice). */
    private val scratch = object : ThreadLocal<TextPaint>() {
        override fun initialValue() = TextPaint()
    }

    private data class FaceKey(
        val typeface: Typeface?, val elegant: Boolean, val features: String?, val variations: String?,
    )

    /**
     * Everything about a paint that moves its glyphs' advances, with the density's app units and the text: what
     * [markerWidth] and [cachedAdvances] keep their answers by. Colors, shaders and the like don't count.
     */
    private data class MeasureKey(
        val text: String, val face: FaceKey, val textSize: Float, val letterSpacing: Float,
        val scaleX: Float, val flags: Int, val hinting: Int, val locales: String, val wordSpacing: Float, val au: Int,
    ) {
        companion object {
            fun of(p: Paint, au: Int, text: String): MeasureKey {
                val variations = if (Platform.hasPaintFontVariations) Api26.variations(p) else null
                val face = FaceKey(p.typeface, p.isElegantTextHeight, p.fontFeatureSettings, variations)
                return MeasureKey(
                    text, face, p.textSize, p.letterSpacing, p.textScaleX, p.flags, p.hinting,
                    if (Platform.hasLocaleList) Api24.locales(p) else p.textLocale.toString(),
                    if (Platform.hasPaintWordSpacing) Api29.wordSpacing(p) else 0f,
                    au,
                )
            }
        }
    }

    // Newer calls in objects of their own: Android 6's verifier never meets them in this class.
    private object Api24 {
        @android.annotation.TargetApi(24)
        fun locales(p: Paint): String = p.textLocales.toLanguageTags()
    }

    private object Api26 {
        @android.annotation.TargetApi(26)
        fun variations(p: Paint): String? = p.fontVariationSettings
    }

    private object Api29 {
        @android.annotation.TargetApi(29)
        fun wordSpacing(p: Paint): Float = p.wordSpacing
    }
}
