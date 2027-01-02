/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.HaMotion
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.BuildScheduler.Companion.FRAME_TARGET_MS
import dev.glassworks.engine.vitro.ui.BuildScheduler.Companion.MIN_REST_SLICE_MS
import dev.glassworks.engine.vitro.ui.BuildScheduler.Companion.REST_SLICE_BUDGET_MS
import dev.glassworks.engine.vitro.ui.BuildScheduler.Companion.SLICE_BUDGET_MS
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayerBudget

/** Refreshes deferred slots against the state at opening. A sidebar keeps its own first-screen choices. */
internal typealias FirstScreenPlan = () -> Map<CardConfig, Boolean>

/**
 * A card of a masonry or sections view still to be added ([SlicedBuild]): [make] builds it, [place] puts it in its
 * column or grid section in place of the slot that held its place there. A card is placed in the chunk that makes it,
 * so it's never out of its view's tree: whatever it opens (an island's page, its subscriptions, a camera) goes with the
 * view. [joinsNext]: the next step's card shares a grid row with this one ([buildSectionsLayout]), so the same chunk
 * makes it, up to [BuildScheduler.JOINED_OVERRUN] budgets: a row whose height a card placed later changed would stretch
 * the cards placed before it in it again.
 */
internal class CardStep(
    val card: CardConfig,
    val make: () -> View,
    val place: (card: View) -> Unit,
    val joinsNext: Boolean = false,
    val firstScreen: Boolean = false,
    /** What holds its place until it comes ([HandPace]). */
    val slot: View? = null,
) {
    /** Its place among the page's steps ([PreparedPartial]). */
    var order = 0
    var parts: CardParts? = null
}

/**
 * A masonry or sections view on screen whose cards below its first screen are still being added. Home Assistant's masonry
 * view (`hui-masonry-view.ts` `_createColumns`) puts its columns up first and adds every card in 16 ms slices with
 * a frame between, which on a panel draws the first screen over many frames and stretches the whole build.
 * Vitro builds the first screen in one pass instead ([buildMasonryLayout]: the cards whose column, decided from
 * the config, puts them within it by HA's card sizes), so the first frame shows it whole. Once that screen has
 * been drawn twice (it settles first: [BuildScheduler.postSlice]), it makes the rest in chunks of at most
 * [BuildScheduler.REST_SLICE_BUDGET_MS], one a frame, each after its frame has been drawn; a card that takes long to
 * make starts a chunk ([BuildScheduler.isHeavyCard]).
 * A chunk puts the cards it made in their columns, so the next frame lays out and draws those and no others, a
 * frame about the size of its chunk. (Keeping them all for one pass at the end made that one frame lay out and draw
 * the whole rest at once: 0.7-1.0 s on the S1.) A card placed later lays out none of the others again: it fills an
 * empty slot, and the cards above it keep their place and size. The finished view is the one a build in one go
 * makes, as every card's column is decided before any is built ([HaMasonry.place]). A sections view works the same way
 * ([buildSectionsLayout]): a card below the first screen holds its grid slot with a placeholder of the same span and
 * rows, and a chunk never splits a grid row ([CardStep.joinsNext]). What waits for the whole view
 * (the islands no card took back, the readiness and metrics, the rebuild for guessed states) waits for its last
 * chunk ([finishBuild]).
 */
internal class SlicedBuild(
    private val scheduler: BuildScheduler,
    val index: Int,
    val viewCfg: ViewConfig,
    val startedAt: Long,
    val unfinished: UnfinishedBuild,
    val foreground: Boolean = true,
) {
    // Even a fast slice must yield for layout and a memory check before building the next group.
    fun needsOffscreenLayout(made: Int): Boolean = !foreground && unfinished.placedSinceLayout + made >= 4

    val steps: ArrayDeque<CardStep> get() = unfinished.steps
    val layers: CardLayerBudget get() = unfinished.layers
    var slices: Int
        get() = unfinished.slices
        set(value) { unfinished.slices = value }
    var longestMs: Long
        get() = unfinished.longestMs
        set(value) { unfinished.longestMs = value }
    /** Chunks run by this [SlicedBuild] instance (so a promoted off-screen build still lets its first screen settle). */
    var localSlices = 0
    /** [VitroView.onFirstScreenDrawn] has been told for this build. */
    var firstScreenTold = false
    /** Whether the preceding chunk's frame used all of the frame target before that chunk began. */
    private var previousFrameOverBudget = false
    val run = Runnable { scheduler.runSlice(this) }
    private var scheduled: (() -> Unit)? = null

    /**
     * The next chunk gets what remains of [FRAME_TARGET_MS] after layout and draw, up to [REST_SLICE_BUDGET_MS].
     * A chunk and the next frame's layout and draw share one frame interval. On the Shelly XL heavy view
     * (2026-12-03), placing the cards took 31 ms and drawing them took about 24 ms more, so nearly every
     * interval exceeded 50 ms. The preceding frame estimates that layout and draw cost.
     *
     * The usual floor is [MIN_REST_SLICE_MS] (8 ms). When two consecutive frames on this build each use the whole
     * target before the chunk starts, the floor rises to [SLICE_BUDGET_MS] (16 ms) to avoid a traversal per card.
     * One frame under the target restores the usual floor.
     */
    fun restBudget(): Long {
        val began = scheduler.frameWorkStartedAt
        scheduler.frameWorkStartedAt = -1L
        val frameMs = if (began < 0) 0L else scheduler.sliceClock() - began
        val over = frameMs >= FRAME_TARGET_MS
        val floor = if (over && previousFrameOverBudget) SLICE_BUDGET_MS else MIN_REST_SLICE_MS
        previousFrameOverBudget = over
        return (FRAME_TARGET_MS - frameMs).coerceIn(floor, REST_SLICE_BUDGET_MS)
    }

    /** The next chunk; the first foreground chunk waits for the first screen to be drawn twice ([BuildScheduler.postSlice]). */
    fun schedule() {
        scheduled = scheduler.postSlice(run, foreground && localSlices <= 1)
    }

    /** A callback may already have opened or replaced the tree at this index. */
    fun stillPreparedIn(cache: ViewCache): Boolean =
        !foreground && index in cache.preparedViews && cache.unfinished[index] === unfinished && index in cache

    /** Attach the cards in order. An attached card can request a font for the first time. */
    fun place(view: VitroView, made: List<Pair<CardStep, View>>) {
        fun attach() {
            for ((step, card) in made) {
                step.placeCard(card, view.viewCache[index]?.let { view.viewCache.cardsHidden[it] } == true)
                unfinished.partial?.placed(step, card)
            }
            if (foreground) unfinished.partial?.advanced(steps)
        }
        android.os.Trace.beginSection("Vitro place")
        try {
            if (foreground) attach() else view.trackOffscreenFontAsks(index) { attach() }
        } finally {
            android.os.Trace.endSection()
        }
    }

    fun unschedule() {
        scheduled?.invoke()
        scheduled = null
    }
}

/**
 * Tracks foreground main-thread frame time before an off-screen slice or step so idle preparation yields when a
 * live-update frame is busy instead of stacking onto the same 16.7 ms vsync window.
 */
internal class OffscreenFramePace(private val scheduler: BuildScheduler) {
    private var consecutiveYields = 0

    fun reset() {
        consecutiveYields = 0
    }

    /** Main-thread ms already spent by the frame that just finished, or 0 when unknown (tests). */
    fun takeFrameSpent(now: Long = scheduler.sliceClock()): Long {
        val start = scheduler.frameWorkStartedAt
        scheduler.frameWorkStartedAt = -1L
        return if (start < 0L) 0L else (now - start).coerceAtLeast(0L)
    }

    /** True when the frame just finished spent at least [FRAME_YIELD_MS], capped at [MAX_YIELDS] consecutive skips. */
    fun shouldYield(frameSpent: Long): Boolean {
        if (frameSpent >= FRAME_YIELD_MS && consecutiveYields < MAX_YIELDS) {
            consecutiveYields++
            return true
        }
        consecutiveYields = 0
        return false
    }

    fun budgetFor(frameSpent: Long): Long =
        (BuildScheduler.OFFSCREEN_SLICE_BUDGET_MS - frameSpent).coerceAtLeast(1L)

    /** When cards began to move with no [MOTION_CALM_MS] of rest since, and when one was last seen moving. */
    private var movingSince = 0L
    private var movedAt = Long.MIN_VALUE / 2

    /** A card on [page] moves, which preparation waits for, but not forever: a gauge on a live meter sweeps all day. */
    fun waitsForMotion(page: VitroView, now: Long): Boolean {
        if (!HaMotion.movesOn(page)) return false
        if (now - movedAt > MOTION_CALM_MS) movingSince = now
        movedAt = now
        return now - movingSince < MOTION_WAIT_MAX_MS
    }

    companion object {
        const val FRAME_YIELD_MS = 3L
        const val MAX_YIELDS = 3

        /** The longest that cards which keep moving hold preparation back, and the rest after which that counts anew. */
        const val MOTION_WAIT_MAX_MS = 3_000L
        const val MOTION_CALM_MS = 2_000L
    }
}

/**
 * A card that takes long to make, so a chunk starts with it ([BuildScheduler.runSlice]): a graph, a map, a logbook, a calendar
 * or a forecast, an entities card of many rows (a 20-row one took 54-91 ms on the S1), or a stack or grid
 * holding one: each type's spec says which (CardSpec.heavy). It reads nothing of the view.
 */
internal fun CardConfig.isHeavy(twoThirdsSpent: Boolean = false): Boolean =
    CardSpecs[type]?.heavy?.invoke(this, twoThirdsSpent) ?: childCards.any { it.isHeavy(twoThirdsSpent) }
