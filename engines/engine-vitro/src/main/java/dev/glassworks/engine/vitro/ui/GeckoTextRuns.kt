/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.Spanned
import android.text.TextUtils
import android.text.method.SingleLineTransformationMethod
import android.text.style.CharacterStyle
import android.text.style.LineHeightSpan
import android.text.style.ParagraphStyle
import android.view.Gravity
import android.widget.TextView
import kotlin.math.floor

/**
 * A one-line text drawn with its glyphs where GeckoView places them, in as few draw calls as that takes: Bubble Card's
 * name marquee ([dev.glassworks.engine.vitro.cards.BubbleTextLine]) and a CSS text's line ([GeckoCutText], [drawLine]).
 * Each holder measures the last text it was given once (Gecko's starts and Android's), and finds its runs again only
 * when the line's fraction of a px changes, from those numbers alone: no measuring and no allocation at draw.
 */
internal class GeckoTextRuns {
    /** What [starts] and [android] were measured for. */
    private var startsOf: String? = null
    private var startsSize = 0f
    private var startsFace: Typeface? = null
    private var startsFeatures: String? = null
    private var startsDensity = 0f

    private var starts = FloatArray(1)

    /** Where each char starts on Android's own line ([starts]' length), and where each cluster that a char starts ends. */
    private var android = FloatArray(1)
    private var clusterEnds = IntArray(0)

    /** Whether [startsOf] can be drawn in runs at all ([isSimpleText]). */
    private var simple = false

    /** The runs for the fraction [runsFraction]: [runCount] ends in [ends], or [WHOLE]. */
    private val ends = IntArray(GeckoBins.MAX_RUNS)
    private var runCount = WHOLE
    private var runsFraction = Float.NaN

    /** The text a [TextView] was [prepare]d for, and whether its text can be drawn in runs ([drawLine]). */
    private var preparedText: CharSequence? = null
    private var preparedOk = false

    /**
     * Where each char of [t] starts on GeckoView's line, device px from the line's start, and where the line ends (the
     * last of [t]'s length + 1): Gecko's advances ([GeckoTextCut.advances]: each glyph's, at FreeType's 26.6 size,
     * rounded to an app unit), which add up to more than Android's float ones. On the emulator, "Kitchen Pendant" at
     * 13 px / 600, 1.5x: the "d"'s middle is 111.024 device px from the start on HA's page, 111.025 by these advances
     * and 110.963 by Android's own layout, either side of a scroll port's edge at 111.0 (m-bubble-state-light-off at
     * w150, 2026-12-02). The marquee draws its glyphs there, so it shows what HA's page shows at that edge.
     */
    fun starts(t: String, p: Paint, density: Float): FloatArray {
        if (measuredFor(t, p, density)) return starts
        val n = t.length
        val au = GeckoTextCut.appUnitsPerDevPx(density)
        val adv = GeckoTextCut.advances(t, p, au)
        val out = FloatArray(n + 1)
        var acc = 0L
        for (i in t.indices) { out[i] = acc.toFloat() / au; acc += adv[i] }
        out[n] = acc.toFloat() / au
        val w = FloatArray(n)
        p.getTextWidths(t, 0, n, w)
        val own = FloatArray(n + 1)
        for (i in 0 until n) own[i + 1] = own[i] + w[i]
        // A cluster is a char and every char after it that advances 0 (a surrogate's low half, a mark): never split.
        val clusters = IntArray(n)
        for (i in 0 until n) {
            var j = i + 1
            while (j < n && out[j + 1] == out[j] && !Character.isWhitespace(t[j])) j++
            clusters[i] = j
        }
        startsOf = t; startsSize = p.textSize; startsFace = p.typeface; startsFeatures = p.fontFeatureSettings
        startsDensity = density
        starts = out; android = own; clusterEnds = clusters
        simple = n > 0 && isSimpleText(t)
        runsFraction = Float.NaN
        return out
    }

    /** Whether [starts] was last measured for [t] in [p] at [density]: compared, not measured. */
    private fun measuredFor(t: CharSequence, p: Paint, density: Float): Boolean =
        startsOf != null && TextUtils.equals(startsOf, t) && measuredWith(p, density)

    /** Whether [starts] was last measured in [p]'s font, size and features at [density]. */
    private fun measuredWith(p: Paint, density: Float): Boolean =
        p.textSize == startsSize && p.typeface === startsFace && p.fontFeatureSettings == startsFeatures && density == startsDensity

    /**
     * The runs for a line drawn from [x0] (device px, on the page's whole px): [GeckoBins.runs] from its fraction, kept
     * until the fraction changes. A marquee moves every frame, and this is arithmetic on the measured starts.
     */
    private fun runsAt(x0: Float): Int {
        val f = x0 - floor(x0)
        if (f == runsFraction) return runCount
        runsFraction = f
        val n = startsOf?.length ?: 0
        runCount = if (simple) GeckoBins.runs(starts, android, n, f, clusterEnds, ends) else WHOLE
        return runCount
    }

    /**
     * [t] drawn from [x] with each run where [starts] puts it, on the whole text as the shaping context. Text with a
     * right-to-left or complex-script char, an emoji or a combining mark is drawn whole instead ([isSimpleText]): its
     * joins and clusters are Android's to shape, and one call can't split them. So is a text past [GeckoBins.MAX_RUNS].
     */
    fun draw(canvas: Canvas, t: String, x: Float, baseline: Float, p: Paint, density: Float) {
        starts(t, p, density)
        val count = runsAt(x)
        if (count == WHOLE) {
            canvas.drawText(t, 0, t.length, x, baseline, p)
            return
        }
        drawRuns(canvas, t, count, x, baseline, p)
    }

    private fun drawRuns(canvas: Canvas, t: String, count: Int, x: Float, baseline: Float, p: Paint) {
        var i = 0
        for (r in 0 until count) {
            canvas.drawTextRun(t, i, ends[r], 0, t.length, x + starts[i], baseline, false, p)
            i = ends[r]
        }
    }

    /**
     * Measures [tv]'s text for [drawLine], at layout or when its text changes, never at draw: its starts, and whether
     * the text itself can be drawn in runs (simple, one line of plain chars, no span that styles a char or a paragraph
     * past its line height). The rest of [drawLine]'s gate is read as it draws.
     */
    fun prepare(tv: TextView) {
        val t = tv.text
        if (t === preparedText && (!preparedOk || measuredFor(t, tv.paint, tv.resources.displayMetrics.density))) return
        preparedText = t
        preparedOk = plainLine(t)
        if (preparedOk) starts(t.toString(), tv.paint, tv.resources.displayMetrics.density)
    }

    /**
     * Draws [tv]'s one line as [TextView.onDraw] does, with its glyphs where GeckoView puts them, and says so; false
     * (nothing drawn) when [tv] should draw itself: anything [prepare] didn't measure, a text that isn't one whole
     * line set from the left in CSS's paint (wrapped, cut with a "…", right-to-left, centred, scrolled, a shadow or a
     * compound drawable), or one needing more than [GeckoBins.MAX_RUNS] runs. [originPx] is how far right of its whole
     * px the view's canvas starts (a text drawn from its exact origin, [GeckoCutText.textOriginPx]).
     */
    fun drawLine(canvas: Canvas, tv: TextView, originPx: Float): Boolean {
        if (!drawsInRuns(tv)) return false
        val l = tv.layout
        val left = tv.compoundPaddingLeft
        val count = runsAt(originPx + left)
        if (count == WHOLE) return false
        val p = tv.paint
        p.color = tv.currentTextColor
        p.drawableState = tv.drawableState
        // TextView's clip and offset (TextView.onDraw, getVerticalOffset) for an unscrolled one-line view.
        val vspace = tv.height - tv.extendedPaddingTop - tv.extendedPaddingBottom
        val clipBottom = tv.height - if (l.height - vspace == 0) 0 else tv.extendedPaddingBottom
        val save = canvas.save()
        canvas.clipRect(left.toFloat(), 0f, (tv.width - tv.compoundPaddingRight).toFloat(), clipBottom.toFloat())
        val baseline = tv.extendedPaddingTop + verticalOffset(tv, l) + l.getLineBaseline(0)
        drawRuns(canvas, startsOf ?: "", count, left.toFloat(), baseline.toFloat(), p)
        canvas.restoreToCount(save)
        return true
    }

    /** [drawLine]'s gate, before the runs: read from the view as it is, no measuring. */
    internal fun drawsInRuns(tv: TextView): Boolean {
        if (!preparedOk || tv.text !== preparedText) return false
        val p = tv.paint
        if (p.flags and CSS_TEXT_FLAGS != CSS_TEXT_FLAGS || p.hinting != Paint.HINTING_OFF) return false
        if (p.letterSpacing != 0f || p.textScaleX != 1f || tv.shadowRadius != 0f) return false
        // The text is the one measured ([prepare] measured this very object); the paint may have changed since.
        if (!measuredWith(p, tv.resources.displayMetrics.density) || !simple) return false
        val method = tv.transformationMethod
        if (method != null && method !is SingleLineTransformationMethod) return false
        if (tv.ellipsize == TextUtils.TruncateAt.MARQUEE || tv.scrollX != 0 || tv.scrollY != 0) return false
        if (tv.compoundPaddingLeft != tv.paddingLeft || tv.compoundPaddingRight != tv.paddingRight ||
            tv.compoundPaddingTop != tv.paddingTop || tv.compoundPaddingBottom != tv.paddingBottom) return false
        val l = tv.layout ?: return false
        return l.lineCount == 1 && l.getEllipsisCount(0) == 0 && l.getParagraphDirection(0) == Layout.DIR_LEFT_TO_RIGHT &&
            l.getLineLeft(0) == 0f
    }

    private companion object {
        /** No runs: the text draws whole, as Android lays it out. */
        const val WHOLE = -1

        /** A text with no line break or control char, and no span but a line height ([CssLineBoxSpan]'s). */
        fun plainLine(t: CharSequence): Boolean {
            if (t.isEmpty()) return false
            for (i in 0 until t.length) if (t[i] < ' ') return false
            if (t !is Spanned) return true
            if (t.getSpans(0, t.length, CharacterStyle::class.java).isNotEmpty()) return false
            return t.getSpans(0, t.length, ParagraphStyle::class.java).all { it is LineHeightSpan }
        }

        /** TextView's getVerticalOffset for its laid-out text: where [l] starts under the padding. */
        fun verticalOffset(tv: TextView, l: Layout): Int {
            val gravity = tv.gravity and Gravity.VERTICAL_GRAVITY_MASK
            if (gravity == Gravity.TOP) return 0
            val box = tv.measuredHeight - tv.extendedPaddingTop - tv.extendedPaddingBottom
            if (l.height >= box) return 0
            return if (gravity == Gravity.BOTTOM) box - l.height else (box - l.height) shr 1
        }
    }
}

/**
 * Whether [GeckoTextRuns] can draw [t] in runs at Gecko's advances: left-to-right Latin, Greek or Cyrillic letters with
 * digits and punctuation, the scripts the per-glyph rounding was measured for (vitro-gecko-text-advances.md). Anything
 * that joins, reorders or builds a cluster (Arabic, Hebrew, the Indic scripts, an emoji's surrogates, a combining mark,
 * a joiner, a bidi control or a variation selector) is outside these ranges and is drawn whole. The ranges, not
 * `Character.UnicodeScript` or ICU's Bidi, because the engine runs down to API 23.
 */
internal fun isSimpleText(t: CharSequence): Boolean {
    for (i in 0 until t.length) {
        val c = t[i].code
        val ok = c < 0x80 ||
            c in 0xA0..0x2FF && c != 0xAD || // Latin-1, Latin Extended-A and B, IPA, the spacing modifiers
            c in 0x370..0x52F && c !in 0x483..0x489 || // Greek, Cyrillic and its supplement, less the combining marks
            c in 0x2010..0x2027 || c in 0x2030..0x205E || // general punctuation, less the format characters
            c in 0x20A0..0x20BF // currency
        if (!ok) return false
    }
    return true
}

/**
 * #2195's split rule for a text drawn at Gecko's positions: CSS text draws unhinted with subpixel positioning
 * ([VitroFonts]' `LINEAR_TEXT_FLAG | SUBPIXEL_TEXT_FLAG`), so Skia puts each glyph on a subpixel bin, and a glyph is
 * where GeckoView draws it when its bin is. A run keeps Android's own advances (one `drawTextRun`, shaping kept) and
 * ends where one of its glyphs would land in another bin than Gecko's, from the line's absolute x ([x0], its fraction
 * of a device px).
 */
internal object GeckoBins {
    /**
     * Skia's subpixel position: a quarter px, the nearest, a tie going right. Measured on the API 29 emulator (#2195):
     * an Inter glyph at 12 and 14 px drawn at x + k/64 moved a quarter px at k = 8, 24, 40 and 56, on a software canvas
     * and through HWUI alike; with hinting on it moved a whole px at k = 32.
     */
    const val BIN = 0.25f

    /** The most runs a text is drawn in; past it, it draws whole as before (long `·`-joined lists: #2195's estimate). */
    const val MAX_RUNS = 4

    /** The bin [x] (device px) lands in at [bin] px. */
    fun of(x: Float, bin: Float = BIN): Long = floor(x / bin + 0.5f).toLong()

    /**
     * Writes into [ends] the ends of the fewest runs that put every cluster of an [n]-char text in Gecko's bin, and
     * says how many: [gecko] and [android] are each char's start from the line's start, Gecko's and Android's ([n] + 1
     * entries), and [clusterEnds] the end of the cluster each char starts. -1 when that takes more than [maxRuns] runs
     * ([ends] holds at least that many): the text draws whole.
     */
    fun runs(
        gecko: FloatArray, android: FloatArray, n: Int, x0: Float, clusterEnds: IntArray, ends: IntArray,
        bin: Float = BIN, maxRuns: Int = MAX_RUNS,
    ): Int {
        var count = 0
        var i = 0
        while (i < n) {
            // Android's own advances from Gecko's start of the run, against Gecko's start of each later cluster.
            var end = clusterEnds[i]
            while (end < n && of(x0 + gecko[i] + android[end] - android[i], bin) == of(x0 + gecko[end], bin)) end = clusterEnds[end]
            if (count == maxRuns) return -1
            ends[count++] = end
            i = end
        }
        return count
    }
}
