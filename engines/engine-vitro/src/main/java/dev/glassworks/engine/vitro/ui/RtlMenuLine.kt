/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Paint
import android.text.Layout
import android.text.style.LineHeightSpan
import android.view.Gravity

// A right-to-left More Info menu line (#2292), as GeckoCutText draws it with `rtlEllipsis`: Gecko's
// `line-height: normal` box, the metrics its cut keeps, its paragraph mark and where its line starts.

/** Gecko's `line-height: normal` box for a menu line: [line] px tall, baseline [above] down; [ascent] and [descent] its cut keeps. */
internal data class NormalLine(val line: Int, val above: Int, val ascent: Int, val descent: Int) {
    companion object {
        /** No box: Android's own line. */
        val NONE = NormalLine(0, 0, 0, 0)
    }
}

/**
 * Whether a right-to-left menu's uncut text needs HA's RTL paragraph mark ([directionMark]): a fitting Latin-first
 * value like "Turbo 2 (מהירות)" or "Auto!" then orders its punctuation and mixed runs as Gecko does. So does a
 * number before any left-to-right letter (Gecko draws "2 Turbo" as "Turbo 2" in a right-to-left line), any
 * Arabic-Indic digit ("Auto ١ ٢"), and a letter whose bidi class isn't left to right: a modifier letter such as
 * "ˆ" (U+02C6, class ON) goes to the line's other end in Gecko's right-to-left line (#3090). Plain alphanumeric
 * left-to-right text that starts with a letter ("Auto", "Turbo 2", "Auto ۱۲" with Persian digits, class EN) draws
 * the same either way.
 */
internal fun needsRtlMark(t: CharSequence): Boolean {
    var sawLtrLetter = false
    for (i in 0 until t.length) {
        val c = t[i]
        if (!c.isLetterOrDigit() && !c.isWhitespace()) return true
        val d = Character.getDirectionality(c)
        if (d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) return true
        // Arabic-Indic digits stay right to left after a Latin letter too (W7 only turns European ones).
        if (d == Character.DIRECTIONALITY_ARABIC_NUMBER) return true
        // A letter of a neutral class (Lm's U+02C6–U+02CF are ON) is ordered by the paragraph's direction.
        if (c.isLetter() && d != Character.DIRECTIONALITY_LEFT_TO_RIGHT) return true
        if (c.isDigit() && !sawLtrLetter) return true
        if (d == Character.DIRECTIONALITY_LEFT_TO_RIGHT) sawLtrLetter = true
    }
    return false
}

/**
 * Where a left-aligned right-to-left line [l] is drawn from, px: Android draws it from `left - (int)extent`, dropping
 * the fractional width, and splits [letterSpacingPx] half-and-half where Gecko puts all of it on each glyph's left.
 * 0 for any other line ([gravity] not left, more than one line, or left to right).
 */
internal fun rtlLeftOrigin(l: Layout, gravity: Int, letterSpacingPx: Float): Float {
    val left = gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.LEFT
    if (!left || l.lineCount != 1 || l.getParagraphDirection(0) != Layout.DIR_RIGHT_TO_LEFT) return 0f
    val extent = l.getLineMax(0)
    return extent - extent.toInt() + if (letterSpacingPx != 0f && LetterSpacing.trimsEdges) letterSpacingPx else letterSpacingPx / 2f
}

/** Keeps a cut right-to-left line at least as tall as the full text's fallback font ([ascent], [descent] px, #2292). */
internal class KeepLineMetricsSpan(private val ascent: Int, private val descent: Int) : LineHeightSpan {
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        if (-ascent < fm.ascent) fm.ascent = -ascent
        if (descent > fm.descent) fm.descent = descent
        if (fm.ascent < fm.top) fm.top = fm.ascent
        if (fm.descent > fm.bottom) fm.bottom = fm.descent
    }
}

/**
 * GeckoView's `line-height: normal` box for a line with Hebrew in it: Noto Sans Hebrew's `hhea` ascent and descent
 * (2189 and -600 of 2048) at [sizePx], rounded out as FreeType rounds them. Gecko's box for such a line is the tallest
 * of the faces it uses, and Android rounds this face a pixel low (#2292). It assumes Noto Sans Hebrew is the device's
 * Hebrew fallback, as AOSP's fonts.xml maps `und-Hebr` on Android 8.1, 10 and 11. Null for a text with no Hebrew.
 */
internal fun hebrewLine(text: CharSequence, sizePx: Float): IntArray? {
    if (text.none { it in '\u0590'..'\u05FF' }) return null
    return intArrayOf(kotlin.math.ceil(2189f / 2048f * sizePx - 1f / 64f).toInt(), kotlin.math.ceil(600f / 2048f * sizePx - 1f / 64f).toInt())
}
