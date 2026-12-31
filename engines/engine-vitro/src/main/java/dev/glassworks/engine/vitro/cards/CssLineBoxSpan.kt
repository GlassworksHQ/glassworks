/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Paint
import android.graphics.Typeface
import android.text.Spanned
import android.text.style.LineHeightSpan
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.primaryMetrics
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * CSS line boxes for a TextView: each line is as tall as the tallest inline box on it, every text run
 * contributing its own `line-height` split evenly above and below its glyphs (half-leading), plus the block's
 * strut. Android's own line spacing can't express that, so this span sets each line's ascent and descent.
 */
class CssLineBoxSpan(
    private val runs: List<Run>,
    private val strut: Run,
    private val cumulative: Boolean = false,
    /**
     * With [cumulative]: how far each line's baseline sits under its exact top ([geckoAbove]), so the baseline lands on
     * the device px nearest that exact place, as GeckoView snaps it, and not the rounded top plus the rounded split. NaN
     * keeps the rounded split.
     */
    private var baselineAbove: Float = Float.NaN,
    /**
     * With [cumulative]: each line's baseline at the device px nearest its exact place, the line's top plus how far its
     * tallest box reaches above the baseline, unrounded, from an exact top of fraction [origin], as GeckoView snaps it
     * (Markdown, #2647). A 14 px line of 22.4 CSS px at 1.5x reaches 23.8 px up: the second one's baseline is 57 px
     * down, not 34 + 24.
     */
    private val snapsBaselines: Boolean = false,
) : LineHeightSpan {
    /** An inline box. An image can learn its natural size and text can get a new face. */
    open class Run(var start: Int, var end: Int, var above: Float, var below: Float, var topAligned: Float = 0f)

    /** A replacement span follows the text through a direction mark, inserted line break or cut. */
    internal class ImageRun(start: Int, val image: MdImageSpan, height: Float, top: Boolean) :
        Run(start, start + 1, if (top) 0f else height, 0f, if (top) height else 0f)

    /** A Markdown text run. Images, icons and list markers keep their own geometry. */
    internal class TextRun(start: Int, end: Int, above: Float, below: Float, val normal: Boolean) :
        Run(start, end, above, below)

    internal var multilineOnly = false

    /** The view and its inline faces have changed. Keep the spans and their text ranges in place. */
    internal fun refresh(text: Spanned, paint: Paint, dp: Float) {
        if (strut is TextRun) {
            strut.refit(paint)
            if (runs.isEmpty()) return
            val faces = text.getSpans(0, text.length, MdTypefaceSpan::class.java).associateBy { text.getSpanStart(it) }
            val runPaint = Paint(paint)
            for (run in runs) {
                if (run !is TextRun) continue
                val span = faces[run.start] ?: continue
                runPaint.cssTypeface = span.face
                runPaint.textSize = span.size * dp
                run.refit(runPaint)
            }
        } else {
            val total = strut.above + strut.below
            if (total == 0f) return
            val fm = paint.fontMetrics
            strut.above = above(-fm.ascent, fm.descent, total, dp)
            strut.below = total - strut.above
            if (!baselineAbove.isNaN()) baselineAbove = geckoAbove(-fm.ascent, fm.descent, paint.textSize, total)
        }
    }

    private fun TextRun.refit(paint: Paint) {
        val fm = paint.primaryMetrics()
        val line = if (normal) normalLine(-fm.ascent, fm.descent, paint.textSize, paint.typeface) else null
        val height = line?.get(0) ?: (above + below)
        above = line?.get(1) ?: geckoAbove(-fm.ascent, fm.descent, paint.textSize, height, paint.typeface)
        below = height - above
    }

    // With [cumulative]: the lines laid out so far in this pass, and where they end, in whole px and unrounded (a layout
    // pass is the lines in order from the first, whose start is never past the last pass's last line's).
    private var lastStart = -1
    private var laidOut = 0f
    private var laidOutPx = 0

    /** The fraction of the lines' exact top, in [-0.5, 0.5), which their parent gives ([MdStack], a stack's title). */
    var origin = 0f
    private var laidFrom = 0f

    /**
     * With [cumulative]: the unrounded height of the lines the last layout pass made, in px (three 22.4 CSS px lines at
     * 1.5x are 100.8, which the view rounds to 101); null without [cumulative], whose lines are whole px each.
     */
    val exactHeight: Float? get() = if (cumulative) laidOut - laidFrom else null

    /**
     * An inline box on the first line only, beside the text's: a list item's outside marker, which GeckoView lays out
     * on its item's first line (`nsLineLayout::AddMarkerFrame`), in its own font ([MdListSymbol.markerRun]).
     */
    var firstLine: Run? = null

    /**
     * This span for a copy of the text whose [removed] characters from [from] gave way to one (an ellipsis,
     * [MdLineText]): the runs after them move back, the runs before keep their place (and stay the same runs).
     */
    fun cut(from: Int, removed: Int): CssLineBoxSpan {
        // A box in the cut part still makes its line as tall as it does in Gecko, which only hides it: it sits on the
        // ellipsis.
        fun start(i: Int) = if (i <= from) i else if (i < from + removed) from else i - removed + 1
        fun end(i: Int) = if (i <= from) i else if (i <= from + removed) from + 1 else i - removed + 1
        val moved = runs.map { r -> if (r.end <= from) r else Run(start(r.start), end(r.end), r.above, r.below, r.topAligned) }
        return CssLineBoxSpan(moved, strut, cumulative, baselineAbove, snapsBaselines).also { it.firstLine = firstLine; it.origin = origin }
    }

    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        if (multilineOnly && start == 0 && end == text.length) return
        var above = strut.above
        var below = strut.below
        firstLine?.takeIf { start == 0 }?.let {
            above = max(above, it.above)
            below = max(below, it.below)
        }
        var topAligned = 0f
        for (r in runs) {
            if (r is ImageRun && text is Spanned) {
                val at = text.getSpanStart(r.image)
                if (at < start || at >= end) continue
            } else if (r.end <= start || r.start >= end) continue
            if (r.topAligned > 0f) { topAligned = max(topAligned, r.topAligned); continue }
            above = max(above, r.above)
            below = max(below, r.below)
        }
        if (topAligned > above + below) below = topAligned - above
        // Round the line's total once, so lines don't each gain a pixel.
        val top = above.roundToInt()
        fm.ascent = -top
        if (cumulative) {
            // Gecko stacks line boxes unrounded (22.4 CSS px is 33.6 device px at 1.5x) and snaps each line to a device px
            // where it falls, so a block of three lines is 101 px and not 3 x 34: each line takes what rounding the
            // running total to a px adds.
            if (start <= lastStart || lastStart < 0) {
                laidFrom = origin
                laidOut = laidFrom
                laidOutPx = 0
            }
            lastStart = start
            // A second 22.4 px line's top is 33.6 device px down: its baseline at 33.6 + 23.8 = 57.4 is 57, one px over
            // the rounded top (34) plus the rounded split (24).
            val ascent = when {
                !baselineAbove.isNaN() -> toPx(laidOut + baselineAbove) - laidOutPx
                snapsBaselines -> toPx(laidOut + above) - laidOutPx
                else -> top
            }
            laidOut += above + below
            val end2 = toPx(laidOut)
            // A `line-height: 0` leaves the line no height.
            val height = (end2 - laidOutPx).coerceAtLeast(if (above + below == 0f) 0 else 1)
            laidOutPx = end2
            fm.ascent = -ascent
            fm.descent = height - ascent
            fm.top = fm.ascent
            fm.bottom = fm.descent
            return
        }
        fm.descent = (above + below).roundToInt() - top
        fm.top = fm.ascent
        fm.bottom = fm.descent
    }

    companion object {
        /** The px nearest [place], a half down the page. A sum of Floats can be a hair short of the half: 21.6 + 64.9 is 86.49999. */
        internal fun toPx(place: Float): Int = ((place * 1000f).roundToInt() / 1000f).roundToInt()

        /**
         * How far a line box of [lineHeight] device px reaches above its baseline, as Blink lays text out: the font's
         * [ascent] and [descent] (device px) rounded to whole CSS px, and the half-leading (the line height less both)
         * floored to one. HA's clock (`line-height: 0.8` on 64 px Roboto) puts its baseline 12 px under the line's
         * top less the rounded 59 px ascent, not the 11.9 an exact split gives.
         */
        fun above(ascent: Float, descent: Float, lineHeight: Float, dp: Float): Float {
            val a = (ascent / dp).roundToInt()
            val d = (descent / dp).roundToInt()
            return (kotlin.math.floor((lineHeight / dp - a - d) / 2f) + a) * dp
        }

        /**
         * `line-height: normal` as GeckoView, the panels' web engine, lays it out (gfxFT2FontBase::InitMetrics and
         * nsLayoutUtils' normal line height): the font's ascent and descent as FreeType gives them, rounded out to whole
         * device px (or its OS/2 typo ones, rounded, when the font sets USE_TYPO_METRICS), and a line as tall as the
         * OS/2 typo ascent + descent + gap, or those two when they're taller, rounded to a device px. The leading is
         * split evenly around them. HA's headings (`h1`…`h6 { line-height: initial }`) are the case that shows it.
         *
         * Android's Roboto (2.138) has a 1.32 em typo line (2146 + 555 units of 2048), well over its 1.17 em hhea
         * ascent + descent, which is what Blink takes: a 28 px h1 is 37 CSS px in GeckoView, not Blink's 33. Inter,
         * which Vitro bundles, has typo = hhea and USE_TYPO_METRICS. A web font is taken at its own tables
         * ([registerWebFace]), any other face at its own hhea, as typo.
         * [ascent] and [descent] are the face's (Android's are its hhea), [sizePx] its size, all in device px.
         * Returns the line's height and how far it reaches above the baseline, in device px.
         */
        fun normalLine(ascent: Float, descent: Float, sizePx: Float, typeface: Typeface? = null): FloatArray {
            val face = resolveFace(ascent, descent, sizePx, typeface)
            // FreeType's size metrics: the ascender rounded up, the descender down (26.6 fixed point, so a value a
            // 64th of a pixel over a whole one is that whole one).
            fun out(v: Float) = kotlin.math.ceil(v - 1f / 64f).toInt()
            val a: Int
            val d: Int
            val typo: Float
            if (face == null) {
                a = out(ascent)
                d = out(descent)
                typo = ascent + descent
            } else {
                a = if (face.useTypo) (face.typoAscent * sizePx).roundToInt() else out(ascent)
                d = if (face.useTypo) (face.typoDescent * sizePx).roundToInt() else out(descent)
                typo = face.typoLine * sizePx
            }
            val line = kotlin.math.floor(max(typo, (a + d).toFloat()) + 0.5f)
            return floatArrayOf(line, a + (line - a - d) / 2f)
        }

        /**
         * How far a line box of [lineHeight] device px reaches above its baseline in GeckoView: the face's ascent and
         * descent as FreeType rounds them out (see [normalLine]), the leading split evenly around them, unrounded. The
         * baseline lands on the device px nearest the line's top plus this. For HA's 16 px title on its 25.6 px line at
         * 1.5x: 23 + (38.4 - 29) / 2 = 27.7, so 28 px down, where Blink's whole-CSS-px split ([above]) gives 27.
         */
        fun geckoAbove(ascent: Float, descent: Float, sizePx: Float, lineHeight: Float, typeface: Typeface? = null): Float {
            val (a, d) = geckoAscentDescent(ascent, descent, sizePx, typeface)
            return a + (lineHeight - a - d) / 2f
        }

        /**
         * The font's ascent and descent as GeckoView lays a line out with them, whole device px: FreeType's, rounded
         * out, or the OS/2 typo ones rounded, for a face that sets USE_TYPO_METRICS ([geckoAbove], [normalLine]).
         */
        fun geckoAscentDescent(ascent: Float, descent: Float, sizePx: Float, typeface: Typeface? = null): IntArray {
            // The face's own metrics when it's a registered one ([registerWebFace]), not a face that shares its ascent.
            val face = resolveFace(ascent, descent, sizePx, typeface)
            fun out(v: Float) = kotlin.math.ceil(v - 1f / 64f).toInt()
            val a = if (face?.useTypo == true) (face.typoAscent * sizePx).roundToInt() else out(ascent)
            val d = if (face?.useTypo == true) (face.typoDescent * sizePx).roundToInt() else out(descent)
            return intArrayOf(a, d)
        }

        /**
         * A face's metrics in em (units over unitsPerEm), as GeckoView reads them from its tables. [hheaDescent] NaN: a
         * built-in face, told apart by its ascent alone.
         */
        private class GeckoFace(
            val hheaAscent: Float, val typoAscent: Float, val typoDescent: Float, val typoLine: Float, val useTypo: Boolean,
            val hheaDescent: Float = Float.NaN,
        )

        /**
         * The face drawing text whose ascent and descent (device px, as Android's paint reads them) are [ascent] and
         * [descent] at [sizePx]: a built-in one, else a web font [WebFonts][dev.glassworks.engine.vitro.fonts.WebFonts]
         * loaded ([registerWebFace]); null for any other, which is taken at its hhea, rounded out.
         */
        private fun geckoFace(ascent: Float, descent: Float, sizePx: Float): GeckoFace? {
            if (sizePx <= 0f) return null
            val up = ascent / sizePx
            val down = descent / sizePx
            GECKO_FACES.firstOrNull { kotlin.math.abs(up - it.hheaAscent) < 0.003f }?.let { return it }
            // Android may read a USE_TYPO_METRICS face's typo ascent where GeckoView does: either one is the face.
            return webFaces.firstOrNull {
                (kotlin.math.abs(up - it.hheaAscent) < 0.003f && kotlin.math.abs(down - it.hheaDescent) < 0.003f) ||
                    (kotlin.math.abs(up - it.typoAscent) < 0.003f && kotlin.math.abs(down - it.typoDescent) < 0.003f)
            }
        }

        /** The web fonts' faces, as [registerWebFace] got them; a face is listed once. */
        private val webFaces = java.util.concurrent.CopyOnWriteArrayList<GeckoFace>()

        /**
         * Resolves the face for [typeface] at [ascent]/[descent]/[sizePx]: web fonts by exact typeface, built-in
         * generic faces ([DROID_SANS_MONO], [NOTO_SERIF]) only when the paint's hhea ascent and descent still fit their
         * Android 10 `1900/500` metrics (another system monospace/serif font falls back to its own hhea rather than
         * borrowing Droid Sans Mono's or Roboto's OS/2 typo line), else [geckoFace].
         */
        private fun resolveFace(ascent: Float, descent: Float, sizePx: Float, typeface: Typeface?): GeckoFace? {
            if (typeface != null) {
                byTypeface[typeface]?.let { return it }
                builtInFaces[typeface]?.let { face ->
                    if (sizePx <= 0f) return null
                    val up = ascent / sizePx
                    val down = descent / sizePx
                    return if (kotlin.math.abs(up - face.hheaAscent) < 0.003f && kotlin.math.abs(down - face.hheaDescent) < 0.003f) face else null
                }
            }
            return geckoFace(ascent, descent, sizePx)
        }

        // Android 10's DroidSansMono.ttf (Typeface.MONOSPACE) and NotoSerif-Regular.ttf (Typeface.SERIF) share
        // Roboto's hhea (1900/-500/0) but have different OS/2 typo lines: without per-typeface registration, geckoFace
        // mistakes them for Roboto (1.31885 em) and makes monospace normal-line boxes 2 px too tall (#3994).
        private val DROID_SANS_MONO = GeckoFace(1900f / 2048f, 1567f / 2048f, 492f / 2048f, 2191f / 2048f, useTypo = false, hheaDescent = 500f / 2048f)
        private val NOTO_SERIF = GeckoFace(1900f / 2048f, 2189f / 2048f, 600f / 2048f, 2789f / 2048f, useTypo = false, hheaDescent = 500f / 2048f)

        private val builtInFaces = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Typeface, GeckoFace>()).apply {
            put(Typeface.MONOSPACE, DROID_SANS_MONO)
            put(Typeface.SERIF, NOTO_SERIF)
        }

        internal fun registerBuiltInFace(typeface: Typeface, monospace: Boolean) {
            builtInFaces[typeface] = if (monospace) DROID_SANS_MONO else NOTO_SERIF
        }

        // Two versions can have identical ascenders and descenders but different line gaps.
        // Weak keys also release discarded candidates and styles after a dashboard reset.
        private val byTypeface = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Typeface, GeckoFace>())

        // Retire only this version and its derived styles. Another file can have equal metrics.
        internal fun forgetWebFace(typeface: Typeface) = synchronized(byTypeface) {
            val old = byTypeface.remove(typeface) ?: return@synchronized
            byTypeface.entries.removeAll { it.value === old }
        }

        internal fun hasWebFace(typeface: Typeface) = byTypeface.containsKey(typeface)

        internal fun inheritWebFace(base: Typeface, variant: Typeface) {
            byTypeface[base]?.let { byTypeface[variant] = it }
        }

        /**
         * A web font's metrics, in its font units over [unitsPerEm] ([dev.glassworks.engine.vitro.fonts.Sfnt.metrics]):
         * from now on its text is laid out with them as GeckoView lays it out. A USE_TYPO_METRICS face's ascent and
         * descent are its OS/2 typo ones, rounded to a device px, where another face's are FreeType's hhea ones rounded
         * out: Comic Neue's 14 px at 1.5x is 19 + 5 px in GeckoView, not 19 + 6 (device parity run `font-markdown`,
         * whose heading then stood 2 px taller in Vitro).
         */
        fun registerWebFace(unitsPerEm: Int, hheaAscent: Int, hheaDescent: Int, typoAscent: Int, typoDescent: Int, typoLineGap: Int, useTypo: Boolean, typeface: Typeface? = null) {
            if (unitsPerEm <= 0) return
            val em = unitsPerEm.toFloat()
            val face = GeckoFace(
                hheaAscent / em, typoAscent / em, -typoDescent / em, (typoAscent - typoDescent + typoLineGap) / em, useTypo,
                hheaDescent = -hheaDescent / em,
            )
            if (typeface != null) byTypeface[typeface] = face
            synchronized(webFaces) {
                if (webFaces.none { it.hheaAscent == face.hheaAscent && it.hheaDescent == face.hheaDescent && it.typoAscent == face.typoAscent &&
                        it.typoDescent == face.typoDescent && it.typoLine == face.typoLine && it.useTypo == face.useTypo }) webFaces += face
            }
        }

        private val GECKO_FACES = listOf(
            // Android 10's /system/fonts/Roboto-*.ttf (2.138): hhea 1900/-500/0, typo 2146/-555/0, no USE_TYPO_METRICS.
            GeckoFace(1900f / 2048f, 2146f / 2048f, 555f / 2048f, 2701f / 2048f, useTypo = false),
            // core's inter.ttf: hhea and typo 1984/-494/0, USE_TYPO_METRICS.
            GeckoFace(1984f / 2048f, 1984f / 2048f, 494f / 2048f, 2478f / 2048f, useTypo = true),
        )

        /**
         * (#1300's narrower cousin of the four-argument [geckoAbove] above: FreeType's rounding without the face's typo
         * metrics, which the button cards were measured with. TODO: fold the two into one.)
         *
         * [above] as GeckoView lays text out: `nsFontMetrics::MaxAscent` and `MaxDescent` round the font's [ascent] and
         * [descent] up to whole device px, and `nsLineLayout` splits the rest of the [lineHeight] evenly, unrounded (a
         * half px is kept). GeckoView then draws the text with its baseline snapped to the nearest device px, which
         * [chooseHeight]'s rounding of the line's top gives. 13 px Roboto on an 18 px line at density 1.5 (19.5 px):
         * 19 up, 5 down, 1.5 px over each, its baseline 20.5 px under the line's top, where Blink's split puts it at 19.5.
         */
        fun geckoAbove(ascent: Float, descent: Float, lineHeight: Float): Float {
            val a = kotlin.math.ceil(ascent)
            val d = kotlin.math.ceil(descent)
            return (lineHeight - a - d) / 2f + a
        }
    }
}
