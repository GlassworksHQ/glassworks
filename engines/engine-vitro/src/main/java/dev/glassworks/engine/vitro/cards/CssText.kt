/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.util.TypedValue
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoWrap
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.cssTypeface

internal fun cssText(
    ctx: VitroCardContext, sizeCss: Float, color: Int, weight: Int = Inter.REGULAR, exactEllipsis: Boolean = false,
): TextView = GeckoCutText(ctx.context).apply {
    this.exactEllipsis = exactEllipsis
    setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeCss * ctx.theme.fontScale)
    setTextColor(color)
    cssTypeface = VitroFonts.typeface(ctx.context, weight, sizeCss)
    includeFontPadding = false
}

/**
 * Makes [tv]'s text (set before) one CSS line box [lineHeight] times its font size, its leading split as Blink does. With
 * [cumulative] a text of several lines stacks them as GeckoView does, unrounded ([CssLineBoxSpan]). With [gecko] too,
 * each line's baseline goes where GeckoView snaps it: the device px nearest its exact top plus GeckoView's split
 * ([CssLineBoxSpan.geckoAbove]).
 */
internal fun lineBox(ctx: VitroCardContext, tv: TextView, sizeCss: Float, lineHeight: Float, cumulative: Boolean = false, gecko: Boolean = false) {
    val fm = tv.paint.fontMetrics
    val total = lineHeight * sizeCss * ctx.dp * ctx.theme.fontScale
    val above = CssLineBoxSpan.above(-fm.ascent, fm.descent, total, ctx.dp)
    val baseline = if (gecko) CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, total) else Float.NaN
    val text = android.text.SpannableString(tv.text)
    text.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, total - above), cumulative || gecko, baseline), 0, text.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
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
}

/**
 * [cssText]'s text as a [CssBlockText]: a block (an `h1.card-header`) whose lines break between words only and whose
 * too-wide word overflows.
 */
internal fun cssBlockText(ctx: VitroCardContext, sizeCss: Float, color: Int, weight: Int = Inter.REGULAR): TextView = CssBlockText(ctx.context).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeCss * ctx.theme.fontScale)
    setTextColor(color)
    cssTypeface = VitroFonts.typeface(ctx.context, weight, sizeCss)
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
 * of them, past the width its parent offers, so its own content box doesn't cut the word (its parent, as HA's card, may).
 * [getText] then answers those lines; TalkBack reads the whole text from the content description, unless the caller set
 * one of its own, which it never replaces or clears (#2680). Right to left, or in a script Gecko breaks between
 * characters, it stays Android's.
 */
internal open class CssBlockText(context: Context) : TextView(context), dev.glassworks.engine.vitro.ui.PicksLigatures {
    /** Its optional ligatures, picked by its text (VitroFonts.kt, cssLigatures). */
    override var ligatureRule: dev.glassworks.engine.vitro.ui.CssLigatureRule? = null

    /** The text the caller set, and whether this view is setting its own lines. */
    private var whole: CharSequence = ""
    private var setting = false

    /** What the shown lines were made from: the text, the box (px) and the paint. */
    private var madeFor: CharSequence? = null
    private var madeBox = -1
    private var madeSize = 0f
    private var madeTypeface: Typeface? = null
    private var madeSpacing = 0f

    /** Whether the view shows GeckoView's lines rather than [whole], and the widest of them, px (0 while whole). */
    private var lined = false
    private var widest = 0

    /** The description the caller set (null: none), and whether this view is setting its own. */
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

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            showWhole()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val box = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
        fit(box)
        if (widest > box) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(widest + compoundPaddingLeft + compoundPaddingRight, MeasureSpec.EXACTLY), heightMeasureSpec)
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /** Lays [whole] out in a [box] px wide: whole while every word fits, else on GeckoView's lines. */
    private fun fit(box: Int) {
        val p = paint
        if (madeFor === whole && madeBox == box && madeSize == p.textSize && madeTypeface === p.typeface && madeSpacing == p.letterSpacing) return
        madeFor = whole
        madeBox = box
        madeSize = p.textSize
        madeTypeface = p.typeface
        madeSpacing = p.letterSpacing
        if (box <= 0 || whole.isEmpty() || layoutDirection == LAYOUT_DIRECTION_RTL || GeckoWrap.breaksBetweenChars(whole)) {
            showWhole()
            return
        }
        val text = GeckoWrap.collapse(whole, preLine = false)
        val au = GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density)
        val adv = GeckoTextCut.advances(text, p, au)
        val boxAu = GeckoTextCut.toAppUnits(box.toFloat(), au)
        val lines = GeckoWrap.breakLines(text, adv, boxAu, preLine = false, nowrap = false)
        if (lines.none { line -> (line.start until line.end).sumOf { adv[it].toLong() } > boxAu }) {
            showWhole()
            return
        }
        val built = SpannableStringBuilder()
        val starts = IntArray(lines.size)
        for ((i, line) in lines.withIndex()) {
            if (i > 0) built.append('\n')
            starts[i] = built.length
            built.append(text, line.start, line.end)
        }
        // The line boxes the caller gave the whole text, over every line.
        for (span in GeckoWrap.wholeSpans(whole)) built.setSpan(span, 0, built.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        var w = box.toFloat()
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

    private fun showWhole() {
        if (!lined) return
        lined = false
        widest = 0
        // The next measure with a width makes the lines again.
        madeFor = null
        setting = true
        try {
            super.setText(whole, BufferType.SPANNABLE)
        } finally {
            setting = false
        }
        describe(null)
    }
}
