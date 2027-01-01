/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactTextBlock
import dev.glassworks.engine.vitro.ui.MeasuresFromOriginY
import dev.glassworks.engine.vitro.ui.startLinesAt
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.exactLinesPx
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing

/**
 * The `h1.card-header` of the history, statistics and logbook cards: 24 px, `--ha-line-height-condensed`, `-0.012em`,
 * under 20 px of padding (the cards drop its bottom padding), and the link to the history (or logbook) panel as a
 * 24 px chevron, named [linkLabel]. The header is a flex row ([CardHeaderRow]), so a title too long for it wraps, as
 * plain text in a flex item does. The chevron stays by the first line (the history and statistics cards stretch the
 * row's items), or, with [centerLink] (the logbook's `align-items: center`), sits in the middle of every line.
 */
internal fun cardHeader(
    ctx: VitroCardContext,
    title: String,
    linkLabel: String = HaText.ui("ui.dialogs.more_info_control.history"),
    centerLink: Boolean = false,
    onLink: () -> Unit,
): CardHeaderRow {
    val tv = cssText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
        tag = CARD_TITLE
        // The card's h1 inherits HA's `direction: rtl`: a wrapped Latin title's lines end on the right there too.
        (this as? dev.glassworks.engine.vitro.ui.GeckoCutText)?.pageParagraph = true
        // A title of spaces is no item of the row, whose line the link has all the same.
        text = if (title.collapses()) "\u00a0" else title
        setCssLetterSpacing(-0.012f)
    }
    lineBox(ctx, tv, ctx.titleSize(), 1.2f, gecko = true)
    val chevron = MdiIconView(ctx.context).apply {
        // `ha-icon-next` points to the inline end: a left chevron in a right-to-left page (#3104).
        // All three cards give it the text's color, whatever the title's is.
        setIcon(dev.glassworks.engine.vitro.ui.nextChevron(this), ctx.primaryInk)
        ctx.onColors(this) { tintColor = ctx.primaryInk }
        // HA's aria-label and tooltip for the link.
        contentDescription = linkLabel
        isClickable = true
        setGuardedClickListener { onLink() }
    }
    return CardHeaderRow(ctx.context, tv, chevron, ctx.px(24f), 20f * ctx.dp, centerLink, linkAlone = title.collapses()).apply {
        setPadding(ctx.px(16f), Math.round(20f * ctx.dp), ctx.px(16f), 0)
    }
}

/**
 * ha-card's own `h1.card-header` with [title] alone (frontend 20261125.5's ha-card.ts), as a card that sets `header`
 * has it: 24 px on `--ha-line-height-condensed` (1.2), -0.012em, `padding: var(--ha-space-5) var(--ha-space-4)
 * var(--ha-space-6)`.
 */
internal fun haCardHeader(ctx: VitroCardContext, title: String): View {
    val header = cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
        tag = CARD_TITLE
        text = title
        setCssLetterSpacing(-0.012f)
        setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(24f))
        lineBox(ctx, this, ctx.titleSize(), 1.2f, gecko = true)
    }
    return ExactTextBlock(ctx.context, header, 20f, 24f)
}

/**
 * A line of a title's font on `--ha-line-height-condensed` with an icon of [icon] px in it, inline with `vertical-align: middle`: the icon's
 * middle sits half the x-height above the baseline, and one that's too tall for the line makes it taller. All in px. [lineHeight]: another
 * text's line, in its size.
 */
internal class TitleIconLine(paint: android.graphics.Paint, icon: Float, lineHeight: Float = 1.2f) {
    /** The line without the icon, and with it. */
    val line = lineHeight * paint.textSize
    val height: Float

    /** How far down in it the icon starts, and the line the text has without the icon. */
    val iconDown: Float
    val textDown: Float

    init {
        val fm = paint.fontMetrics
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, paint.textSize, line)
        val x = android.graphics.Path().also { paint.getTextPath("x", 0, 1, 0f, 0f, it) }
        val bounds = android.graphics.RectF().also { @Suppress("DEPRECATION") x.computeBounds(it, true) }
        val iconAbove = icon / 2f - bounds.top / 2f
        val top = max(above, iconAbove)
        height = top + max(line - above, icon - iconAbove)
        iconDown = top - iconAbove
        textDown = top - above
    }
}

/**
 * The header's flex row (`justify-content: space-between`): the title, a text flex item, is as wide as its text on one
 * line (max-content) and shrinks to the room the [link] leaves, but never under its longest word (min-content), so a
 * word too long for that room overflows the row, pushing the link past it, and is never broken. With room to spare,
 * the link sits at the row's end, or at its start with [linkAlone] in it. Vertically it's centered on the title's first line, or on the whole title with
 * [centerLink]. The title's lines and the link snap from the row's exact top (#3507), [topPx] of padding down.
 */
internal class CardHeaderRow(
    context: android.content.Context,
    val title: TextView,
    private val link: View,
    private val linkSize: Int,
    private val topPx: Float,
    private val centerLink: Boolean,
    private val linkAlone: Boolean = false,
) : ViewGroup(context), MeasuresFromOriginY {
    /**
     * What the title's exact lines add to its whole px, device px (#2475): HA's line is 1.2 of its size, 28.8 CSS px, so
     * 43.2 at 1.5x where the view's is 43. 0 when the row or the title isn't shown.
     */
    val exactExtraPx: Float
        get() {
            if (visibility == GONE) return 0f
            if (linkIsTaller) return linkLine - rowPx
            val exact = exactLinesPx(title, 1.2f * title.textSize)
            return if (exact.isNaN()) 0f else exact - (title.measuredHeight - title.paddingTop - title.paddingBottom)
        }

    /** The px the title's lines are taller by than from a whole top (0 or 1): 43.2 px from .4 is 44. */
    val roundedUpPx: Int
        get() = exactLinesPx(title, 1.2f * title.textSize).let { if (visibility == GONE || it.isNaN() || linkIsTaller) 0 else title.measuredHeight - title.paddingTop - title.paddingBottom - Math.round(it) }

    init {
        addView(title)
        addView(link)
    }

    /** The title's widths on one line and of its longest word, px (by [title]'s text). */
    private var measuredFor: CharSequence? = null
    private var maxContent = 0
    private var minContent = 0

    private fun measureText() {
        val text = title.text
        if (measuredFor === text) return
        measuredFor = text
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        title.measure(unspecified, unspecified)
        maxContent = title.measuredWidth
        val plain = text.toString()
        minContent = plain.split(Regex("\\s+")).filter { it.isNotEmpty() }
            .maxOfOrNull { ceil(title.paint.measureText(it).toDouble()).toInt() + title.paddingLeft + title.paddingRight } ?: 0
    }

    private var titleWidth = 0
    private var linkInRow = true

    /**
     * How much taller Gecko's title is than this row's: its lines, each [linePx] unrounded, less the whole-px lines
     * [title] was laid out in (43 px for a 43.2 px line), as of its last measure. What lies under the header starts that much lower there.
     */
    fun titleLinesRemainder(linePx: Float): Float = if (title.measuredHeight == 0) 0f else if (linkIsTaller) linkLine - rowPx else title.lineCount * linePx - title.measuredHeight

    /** The height of the link's own line, px, and how far down in it the link is, as of the last measure ([measureLinkLine]). */
    private var linkLine = 0f
    private var linkDown = 0f

    /** The link's line is taller than all the title's: a theme's small title. */
    private var linkIsTaller = false

    /** The row's height without its padding, and the title's top in it, px. */
    private var rowPx = 0
    private var titleDown = 0f

    /**
     * The chevron (`ha-icon-next`, an `ha-svg-icon`) is an inline box with `vertical-align: middle` in the link's line, which has the title's
     * font: its middle sits half the font's x-height above the baseline. For HA's 24 px Roboto in a 28.8 px line that's 4.3 px down, where
     * centering the 24 px icon in the line puts it at 2.4 px, a device pixel or two high. In a line that's too low for it, a 16 px title's, it
     * makes the line taller, and the row with it.
     */
    private fun measureLinkLine() {
        val with = TitleIconLine(title.paint, linkSize.toFloat())
        linkLine = with.height
        linkDown = with.iconDown
        val lines = title.lineCount * with.line
        linkIsTaller = linkLine > lines + 0.01f
        // The logbook centers the title and the link's line on each other (#3122); the other two start both at the top.
        titleDown = if (centerLink && linkIsTaller) (linkLine - lines) / 2f else 0f
        if (centerLink && !linkIsTaller) linkDown += (lines - linkLine) / 2f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureText()
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val inner = max(0, w - paddingLeft - paddingRight)
        val room = inner - linkSize
        linkInRow = maxContent <= room
        titleWidth = if (linkInRow) maxContent else max(room, minContent)
        val titleSpec = MeasureSpec.makeMeasureSpec(titleWidth, MeasureSpec.EXACTLY)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        title.startLinesAt(ExactOrigin.ofY(this) + topPx - paddingTop)
        title.measure(titleSpec, free)
        measureLinkLine()
        if (titleDown > 0f) {
            title.startLinesAt(ExactOrigin.ofY(this) + topPx - paddingTop + titleDown - titleDown.toInt())
            title.measure(titleSpec, free)
        }
        val exact = MeasureSpec.makeMeasureSpec(linkSize, MeasureSpec.EXACTLY)
        link.measure(exact, exact)
        if (paddingLeft + titleWidth + (if (linkInRow) 0 else linkSize) > w) spill.spill() else spill.unspill()
        rowPx = if (linkIsTaller) max(Math.round(linkLine), titleDown.toInt() + title.measuredHeight) else max(title.measuredHeight, linkSize)
        setMeasuredDimension(w, paddingTop + rowPx + paddingBottom)
    }

    /**
     * The title's longest word, and the link after it, run past the card. `ha-card` doesn't clip (its styles have no
     * `overflow: hidden`, `src/components/ha-card.ts`), and neither does the card's `.card-header`
     * (`hui-history-graph-card.ts` `static styles`, `hui-statistics-graph-card.ts`), so GeckoView draws the rest of the
     * word past the card's edge, over the gap and the next column: "Temperatures" in a 150 px card, where Vitro cut it
     * to "Temperatur". Nothing between this row and its card cuts it then ([CardSpill]), and it puts back what it
     * changed when the title fits again.
     */
    private val spill = CardSpill(this)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        // The title at the inline start and the toggle at the end: mirrored in a right-to-left page ([pageRtl]).
        val rtl = pageRtl(this)
        fun x(start: Int, width: Int) = if (rtl) w - start - width else start
        val titleTop = paddingTop + titleDown.toInt()
        title.layout(x(paddingLeft, titleWidth), titleTop, x(paddingLeft, titleWidth) + titleWidth, titleTop + title.measuredHeight)
        val linkStart = if (linkAlone) paddingLeft else if (linkInRow) w - paddingRight - linkSize else paddingLeft + titleWidth
        val top = ExactOrigin.roundHalfUp((ExactOrigin.ofY(this) + topPx + linkDown).toDouble())
        link.layout(x(linkStart, linkSize), top, x(linkStart, linkSize) + linkSize, top + linkSize)
    }
}
