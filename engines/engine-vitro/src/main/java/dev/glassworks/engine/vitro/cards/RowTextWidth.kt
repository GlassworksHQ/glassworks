/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Rect
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.method.TransformationMethod
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntityRowView.Companion.breaksAfterSlash
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoWrap
import kotlin.math.max

/**
 * The widths an entities row shares out between its name and its state, as GeckoView measures them. Android's are rounded
 * up to whole px, so the name came out a fraction of a px too narrow for its "T…", and a date took a word more on its
 * line than the page does (#4010).
 */
internal object RowTextWidth {
    /**
     * The width of [text]'s widest run that can't wrap, by [width] of a part of it: broken at blanks and after a slash
     * ([breaksAfterSlash]), after a hyphen or one of [ENDINGS], and in Thai, Chinese or Japanese between words or characters too, as GeckoView's
     * `LineBreaker` breaks them with no blank there (#4085). GeckoView finds Thai words by a model of its own, so it can
     * break one where Android's dictionary doesn't.
     */
    inline fun widestRun(text: CharSequence, width: (Int, Int) -> Float): Float {
        val between = betweenChars(text)
        var widest = 0f
        var start = 0
        for (i in 0..text.length) {
            if (i == text.length || Character.isWhitespace(text[i])) {
                if (i > start) widest = max(widest, width(start, i))
                start = i + 1
            } else if (breaksAfterSlash(text, i) || i + 1 in between) {
                widest = max(widest, width(start, i + 1))
                start = i + 1
            }
        }
        return widest
    }

    /**
     * Where a line of [text] may end when it has characters that wrap with no blank between them, or a hyphen, a dash or
     * one of [ENDINGS], else nothing. Never between a slash and a digit, where a newer Android would break ([breaksAfterSlash]).
     */
    fun betweenChars(text: CharSequence): Set<Int> =
        if (text.none { it in DASHES || it in ENDINGS } && !GeckoWrap.breaksBetweenChars(text)) emptySet()
        else GeckoWrap.lineBreaks(text.toString()).filterTo(HashSet()) { it >= text.length || text[it - 1] != '/' || !Character.isDigit(text[it]) }

    /**
     * [text] for a layout that wraps it, with a zero-width space after each hyphen or dash a line may end at: Android's
     * line breaker leaves "Semi-automatic" to its hyphenation, which is off, and would split "auto" from "matic" (#4091).
     */
    fun breakable(text: CharSequence): CharSequence {
        if (text.none { it in DASHES }) return text
        val ends = betweenChars(text).filter { it < text.length && text[it - 1] in DASHES && !Character.isWhitespace(text[it]) && text[it] != ZERO_WIDTH_SPACE }
        if (ends.isEmpty()) return text
        return SpannableStringBuilder(text).apply { for (end in ends.sortedDescending()) insert(end, ZERO_WIDTH_SPACE.toString()) }
    }

    /** Shows a view's text as [breakable] gives it. Its own text stays as set, for [setTextIfChanged] and TalkBack. */
    object Breakable : TransformationMethod {
        override fun getTransformation(source: CharSequence?, view: View?): CharSequence? = source?.let(::breakable)

        override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) = Unit
    }

    /** [EntityRowSupport.shrinkEndWidth] unrounded, for a state of [text] in a row with [content] px inside its padding. */
    fun exactEnd(content: Int, density: Float, text: CharSequence, paint: TextPaint): Float {
        val measure = Measure(text, paint, density)
        return exactEnd(content, density, measure.width(0, text.length), widestRun(text, measure::width))
    }

    /** The same for a text [full] px wide whose widest run is [widest] px. */
    private fun exactEnd(content: Int, density: Float, full: Float, widest: Float): Float {
        val basis = 0.3f * content
        val over = (40f + 24f) * density + basis + full - content
        val shrunk = if (widest < full && over > 0f) max(full - over * full / (basis + full), widest) else full
        return shrunk.coerceIn(0f, content.toFloat())
    }

    /** Whether a line of [layout] is wider than [box] px, the blank it breaks at aside. */
    fun overruns(layout: Layout?, paint: TextPaint, density: Float, box: Float): Boolean {
        val l = layout ?: return false
        val measure = Measure(l.text, paint, density)
        return (0 until l.lineCount).any { measure.width(l.getLineStart(it), l.getLineVisibleEnd(it)) > box + ROUNDING }
    }

    /**
     * [target], the width [texts] wrap in under each other ([EntityRowSupport.shrinkEndWidth]), or a px less when a line of
     * theirs fits only for its rounding up: a row [content] px wide inside its padding gives them a fraction less (#4110).
     */
    fun wrapWidth(target: Int, widest: Int, content: Int, density: Float, texts: List<TextView>): Int {
        if (target - 1 < widest) return target
        val measures = texts.map { Measure(it.text, it.paint, density) }
        val exact = exactEnd(content, density, texts.indices.maxOf { measures[it].width(0, texts[it].text.length) },
            texts.indices.maxOf { widestRun(texts[it].text, measures[it]::width) })
        return if (exact < target && texts.any { widestLine(it, target, density) > exact + ROUNDING }) target - 1 else target
    }

    /** How wide [view]'s text's widest line is in [width] px, laid out as it's shown; the last few are kept, as a row asks in every measure. */
    private fun widestLine(view: TextView, width: Int, density: Float): Float =
        lines.getOrPut(listOf(view.text.toString(), width, view.textSize, view.typeface, density)) {
            val text = breakable(view.text)
            val l = StaticLayout.Builder.obtain(text, 0, text.length, view.paint, width).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).setIncludePad(false).build()
            val measure = Measure(text, view.paint, density)
            (0 until l.lineCount).maxOf { measure.width(l.getLineStart(it), l.getLineVisibleEnd(it)) }
        }

    private val lines = object : LinkedHashMap<List<Any?>, Float>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<Any?>, Float>) = size > 64
    }

    private class Measure(text: CharSequence, paint: TextPaint, density: Float) {
        private val au = GeckoTextCut.appUnitsPerDevPx(density)
        private val advances = GeckoTextCut.cachedAdvances(text, paint, au)

        fun width(from: Int, to: Int): Float {
            var sum = 0L
            for (i in from until to) sum += advances[i]
            return sum.toFloat() / au
        }
    }

    /** The hyphens and dashes a line may break at: "Semi-" over "automatic" (#4091). A no-break hyphen isn't one. */
    private const val DASHES = "-\u2010\u2012\u2013\u2014"

    /**
     * Other characters a line may break after with no blank (UAX #14's `EX`, `BA`, `CL` and `IN`): "news?" over "page=two"
     * (#4115). After a dot, a comma, an underscore, a percent sign or a bracket GeckoView keeps the letters that follow.
     */
    private const val ENDINGS = "?!|}\u2026"

    private const val ZERO_WIDTH_SPACE = '\u200B'

    /** Less than half an app unit, for the float share of a width. */
    private const val ROUNDING = 0.01f
}
