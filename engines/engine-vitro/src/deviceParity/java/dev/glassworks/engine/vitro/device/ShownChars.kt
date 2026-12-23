/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.text.Layout
import dev.glassworks.engine.vitro.ui.ExactTextClip
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Which characters of a drawn line the device run's dump counts as shown ([VitroDump]), as the web probe counts HA's
 * (lib/devicepage.mjs): a character is shown when the middle of its advance is inside the clip. Its advance, not its
 * ink: a glyph can overhang its advance (the "T" of "Thursday" pokes left of the edge it starts on) without being cut.
 *
 * The web reads GeckoView's advances against an edge in app units. Vitro's clip is whole px, so its right edge gets
 * half a px of slack for the fraction Gecko's box may end at; a view that knows its edge exactly ([ExactTextClip]) gets
 * none. A name cut bare at its box is read at Gecko's advances against its exact edge (`GeckoBareCut`): with the
 * slack, "Hall Lamp" kept a fourth letter whose middle is 0.05 px past the 143.0 edge both engines clip it at (#1305).
 */
internal object ShownChars {
    /** The right edge a character's middle may reach, screen px: [clipRight] with the slack, or the exact edge. */
    fun rightEdge(clipRight: Int, exactRight: Float?): Float =
        exactRight?.let { min(clipRight + SLACK, it) } ?: (clipRight + SLACK)

    /**
     * Where the char at [offset] of [layout]'s [line] starts and ends on screen, left to right: where [exact] says the
     * view draws it ([viewLeft] + its x; its visual span first, ExactTextClip.drawnSpan), else where the layout places
     * it from [originX]. Measure all [count] UTF-16 units of the grapheme together, including at a wrapped line end.
     *
     * On a [bidi] line (a right-to-left paragraph, or right-to-left letters in it) a char's edges aren't the carets of
     * its offset and the next: a right-to-left char's next caret is its left edge, the line's last char is its leftmost
     * in a right-to-left paragraph, and a caret where two runs meet sits on one of them only. There the layout's own
     * highlight of that one char says where it is drawn. Reading the line's last char to the line's right edge left
     * every right-to-left run's leftmost glyph out of its box ("קירור" 38 device px wide where GeckoView's is 48), and
     * the weight and width gates read the glyph it cut (#3056).
     */
    fun span(
        layout: Layout, line: Int, offset: Int, originX: Float, viewLeft: Float, exact: ExactTextClip?,
        bidi: Boolean = bidi(layout, line), count: Int = 1,
    ): Pair<Float, Float> {
        val next = offset + count
        exact?.drawnSpan(offset)?.let { (l, r) ->
            var left = l
            var right = r
            for (i in offset + 1 until next) {
                val span = exact.drawnSpan(i) ?: continue
                left = min(left, span.first)
                right = max(right, span.second)
            }
            return viewLeft + left to viewLeft + right
        }
        val end = layout.getLineEnd(line)
        val gx0 = exact?.drawnX(offset)
        val gx1 = exact?.drawnX(next)
        if (bidi && gx0 == null) {
            // A wrapped line's last char: a highlight to the next line's start is one of two lines, which Android fills
            // out to the paragraph's edge. It is read from its own caret and advance instead, on its own line.
            if (next >= end && line < layout.lineCount - 1) {
                val x = originX + layout.getPrimaryHorizontal(offset)
                val w = Layout.getDesiredWidth(layout.text, offset, next, layout.paint)
                return if (layout.isRtlCharAt(offset)) x - w to x else x to x + w
            }
            val path = Path()
            layout.getSelectionPath(offset, next, path)
            val r = RectF()
            path.computeBounds(r, true)
            if (r.right > r.left) return originX + r.left to originX + r.right
            // A zero-width char (a direction mark) is where its caret is.
            val x = originX + layout.getPrimaryHorizontal(offset)
            return x to x
        }
        val x0 = if (gx0 != null) viewLeft + gx0 else originX + layout.getPrimaryHorizontal(offset)
        val x1 = if (gx0 != null && gx1 != null) viewLeft + gx1
            else if (next < end) originX + layout.getPrimaryHorizontal(next) else originX + layout.getLineRight(line)
        return min(x0, x1) to max(x0, x1)
    }

    /**
     * One iterator per run. A clip keeps or drops the entire flag, joined emoji or accented letter (#3135), and the
     * entire conjunct ([Conjuncts], #3157). [following]: the break after an offset, the platform's own unless a test
     * stands in for an older ICU.
     */
    class Graphemes(private val text: CharSequence, private val following: (Int) -> Int = platform(text)) {
        /** Never read through an ellipsis or into the next line. */
        fun units(offset: Int, end: Int): Int {
            var next = following(offset)
            // Past [end] is clamped below; BreakIterator.DONE (-1) at the text's end stops it.
            while (next > offset && Conjuncts.joins(text, next)) next = following(next)
            return min(next, end) - offset
        }

        private companion object {
            fun platform(text: CharSequence): (Int) -> Int = if (Build.VERSION.SDK_INT >= 24) {
                android.icu.text.BreakIterator.getCharacterInstance(Locale.ROOT).also { it.setText(text.toString()) }::following
            } else {
                java.text.BreakIterator.getCharacterInstance(Locale.ROOT).also { it.setText(text.toString()) }::following
            }
        }
    }

    /**
     * Unicode 15.1's conjunct rule (GB9c): no grapheme break between a consonant, then a virama (with InCB=Extend marks
     * around it), and the next consonant, in the six scripts whose virama links them (Devanagari, Bengali, Gujarati,
     * Oriya, Telugu, Malayalam; Tamil's doesn't). The web's Intl.Segmenter follows it, and so does API 34's ICU 72
     * (CLDR's conjunct rule); the API 29 image's ICU 63 breaks after the virama, so a clip through `क्ष` read two
     * characters there and one on the web. The probe applies the same rule (lib/devicepage.mjs `joinsConjunct`), so both
     * read one glyph whatever their ICU.
     *
     * InCB=Extend is a table, not the platform's marks: ICU 63 is Unicode 11, which hasn't Telugu's nukta (U+0C3C,
     * Unicode 14), and a vowel sign such as `ु`, a non-spacing mark of combining class 0, isn't one. ICU 63 breaks before
     * an Extend mark it doesn't know, which is joined too: 15.1 never breaks before one (GB9).
     */
    object Conjuncts {
        private val LINKERS = intArrayOf(0x094D, 0x09CD, 0x0ACD, 0x0B4D, 0x0C4D, 0x0D4D)

        /** InCB=Consonant, as ranges: the scripts' consonants, their nukta forms and later additions. */
        private val CONSONANTS = intArrayOf(
            0x0915, 0x0939, 0x0958, 0x095F, 0x0978, 0x097F,
            0x0995, 0x09B9, 0x09DC, 0x09DF, 0x09F0, 0x09F1,
            0x0A95, 0x0AB9, 0x0AF9, 0x0AF9,
            0x0B15, 0x0B39, 0x0B5C, 0x0B5F, 0x0B71, 0x0B71,
            0x0C15, 0x0C39, 0x0C58, 0x0C5A,
            0x0D15, 0x0D3A,
        )

        /**
         * InCB=Extend, as ranges, for these scripts: the combining diacritics, the nuktas, Devanagari's stress signs,
         * Bengali's sandhi mark, Telugu's length marks, Malayalam's other viramas, the Vedic marks (all of combining
         * class other than 0) and ZWJ.
         */
        private val EXTEND = intArrayOf(
            0x0300, 0x034E, 0x0350, 0x036F,
            0x093C, 0x093C, 0x0951, 0x0954,
            0x09BC, 0x09BC, 0x09FE, 0x09FE,
            0x0ABC, 0x0ABC, 0x0B3C, 0x0B3C,
            0x0C3C, 0x0C3C, 0x0C55, 0x0C56,
            0x0D3B, 0x0D3C,
            0x1CD0, 0x1CD2, 0x1CD4, 0x1CE0, 0x1CE2, 0x1CE8, 0x1CED, 0x1CED, 0x1CF4, 0x1CF4, 0x1CF8, 0x1CF9,
            0x200D, 0x200D,
            0xA8E0, 0xA8F1,
        )

        private fun IntArray.holds(c: Int) = (indices step 2).any { c in this[it]..this[it + 1] }

        /** Whether the break before [at] in [text] is inside a conjunct, or before an Extend mark. */
        fun joins(text: CharSequence, at: Int): Boolean {
            if (at !in 1 until text.length) return false
            val next = Character.codePointAt(text, at)
            if (EXTEND.holds(next)) return true
            if (!CONSONANTS.holds(next)) return false
            var linked = false
            var i = at
            while (i > 0) {
                val c = Character.codePointBefore(text, i)
                i -= Character.charCount(c)
                when {
                    c in LINKERS -> linked = true
                    EXTEND.holds(c) -> Unit
                    else -> return linked && CONSONANTS.holds(c)
                }
            }
            return false
        }
    }

    /** Whether [line] of [layout] is laid out right to left, or holds a right-to-left char ([span]). */
    fun bidi(layout: Layout, line: Int): Boolean {
        if (layout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT) return true
        for (o in layout.getLineStart(line) until layout.getLineEnd(line)) if (layout.isRtlCharAt(o)) return true
        return false
    }

    /** Whether a character from [l] to [r] is shown between [clipLeft] and [rightEdge] ([rightEdge]'s answer). */
    fun shows(l: Float, r: Float, clipLeft: Int, rightEdge: Float): Boolean {
        val mid = (l + r) / 2f
        return mid >= clipLeft - SLACK && mid <= rightEdge
    }

    /**
     * One clip's edges, read three ways: what [shows], and with the edges moved [EDGE] in ([sure]) and out ([may]): the
     * characters on the edge (VitroDump's `inner` and `outer`, #3079).
     *
     * The band is built on the clip's own edges, the exact one when the view knows it, with no slack: the web probe's
     * is, and [EDGE] is already the sub-px either way. Built on the slack, a whole-px clip at 111 had its band from 111
     * to 112 where the web's is 110.5 to 111.5, so a "d" at 111.9 in Vitro passed against one at 110.7 on the web (#3089).
     * What [shows] keeps its slack, so a char Vitro shows under it, up to half a px past the clip, is on the edge.
     */
    class Edges(private val clipLeft: Int, clipRight: Int, exactRight: Float?, ownRight: Boolean = true) {
        val right = rightEdge(clipRight, exactRight)

        /**
         * The band's right edge: the exact edge, while the right clip is the view's own and that edge rounded (within
         * [SLACK] of it: a name's box at 143.3 is clipped at 143, and its band stays on 143.3, #3113). Otherwise the
         * nearer of the exact edge and the clip's: an ancestor that clips the view further in ([ownRight] false) cuts it
         * at its own edge, however near the view's exact one it is (an ancestor at 143 under a view edge at 143.3 has
         * its band on 143, #3124 review).
         */
        private val bandRight = when {
            exactRight == null -> clipRight.toFloat()
            ownRight && exactRight <= clipRight + SLACK -> exactRight
            else -> min(exactRight, clipRight.toFloat())
        }

        fun shows(l: Float, r: Float): Boolean = shows(l, r, clipLeft, right)

        /** Whether a character from [l] to [r] shows for sure: its middle more than [EDGE] inside the edges. */
        fun sure(l: Float, r: Float): Boolean {
            val mid = (l + r) / 2f
            return mid > clipLeft + EDGE && mid < bandRight - EDGE
        }

        /** Whether a character from [l] to [r] may show: its middle no more than [EDGE] outside the edges. */
        fun may(l: Float, r: Float): Boolean {
            val mid = (l + r) / 2f
            return mid >= clipLeft - EDGE && mid <= bandRight + EDGE
        }
    }

    /**
     * One clip's top and bottom, read as [Edges] reads its sides, for a line whose glyphs' middle is [middle]: the web
     * probe reads a character's own box, the font's ascent and descent about the baseline, not the line around it. The
     * line's whole px can be half in where its glyphs aren't (a list's date at the card's bottom edge, #3495).
     */
    class Rows(private val top: Int, private val bottom: Int) {
        fun shows(mid: Float): Boolean = mid >= top && mid <= bottom

        fun sure(mid: Float): Boolean = mid > top + EDGE && mid < bottom - EDGE

        fun may(mid: Float): Boolean = mid >= top - EDGE && mid <= bottom + EDGE

        companion object {
            /** The middle of the glyph box Gecko gives a line on [baseline]: the ascent and the descent, each rounded up. */
            fun middle(baseline: Float, ascent: Float, descent: Float): Float = baseline + (ceil(descent) - ceil(ascent)) / 2f
        }
    }

    /**
     * How near the edge it's read against a character's middle is on the edge, inside or out, device px (#3079). The
     * engines place a glyph a few hundredths of a px apart: Bubble's "Kitchen Pendant" has its "d" at 111.024 device px
     * on HA's page and 110.963 in Vitro, against a scroll port's edge at 111.0. Such a character reads either way
     * (ParityGates.sameButEdge): sub-px rounding, which the parity bar doesn't chase. The web probe uses the same half
     * device px (lib/devicepage.mjs, `EDGE`).
     */
    const val EDGE = 0.5f

    private const val SLACK = 0.5f
}
