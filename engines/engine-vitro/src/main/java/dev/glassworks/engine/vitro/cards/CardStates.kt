/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaCardSize

/** The states the masonry sizes read: a card's own through [read], and all of [store]'s for auto-entities' filter. */
internal class CardStates(
    val store: EntityStore,
    private val read: (CardConfig) -> EntityState? = { c -> c.entity?.let(store::get) },
    haConfig: org.json.JSONObject? = null,
    /** False for Vitro's own guess at a card's height: January changed the weights, not the heights the cards are drawn at. */
    weighsColumns: Boolean = true,
    val now: () -> Long = VitroClock::now,
) : (CardConfig) -> EntityState? {
    val revisedEstimates = weighsColumns && HaRelease.has(HaChange.MASONRY_SIZE_ESTIMATES, haConfig)
    val januaryConditions = HaRelease.has(HaChange.CONDITION_NONE_AND_BLANKS, haConfig)
    override fun invoke(card: CardConfig): EntityState? = read(card)
}

/** Nested probes pass the same state reader through stacks, grids and filters. Without a session use the newest release. */
internal val HaCardSize.LiveSizeProbe.revisedEstimates: Boolean
    get() = (state as? CardStates)?.revisedEstimates ?: true

/** An entity-filter card is weighed with the entities it shows, so its conditions follow the same release. */
internal val HaCardSize.LiveSizeProbe.januaryConditions: Boolean
    get() = (state as? CardStates)?.januaryConditions ?: true

/**
 * auto-entities 1.16.1's `getCardSize`: its card's, but the number of rows where that's 1; where it's 0 the number of
 * include rules, and 5 without any.
 */
internal fun HaCardSize.LiveSizeProbe.autoEntitiesSize(): Double {
    val states = state as? CardStates
    val matches = if (states == null) emptyList() else AutoEntitiesFilter.evaluate(raw, states.store.ordered(), states.store::get, now = states.now)
    var size = of(AutoEntitiesFilter.innerCard(raw, matches))
    if (size == 1.0 && matches.isNotEmpty()) size = matches.size.toDouble()
    if (size == 0.0) size = (raw.optJSONObject("filter")?.optJSONArray("include")?.length() ?: 0).toDouble()
    return if (size == 0.0) 5.0 else size
}
