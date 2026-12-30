/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaText

/**
 * What HA's logbook detail dialog says about an entry (`dialog-logbook-detail.ts` and `ha-logbook-chain.ts`, frontend
 * 20261125.5): its facts, and a row for each step that led to it. Words only; [LogbookDetailDialog] draws them.
 * [store] is HA's states now, [action] an action's name ("Turn on", `computeServiceLabel`).
 */
internal class LogbookDetailWords(
    private val entry: LogbookEntry,
    private val store: (String) -> EntityState?,
    private val action: (domain: String, service: String) -> String,
    /** [HaChange.LOGBOOK_LOGGED_NAME]. */
    private val logged: Boolean = false,
) {
    /** The entry's own rows. [state] is what it changed to and [before] what from, null when that isn't known or is the same; [event] what else it says. */
    data class Facts(val name: String, val context: String?, val entityId: String?, val before: String?, val state: String?, val event: String?)

    /** One step: [cause] for what set the run off, else [row] for the run ([run]) or what it did. */
    data class Step(
        val name: String,
        val secondary: String? = null,
        val state: String? = null,
        val whenSec: Double? = null,
        /** The entity a tap opens, one HA has. */
        val entityId: String? = null,
        val run: Boolean = false,
        val cause: HaLogbook.Cause? = null,
        val row: LogbookEntry? = null,
        /** The state its color and icon are of, as it was then. */
        val historic: EntityState? = null,
        val trace: String? = null,
    )

    private fun known(id: String?): EntityState? = id?.let(store)

    /** `computeLogbookItem`'s name and context: the entity's own with its area and devices, else the entry's name. */
    private fun named(e: LogbookEntry): Pair<String, String?> {
        val s = known(e.entityId)
        val display = s?.let { HaLogbook.entityDisplay(it.entityId, it, HaLogbook.NameDetail.AREA) }
        return (HaLogbook.nameOf(e, display?.first, logged) ?: e.entityId.orEmpty()) to display?.second
    }

    /** `_renderSubjectRow` and `_transitionValues`. [previous] is the state before, once it's settled. */
    fun facts(previous: String?): Facts {
        val (name, context) = named(entry)
        val s = known(entry.entityId)
        val value = HaLogbook.value(entry, store)
        // An entry with a state is a change, whatever its value says: a pressed button's is its timestamp there.
        val state = entry.state.takeIf { HaLogbook.category(entry) == "entity" }
        return Facts(
            name, context, s?.entityId,
            before = previous.takeIf { state != null && it != state }?.let { formatted(s, it) },
            state = state?.let { formatted(s, it) },
            event = if (state == null) value?.text?.takeIf { it.isNotEmpty() } else null,
        )
    }

    /** `hass.formatEntityState(stateObj, state)`, or the state as it is for an entity HA doesn't have. */
    private fun formatted(s: EntityState?, state: String): String = s?.copy(state = state)?.formattedState() ?: state

    /** `ha-logbook-chain`'s rows, topmost first; empty when nothing is known to have caused the entry. */
    fun steps(chain: LogbookChain, traces: LogbookTraces): List<Step> {
        if (chain.noKnownCause) return emptyList()
        val from = chain.runRow ?: entry
        return chain.origins.map { origin(it, from, chain.triggerRow.takeIf { _ -> it.type == "state" }) } +
            listOfNotNull(chain.syntheticRun?.let { synthetic(it, traces) }) +
            chain.visibleRows(entry).map { if (it.isRun()) run(it, traces) else effect(it) }
    }

    /** `_renderOriginNode`. */
    private fun origin(cause: HaLogbook.Cause, from: LogbookEntry, trigger: LogbookEntry?): Step {
        val s = known(cause.entityId)
        val state = if (cause.type == "state") (trigger?.state ?: from.contextState)?.takeIf { it.isNotEmpty() } else null
        return Step(
            name = cause.name.ifEmpty { HaText.ui("ui.components.logbook.cause.scheduled") },
            secondary = if (cause.type == "state") s?.let { HaLogbook.entityDisplay(it.entityId, it, HaLogbook.NameDetail.AREA).second } else actionUsed(from),
            state = state?.let { formatted(s, it) },
            // HA writes the time under a state only.
            whenSec = trigger?.whenSec.takeIf { state != null },
            entityId = s?.entityId,
            cause = cause,
            historic = s.takeIf { cause.type == "state" }?.let { if (state != null) HaLogbook.historicState(it, state) else it },
        )
    }

    /** `_actionUsedText`. */
    private fun actionUsed(from: LogbookEntry): String? {
        val domain = from.contextDomain ?: return null
        val service = from.contextService ?: return null
        if (from.contextEventType != "call_service") return null
        return HaText.ui("ui.dialogs.logbook_detail.action_used", "name" to action(domain, service))
    }

    /** `_renderSyntheticRunNode`: the run the entry names, when its own row couldn't be found. */
    private fun synthetic(cause: HaLogbook.Cause, traces: LogbookTraces) = Step(
        name = cause.name,
        secondary = entry.contextSource?.let(::triggerSource) ?: ran(cause.type == "script"),
        entityId = known(cause.entityId)?.entityId, run = true, cause = cause, trace = traces.of(entry.contextId),
    )

    private fun ran(script: Boolean) = HaText.ui(if (script) "ui.components.logbook.script_ran" else "ui.components.logbook.automation_triggered")

    /** `_renderRunNode`. */
    private fun run(row: LogbookEntry, traces: LogbookTraces) = Step(
        name = named(row).first, state = HaLogbook.value(row, store)?.text, whenSec = row.whenSec,
        entityId = known(row.entityId)?.entityId, run = true, row = row, trace = traces.ofRun(row),
    )

    /** `_renderEffectNode`. */
    private fun effect(row: LogbookEntry): Step {
        val (name, context) = named(row)
        val s = known(row.entityId)
        return Step(name, context, HaLogbook.value(row, store)?.text, row.whenSec, s?.entityId, row = row, historic = s?.let { HaLogbook.historicState(it, row.state) })
    }

    companion object {
        /** What each of [HaLogbook.TRIGGER_PHRASES] is said with, in the same order. */
        private val SAID = listOf(
            "ui.components.logbook.numeric_state_of", "ui.components.logbook.state_of", "ui.components.logbook.event", "ui.components.logbook.time_pattern",
            "ui.components.logbook.time", "ui.components.logbook.homeassistant_stopping", "ui.components.logbook.homeassistant_starting",
        )

        /** `localizeTriggerSource`: core's English for what set a run off, its phrase in the user's language and the entity's id as it is. */
        fun triggerSource(source: String): String {
            val at = HaLogbook.TRIGGER_PHRASES.indexOfFirst { source.startsWith(it.first) }
            if (at < 0) return source
            return HaText.ui(SAID[at]) + source.removePrefix(HaLogbook.TRIGGER_PHRASES[at].first)
        }
    }
}
