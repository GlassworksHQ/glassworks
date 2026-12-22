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
 * condition. After every layout pass and before what it draws, so no frame shows a card at the fraction the pass gave it.
 */
internal class WholeTops(private val page: View, private val web: Web) : ViewTreeObserver.OnGlobalLayoutListener {
    /** HA's side of the screen, drawn first: its slots, and which of them the probe has at a whole px (`wholeTop`). */
    class Web(dump: JSONObject?) {
        private val slots = dump?.optJSONArray("slots")
        val count = slots?.length() ?: 0
        fun whole(slot: Int): Boolean = slots?.optJSONObject(slot)?.optBoolean("wholeTop") == true
    }

    /** The height each card was given here: the view's own passes lay it out at theirs again. */
    private val given = WeakHashMap<View, Int>()

    override fun onGlobalLayout() {
        val slots = VitroDump.vitroView(page)?.let(VitroDump::slots) ?: return
        // A screen still building has other slots than HA's: which is which isn't known yet.
        if (slots.size != web.count) return
        slots.forEachIndexed { i, (card, _) -> if (web.whole(i)) align(card) }
    }

    /** Lays [card] out from a whole px. */
    fun align(card: View) {
        val lp = card.layoutParams as? ExactOrigin.CarrierY ?: return
        if (lp.originFractionY == 0f && card.height == (given[card] ?: card.height)) return
        lp.originFractionY = 0f
        val reads = ExactOrigin.relayoutY(card)
        val (exact, own) = exactHeight(card)
        var height = ExactOrigin.roundHalfUp(exact)
        if (reads || card.height != height) {
            // As the view measures it: at its own height, or at its slot's or its stretched row's.
            fun measure(spec: Int) = card.measure(MeasureSpec.makeMeasureSpec(card.width, MeasureSpec.EXACTLY), spec)
            if (own) {
                measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                height = max(height, card.measuredHeight)
            }
            // A px that's only its own height rounded isn't measured again for, unless what's in it reads the fraction.
            val rounding = own && card is ExactHeight && card.measuredHeight == height - 1 && !readsFractionInMeasure(card)
            if (card.measuredHeight != height && !rounding) measure(MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            card.layout(card.left, card.top, card.right, card.top + height)
            ExactOrigin.layOutReaders(card)
        }
        given[card] = height
    }

    /** What [card] is as tall as in HA, device px, and whether that's its own height: else its slot's, or its row's that stretched it. */
    private fun exactHeight(card: View): Pair<Double, Boolean> {
        val drawn = card.height.toDouble()
        val lp = card.layoutParams as? HaGridLayout.LayoutParams
            ?: return ExactHeight.of(card, card.measuredHeight).let { if (abs(it - drawn) < 1) it to true else drawn to false }
        lp.fixedWhole?.let { return it.toDouble() to false }
        if (abs(lp.naturalExact - drawn) < 1) return lp.naturalExact to true
        val row = card.parent as ViewGroup
        val beside = (0 until row.childCount).map(row::getChildAt).filter { it !== card && it.visibility == View.VISIBLE && it.top == card.top }
            .mapNotNull { (it.layoutParams as? HaGridLayout.LayoutParams)?.naturalExact }
        return (beside.firstOrNull { abs(it - drawn) < 1 } ?: drawn) to false
    }
}
