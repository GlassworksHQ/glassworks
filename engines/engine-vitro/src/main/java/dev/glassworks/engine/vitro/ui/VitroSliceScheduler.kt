/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayerBudget
import dev.glassworks.engine.vitro.ui.VitroView.Companion.FRAME_TARGET_MS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.isHeavyCard
import dev.glassworks.engine.vitro.ui.VitroView.Companion.MIN_REST_SLICE_MS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.REST_SLICE_BUDGET_MS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.SLICE_BUDGET_MS

/**
 * A card of a masonry view still to be added ([SlicedBuild]): [make] builds it, [place] puts it in its column in
 * place of the empty slot that held its place there. A card is placed in the step that makes it, so it's never out
 * of its view's tree: whatever it opens (an island's page, its subscriptions, a camera) goes with the view.
 */
internal class CardStep(val card: CardConfig, val make: () -> View, val place: (card: View) -> Unit)

/**
 * A masonry view on screen whose cards below its first screen are still being added. Home Assistant's masonry
 * view (`hui-masonry-view.ts` `_createColumns`) puts its columns up first and adds every card in 16 ms slices with
 * a frame between, which on a panel draws the first screen over many frames and stretches the whole build.
 * Vitro builds the first screen in one pass instead ([buildMasonryLayout]: the cards whose column, decided from
 * the config, puts them within it by HA's card sizes), so the first frame shows it whole. Once that screen has
 * been drawn twice (it settles first: [postSlice]), it makes the rest in chunks of at most [REST_SLICE_BUDGET_MS],
 * one a frame, each after its frame has been drawn; a card that takes long to make starts a chunk ([isHeavyCard]).
 * A chunk puts the cards it made in their columns, so the next frame lays out and draws those and no others, a
 * frame about the size of its chunk. (Keeping them all for one pass at the end made that one frame lay out and draw
 * the whole rest at once: 0.7-1.0 s on the S1.) A card placed later lays out none of the others again: it fills an
 * empty slot, and the cards above it keep their place and size. The finished view is the one a build in one go
 * makes, as every card's column is decided before any is built ([HaMasonry.place]). What waits for the whole view
 * (the islands no card took back, the readiness and metrics, the rebuild for guessed states) waits for its last
 * chunk ([finishBuild]).
 */
internal class SlicedBuild(
    private val view: VitroView,
    val index: Int,
    val viewCfg: ViewConfig,
    val startedAt: Long,
    steps: List<CardStep>,
    /** The view's card layers ([cacheCardAsLayer]): a card a later chunk adds counts against the same budget. */
    val layers: CardLayerBudget,
) {
    val steps = ArrayDeque(steps)
    var slices = 0
    var longestMs = 0L
    /** [onFirstScreenDrawn] has been told for this build. */
    var firstScreenTold = false
    val run = Runnable { view.runSlice(this, budgetMs = view.restBudget()) }
    private var scheduled: (() -> Unit)? = null

    /** The next chunk; the first waits for the first screen to be drawn twice ([postSlice]). */
    fun schedule() {
        scheduled = view.postSlice(run, slices <= 1)
    }

    fun unschedule() {
        scheduled?.invoke()
        scheduled = null
    }
}

/**
 * The next chunk's budget: what's left of [FRAME_TARGET_MS] once the frame before it is counted, between
 * [MIN_REST_SLICE_MS] and [REST_SLICE_BUDGET_MS]. Clarity, like a user, sees the time from one frame to the next,
 * which holds a chunk and the frame that lays out and draws the cards it placed, about as costly as the last one
 * (Shelly XL heavy, 2026-12-03: a chunk made and placed its cards in 31 ms, and the next frame measured, laid out
 * and drew them in about 24 more, past 50 ms nearly every time).
 */
internal fun VitroView.restBudget(): Long {
    val began = frameWorkStartedAt
    frameWorkStartedAt = -1L
    if (began < 0) return REST_SLICE_BUDGET_MS
    return (FRAME_TARGET_MS - (sliceClock() - began)).coerceIn(MIN_REST_SLICE_MS, REST_SLICE_BUDGET_MS)
}

/**
 * Stops the build in progress: no card is made or added after this. [dropPartial]: its half-built view goes too,
 * its islands closed (another view is shown, so none is handed over); else the caller drops or rebuilds it.
 */
internal fun VitroView.cancelBuild(dropPartial: Boolean) {
    val b = building ?: return
    building = null
    b.unschedule()
    b.steps.clear()
    if (dropPartial) dropView(b.index, keepIslands = false)
}

/**
 * One chunk of [b]: cards made in config order until [budgetMs] has passed since [start] (at least one), off the
 * tree, then attached together, so the next frame lays out only them. The last chunk finishes the view. The first
 * chunk runs in the build's own pass ([renderView]), with HA's [SLICE_BUDGET_MS] counted from the build's start:
 * a first screen that took longer than that is drawn before any card below it is made.
 */
internal fun VitroView.runSlice(b: SlicedBuild, start: Long? = null, budgetMs: Long = REST_SLICE_BUDGET_MS) {
    if (building !== b) return
    // Every chunk after the build's own first one runs once the first screen has been drawn ([postSlice]).
    if (b.slices > 0 && !b.firstScreenTold) {
        b.firstScreenTold = true
        onFirstScreenDrawn?.invoke(b.index)
    }
    chunksRun++
    val began = sliceClock()
    // A chunk after the first counts from its own start, on the same reading, so it always makes a card.
    val from = start ?: began
    b.slices++
    val made = ArrayList<Pair<CardStep, View>>()
    buildingIndex = b.index
    layerPool.buildingLayers = b.layers
    val split = buildSplit
    val madeFrom = split?.now() ?: 0L
    android.os.Trace.beginSection("Vitro chunk")
    try {
        // A card whose build ends this one (a re-entrant render or drop) leaves the rest unmade.
        while (building === b && b.steps.isNotEmpty()) {
            if ((made.isNotEmpty() || from != began) && sliceClock() - from > budgetMs) break
            // A card that takes long to make starts a chunk of its own budget: after other cards, it'd run it over.
            if (made.isNotEmpty() && isHeavyCard(b.steps.first().card)) break
            val step = b.steps.removeFirst()
            made += step to step.make()
        }
        android.os.Trace.beginSection("Vitro chunk: ${made.size} cards")
        android.os.Trace.endSection()
    } finally {
        android.os.Trace.endSection()
        buildingIndex = -1
        layerPool.buildingLayers = null
    }
    val placeFrom = split?.now() ?: 0L
    if (split != null) {
        split.chunks++
        split.chunkMakeNs += placeFrom - madeFrom
    }
    // A card whose build ended this one: the cards this chunk made are never placed, so never attached or detached.
    if (building !== b) {
        made.forEach { releaseBuildListeners(it.second) }
        return
    }
    // Into their columns, in config order: the next frame lays out and draws these.
    android.os.Trace.beginSection("Vitro place")
    try {
        for ((step, card) in made) step.place(card)
    } finally {
        android.os.Trace.endSection()
    }
    if (split != null) split.chunkPlaceNs += split.now() - placeFrom
    val added = made.map { it.second }
    onChunk?.invoke(added)
    b.longestMs = maxOf(b.longestMs, sliceClock() - began)
    // Islands of the cards just added run only while their view is on screen, as [updateIslandsShown] sets them.
    val root = viewCache[b.index]
    if (root != null) {
        val shown = dashboardShown && activityShown && b.index == currentViewIndex && root.visibility == VISIBLE
        for (card in added) islandsIn(card).forEach { it.setShown(shown && visibleWithin(it as View, root)) }
    }
    if (b.steps.isEmpty()) {
        building = null
        finishBuild(b.index, b.viewCfg, b.startedAt, cached = false, slices = b.slices, longestSliceMs = b.longestMs)
    } else {
        b.schedule()
    }
}
