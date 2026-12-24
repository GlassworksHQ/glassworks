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
    val tv = cssText(ctx.headerText(), 24f, ctx.theme.primaryTextColor).apply {
        tag = CARD_TITLE
        // The card's h1 inherits HA's `direction: rtl`: a wrapped Latin title's lines end on the right there too.
        (this as? dev.glassworks.engine.vitro.ui.GeckoCutText)?.pageParagraph = true
        text = title
        setCssLetterSpacing(-0.012f)
    }
    lineBox(ctx, tv, 24f, 1.2f, gecko = true)
    val chevron = MdiIconView(ctx.context).apply {
        // `ha-icon-next` points to the inline end: a left chevron in a right-to-left page (#3104).
        setIcon(dev.glassworks.engine.vitro.ui.nextChevron(this), ctx.theme.primaryTextColor)
        // HA's aria-label and tooltip for the link.
        contentDescription = linkLabel
        isClickable = true
        setGuardedClickListener { onLink() }
    }
    return CardHeaderRow(ctx.context, tv, chevron, ctx.px(24f), 20f * ctx.dp, centerLink).apply {
        setPadding(ctx.px(16f), Math.round(20f * ctx.dp), ctx.px(16f), 0)
    }
}

/**
 * ha-card's own `h1.card-header` with [title] alone (frontend 20261125.5's ha-card.ts), as a card that sets `header`
 * has it: 24 px on `--ha-line-height-condensed` (1.2), -0.012em, `padding: var(--ha-space-5) var(--ha-space-4)
 * var(--ha-space-6)`.
 */
internal fun haCardHeader(ctx: VitroCardContext, title: String): View {
    val header = cssBlockText(ctx.headerText(), 24f, ctx.theme.primaryTextColor).apply {
        tag = CARD_TITLE
        text = title
        setCssLetterSpacing(-0.012f)
        setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(24f))
        lineBox(ctx, this, 24f, 1.2f, gecko = true)
    }
    return ExactTextBlock(ctx.context, header, 20f, 24f, 1.2f * header.textSize)
}

/**
 * The header's flex row (`justify-content: space-between`): the title, a text flex item, is as wide as its text on one
 * line (max-content) and shrinks to the room the [link] leaves, but never under its longest word (min-content), so a
 * word too long for that room overflows the row, pushing the link past it, and is never broken. With room to spare,
 * the link sits at the row's end. Vertically it's centered on the title's first line, or on the whole title with
 * [centerLink]. The title's lines and the link snap from the row's exact top (#3507), [topPx] of padding down.
 */
internal class CardHeaderRow(
    context: android.content.Context,
    val title: TextView,
    private val link: View,
    private val linkSize: Int,
    private val topPx: Float,
    private val centerLink: Boolean,
) : ViewGroup(context), MeasuresFromOriginY {
    /**
     * What the title's exact lines add to its whole px, device px (#2475): HA's line is 1.2 of its size, 28.8 CSS px, so
     * 43.2 at 1.5x where the view's is 43. 0 when the row or the title isn't shown.
     */
    val exactExtraPx: Float
        get() {
            if (visibility == GONE) return 0f
            val exact = exactLinesPx(title, 1.2f * title.textSize)
            return if (exact.isNaN()) 0f else exact - (title.measuredHeight - title.paddingTop - title.paddingBottom)
        }

    /** The px the title's lines are taller by than from a whole top (0 or 1): 43.2 px from .4 is 44. */
    val roundedUpPx: Int
        get() = exactLinesPx(title, 1.2f * title.textSize).let { if (visibility == GONE || it.isNaN()) 0 else title.measuredHeight - title.paddingTop - title.paddingBottom - Math.round(it) }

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
    fun titleLinesRemainder(linePx: Float): Float = if (title.measuredHeight == 0) 0f else title.lineCount * linePx - title.measuredHeight

    /**
     * The link's top in the title, unrounded, in device px. The chevron (`ha-icon-next`, an `ha-svg-icon`) is an inline box
     * with `vertical-align: middle` in the link's line, which is the title's: its middle sits half the font's x-height
     * above the baseline. For HA's 24 px Roboto in a 28.8 px line that's 4.3 px down, where centering the 24 px icon in
     * the line puts it at 2.4 px, a device pixel or two high.
     */
    private fun linkTopInLine(): Float {
        val paint = title.paint
        val fm = paint.fontMetrics
        val line = 1.2f * paint.textSize
        // The logbook centers the link's line among the title lines. Its SVG still sits on that
        // line's x-height, so centering the bare icon puts it 4 px high at hdpi (#3122).
        val baseline = (if (centerLink) (title.lineCount - 1) * line / 2f else 0f) + CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, paint.textSize, line)
        val x = android.graphics.Path().also { title.paint.getTextPath("x", 0, 1, 0f, 0f, it) }
        val bounds = android.graphics.RectF().also { @Suppress("DEPRECATION") x.computeBounds(it, true) }
        return baseline + bounds.top / 2f - linkSize / 2f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureText()
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val inner = max(0, w - paddingLeft - paddingRight)
        val room = inner - linkSize
        linkInRow = maxContent <= room
        titleWidth = if (linkInRow) maxContent else max(room, minContent)
        title.startLinesAt(ExactOrigin.ofY(this) + topPx - paddingTop)
        title.measure(MeasureSpec.makeMeasureSpec(titleWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val exact = MeasureSpec.makeMeasureSpec(linkSize, MeasureSpec.EXACTLY)
        link.measure(exact, exact)
        if (paddingLeft + titleWidth + (if (linkInRow) 0 else linkSize) > w) spill.spill() else spill.unspill()
        setMeasuredDimension(w, paddingTop + max(title.measuredHeight, linkSize) + paddingBottom)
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

    /**
     * A row that leaves the window no longer spills: its card keeps a list of the rows that do ([CardSurface.spillContent]),
     * and a card whose row was rebuilt (a new config, a card made again) would stay a spilling card, with no hardware
     * layer, for a row nobody holds. Back in a window, the next measure spills it again if the title still runs over.
     */
    override fun onDetachedFromWindow() {
        spill.unspill()
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        // The title at the inline start and the toggle at the end: mirrored in a right-to-left page ([pageRtl]).
        val rtl = pageRtl(this)
        fun x(start: Int, width: Int) = if (rtl) w - start - width else start
        title.layout(x(paddingLeft, titleWidth), paddingTop, x(paddingLeft, titleWidth) + titleWidth, paddingTop + title.measuredHeight)
        val linkStart = if (linkInRow) w - paddingRight - linkSize else paddingLeft + titleWidth
        val top = ExactOrigin.roundHalfUp((ExactOrigin.ofY(this) + topPx + linkTopInLine()).toDouble())
        link.layout(x(linkStart, linkSize), top, x(linkStart, linkSize) + linkSize, top + linkSize)
    }
}
