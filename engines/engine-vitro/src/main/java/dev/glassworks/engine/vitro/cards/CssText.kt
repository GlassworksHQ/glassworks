/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CastingText
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoWrap
import dev.glassworks.engine.vitro.ui.INK_FREE
import dev.glassworks.engine.vitro.ui.ShowsInkPastLine
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.cssNoOptionalLigatures
import dev.glassworks.engine.vitro.ui.directionMark
import dev.glassworks.engine.vitro.ui.drawText
import dev.glassworks.engine.vitro.ui.hebrewLine
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.showInkPast
import dev.glassworks.ui.Inter
import kotlin.math.roundToInt

internal fun cssText(
    ctx: VitroCardContext, sizeCss: Float, color: Int, weight: Int = Inter.REGULAR, exactEllipsis: Boolean = false,
    view: GeckoCutText = GeckoCutText(ctx.context),
): TextView = view.apply {
    this.exactEllipsis = exactEllipsis
    setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeCss * ctx.theme.fontScale)
    setTextColor(color)
    pageFont(ctx, weight)
    includeFontPadding = false
    // A panel's own style can space every text's lines out, on top of the height they're given (the Aqara S1's by 1.1).
    setLineSpacing(0f, 1f)
}

/**
 * Whether a block of this text alone has no line in the browser: spaces, tabs and line feeds collapse to nothing, so a
 * `title: " "` is truthy, and has its header, with no line in it. A no-break space keeps its line.
 */
internal fun CharSequence.collapses(): Boolean = all { it == ' ' || it == '\t' || it == '\n' }

/**
 * [collapses] for the text this view shows, which on a right-to-left page can start with the mark that [CssBlockText] puts
 * before it. An empty one has no line either.
 */
internal val TextView.hasNoLine: Boolean
    get() = text.let { t -> (if (t.startsWith('\u200F') || t.startsWith('\u200E')) t.subSequence(1, t.length) else t).collapses() }

/** This name, or an empty one where the browser shows none ([collapses]). */
internal fun String.orNoLine(): String = if (collapses()) "" else this

/**
 * Makes [tv]'s text (set before) one CSS line box [lineHeight] times its font size, its leading split as Blink does. With
 * [cumulative] a text of several lines stacks them as GeckoView does, unrounded ([CssLineBoxSpan]). With [gecko] too,
 * each line's baseline goes where GeckoView snaps it: the device px nearest its exact top plus GeckoView's split
 * ([CssLineBoxSpan.geckoAbove]). A text that [collapses] has none: the view is as tall as its paddings.
 */
internal fun lineBox(ctx: VitroCardContext, tv: TextView, sizeCss: Float, lineHeight: Float, cumulative: Boolean = false, gecko: Boolean = false, origin: Float = 0f) {
    val fm = tv.paint.fontMetrics
    // A text of 0 px has a line of 0, also where [lineHeight] is a height over that 0.
    val total = if (sizeCss > 0f) lineHeight * sizeCss * ctx.dp * ctx.theme.fontScale else 0f
    val above = CssLineBoxSpan.above(-fm.ascent, fm.descent, total, ctx.dp)
    val baseline = if (gecko) CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, total) else Float.NaN
    val none = tv.text.isNotEmpty() && tv.hasNoLine
    // One line of no height: Android starts another at a line feed.
    val text = android.text.SpannableString(if (none) " " else tv.text)
    val box = if (none) CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, 0f, 0f))
        else CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, total - above), cumulative || gecko, baseline).also { it.origin = origin }
    text.setSpan(box, 0, text.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    tv.text = text
}

/**
 * [tv] takes the page's direction and sits on GeckoView’s normal line box, its baseline too (#4007): a taller one (#4103)
 * with Hebrew or Thai in it, as `line-height: normal` counts every font it draws with ([hebrewLine]). [exact]: another font's
 * ascent and descent are each rounded up to a px, as GeckoView's are, where Android rounds them: a "▸" at 21 px is 23 over the
 * baseline and 7 under it, not 22 and 6.
 */
internal fun normalLineBox(tv: TextView, exact: Boolean = false, keepInk: Boolean = false): Float {
    val (height, above) = normalLineBoxMetrics(tv, exact, keepInk)
    val line = height.roundToInt()
    if (tv.minHeight != line) tv.minHeight = line
    // A TextView given only an end keeps itself at the top, and TOP or CENTER_VERTICAL is TOP.
    tv.gravity = (tv.gravity and Gravity.VERTICAL_GRAVITY_MASK.inv()) or Gravity.CENTER_VERTICAL
    if (tv is GeckoCutText) {
        tv.pageParagraph = true
        tv.setNormalLineBox(line, above.roundToInt())
    }
    return height
}

/** Per-line normal height and ascent above baseline (px), counting fallback fonts and optionally ink bounds. */
internal fun normalLineBoxMetrics(tv: TextView, exact: Boolean = false, keepInk: Boolean = false): Pair<Float, Float> {
    val (normal, ascent) = normalLineMetrics(tv, exact)
    // A fallback's combining marks can extend beyond the ascent reported for its base glyphs.
    val ink = if (keepInk) android.graphics.Rect().also { tv.paint.getTextBounds(tv.text.toString(), 0, tv.text.length, it) } else null
    val above = maxOf(ascent, -(ink?.top ?: 0).toFloat())
    val height = above + maxOf(normal - ascent, (ink?.bottom ?: 0).toFloat())
    return height to above
}

/**
 * The `line-height: normal` line of what [tv] says, px, every font it draws with counted, and how much of it is over the
 * baseline. [exact]: as [normalLineBox]'s.
 */
internal fun normalLineOf(tv: TextView, exact: Boolean = false): Pair<Int, Float> {
    val (height, above) = normalLineMetrics(tv, exact)
    return height.roundToInt() to above
}

private fun normalLineMetrics(tv: TextView, exact: Boolean): Pair<Float, Float> {
    val fm = tv.paint.fontMetrics
    val (own, ownAbove) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize)
    val fonts = listOfNotNull(hebrewLine(tv.text, tv.textSize), HaControlSelectMenu.fallbackLine(tv.paint, tv.text), if (exact) otherFontsLine(tv) else null)
    val above = fonts.maxOf { it[0].toFloat() }.coerceAtLeast(ownAbove)
    return (above + fonts.maxOf { it[1].toFloat() }.coerceAtLeast(own - ownAbove)) to above
}

/** How far the fonts of [tv]'s text reach over and under its baseline, px, when one of them isn't its own; else null. */
private fun otherFontsLine(tv: TextView): IntArray? {
    val em = 1_000f
    // Before Android 9 a layout doesn't say so: the "▸" of a speaker's place comes from a font that reaches this far there too.
    val line = if (!dev.glassworks.platform.Platform.hasFallbackLineSpacing && '\u25B8' in tv.text) intArrayOf(1_069, 293)
    else HaControlSelectMenu.fallbackLine(android.text.TextPaint(tv.paint).apply { textSize = em }, tv.text)
    val own = android.text.TextPaint(tv.paint).apply { textSize = em }.fontMetrics
    if (line[0] <= -own.ascent + 1 && line[1] <= own.descent + 1) return null
    return IntArray(2) { kotlin.math.ceil(line[it] * tv.textSize / em - 1f / 64f).toInt() }
}

/** [lineBox] for a text on a tight line that no box clips: its letters show past the line, above and below ([INK_FREE]). */
internal fun openLineBox(ctx: VitroCardContext, tv: TextView, sizeCss: Float, lineHeight: Float, gecko: Boolean = false) {
    lineBox(ctx, tv, sizeCss, lineHeight, gecko = gecko)
    tv.showInkPast(INK_FREE)
}

/**
 * [tv]'s text (set before) on GeckoView's `line-height: normal` lines: its own font's ([line] px tall, [above] of it over
 * the baseline), or taller with Hebrew in it, whose fallback font reaches further each way ([hebrewLine]).
 */
internal fun normalLines(tv: TextView, line: Float, above: Float) {
    val hebrew = hebrewLine(tv.text, tv.textSize)
    val top = if (hebrew == null) above else maxOf(above, hebrew[0].toFloat())
    val bottom = if (hebrew == null) line - above else maxOf(line - above, hebrew[1].toFloat())
    val text = android.text.SpannableString(tv.text)
    text.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, top, bottom)), 0, text.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    tv.text = text
}

/**
 * A text that wraps as CSS's `white-space: normal` does: greedily, each line taking every word that fits, where a line
 * may break, with no hyphens (CSS's `hyphens: manual`). A word too wide for a line on its own is still broken where it
 * must, as `overflow-wrap: break-word` does: as many letters as fit, at least one a line. Android's default, the
 * high-quality breaker, balances lines instead and can leave a piece of an overlong word running past the line (bold
 * 13 px "Humidity" in 11 px: "H", "um", "i", … where GeckoView has "H", "u", "m", "i", …).
 */
internal fun TextView.cssWrap() {
    breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
    hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
    // Its lines are as wide as GeckoView's, which keeps "fi" and "fl" apart (#3509).
    if (this is dev.glassworks.engine.vitro.ui.PicksLigatures) cssNoOptionalLigatures()
}

/**
 * Whether this is one of Unicode's bidi controls (ALM, LRM, RLM, the embeddings, overrides and isolates): zero width,
 * never drawn, and no text a reader compares; [CssBlockText]'s direction mark is one.
 */
internal fun Char.isBidiControl(): Boolean =
    this == '\u061C' || this == '\u200E' || this == '\u200F' || this in '\u202A'..'\u202E' || this in '\u2066'..'\u2069'

/**
 * [cssText]'s text as a [CssBlockText]: a block (an `h1.card-header`) whose lines break between words only and whose
 * too-wide word overflows.
 */
internal fun cssBlockText(ctx: VitroCardContext, sizeCss: Float, color: Int, weight: Int = Inter.REGULAR): TextView = CssBlockText(ctx.context).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeCss * ctx.theme.fontScale)
    setTextColor(color)
    pageFont(ctx, weight)
    includeFontPadding = false
    // Lines that fit fill as CSS's do, not balanced as Android's default breaker leaves them.
    cssWrap()
}

/**
 * A block of text that keeps its words whole and lets one too wide for it overflow, as HA's `h1.card-header` does
 * (`display: block`, `white-space: normal`, no `overflow-wrap` and no `overflow`: `ha-card.ts`, frontend 20261125.1).
 * CSS breaks its lines between words only, so a word wider than the box stays whole on its line and runs on past the
 * box's end: a glance card's "Downstairs" in a card 150 px wide is 1.4 px wider than its title's box, and stays one
 * line where Android broke it into "Downstair" / "s" and the entities under it moved down a line.
 *
 * While every word fits, it is the TextView it was, breaking greedily ([cssWrap]) at the same spaces CSS does. Once one doesn't, it shows the
 * lines GeckoView breaks ([GeckoWrap.breakLines], in app units), start-aligned, and measures itself as wide as the widest
 * of them, past the width its parent offers, so its own content box doesn't cut the word. A line that runs past that
 * width, its end padding and all, runs past the card too, and nothing between it and the card clips it ([CardSpill]), as
 * `ha-card`, which sets no `overflow`, clips nothing: GeckoView draws the ")" of "(הטמפרטורות)" past a 150 px card's edge.
 * [getText] then answers those lines; TalkBack reads the whole text from the content description, unless the caller set
 * one of its own, which it never replaces or clears (#2680). In a right-to-left page the line keeps its start, the box's
 * right, and runs past the left ([layout], #3479). In a script Gecko breaks between characters, it stays Android's.
 *
 * Its paragraph takes the page's direction ([pageRtl]), as the header does (CSS's inherited `direction`, which HA sets
 * from the language; `.card-header` has no `dir="auto"`), never its text's first strong letter, Android's default: in a
 * left-to-right dashboard a title in Hebrew starts at the card's left edge and an overlong word of it runs past the
 * right one, as GeckoView draws it, where Android set it against the right edge and moved it by the widening (#2679).
 * Android ignores a view's `textDirection` in an app that doesn't declare `supportsRtl` (none of ours do), so a text
 * whose first strong letter disagrees with the page shows behind a zero-width mark of the page's direction (U+200E or
 * U+200F), which the paragraph then takes; [getText] answers it, and the description reads the text without it. On a
 * panel, where Android lays every view out left to right, a Hebrew dashboard's page is right to left all the same: there
 * an English title is a right-to-left paragraph, as HA's is (#2828).
 */
internal open class CssBlockText(context: Context) : CastingText(context), dev.glassworks.engine.vitro.ui.PicksLigatures, ShowsInkPastLine {
    /** Its optional ligatures, picked by its text (VitroFonts.kt, cssLigatures). */
    override var ligatureRule: dev.glassworks.engine.vitro.ui.CssLigatureRule? = null

    override var inkPast = 0
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        if (inkPast == 0 || !drawText(canvas, inkPast)) super.onDraw(canvas)
    }

    override fun hasOverlappingRendering(): Boolean = inkPast == 0 && super.hasOverlappingRendering()

    /** The text the caller set, and whether this view is setting its own lines. */
    private var whole: CharSequence = ""
    private var setting = false

    /** What the shown lines were made from: the text, the box (px), the paint and the view's direction. */
    private var madeFor: CharSequence? = null
    private var madeRtl = false
    private var madeBox = -1
    private var madeSize = 0f
    private var madeTypeface: Typeface? = null
    private var madeSpacing = 0f

    /**
     * Whether the view shows other text than [whole] (GeckoView's lines, or [whole] behind a direction mark), and the
     * widest of the lines, px (0 while whole).
     */
    private var lined = false
    private var widest = 0

    /**
     * The description the caller set (null: none), and whether this view is setting its own. Built in code only: these
     * initializers run after TextView's constructor, so they would clear a description its XML attributes set.
     */
    private var callerDescription: CharSequence? = null
    private var describing = false

    override fun setContentDescription(contentDescription: CharSequence?) {
        if (!describing) {
            callerDescription = contentDescription
            // The caller cleared its own while the lines show: TalkBack reads the whole text from this view's again.
            if (contentDescription == null && lined) return describe(whole.toString())
        }
        super.setContentDescription(contentDescription)
    }

    /** This view's own description ([text], or none), only while the caller hasn't set one. */
    private fun describe(text: CharSequence?) {
        if (callerDescription != null) return
        describing = true
        try {
            contentDescription = text
        } finally {
            describing = false
        }
    }

    /** The view's direction changed: the next measure fits the text again, its mark included. */
    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        madeFor = null
    }

    /**
     * The mark that gives the paragraph [text] (chars [start] to [end]) the page's direction ([pageRtl]), or null when
     * Android already gives it that one.
     */
    private fun mark(text: CharSequence = whole, start: Int = 0, end: Int = text.length): Char? =
        directionMark(this, pageRtl(this), text, start, end)

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        ligatureRule?.pick(text)
        if (!setting) {
            whole = text ?: ""
            madeFor = null
            if (lined) {
                lined = false
                widest = 0
                describe(null)
            }
        }
    }

    /** How much wider than its parent offered the view measured itself, px, in a right-to-left page ([layout]). */
    private var pastStart = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        pastStart = 0
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            showWhole(mark())
            overflows = false
            updateSpill()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val offered = MeasureSpec.getSize(widthMeasureSpec)
        val box = offered - compoundPaddingLeft - compoundPaddingRight
        fit(box)
        if (widest > box) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(widest + compoundPaddingLeft + compoundPaddingRight, MeasureSpec.EXACTLY), heightMeasureSpec)
            if (madeRtl) pastStart = measuredWidth - offered
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        // Past its end padding too, the line runs past what its parent gave it, and past the card (#2679 device parity).
        val startPadding = if (madeRtl) compoundPaddingRight else compoundPaddingLeft
        overflows = startPadding + widest > offered
        updateSpill()
    }

    /**
     * A parent lays its children out from the left on a panel, a right-to-left page too: a view wider than its box then
     * runs past the right, where the page has it run past the left. One that places it by its right edge, or centers it,
     * has it start left of the box already.
     */
    override fun layout(l: Int, t: Int, r: Int, b: Int) {
        super.layout(l, t, r, b)
        if (pastStart <= 0) return
        val margin = (layoutParams as? ViewGroup.MarginLayoutParams)?.leftMargin ?: 0
        if (l >= ((parent as? ViewGroup)?.paddingLeft ?: 0) + margin) offsetLeftAndRight(-pastStart)
    }

    /** Lets a line past the card run on unclipped ([CardSpill]). */
    private val spill = CardSpill(this)
    private var overflows = false

    private fun updateSpill() = if (overflows && inCard()) spill.spill() else spill.unspill()

    // [inCard]: measured before it was in one, it knew none.
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateSpill()
    }

    /**
     * Whether a [CardSurface] holds this view: outside one (More Info's vacuum areas, in a dialog that clips as HA's
     * `ha-dialog` content does) nothing spills, and no view above it stops clipping.
     */
    private fun inCard(): Boolean {
        var p = parent
        while (p is ViewGroup && p !is VitroView) {
            if (p is CardSurface) return true
            p = p.parent
        }
        return false
    }

    /** Lays [whole] out in a [box] px wide: whole while every word fits, else on GeckoView's lines. */
    private fun fit(box: Int) {
        val p = paint
        val rtl = pageRtl(this)
        if (madeFor === whole && madeRtl == rtl && madeBox == box && madeSize == p.textSize && madeTypeface === p.typeface && madeSpacing == p.letterSpacing) return
        madeFor = whole
        madeRtl = rtl
        madeBox = box
        madeSize = p.textSize
        madeTypeface = p.typeface
        madeSpacing = p.letterSpacing
        val mark = mark()
        if (whole.isEmpty() || GeckoWrap.breaksBetweenChars(whole)) {
            showWhole(mark)
            return
        }
        val text = GeckoWrap.collapse(whole, preLine = false)
        val au = GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density)
        val adv = GeckoTextCut.advances(text, p, au)
        val boxAu = GeckoTextCut.toAppUnits(maxOf(box, 0).toFloat(), au) // paddings wider than the column leave it none
        val lines = GeckoWrap.breakLines(text, adv, boxAu, preLine = false, nowrap = false)
        if (lines.none { line -> (line.start until line.end).sumOf { adv[it].toLong() } > boxAu }) {
            showWhole(mark)
            return
        }
        val built = SpannableStringBuilder()
        val starts = IntArray(lines.size)
        for ((i, line) in lines.withIndex()) {
            if (i > 0) built.append('\n')
            // Each line is a paragraph of its own, so each takes the mark its own first strong letter needs: in HA's h1,
            // one paragraph, a line of "Downstairs" / "התאורה" still starts at the left (#2679 review).
            val lineMark = mark(text, line.start, line.end)
            if (lineMark != null) built.append(lineMark)
            starts[i] = built.length
            built.append(text, line.start, line.end)
        }
        // The line boxes the caller gave the whole text, over every line.
        for (span in GeckoWrap.wholeSpans(whole)) built.setSpan(span, 0, built.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        var w = maxOf(box, 0).toFloat()
        for (i in lines.indices) {
            val end = if (i + 1 < starts.size) starts[i + 1] - 1 else built.length
            w = kotlin.math.max(w, Layout.getDesiredWidth(built, starts[i], end, p))
        }
        setting = true
        try {
            super.setText(built, BufferType.SPANNABLE)
        } finally {
            setting = false
        }
        lined = true
        // One px over the widest line, so Android never breaks it again.
        widest = kotlin.math.ceil(w).toInt() + 1
        describe(whole.toString())
    }

    /** Shows [whole], behind [mark] when its paragraph needs one. */
    private fun showWhole(mark: Char? = null) {
        if (mark == null && !lined) return
        val shown: CharSequence = if (mark == null) whole else SpannableStringBuilder(whole).insert(0, mark.toString())
        if (mark != null && lined && widest == 0 && text.toString() == shown.toString()) return
        lined = mark != null
        widest = 0
        // The next measure with a width makes the lines again.
        madeFor = null
        setting = true
        try {
            super.setText(shown, BufferType.SPANNABLE)
        } finally {
            setting = false
        }
        describe(if (mark == null) null else whole.toString())
    }
}
