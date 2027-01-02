/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.scripts

import android.content.Context
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.compat.CardVerdict
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.i18n.Catalog
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private val T = Catalog("vitro")

/** The states a card's script may see ([ScriptStates]). Any thread. */
interface CardStates {
    /** The state called [id] as JSON, or null when there is none. */
    fun state(id: String): ByteArray?

    /** Every id there is, in Home Assistant's order. */
    fun ids(): List<String>
}

/**
 * Runs JavaScript from cards where it can reach nothing (engines/engine-vitro-scripts). Nothing here waits. A space is the script of
 * ours that runs a card type's scripts; a unit is one card's.
 */
interface CardScriptRunner {
    fun space(name: String, source: ByteArray)

    /** Runs now, and again whenever a state it has read changes ([changed]). Both functions are called on the runner's own thread, in order. */
    fun unit(space: String, args: () -> ByteArray, answered: (CardScriptAnswer) -> Unit): CardScriptUnit

    /** These states are new, changed or gone. Nobody has to say so while there's no unit. */
    fun changed(ids: Collection<String>)

    /** The end, for good: nothing runs or answers any more, and nothing it was given stays anywhere. */
    fun close()
}

interface CardScriptUnit {
    /** Nobody sees the card: what it's due waits. */
    fun pause(paused: Boolean)
    fun end()
}

/**
 * [text]: what the space answered, or null when the card has to go to a browser. [reads]: the ids it read for the first time, [EVERY]
 * for all. [missing]: the ids it read there was no state for.
 */
class CardScriptAnswer(val text: String?, val reads: List<String>, val missing: Set<String> = emptySet()) {
    companion object { const val EVERY = "*" }
}

/**
 * Cards whose JavaScript Vitro runs itself (Settings → Vitro, off by default), and those it gave up on: they're web cards until the
 * app starts again, or somebody signs out.
 */
object ScriptCards {
    /** Set by an app that has the engine (VitroScripts.register). */
    @Volatile var provider: ((Context, CardStates) -> CardScriptRunner)? = null

    /** Read once, before the first dashboard: which cards are native follows from it ([CardConfig.compat]). */
    @Volatile var on = false
        internal set

    private val gaveUp = ConcurrentHashMap<String, String>()
    private val types: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    private val changes = AtomicInteger()

    /** 0 while it has given up on no card, and another number each time it does: a view's own verdict may be another one since ([ViewConfig.webFallback]). */
    internal val givenUp: Int get() = if (gaveUp.isEmpty()) 0 else changes.get()

    internal fun start(settings: EngineSettings) { on = settings.cardScripts && provider != null }

    /** [card]'s scripts need a browser. */
    fun giveUp(card: CardConfig) {
        types += card.type
        if (gaveUp.put(card.raw.toString(), T("vitro.fallback.buttonCardScript")) == null) changes.incrementAndGet()
    }

    fun gaveUp(card: CardConfig): Boolean = verdict(card) != null

    /** What [card]'s verdict is now that its scripts have run, or null when the one from its config still holds. */
    internal fun verdict(card: CardConfig): CardVerdict? {
        if (card.type !in types) return null // each card of a page is asked this, and a config's text costs
        return gaveUp[card.raw.toString()]?.let { CardVerdict(card.type, CardRoute.ISLAND, listOf(it)) }
    }

    /** Another person or another home: their cards begin anew. */
    internal fun forget() { gaveUp.clear(); types.clear() }

    internal fun reset() { on = false; provider = null; forget() }
}
