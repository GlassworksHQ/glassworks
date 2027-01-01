/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.model.CardRouter

/**
 * First-screen readiness checks for [VitroView]: whether the active view's first screen has been drawn while
 * below-the-fold cards continue building in chunks, and whether all its entities are settled with no loading
 * placeholders or guessed states waiting.
 */
internal fun VitroView.firstScreenDrawn(index: Int): Boolean {
    if (scheduler.resourceHold != null || scheduler.hasDeferredRebuild || viewCache[index] == null) return false
    val b = scheduler.building ?: return currentViewBuilt && index == currentViewIndex
    return b.foreground && b.index == index && b.firstScreenTold
}

/** True when [LoadingSlots] still holds any placeholder card for view [index]. */
internal fun VitroView.hasUnsettledPlaceholders(index: Int): Boolean =
    scheduler.loading.waits[index]?.pending?.isNotEmpty() == true

/**
 * True when view [index] has no pending resource/deferred hold, no active placeholder slots, no guessed states or
 * pending state-driven rebuild, and every entity referenced by the view is settled in [EntityStore].
 */
internal fun VitroView.firstScreenStatesReady(index: Int): Boolean {
    if (scheduler.resourceHold != null || scheduler.hasDeferredRebuild || viewCache[index] == null) return false
    if (hasUnsettledPlaceholders(index)) return false
    if (index in scheduler.stateRebuilds) return false
    val active = scheduler.building?.takeIf { it.index == index }
    if (active != null && active.unfinished.guessedStates.isNotEmpty()) return false
    val viewCfg = dashboard?.views?.getOrNull(index) ?: return false
    if (CardRouter.followsAllEntities(viewCfg)) return store.settledAll
    val refs = CardRouter.referencedEntities(viewCfg)
    return refs.all(store::isSettled)
}

/** Hooks a callback notified on the main thread when [LoadingSlots] clears the last pending entity for a view. */
internal fun VitroView.onLoadingSlotsSettled(listener: ((Int) -> Unit)?) {
    scheduler.loading.onSettled = listener
}
