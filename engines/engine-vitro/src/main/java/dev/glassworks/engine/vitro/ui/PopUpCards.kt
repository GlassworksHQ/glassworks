/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.SectionConfig

/**
 * The cards of a pop-up as it opens (#3596). Made in one go they held the first frame of the slide back for half a second
 * on a wall panel. So the tap makes only what fits in [FIRST_MS], every card on a fast tablet, and the sheet slides in at
 * once. The rest come after the slide, a few a frame as a view's do ([SlicedBuild]), each in the place held for it.
 *
 * [steps]: the cards still to be made, in the config's order. Main thread.
 */
internal class PopUpCards private constructor(private val owner: VitroView, val view: View, private val steps: ArrayDeque<CardStep>) {
    val finished: Boolean get() = steps.isEmpty()

    /** The longest a card took so far, ms: with less than that left, the next one waits. */
    private var longest = 0L

    /** Makes cards while they fit before [until] (uptime, ms), and always the next one when [atLeastOne]. */
    fun make(until: Long, atLeastOne: Boolean) {
        var first = atLeastOne
        while (steps.isNotEmpty()) {
            val now = SystemClock.uptimeMillis()
            if (!first && now + longest >= until) break
            // One that takes long starts a chunk of its own.
            if (!first && until != Long.MAX_VALUE && atLeastOne && BuildScheduler.isHeavyCard(steps.first().card)) break
            first = false
            val step = steps.removeFirst()
            step.place(step.make())
            longest = maxOf(longest, SystemClock.uptimeMillis() - now)
        }
    }

    private val chunk: Runnable = owner.guardedRunnable("build") {
        make(SystemClock.uptimeMillis() + CHUNK_MS, atLeastOne = true)
        owner.updateIslandsShown()
        owner.updateCardsHidden()
        if (!finished) next()
    }
    private fun next() = owner.postOnAnimation(chunk)

    /** Makes the rest once [delayMs] have passed. */
    fun finishAfter(delayMs: Long) {
        if (!finished) owner.postDelayed(chunk, delayMs)
    }

    /** The pop-up goes: what isn't made yet never is. */
    fun cancel() {
        owner.removeCallbacks(chunk)
        steps.clear()
    }

    companion object {
        /** What a tap may cost before anything moves: under the 50 ms that still feel immediate, less a frame's own work. */
        const val FIRST_MS = 40L

        /** What the cards may take of a frame after the slide: laying them out and drawing them comes on top. */
        const val CHUNK_MS = 12L

        /** New pop-ups hold a sections grid; an old one, the stack its cards were in: one under the other, 14 px apart. */
        fun of(owner: VitroView, popUp: BubblePopUp, ctx: VitroCardContext): PopUpCards {
            val cards = popUp.content
            if (popUp.old) {
                val gap = (BubblePopUps.OLD_GAP * ctx.dp).toInt()
                val stack = ExactStackColumn(owner.context).apply {
                    orientation = LinearLayout.VERTICAL
                    clipChildren = false
                    clipToPadding = false
                }
                return PopUpCards(owner, stack, cards.mapTo(ArrayDeque()) { card ->
                    CardStep(card, make = { owner.wrapVisibility(card, owner.buildCard(card, ctx, fillViewport = false), ctx) }, place = { v ->
                        stack.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
                    })
                })
            }
            val steps = ArrayList<Pair<Int, CardStep>>()
            val slices = SectionSlices(
                placed = true, later = BooleanArray(cards.size) { true }, joinsNext = BooleanArray(cards.size), queueAt = IntArray(cards.size) { it },
                pinned = BooleanArray(cards.size) { owner.layoutStyle(cards[it], ctx).positionFixed },
                autoHeightPx = { k -> owner.px((HaCardSize.of(cards[k], { owner.shownNow(it, ctx) }, owner::peekState) * 50.0).toFloat()) },
            )
            val grid = owner.buildSection(SectionConfig("grid", null, 1, cards, emptyList()), ctx, span = 1, cardOffset = 0, slices, steps)
            return PopUpCards(owner, grid, steps.mapTo(ArrayDeque()) { it.second })
        }
    }
}
