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
import android.text.style.AlignmentSpan
import android.text.style.CharacterStyle
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.LineHeightSpan
import android.text.style.ParagraphStyle
import android.text.style.TabStopSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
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
    private var startsSpacing = 0f
    private var startsScaleX = 0f
    private var startsFlags = 0
    private var startsHinting = 0

    private var starts = FloatArray(1)

    /** Where each char starts on Android's own line ([starts]' length), and where each cluster that a char starts ends. */
    private var android = FloatArray(1)
    private var clusterEnds = IntArray(0)

    /** Whether [startsOf] can be drawn in runs at all ([isSimpleText]). */
    private var simple = false

    /**
     * The runs for the fraction [runsFraction] at the cap [runsCap]: [runCount] ends in [ends], or [WHOLE]. [ends] is
     * sized to the text when it's measured: a run per cluster at most.
     */
    private var ends = IntArray(0)
    private var runCount = WHOLE
    private var runsFraction = Float.NaN
    private var runsCap = 0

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
        // Only a simple text is drawn in runs, so only it needs its clusters, and room for a run per cluster at most.
        val isSimple = n > 0 && isSimpleText(t)
        startsOf = t; startsSize = p.textSize; startsFace = p.typeface; startsFeatures = p.fontFeatureSettings
        startsDensity = density; startsSpacing = p.letterSpacing; startsScaleX = p.textScaleX; startsFlags = p.flags
        startsHinting = p.hinting
        starts = out; android = own
        clusterEnds = if (isSimple) clusterEnds(out, t) else IntArray(0)
        ends = IntArray(if (isSimple) n else 0)
        simple = isSimple
        runsFraction = Float.NaN
        return out
    }

    /** Whether [starts] was last measured for [t] in [p] at [density]: compared, not measured. */
    private fun measuredFor(t: CharSequence, p: Paint, density: Float): Boolean =
        startsOf != null && TextUtils.equals(startsOf, t) && measuredWith(p, density)

    /**
     * Whether [starts] was last measured in [p] as it is now at [density]: its font, size and features, and all else
     * that moves a glyph (letter spacing, scale, flags and hinting). A paint measured with letter spacing that then
     * drops it passes the draw gate, and must not draw at the spaced starts.
     */
    private fun measuredWith(p: Paint, density: Float): Boolean =
        p.textSize == startsSize && p.typeface === startsFace && p.fontFeatureSettings == startsFeatures && density == startsDensity &&
            p.letterSpacing == startsSpacing && p.textScaleX == startsScaleX && p.flags == startsFlags && p.hinting == startsHinting

    /**
     * The runs for a line drawn from [x0] (device px, on the page's whole px): [GeckoBins.runs] from its fraction, at
     * most [maxRuns], kept until the fraction changes. A marquee moves every frame, and this is arithmetic on the
     * measured starts.
     */
    private fun runsAt(x0: Float, maxRuns: Int): Int {
        val f = x0 - floor(x0)
        if (f == runsFraction && maxRuns == runsCap) return runCount
        runsFraction = f
        runsCap = maxRuns
        val n = startsOf?.length ?: 0
        runCount = if (simple) GeckoBins.runs(starts, android, n, f, clusterEnds, ends, maxRuns = maxRuns) else WHOLE
        return runCount
    }

    /**
     * [t] drawn from [x] with each run where [starts] puts it, on the whole text as the shaping context: Bubble Card's
     * marquee, in as many runs as it takes, as it drew before the bin rule. Text with a right-to-left or complex-script
     * char, an emoji or a combining mark is drawn whole instead ([isSimpleText]): its joins and clusters are Android's
     * to shape, and one call can't split them.
     */
    fun draw(canvas: Canvas, t: String, x: Float, baseline: Float, p: Paint, density: Float) {
        starts(t, p, density)
        val count = runsAt(x, Int.MAX_VALUE)
        if (count == WHOLE) {
            canvas.drawText(t, 0, t.length, x, baseline, p)
            return
        }
        drawRuns(canvas, t, count, x, baseline, p, 0f)
    }

    /**
     * Each run on Gecko's start of it, from [x]; [past] is how far right of its whole px the canvas itself is drawn. A
     * start on a bin's edge is Gecko's exactly, and goes right; drawn on the float that stands for it, Skia could take
     * the left, so it's drawn [GeckoBins.NUDGE] right of it.
     */
    private fun drawRuns(canvas: Canvas, t: String, count: Int, x: Float, baseline: Float, p: Paint, past: Float) {
        var i = 0
        for (r in 0 until count) {
            val at = x + starts[i]
            val drawAt = if (GeckoBins.onEdge(at + past)) at + GeckoBins.NUDGE else at
            canvas.drawTextRun(t, i, ends[r], 0, t.length, drawAt, baseline, false, p)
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
        preparations++
        preparedText = t
        preparedOk = plainLine(t)
        if (preparedOk) starts(t.toString(), tv.paint, tv.resources.displayMetrics.density)
    }

    /**
     * [tv] was given the text [prepare] measured again, as another object (a card sets its text on every render): what
     * was measured stands for it. Points at the new object only, so [drawsInRuns]' identity check holds; no measuring,
     * no allocation. The caller tells the text is the same, char by char ([GeckoCutText]'s same-text check).
     */
    fun rebind(tv: TextView) {
        val t = tv.text
        // The very text measured, with nothing on it that styles a char or a paragraph; else measured again at the
        // next layout (and drawn whole until then): a detached view may hold another text's starts, a span its own look.
        preparedText = if (preparedOk && TextUtils.equals(startsOf, t) && !styled(t)) t else null
    }

    /**
     * [prepare] for a line a view lays out and draws itself ([dev.glassworks.engine.vitro.cards.EntityRowView]'s name
     * and state), when the view lays it out: the same measure, keyed on the layout's text.
     */
    fun prepare(l: Layout, density: Float) {
        val t = l.text
        if (t === preparedText && (!preparedOk || measuredFor(t, l.paint, density))) return
        preparations++
        preparedText = t
        preparedOk = plainLine(t)
        if (preparedOk) starts(t.toString(), l.paint, density)
    }

    /**
     * Draws [l]'s one line at the canvas origin as [Layout.draw] does, with its glyphs where GeckoView puts them, and
     * says so; false (nothing drawn) under the same gate as [drawLine]. [past] is how far right of a whole px that
     * origin is drawn; [view] is the view drawing it, whose page's direction counts as a text view's does.
     */
    fun drawLayout(canvas: Canvas, l: Layout, past: Float, density: Float, view: View): Boolean {
        if (view.layoutDirection != View.LAYOUT_DIRECTION_LTR) return false
        if (!preparedOk || l.text !== preparedText || !lineInRuns(l, l.paint, density)) return false
        val count = runsAt(past, GeckoBins.MAX_RUNS)
        if (count == WHOLE) return false
        drawRuns(canvas, startsOf ?: "", count, 0f, l.getLineBaseline(0).toFloat(), l.paint, past)
        return true
    }

    /** One whole line set from the left, in CSS's paint, of the text [prepare] measured: the gate both views share. */
    private fun lineInRuns(l: Layout, p: Paint, density: Float): Boolean {
        if (p.flags and CSS_TEXT_FLAGS != CSS_TEXT_FLAGS || p.hinting != Paint.HINTING_OFF) return false
        if (p.letterSpacing != 0f || p.textScaleX != 1f) return false
        // The text is the one measured (the caller checked it is that very object); the paint may have changed since.
        if (!measuredWith(p, density) || !simple) return false
        // Set from the start by its alignment, not only by where its line falls: a right-aligned line exactly as wide
        // as its box also starts at 0 (a row's state), where a wider box would set it further right. And the whole text
        // on that one line: on Android 6 and 7, `maxLines = 1` with no ellipsis keeps the first of the lines it wraps to.
        return l.lineCount == 1 && l.getLineEnd(0) == l.text.length && l.getEllipsisCount(0) == 0 &&
            l.getParagraphDirection(0) == Layout.DIR_LEFT_TO_RIGHT &&
            l.getParagraphAlignment(0) == Layout.Alignment.ALIGN_NORMAL && l.getLineLeft(0) == 0f
    }

    /** How many times [prepare] did its work past the same-text check (tests: a same-text bind does none). */
    internal var preparations = 0
        private set

    /**
     * Draws [tv]'s one line as [TextView.onDraw] does, with its glyphs where GeckoView puts them, and says so; false
     * (nothing drawn) when [tv] should draw itself: anything [prepare] didn't measure, a text that isn't one whole
     * line set from the left in CSS's paint (wrapped, cut with a "…", right-to-left, centred, scrolled, a shadow or a
     * compound drawable), or one needing more than [GeckoBins.MAX_RUNS] runs. [originPx] is how far right of its whole
     * px the view's canvas starts (a text drawn from its exact origin, [GeckoCutText.textOriginPx]). Its parents lay it
     * out at whole px, but a view's own `translationX`, or a parent's, moves it by a fraction (HaButton centres its
     * label so, "Add target" among them): that counts in where its glyphs land. [originKnown]: [originPx] is the box's
     * exact left, set by the layout that placed it; else the line draws in runs only where its parents put it on a
     * whole px of GeckoView's too ([startsOnWholePx]).
     */
    fun drawLine(canvas: Canvas, tv: TextView, originPx: Float, originKnown: Boolean): Boolean {
        if (!drawsInRuns(tv) || !(originKnown || startsOnWholePx(tv))) return false
        val l = tv.layout
        val left = tv.compoundPaddingLeft
        val past = originPx + viewTranslationX(tv)
        val count = runsAt(past + left, GeckoBins.MAX_RUNS)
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
        drawRuns(canvas, startsOf ?: "", count, left.toFloat(), baseline.toFloat(), p, past)
        canvas.restoreToCount(save)
        return true
    }

    /** [drawLine]'s gate, before the runs: read from the view as it is, no measuring. */
    internal fun drawsInRuns(tv: TextView): Boolean {
        if (!preparedOk || tv.text !== preparedText || tv.shadowRadius != 0f) return false
        // A right-to-left page sets its texts from the other side: drawn whole, as before.
        if (tv.layoutDirection != View.LAYOUT_DIRECTION_LTR) return false
        val method = tv.transformationMethod
        if (method != null && method !is SingleLineTransformationMethod) return false
        if (tv.ellipsize == TextUtils.TruncateAt.MARQUEE || tv.scrollX != 0 || tv.scrollY != 0) return false
        if (tv.compoundPaddingLeft != tv.paddingLeft || tv.compoundPaddingRight != tv.paddingRight ||
            tv.compoundPaddingTop != tv.paddingTop || tv.compoundPaddingBottom != tv.paddingBottom) return false
        val l = tv.layout ?: return false
        return lineInRuns(l, tv.paint, tv.resources.displayMetrics.density)
    }

    private companion object {
        /** No runs: the text draws whole, as Android lays it out. */
        const val WHOLE = -1

        /**
         * Whether [t] carries a span that changes how its line draws: a char's style, or a margin, a background, an
         * alignment or tab stops. Spans' edges are walked from before the text, so one covering it all counts; nothing
         * is allocated (a rebind runs on every render).
         */
        fun styled(t: CharSequence): Boolean {
            if (t !is Spanned) return false
            val n = t.length
            return t.nextSpanTransition(-1, n, CharacterStyle::class.java) < n ||
                t.nextSpanTransition(-1, n, LeadingMarginSpan::class.java) < n ||
                t.nextSpanTransition(-1, n, LineBackgroundSpan::class.java) < n ||
                t.nextSpanTransition(-1, n, AlignmentSpan::class.java) < n ||
                t.nextSpanTransition(-1, n, TabStopSpan::class.java) < n
        }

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
 * The `translationX` of [v] and of every view it's drawn in: how far right of their whole px they draw it. Layout puts
 * views at whole px; a translation (HaButton centring its label) moves one by a fraction. A walk up the parents, a few
 * float adds, no allocation: read at draw.
 */
internal fun viewTranslationX(v: View): Float {
    var x = 0f
    var at: View? = v
    while (at != null) {
        x += at.translationX
        at = at.parent as? View
    }
    return x
}

/**
 * Whether GeckoView's box for [v] starts on a whole px where Vitro lays [v] out, up to the card it's in: the runs put
 * glyphs in the bins of a line drawn from there, so a line GeckoView starts at a fraction of a px instead (one placed
 * after a text, centred, or in a card at a fraction, #3034's moved table) draws whole, as Android lays it out. Read
 * from where each parent put each view on the way up, whatever lays it out:
 * - at its parent's content start (its padding and its own margin), where the box starts too;
 * - in a row ([LinearLayout], horizontal) after siblings of a set width that aren't text: a text's width is its
 *   glyphs' in GeckoView, a fraction of a px, and the next box starts there;
 * - centred, at a set width (or its parent's) with an even number of px either side: (box − width) / 2 is whole in
 *   GeckoView's app units too.
 * The walk ends at a card ([CardSurface]) or the dashboard ([VitroView]), whose fraction is known ([ExactOrigin.of]):
 * 0 only. A walk up the parents and along a row's siblings, no allocation: read at draw.
 */
internal fun startsOnWholePx(v: View): Boolean {
    var child = v
    while (true) {
        if (child is CardSurface || child is VitroView) return ExactOrigin.of(child) == 0f
        (child.layoutParams as? ExactOrigin.Carrier)?.let { return it.originFraction == 0f }
        val parent = child.parent as? ViewGroup ?: return true
        if (!placedOnWholePx(parent, child)) return false
        child = parent
    }
}

/** [startsOnWholePx]'s step: whether [parent] put [child] where GeckoView's box for it starts on a whole px too. */
private fun placedOnWholePx(parent: ViewGroup, child: View): Boolean {
    val lp = child.layoutParams
    val margin = (lp as? ViewGroup.MarginLayoutParams)?.leftMargin ?: 0
    val start = parent.paddingLeft + margin
    if (child.left == start) return true
    if (parent is LinearLayout && parent.orientation == LinearLayout.HORIZONTAL) {
        var x = parent.paddingLeft
        for (i in 0 until parent.childCount) {
            val s = parent.getChildAt(i)
            if (s === child) return child.left == x + margin
            if (s.visibility == View.GONE) continue
            val sl = s.layoutParams as? LinearLayout.LayoutParams ?: return false
            if (s is TextView || sl.width < 0 || sl.weight != 0f) return false
            x += sl.leftMargin + s.width + sl.rightMargin
        }
        return false
    }
    if (lp == null || lp.width == ViewGroup.LayoutParams.WRAP_CONTENT) return false
    if (parent.layoutParams?.width == ViewGroup.LayoutParams.WRAP_CONTENT) return false
    val rightMargin = (lp as? ViewGroup.MarginLayoutParams)?.rightMargin ?: 0
    val free = parent.width - parent.paddingLeft - parent.paddingRight - margin - rightMargin - child.width
    return free > 0 && free % 2 == 0 && child.left == start + free / 2
}

/**
 * Where the cluster each char of [t] starts ends, from Gecko's [starts] (its length + 1 entries): a char and every
 * char after it that advances 0 and isn't a space (a surrogate's low half, a mark), never split into two runs. One pass
 * from the end, so a long run of marks costs its length, not its square.
 */
internal fun clusterEnds(starts: FloatArray, t: CharSequence): IntArray {
    val n = t.length
    val ends = IntArray(n)
    for (i in n - 1 downTo 0) {
        val next = i + 1
        ends[i] = if (next < n && starts[next + 1] == starts[next] && !Character.isWhitespace(t[next])) ends[next] else next
    }
    return ends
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

    /** How near a bin's edge, in bins, a position is on it: a float's error at a page's x, with room. */
    private const val EDGE = 1e-3f

    /** How far right of an edge a run that starts on it is drawn, px: far under anything drawn, past a float's error. */
    const val NUDGE = 1e-3f

    /** Whether [x] is on the edge between two bins, where a float's error picks the side. */
    fun onEdge(x: Float, bin: Float = BIN): Boolean {
        val b = x / bin
        return kotlin.math.abs(b - floor(b) - 0.5f) < EDGE
    }

    /**
     * The bin GeckoView draws a glyph at [x] in. Its positions are whole app units, so one on an edge is exactly on it
     * and goes right, where the float sum that stands for it can land a hair under.
     */
    fun ofGecko(x: Float, bin: Float = BIN): Long = of(x + EDGE * bin, bin)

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
            // Android's own advances from Gecko's start of the run, against Gecko's start of each later cluster. A glyph
            // that Android's advances put on a bin's edge lands on either side by a float's error, so it starts a run of
            // its own, on Gecko's start, which is where Gecko's bin is decided too.
            var end = clusterEnds[i]
            while (end < n) {
                val drawn = x0 + gecko[i] + android[end] - android[i]
                if (onEdge(drawn, bin) || of(drawn, bin) != ofGecko(x0 + gecko[end], bin)) break
                end = clusterEnds[end]
            }
            if (count == maxRuns) return -1
            ends[count++] = end
            i = end
        }
        return count
    }
}
