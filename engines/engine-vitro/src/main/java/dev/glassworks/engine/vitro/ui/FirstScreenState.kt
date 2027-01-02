/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.model.CardRouter

/** View [index]'s first screen has been drawn, while the cards below it may still come in chunks ([SlicedBuild]). */
internal fun VitroView.firstScreenDrawn(index: Int): Boolean {
    if (scheduler.resourceHold != null || scheduler.hasDeferredRebuild || viewCache[index] == null) return false
    val b = scheduler.building ?: return currentViewBuilt && index == currentViewIndex
    return b.foreground && b.index == index && b.firstScreenTold
}

/**
 * Nothing on view [index] waits for a state: Home Assistant has answered for every entity it reads, and no card was made on
 * a guess. A state from before this subscription, or from a connection that's gone, is no answer: a lock can have been opened since. Asks the store, never who still
 * waits in [LoadingSlots]: a card made after its state came, an error tile and a web card don't sign off there.
 */
internal fun VitroView.firstStatesIn(index: Int): Boolean {
    if (index in scheduler.stateRebuilds) return false
    if (scheduler.building?.takeIf { it.index == index }?.unfinished?.guessedStates?.isNotEmpty() == true) return false
    val view = dashboard?.views?.getOrNull(index) ?: return false
    if (CardRouter.followsAllEntities(view)) return store.currentAll
    return CardRouter.referencedEntities(view).all(store::isCurrent)
}
