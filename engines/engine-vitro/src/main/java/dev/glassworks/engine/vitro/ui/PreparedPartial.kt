/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.model.CardConfig

/**
 * A page of which idle time builds only some cards. The others keep their slots and are made as the page opens, in the
 * order a page built then has. The cards ready before them show in that order too: one that's further down waits until
 * all above it are there, so nothing on screen moves.
 */
internal abstract class PreparedPartial(private val ahead: Set<CardConfig>, val stillFits: () -> Boolean) {
    // Record how many ready steps precede each deferred one. Completed steps can be collected.
    private val deferred = ArrayList<Pair<Int, CardStep>>()
    private var build: UnfinishedBuild? = null
    private var readyCount = 0

    fun waits(card: CardConfig): Boolean = card !in ahead

    fun begin(unfinished: UnfinishedBuild) {
        build = unfinished
        unfinished.partial = this
        val steps = unfinished.steps
        repeat(steps.size) { order ->
            val step = steps.removeFirst()
            step.order = order
            if (waits(step.card)) {
                deferred += readyCount to step
            } else {
                steps.addLast(step)
                readyCount++
            }
        }
    }

    /** Puts the deferred steps back where they belong. A tap can come between any two slices, even before [begin]. */
    fun resume(cache: ViewCache, index: Int) {
        val unfinished = build ?: return
        cache.unfinished[index] = unfinished
        val steps = unfinished.steps
        val done = readyCount - steps.size
        // Move the remaining ready steps to the back once, inserting deferred steps before each.
        var next = 0
        for (i in done..readyCount) {
            while (next < deferred.size && deferred[next].first <= i) {
                steps.addLast(deferred[next++].second)
            }
            if (i < readyCount) steps.addLast(steps.removeFirst())
        }
    }

    /** [step]'s card is in its place. */
    open fun placed(step: CardStep, card: View) = Unit

    /** The page is open with its [first] screen, and [left] is still to come. */
    abstract fun opened(first: (CardConfig) -> Boolean, left: List<CardStep>)

    /** Some more cards are in, and [left] is still to come. */
    open fun advanced(left: List<CardStep>) = Unit
}

/** A column's cards move up as a gap above them fills, so they leave the layout until then ([MasonryGap]). */
internal class PreparedMasonry(ahead: Set<CardConfig>, private val columns: List<CardColumn>, columnsMatch: () -> Boolean) :
    PreparedPartial(ahead, columnsMatch) {
    override fun opened(first: (CardConfig) -> Boolean, left: List<CardStep>) = columns.forEach(CardColumn::hidePastGaps)
}

/**
 * A section's slot is as large as its card is planned to be, but a card with `rows: auto` can turn out taller or
 * shorter and move what's under it, in later sections too. The cards ready there keep their places and aren't drawn
 * ([HaGridLayout.holdBack]) until all before them are in: what a page built as it opens shows meanwhile, too.
 */
internal class PreparedSections(ahead: Set<CardConfig>) : PreparedPartial(ahead, { true }) {
    private class Ready(val order: Int, val config: CardConfig, val view: View)

    private val ready = ArrayList<Ready>()

    override fun placed(step: CardStep, card: View) {
        ready += Ready(step.order, step.card, card)
    }

    override fun opened(first: (CardConfig) -> Boolean, left: List<CardStep>) {
        val next = left.firstOrNull()?.order ?: return ready.clear()
        ready.removeAll { it.order < next || first(it.config) }
        for (card in ready) (card.view.parent as? HaGridLayout)?.holdBack(card.view, true)
    }

    override fun advanced(left: List<CardStep>) {
        val next = left.firstOrNull()?.order ?: Int.MAX_VALUE
        val shown = ready.filter { it.order < next }
        if (shown.isEmpty()) return
        ready.removeAll(shown)
        for (card in shown) (card.view.parent as? HaGridLayout)?.holdBack(card.view, false)
    }
}

/**
 * A GONE slot takes no space. Move cards between parents in the same window without ending
 * their subscriptions or closing a camera. The column takes them back before removing the slot.
 */
internal class MasonryGap(context: Context) : LinearLayout(context) {
    fun hold(child: View) {
        attachViewToParent(child, -1, child.layoutParams)
    }

    fun takeFirst(): View = getChildAt(0).also { detachViewFromParent(0) }
}
