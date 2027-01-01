/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.bubblePageTheme
import dev.glassworks.engine.vitro.cards.CardStates
import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.CardConfig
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

    /** The longest a card took so far, ms: with less than that left, the next one waits. The sheet itself, before the first card. */
    private var longest = 0L

    /** All of them, now. */
    fun makeAll() = make(Long.MAX_VALUE, atLeastOne = true)

    /** What fits in [FIRST_MS] of a tap that came at [began] (uptime, ms). */
    fun makeFirst(began: Long) {
        longest = SystemClock.uptimeMillis() - began
        make(began + FIRST_MS, atLeastOne = false)
    }

    /** Makes cards while they fit before [until] (uptime, ms), and always the next one when [atLeastOne]. */
    private fun make(until: Long, atLeastOne: Boolean) {
        val limited = until != Long.MAX_VALUE
        val from = SystemClock.uptimeMillis()
        var made = 0
        var joined = false
        while (steps.isNotEmpty()) {
            val now = SystemClock.uptimeMillis()
            val step = steps.first()
            if (limited && joined) {
                // In the row of the one before it: with it, but for a long chain of shared rows.
                if (now - from > JOINED_MS) break
            } else if (limited) {
                if ((made > 0 || !atLeastOne) && now + longest * (if (step.joinsNext) 2 else 1) >= until) break
                // One that takes long starts a chunk of its own.
                if (made > 0 && BuildScheduler.isHeavyCard(step.card)) break
            }
            steps.removeFirst()
            put(step)
            made++
            joined = step.joinsNext
            longest = maxOf(longest, SystemClock.uptimeMillis() - now)
        }
    }

    private fun put(step: CardStep) {
        val card = step.make()
        var placed = false
        try {
            step.place(card)
            placed = true
        } finally {
            if (!placed) { releaseBuildListeners(card); releaseIslandsIn(card) }
        }
        // Added to a tree whose cards wait already (the screen off, HA's frontend in front), it waits too ([updateCardsHidden]).
        if (owner.viewCache.cardsHidden[view] == true) setWaiting(card, true)
    }

    private val chunk: Runnable = owner.guardedRunnable("build") {
        try {
            make(SystemClock.uptimeMillis() + CHUNK_MS, atLeastOne = true)
        } finally {
            // One that throws outside its own guard doesn't take the ones after it along.
            finish()
        }
        owner.updateIslandsShown()
        owner.updateCardsHidden()
    }

    /** Makes the rest, a few a frame from the next one on. */
    fun finish() {
        if (!finished) owner.postOnAnimation(chunk)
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

        /** How long the cards that share a row may take together. */
        private const val JOINED_MS = BuildScheduler.REST_SLICE_BUDGET_MS * BuildScheduler.JOINED_OVERRUN

        /** New pop-ups hold a sections grid; an old one, the stack its cards were in: one under the other, 14 px apart. */
        fun of(owner: VitroView, popUp: BubblePopUp, ctx: VitroCardContext, look: BubbleLook = BubbleLook.of(ctx, popUp.card)): PopUpCards {
            val cards = popUp.content
            val inherited = look.popUpContentVars(popUp.card, ctx.bubblePageTheme, ctx.theme, ctx.cardVars)
            // `.bubble-pop-up-container > .bubble-cards-container` sets `--row-height: var(--ha-section-grid-row-height, 56px)`
            // (`cards/pop-up/cards/styles.css:11`), even when the standalone pop-up is declared in a masonry view.
            val gridVars = if (popUp.old) emptyMap() else mapOf(
                "row-height" to (inherited["ha-section-grid-row-height"] ?: ctx.theme.vars["ha-section-grid-row-height"] ?: "56px"),
                "row-gap" to (inherited["ha-section-grid-row-gap"] ?: ctx.theme.vars["ha-section-grid-row-gap"] ?: "8px"),
            )
            val contentCtx = VitroCardContext(ctx.session, ctx.scope.forChild(ctx.cardVars + inherited + gridVars, ctx.cardLayout))
            val states = CardStates(owner.store, haConfig = contentCtx.haConfig())
            val firstScreenDp = (owner.viewport.heightPx / contentCtx.dp).toDouble()
            if (popUp.old) {
                val gapDp = look.popUpGap(old = true) ?: BubblePopUps.OLD_GAP
                val gap = (gapDp * contentCtx.dp).toInt()
                val stack = ExactStackColumn(owner.context).apply {
                    orientation = LinearLayout.VERTICAL
                    clipChildren = false
                    clipToPadding = false
                }
                var top = 0.0
                return PopUpCards(owner, stack, cards.mapTo(ArrayDeque()) { card ->
                    val early = top < firstScreenDp
                    if (owner.shownNow(card, contentCtx)) top += HaCardSize.of(card, { owner.shownNow(it, contentCtx) }, states) * 50.0 + gapDp
                    CardStep(card, make = {
                        owner.wrapVisibility(card, owner.buildCard(card, contentCtx, fillViewport = false), contentCtx).also { if (early) owner.startCamerasEarly(it) }
                    }, place = { v ->
                        stack.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
                    })
                })
            }
            val steps = ArrayList<Pair<Int, CardStep>>()
            val pinned = BooleanArray(cards.size) { owner.layoutStyle(cards[it], contentCtx).positionFixed }
            val (joins, early) = planGrid(owner, cards, pinned, states, firstScreenDp, contentCtx)
            val slices = SectionSlices(
                placed = true, later = BooleanArray(cards.size) { true }, joinsNext = joins, queueAt = IntArray(cards.size) { it },
                pinned = pinned,
                autoHeightPx = { k -> owner.px((HaCardSize.of(cards[k], { owner.shownNow(it, contentCtx) }, states) * 50.0).toFloat()) },
                earlyCamera = early,
            )
            val grid = owner.buildSection(SectionConfig("grid", null, 1, cards, emptyList()), contentCtx, span = 1, cardOffset = 0, slices, steps, alwaysShows = true)
            return PopUpCards(owner, grid, steps.mapTo(ArrayDeque()) { it.second })
        }

        /**
         * Plans [CardStep.joinsNext] (cards sharing a grid row with an auto-height sibling) and [SectionSlices.earlyCamera]
         * (cards whose estimated top falls within the pop-up's first screen so below-the-fold cards don't open streams early).
         */
        private fun planGrid(
            owner: VitroView, cards: List<CardConfig>, pinned: BooleanArray, states: CardStates, firstScreenDp: Double, ctx: VitroCardContext,
        ): Pair<BooleanArray, BooleanArray> {
            val joins = BooleanArray(cards.size)
            val early = BooleanArray(cards.size)
            val shown = cards.indices.filter { owner.shownNow(cards[it], ctx) }
            // A pinned card leaves an empty row.
            val sizes = shown.map { if (pinned[it]) HaGridSize(COLUMNS, 1) else HaGridSize.of(cards[it], owner.peekState(cards[it]), haConfig = ctx.haConfig(), missing = owner.isMissing(cards[it])) }
            val cells = HaCssGrid.place(COLUMNS, sizes.map { (it.columns?.coerceAtMost(COLUMNS) ?: COLUMNS) to (it.rows ?: 1) })
            val rowHeights = HashMap<Int, Double>()
            for (n in shown.indices) {
                val r = cells[n].first
                val rows = sizes[n].rows
                val h = if (rows != null) rows * 64.0 else HaCardSize.of(cards[shown[n]], { owner.shownNow(it, ctx) }, states) * 50.0 + 8.0
                rowHeights[r] = maxOf(rowHeights[r] ?: 0.0, h)
            }
            val rowTops = HashMap<Int, Double>()
            var y = 0.0
            for (r in rowHeights.keys.sorted()) {
                rowTops[r] = y
                y += rowHeights.getValue(r)
            }
            var end = -1
            for (n in shown.indices) {
                val idx = shown[n]
                early[idx] = (rowTops[cells[n].first] ?: 0.0) < firstScreenDp
                val shares = n > 0 && cells[n].first <= end && (sizes[n].rowSize == null || sizes[n - 1].rowSize == null)
                // The ones hidden between them come along.
                if (shares) joins.fill(true, shown[n - 1], idx)
                end = maxOf(end, cells[n].first + (sizes[n].rows ?: 1) - 1)
            }
            return joins to early
        }
        private const val COLUMNS = 12
    }
}
