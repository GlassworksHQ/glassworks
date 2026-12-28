/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewTreeObserver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.readsFractionInMeasure
import org.json.JSONArray
import org.json.JSONObject
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.max

/**
 * Vitro's side of `align` (tools/vitro-parity/lib/devicepage.mjs). The web probe moves HA's cards to their nearest whole
 * px, and a card is then as tall as it is from there: a picture at 7391.29 px, 127.43 tall, ends at 7519, and at 7518
 * once it's moved to 7391. Vitro's card still ended at 7519, and the run called the px a difference (#3502). So each card
 * HA's page had moved is laid out here from the same whole px: no fraction in its top, its exact height rounded from there.
 *
 * It stays where the view put it, and so do the cards under it: only what's in it and its bottom edge change. Which ones
 * is the probe's own answer for this screen ([Web]), so the two sides can't disagree on a type, an error card or a
 * condition.
 *
 * The run starts it once the screen is ready to be captured, never while it loads or changes ([start]). From then on it
 * runs after every layout pass and before what that draws, so no frame shows a card at the fraction the pass gave it.
 */
internal class WholeTops(private val page: View, private val web: Web) : ViewTreeObserver.OnGlobalLayoutListener {
    /** HA's side of the screen: how many slots it has, and which the probe has at a whole px (`wholeTop`). */
    class Web(private val wholes: List<Boolean>) {
        val count get() = wholes.size
        fun whole(slot: Int): Boolean = wholes.getOrElse(slot) { false }

        companion object {
            /** No screen, or one whose cards weren't moved. */
            val NONE = Web(emptyList())

            /** From HA's side as just drawn. */
            fun of(dump: JSONObject): Web = Web(dump.optJSONArray("slots").bools { a, i -> a.optJSONObject(i)?.optBoolean("wholeTop") == true })

            /** From a cached one (`webWholeTops`, tools/vitro-parity/device.mjs), which the run doesn't draw again. */
            fun cached(batch: JSONObject): Web = Web(batch.optJSONArray("webWholeTops").bools { a, i -> a.optBoolean(i) })

            private fun JSONArray?.bools(at: (JSONArray, Int) -> Boolean): List<Boolean> = this?.let { a -> (0 until a.length()).map { at(a, it) } }.orEmpty()
        }
    }

    /** A card's minimum width can carry it past its slot. Remember both widths across layout passes. */
    private data class Size(val slotWidth: Int, val cardWidth: Int, val height: Int)
    private val given = WeakHashMap<View, Size>()

    /** Aligns the cards now and after each layout pass, until [stop]. */
    fun start() {
        page.viewTreeObserver.addOnGlobalLayoutListener(this)
        onGlobalLayout()
    }

    fun stop() = page.viewTreeObserver.removeOnGlobalLayoutListener(this)

    override fun onGlobalLayout() {
        val slots = VitroDump.vitroView(page)?.let(VitroDump::slots) ?: return
        // A screen with other slots than HA's: which is which isn't known.
        if (slots.size != web.count) return
        slots.forEachIndexed { i, (card, _) -> if (web.whole(i)) align(card) }
    }

    /** Lays [card] out from a whole px on both axes, matching devicepage.mjs `align`. */
    fun align(card: View) {
        val cx = card.layoutParams as? ExactOrigin.Carrier
        val cy = card.layoutParams as? ExactOrigin.CarrierY
        if (cx == null && cy == null) return
        val xChanged = cx != null && cx.originFraction != 0f
        val yChanged = cy != null && cy.originFractionY != 0f
        val width = exactWidth(card)
        val wChanged = width != card.width
        if (!xChanged && !yChanged && given[card] == Size(width, card.width, card.height)) return
        if (cx != null) cx.originFraction = 0f
        if (cy != null) cy.originFractionY = 0f
        val markedX = xChanged || wChanged
        if (markedX) ExactOrigin.relayout(card)
        val markedY = yChanged && readsFractionInMeasure(card)
        if (markedY) ExactOrigin.remeasureY(card)
        val (exact, own) = exactHeight(card)
        var height = ExactOrigin.roundHalfUp(exact)
        if (markedX || markedY || card.height != height) {
            // As the view measures it: at its own height, or at its slot's or its stretched row's. Always one that was
            // marked for layout: a mark left on a view stops the next layout request in it on its way up (#3511).
            fun measure(spec: Int) = card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), spec)
            if (own) {
                measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                height = if (wChanged) {
                    val measured = ExactHeight.of(card, card.measuredHeight)
                    if (measured.isNaN()) card.measuredHeight else ExactOrigin.roundHalfUp(measured)
                } else {
                    max(height, card.measuredHeight)
                }
            }
            // A px that's only its own height rounded isn't measured again for, unless what's in it reads the fraction.
            val rounding = own && card is ExactHeight && card.measuredHeight == height - 1 && !markedX && !readsFractionInMeasure(card)
            if (!own || card.measuredHeight != height && !rounding) measure(MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            // As in HaGridLayout, measure at the slot width but lay out at the card's own width.
            card.layout(card.left, card.top, card.left + card.measuredWidth, card.top + height)
        }
        // What reads the fraction only as it lays out: a tile's icon and lines.
        ExactOrigin.layOutReaders(card)
        given[card] = Size(width, card.width, card.height)
    }

    /** What [card] is as wide as from a whole px: its grid cell's exact width rounded from 0, else its laid width. */
    private fun exactWidth(card: View): Int {
        val lp = card.layoutParams as? HaGridLayout.LayoutParams ?: return card.width
        val css = lp.exactWidthCss
        if (css.isNaN() || css <= 0f) return card.width
        return ExactOrigin.roundHalfUp(css.toDouble() * card.resources.displayMetrics.density)
    }

    /** What [card] is as tall as in HA, device px, and whether that's its own height: else its slot's, or its row's that stretched it. */
    private fun exactHeight(card: View): Pair<Double, Boolean> {
        val drawn = card.height.toDouble()
        val lp = card.layoutParams as? HaGridLayout.LayoutParams
            ?: return ExactHeight.of(card, card.measuredHeight).let { if (abs(it - drawn) < 1) it to true else drawn to false }
        // A slot of no rows is as tall as the card's borders, as in the grid.
        lp.fixedWhole?.let { return (if (it == 0) card.minimumHeight else it).toDouble() to false }
        val natural = lp.naturalExact.takeUnless { it.isNaN() } ?: lp.naturalMainHeight.toDouble()
        if (abs(natural - drawn) < 1) return natural to true
        val row = card.parent as ViewGroup
        val beside = (0 until row.childCount).map(row::getChildAt).filter { it !== card && it.visibility == View.VISIBLE && it.top == card.top }
            .mapNotNull { (it.layoutParams as? HaGridLayout.LayoutParams)?.naturalExact }
        return (beside.firstOrNull { abs(it - drawn) < 1 } ?: drawn) to false
    }
}
