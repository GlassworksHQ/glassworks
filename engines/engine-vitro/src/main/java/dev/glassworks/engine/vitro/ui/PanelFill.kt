/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.theme.CardModStyle
import org.json.JSONObject

/**
 * Whether this card is as tall as the panel view it's the card of (#3904). hui-panel-view, its hui-card and HA's own containers
 * hand their height down, so a card with `ha-card { height: 100% }` ([dev.glassworks.engine.vitro.cards.CardSpec.fullHeight])
 * fills the view, however little is in it. A vertical stack fills it too, unseen, but its cards keep their own heights; so does
 * a card whose style names no height. Mushroom's cards have `height: auto`, but for its template card and with `fill_container`.
 */
internal fun CardConfig.fillsPanel(): Boolean = when {
    // HA's containers: the row and the grid stretch their cards, the other two are their one card.
    type == "horizontal-stack" || type == "grid" -> true
    type == "conditional" -> childCards.firstOrNull()?.fillsPanel() == true
    type == "entity-filter" -> EntityFilterConfig.innerCard(this).fillsPanel()
    type == "custom:auto-entities" -> (raw.optJSONObject("card")?.truthyText("type") ?: "entities")
        .let { LovelaceParser.parseCard(JSONObject().put("type", it)) }.fillsPanel()
    // An empty state in it centers its text in the view.
    type == "vertical-stack" -> hasPanelEmptyState()
    isFlowCard || type == "shopping-list" -> true
    type == "custom:button-card" -> raw.optBoolean("section_mode", false)
    type == "custom:mushroom-template-card" -> true
    type.startsWith("custom:mushroom-") -> raw.optBoolean("fill_container", false)
    else -> CardSpecs[type]?.fullHeight == true
}

/** Only transparent wrappers pass a panel's definite height on to its single card. */
internal fun View.isPanelCard(): Boolean {
    var owner = parent
    while (owner is ContainedCard || owner is MarginCardFrame || owner is ConditionalColumn || owner is PanelWarning) {
        owner = owner.parent
    }
    return owner is PanelScrollView
}

/** HA's flow cards (`energy-sankey`, `power-sankey`, the water and gas ones), `ha-card.is-panel { height: 100% }` and 400 or 500 px tall without that class. */
internal val CardConfig.isFlowCard: Boolean get() = !type.startsWith("custom:") && type.endsWith("-sankey")

/**
 * The height card_mod gives a panel view's card, px of a view [viewHeight] px tall, or null for none that counts. Only one with
 * `!important` does: a card's own `height: 100%` comes after card-mod's styles. -1 is the card's own height (`auto`).
 */
internal fun CardModStyle.panelHeightPx(viewHeight: Int, dp: Float): Int? {
    val css = fixedHeight?.takeIf { heightImportant && !positionFixed }?.trim()?.lowercase() ?: return null
    if (css == "auto") return PanelScrollView.OWN_HEIGHT
    val (number, unit) = PANEL_HEIGHT.matchEntire(css)?.destructured ?: return null
    val value = number.toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    return Math.round(if (unit == "%") viewHeight * value / 100f else value * dp)
}

/**
 * What counts of [style], the panel's card_mod, for this card's height. Home Assistant's vertical stack and grid card can be
 * given one, but the cards in them keep their own and run on past it, and the page scrolls to them: here such a card is as
 * tall as they are. So is a horizontal stack with one of the two in it.
 */
internal fun CardConfig.panelStyle(style: CardModStyle): CardModStyle? {
    if (keepsToItsHeight()) return style
    val wholeView = (style.panelHeightPx(viewHeight = 1000, dp = 0f) ?: 0) >= 1000
    return if (wholeView) null else style.copy(fixedHeight = "auto")
}

private fun CardConfig.keepsToItsHeight(): Boolean = when (type) {
    "vertical-stack", "grid" -> false
    "horizontal-stack", "conditional" -> childCards.all { it.keepsToItsHeight() }
    "custom:auto-entities" -> raw.optJSONObject("card")?.text("type").let { it != "vertical-stack" && it != "grid" }
    else -> true
}

/** Whether [panelHeightPx] has a height for the card that isn't its own: what's in it can be taller. */
internal fun CardModStyle.setsPanelHeight(): Boolean = panelHeightPx(viewHeight = 0, dp = 1f).let { it != null && it != PanelScrollView.OWN_HEIGHT }

private val PANEL_HEIGHT = Regex("""(\d+(?:\.\d+)?)(px|%)""")

/** A native panel view's scroller: its card is as tall as the view when it fills it ([fill]), and content taller than that scrolls. */
internal class PanelScrollView(context: Context) : InsetScrollView(context) {
    private var fills = false
    private var exactly = false
    private var height: CardModStyle? = null
    private var card: View? = null

    /**
     * What the child was last measured with: its width's spec, the view's height for it, and its own spec. As long as nothing in
     * it or round it changed, that's all there is to ask it again.
     */
    private var lastWidth = 0
    private var lastRoom = -1
    private var lastSpec = 0

    /** What [heightFor] asked the card with for its own height, when it did: a card waiting for a layout measures again even for that. */
    private var asked: Int? = null

    /**
     * [fills]: the card is as tall as the view, or taller for its content. [exactly]: never taller, whatever it is by itself (a flow
     * card draws itself into any height). [height]: the card's card_mod, when its height counts ([panelHeightPx]). [card]:
     * the panel's card before any warning around it. A conditional's child can hide or show its margins on each layout.
     */
    fun fill(fills: Boolean, exactly: Boolean = false, height: CardModStyle? = null, card: View? = null) {
        this.fills = fills
        this.exactly = exactly
        this.height = height
        this.card = card
        // The view's background is the card's to carry, and to scroll, only where it covers the view (ViewBackdropController).
        isFillViewport = fills && height == null
        lastRoom = -1
        requestLayout()
    }

    /** A card that fills the view keeps its size and its touches (a map's): only a taller one scrolls clear of what covers it ([EndRoom]). */
    override fun wantsRoom(): Boolean =
        !fills && height == null || (getChildAt(0)?.height ?: 0) > getHeight() - paddingTop - ownPaddingBottom

    override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
        if (!fills && height == null || MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) {
            return super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed)
        }
        val lp = child.layoutParams as MarginLayoutParams
        val width = getChildMeasureSpec(widthSpec, paddingLeft + paddingRight + lp.leftMargin + lp.rightMargin + widthUsed, lp.width)
        val room = (MeasureSpec.getSize(heightSpec) - paddingTop - ownPaddingBottom - lp.topMargin - lp.bottomMargin).coerceAtLeast(0)
        if (child.isLayoutRequested || width != lastWidth || room != lastRoom) {
            asked = null
            lastSpec = heightFor(child, width, room)
            lastWidth = width
            lastRoom = room
            if (asked == lastSpec) return
        }
        child.measure(width, lastSpec)
    }

    /**
     * The spec the card is measured with in the end. Only its own height tells whether it's taller than the view, so it's asked for
     * that first, in the way that gives what's in it the same specs as the measure after it: `AT_MOST` for a card shorter than the
     * view, as it was the last time. Then only the card itself measures twice, and its rows once.
     */
    private fun heightFor(child: View, width: Int, room: Int): Int {
        val margins = card?.outerMarginFrame()?.let { it.paddingTop + it.paddingBottom } ?: 0
        val full = room + margins
        val filled = MeasureSpec.makeMeasureSpec(full, MeasureSpec.EXACTLY)
        val own = MeasureSpec.makeMeasureSpec(full, MeasureSpec.UNSPECIFIED)
        height?.panelHeightPx(room, resources.displayMetrics.density)?.let { px ->
            return if (px == OWN_HEIGHT) own else MeasureSpec.makeMeasureSpec(px + margins, MeasureSpec.EXACTLY)
        }
        if (exactly) return filled
        val wasTaller = MeasureSpec.getMode(lastSpec) == MeasureSpec.UNSPECIFIED && lastRoom >= 0
        val ask = if (wasTaller) own else MeasureSpec.makeMeasureSpec(full, MeasureSpec.AT_MOST)
        child.measure(width, ask)
        asked = ask
        return if (child.measuredHeight < full) filled else own
    }

    companion object {
        const val OWN_HEIGHT = -1
    }
}
