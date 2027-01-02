/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.TextCast
import kotlin.math.max
import kotlin.math.roundToInt

/** A list item's content sets the height of its hanging bullet, even inside a table cell of fixed height. */
internal class MdListFrame(val content: MdBox) : FrameLayout(content.context) {
    init {
        clipChildren = false
        clipToPadding = false
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
        if (child is TextView) {
            // Gecko's decimal suffix is ". " (CounterStyleManager.cpp). The dot is in the label.
            // Measure its trailing space again if a web font replaces the fallback.
            val lp = child.layoutParams as LayoutParams
            val margin = -lp.width - child.paint.measureText(" ").roundToInt()
            if (lp.gravity == Gravity.RIGHT) lp.rightMargin = margin else lp.leftMargin = margin
        }
        // The content is measured first. A plain View takes the entire AT_MOST height, so the first bullet would
        // otherwise take all the room in a table cell and leave the following items zero height (#3300).
        val height = if (child is MdListSymbol) MeasureSpec.makeMeasureSpec(content.measuredHeight, MeasureSpec.EXACTLY) else heightSpec
        super.measureChildWithMargins(child, widthSpec, widthUsed, height, heightUsed)
    }
}

/**
 * A `disc` / `circle` / `square` list marker as GeckoView, the panels' web engine, paints it. Gecko's `::marker` for
 * these styles is the text "• " (U+2022, U+25E6 or U+25AA, then a space; CounterStyleManager.cpp), set in
 * `-moz-bullet-font`, a font of its own html.css declares (layout/style/res/html.css, the `@font-face` at its top):
 * 1024 units an em, whose disc is a circle 343 units across over x 115–458 and y 133–476 above the baseline, the ring
 * two contours (105–473 × 134–502 outside, 128–449 × 158–479 inside), the square 123–450 × 142–469, each glyph 574
 * units wide and the space 410. The outside marker ends where the item's content starts, on its first line's
 * baseline, at the item's font size. Measured on the device run (API 29, 14 px Roboto at 1.5x): a disc 7.1 px
 * across, its center 6.24 px over the baseline and 14.3 px before the text (Roboto's "•" is far smaller).
 */
class MdListSymbol(
    context: Context,
    private val content: View,
    /** 0 disc, 1 circle, 2 square. */
    private val kind: Int,
    private val color: Int,
    /** The item's font size in device px: the marker's, as `::marker` inherits it. */
    private val textSizePx: Float,
    private val rtl: Boolean,
    /** `text-shadow`, which the bullet casts as the text does. */
    private val cast: TextCast? = null,
) : View(context) {
    /** The marker's advance, "• " in `-moz-bullet-font`, in device px. */
    private val advance = (GLYPH_ADVANCE + SPACE_ADVANCE) * textSizePx / UNITS_PER_EM

    /** The marker box's width in device px: it hangs this far before the content. */
    val boxWidth: Int = kotlin.math.ceil(advance).toInt()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val oval = RectF()
    private var rightEdgeOffset = 0f

    init {
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidate() }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // The RTL marker starts at the item's right edge. Its grid track can end between
        // pixels (746.7 at w498), even when the frame and marker both have whole-pixel bounds.
        val exact = ExactOrigin.exactWidthOf(content)
        val offset = if (exact == null) 0f else exact - content.width
        if (rightEdgeOffset != offset) {
            rightEdgeOffset = offset
            invalidate()
        }
    }

    override fun draw(canvas: Canvas) = cast?.draw(canvas, this) { super.draw(canvas) } ?: super.draw(canvas)

    override fun onDraw(canvas: Canvas) {
        if (TextCast.casting && cast?.shapes != true) return
        // The content and this view share the list item's frame; the marker's glyph starts `advance` before it.
        val baseline = (baselineIn(content) ?: return) + content.top - top
        val unit = textSizePx / UNITS_PER_EM
        val origin = if (rtl) rightEdgeOffset + SPACE_ADVANCE * unit else width - advance
        fun box(l: Float, b: Float, r: Float, t: Float) = oval.set(origin + l * unit, baseline - t * unit, origin + r * unit, baseline - b * unit)
        paint.color = color
        cast?.shape(paint)
        paint.style = Paint.Style.FILL
        when (kind) {
            0 -> { box(115f, 133f, 458f, 476f); canvas.drawOval(oval, paint) }
            1 -> {
                path.rewind()
                box(105f, 134f, 473f, 502f); path.addOval(oval, Path.Direction.CW)
                // Opposite winding keeps the center open even when rewind resets the path's fill type.
                box(128f, 158f, 449f, 479f); path.addOval(oval, Path.Direction.CCW)
                canvas.drawPath(path, paint)
            }
            else -> { box(123f, 142f, 450f, 469f); canvas.drawRect(oval, paint) }
        }
    }

    /** The first text line's baseline in [v]'s own coordinates. */
    private fun baselineIn(v: View): Float? {
        if (v.visibility == GONE) return null
        if (v is TextView) return if (v.text.isNotEmpty() && v.layout != null) v.baseline.toFloat() else null
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i)
                baselineIn(c)?.let { return it + c.top + c.translationY }
            }
        }
        return null
    }

    companion object {
        /** `-moz-bullet-font`'s units per em, its marker glyphs' advance and its space's. */
        private const val UNITS_PER_EM = 1024f
        private const val GLYPH_ADVANCE = 574f
        private const val SPACE_ADVANCE = 410f

        /**
         * `-moz-bullet-font`'s vertical metrics (GeckoView 159's html.css, read 2026-12-03): hhea ascent 819 and descent
         * 41, OS/2 typo 819 / 41 with a 100 line gap, no USE_TYPO_METRICS. Roboto reaches far lower (500 of 2048) and a
         * little higher, so on a 22.4 px line the marker's box rises over the text's.
         */
        private const val ASCENT = 819f
        private const val DESCENT = 41f
        private const val TYPO_LINE = 960f

        /**
         * The marker's inline box on its item's first line, in device px. GeckoView lays an outside marker out on that
         * line (`nsLineLayout::AddMarkerFrame`) as an inline box of `-moz-bullet-font` at the item's font size
         * ([textSizePx]) and line height ([lineHeightPx], or `normal` when null: the font's own typo line): its
         * ascent and descent rounded out to whole device px as FreeType gives them, the leading split evenly around
         * them. For HA's 14 px text on its 22.4 px line at 1.5x that's 17 + 1 px of glyph in 33.6, reaching 24.8 px
         * over the baseline where Roboto's 20 + 6 reach 23.8: every item's first line is 34.6 px, not 33.6, and its
         * text a px lower (x-census-markdown-titled-sections-full-width on the device, #1437).
         */
        fun markerRun(textSizePx: Float, lineHeightPx: Float?): CssLineBoxSpan.Run {
            fun out(v: Float) = kotlin.math.ceil(v - 1f / 64f)
            val a = out(ASCENT * textSizePx / UNITS_PER_EM)
            val d = out(DESCENT * textSizePx / UNITS_PER_EM)
            val line = lineHeightPx ?: kotlin.math.floor(max(TYPO_LINE * textSizePx / UNITS_PER_EM, a + d) + 0.5f)
            val above = a + (line - a - d) / 2f
            return CssLineBoxSpan.Run(0, 0, above, line - above)
        }
    }
}
