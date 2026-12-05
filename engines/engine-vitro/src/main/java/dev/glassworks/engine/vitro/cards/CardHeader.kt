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
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
): View {
    val tv = cssText(ctx, 24f, ctx.theme.primaryTextColor).apply {
        text = title
        setCssLetterSpacing(-0.012f)
    }
    lineBox(ctx, tv, 24f, 1.2f)
    val chevron = MdiIconView(ctx.context).apply {
        setIcon("mdi:chevron-right", ctx.theme.primaryTextColor)
        // HA's aria-label and tooltip for the link.
        contentDescription = linkLabel
        isClickable = true
        setOnClickListener { onLink() }
    }
    return CardHeaderRow(ctx.context, tv, chevron, ctx.px(24f), centerLink).apply {
        setPadding(ctx.px(16f), Math.round(20f * ctx.dp), ctx.px(16f), 0)
    }
}

/**
 * The header's flex row (`justify-content: space-between`): the title, a text flex item, is as wide as its text on one
 * line (max-content) and shrinks to the room the [link] leaves, but never under its longest word (min-content), so a
 * word too long for that room overflows the row, pushing the link past it, and is never broken. With room to spare,
 * the link sits at the row's end. Vertically it's centered on the title's first line, or on the whole title with
 * [centerLink].
 */
internal class CardHeaderRow(
    context: android.content.Context,
    private val title: TextView,
    private val link: View,
    private val linkSize: Int,
    private val centerLink: Boolean,
) : ViewGroup(context) {
    init {
        addView(title)
        addView(link)
    }

    /** One line's height, and the title's widths on one line and of its longest word, px (by [title]'s text). */
    private var measuredFor: CharSequence? = null
    private var firstLine = 0
    private var maxContent = 0
    private var minContent = 0

    private fun measureText() {
        val text = title.text
        if (measuredFor === text) return
        measuredFor = text
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        title.measure(unspecified, unspecified)
        firstLine = title.measuredHeight
        maxContent = title.measuredWidth
        val plain = text.toString()
        minContent = plain.split(Regex("\\s+")).filter { it.isNotEmpty() }
            .maxOfOrNull { ceil(title.paint.measureText(it).toDouble()).toInt() + title.paddingLeft + title.paddingRight } ?: 0
    }

    private var titleWidth = 0
    private var linkInRow = true

    /**
     * How much taller Gecko's title is than this row's: its lines, each [linePx] unrounded, less the whole-px lines
     * [title] was laid out in (43 px for a 43.2 px line), as of its last layout. What lies under the header starts that much lower there.
     */
    fun titleLinesRemainder(linePx: Float): Float = if (title.height == 0) 0f else title.lineCount * linePx - title.height

    /**
     * The link's top in the title's first line box, px. The chevron (`ha-icon-next`, an `ha-svg-icon`) is an inline box
     * with `vertical-align: middle` in the link's line, which is the title's: its middle sits half the font's x-height
     * above the baseline. For HA's 24 px Roboto in a 28.8 px line that's 4.3 px down, where centering the 24 px icon in
     * the line puts it at 2.4 px, a device pixel or two high.
     */
    private fun linkTopInLine(): Float {
        val baseline = title.baseline.takeIf { it >= 0 } ?: return (firstLine - linkSize) / 2f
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
        title.measure(MeasureSpec.makeMeasureSpec(titleWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val exact = MeasureSpec.makeMeasureSpec(linkSize, MeasureSpec.EXACTLY)
        link.measure(exact, exact)
        if (paddingLeft + titleWidth + (if (linkInRow) 0 else linkSize) > w) spill() else unspill()
        setMeasuredDimension(w, paddingTop + max(title.measuredHeight, linkSize) + paddingBottom)
    }

    /**
     * The title's longest word, and the link after it, run past the card. `ha-card` doesn't clip (its styles have no
     * `overflow: hidden`, `src/components/ha-card.ts`), and neither does the card's `.card-header`
     * (`hui-history-graph-card.ts` `static styles`, `hui-statistics-graph-card.ts`), so GeckoView draws the rest of the
     * word past the card's edge, over the gap and the next column: "Temperatures" in a 150 px card, where Vitro cut it
     * to "Temperatur". Nothing between this row and its card cuts it then ([CardSurface.spillContent]). Once per spill:
     * [unspill] puts back what it changed when the title fits again.
     */
    private fun spill() {
        if (spilled) return
        spilled = true
        var p: android.view.ViewParent? = this
        while (p is ViewGroup) {
            if (p is CardSurface) {
                spillCard = p
                p.spillContent(this)
                return
            }
            // Neither at the children's boxes nor at the padding box (the row's own 16 px sides).
            unclipped += p
            unclippedFlags += (if (p.clipChildren) CLIPS_CHILDREN else 0) or (if (p.clipToPadding) CLIPS_TO_PADDING else 0)
            p.clipChildren = false
            p.clipToPadding = false
            p = p.parent
        }
    }

    /** The title fits the card again: the views between it and its card clip as they did, and the card is told. */
    private fun unspill() {
        if (!spilled) return
        spilled = false
        val card = spillCard
        spillCard = null
        for (i in unclipped.indices) {
            val flags = unclippedFlags[i]
            unclipped[i].clipChildren = flags and CLIPS_CHILDREN != 0
            unclipped[i].clipToPadding = flags and CLIPS_TO_PADDING != 0
        }
        unclipped.clear()
        unclippedFlags.clear()
        card?.unspillContent(this)
    }

    /** The title runs past the card ([spill]), and the card it told (null with no card round the row). */
    private var spilled = false
    private var spillCard: CardSurface? = null

    /** The views [spill] stopped clipping, and their clips before it ([CLIPS_CHILDREN], [CLIPS_TO_PADDING]). */
    private val unclipped = ArrayList<ViewGroup>(0)
    private val unclippedFlags = ArrayList<Int>(0)

    /**
     * A row that leaves the window no longer spills: its card keeps a list of the rows that do ([CardSurface.spillContent]),
     * and a card whose row was rebuilt (a new config, a card made again) would stay a spilling card, with no hardware
     * layer, for a row nobody holds. Back in a window, the next measure spills it again if the title still runs over.
     */
    override fun onDetachedFromWindow() {
        unspill()
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        fun x(start: Int, width: Int) = if (rtl) w - start - width else start
        title.layout(x(paddingLeft, titleWidth), paddingTop, x(paddingLeft, titleWidth) + titleWidth, paddingTop + title.measuredHeight)
        val linkStart = if (linkInRow) w - paddingRight - linkSize else paddingLeft + titleWidth
        val top = paddingTop + if (centerLink) (title.measuredHeight - linkSize) / 2 else Math.round(linkTopInLine())
        link.layout(x(linkStart, linkSize), top, x(linkStart, linkSize) + linkSize, top + linkSize)
    }

    private companion object {
        const val CLIPS_CHILDREN = 1
        const val CLIPS_TO_PADDING = 2
    }
}
