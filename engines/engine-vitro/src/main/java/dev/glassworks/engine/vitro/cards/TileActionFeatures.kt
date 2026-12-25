/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import org.json.JSONObject

/** A button of [buildActionButtons]: what it calls, how it looks for the state it's drawn in ([label] is HA's key for its name), and whether it can be pressed. */
internal class ActionButton(val service: String, val icon: String, val label: String, val disabled: Boolean)

/** `TIMER_ACTIONS_BUTTON`: `timer.start` starts an idle timer, resumes a paused one, and restarts an active one. */
private val TIMER_ACTIONS: Map<String, (EntityState) -> ActionButton> = mapOf(
    "start" to { s ->
        if (s.state == "active") ActionButton("start", "mdi:restart", "ui.card.timer.actions.restart", false) else ActionButton("start", "mdi:play", "ui.card.timer.actions.start", false)
    },
    "pause" to { s -> ActionButton("pause", "mdi:pause", "ui.card.timer.actions.pause", s.state != "active") },
    "cancel" to { s -> ActionButton("cancel", "mdi:stop", "ui.card.timer.actions.cancel", s.state == "idle") },
    "finish" to { s -> ActionButton("finish", "mdi:flag-checkered", "ui.card.timer.actions.finish", s.state == "idle") },
)

/** `COUNTER_ACTIONS_BUTTON`: at its maximum or minimum a counter's plus or minus can't be pressed. */
private val COUNTER_ACTIONS: Map<String, (EntityState) -> ActionButton> = mapOf(
    "increment" to { s -> ActionButton("increment", "mdi:plus", "ui.card.counter.actions.increment", counterIs(s, "maximum")) },
    "reset" to { _ -> ActionButton("reset", "mdi:restore", "ui.card.counter.actions.reset", false) },
    "decrement" to { s -> ActionButton("decrement", "mdi:minus", "ui.card.counter.actions.decrement", counterIs(s, "minimum")) },
)

/** `parseInt(state) === attributes[limit]`. */
private fun counterIs(s: EntityState, limit: String): Boolean {
    val at = Regex("""^\s*[+-]?\d+""").find(s.state)?.value?.trim()?.toDoubleOrNull() ?: return false
    return (s.attributes[limit] as? Number)?.toDouble() == at
}

private const val MOW = 1
private const val MOW_PAUSE = 2
private const val MOW_DOCK = 4
private const val MOW_STOP = 8

/** `LAWN_MOWER_COMMANDS_BUTTONS`. HA's start button asks for a text HA doesn't have, and goes without a name: this one has it. */
private val MOWER_COMMANDS: Map<String, (EntityState) -> ActionButton> = mapOf(
    "start_pause" to { s ->
        if (s.state == "mowing" && supports(s, MOW_PAUSE)) ActionButton("pause", "mdi:pause", "ui.dialogs.more_info_control.lawn_mower.pause", false)
        else ActionButton("start_mowing", "mdi:play", "ui.dialogs.more_info_control.lawn_mower.start_mowing", !supports(s, MOW) || s.state == "mowing")
    },
    "stop" to { s -> ActionButton("stop", "mdi:stop", "ui.dialogs.more_info_control.lawn_mower.stop", s.state == "docked" || s.state == "idle") },
    "dock" to { s -> ActionButton("dock", "mdi:home-import-outline", "ui.dialogs.more_info_control.lawn_mower.dock", s.state == "docked") },
)

/** `LAWN_MOWER_COMMANDS_FEATURES`: the features any of which a command needs. */
private val MOWER_NEEDS = mapOf("start_pause" to (MOW or MOW_PAUSE), "stop" to MOW_STOP, "dock" to MOW_DOCK)

/** HA's `hui-lawn-mower-commands-card-feature`: start or pause, stop and dock, or the `commands` it's given, those the mower has. */
internal fun TileCardView.buildLawnMowerCommandsFeature(cfg: JSONObject, entityId: String): View =
    buildActionButtons(entityId, "lawn_mower", actionsOf(cfg, "commands") ?: MOWER_COMMANDS.keys.toList(), MOWER_COMMANDS) { s, c -> supports(s, MOWER_NEEDS.getValue(c)) }

/** HA's `hui-timer-actions-card-feature`: Start (or Restart), Pause and Cancel, or the `actions` it's given, in their order. */
internal fun TileCardView.buildTimerActionsFeature(cfg: JSONObject, entityId: String): View =
    buildActionButtons(entityId, "timer", actionsOf(cfg) ?: listOf("start", "pause", "cancel"), TIMER_ACTIONS)

/** HA's `hui-counter-actions-card-feature`: minus, reset and plus, or the `actions` it's given, in their order. */
internal fun TileCardView.buildCounterActionsFeature(cfg: JSONObject, entityId: String): View =
    buildActionButtons(entityId, "counter", actionsOf(cfg) ?: listOf("decrement", "reset", "increment"), COUNTER_ACTIONS)

/** `actions`, or null for the feature's own: an empty list is none at all, which leaves the row empty. */
internal fun actionsOf(cfg: JSONObject, key: String = "actions"): List<Any?>? = cfg.optJSONArray(key)?.let { a -> (0 until a.length()).map(a::opt) }

/**
 * The [actions] HA knows as buttons of [domain]'s services, for an entity of [domain], those it can do ([offers]);
 * `unavailable`, none can be pressed. With [offers], the feature shows only for an entity that can do any of them.
 */
internal fun TileCardView.buildActionButtons(
    entityId: String, domain: String, actions: List<Any?>, known: Map<String, (EntityState) -> ActionButton>, offers: ((EntityState, String) -> Boolean)? = null,
): View {
    val ctx = cardContext
    val group = ButtonGroup(ctx, guardTap = true, absorbDisabled = true)
    val shown = actions.mapNotNull { a -> known[a]?.let { (a as String) to it } }
    featureBinders += { s ->
        val supported = s != null && s.domain == domain && (offers == null || known.keys.any { offers(s, it) })
        group.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) group.bind(shown.filter { (action, _) -> offers == null || offers(s, action) }.map { (action, of) ->
            val b = of(s)
            GroupButton(action, b.icon, HaText.ui(b.label), b.disabled || s.state == "unavailable") {
                // Only what the button says: drawn for the state before, it may do something else by now.
                val now = ctx.store[entityId]
                if (now != null && now.state != "unavailable" && (offers == null || offers(now, action)) && of(now).let { it.service == b.service && !it.disabled }) {
                    ctx.callService(domain, b.service, JSONObject().put("entity_id", entityId), null)
                }
            }
        })
    }
    return group
}

/**
 * HA's `hui-update-actions-card-feature`: Skip and Install, for an update that can install itself. Install makes a
 * backup first with `backup: yes`, when the update can, and with `backup: ask` asks whether to ([UpdateBackupDialog]).
 */
internal fun TileCardView.buildUpdateActionsFeature(cfg: JSONObject, entityId: String): View {
    val ctx = cardContext
    val group = ButtonGroup(ctx, guardTap = true, absorbDisabled = true)
    fun supported(s: EntityState?) = s != null && s.domain == "update" && s.supports(UpdateFeatures.INSTALL)
    featureBinders += { s ->
        group.visibility = if (supported(s)) VISIBLE else GONE
        if (s != null && supported(s)) group.bind(listOf(
            GroupButton("skip", "mdi:cancel", HaText.ui("ui.dialogs.more_info_control.update.skip"), !canSkip(s)) {
                if (ctx.store[entityId]?.let(::canSkip) == true) ctx.callService("update", "skip", JSONObject().put("entity_id", entityId), null)
            },
            GroupButton("install", "mdi:cellphone-arrow-down", HaText.ui("ui.dialogs.more_info_control.update.install"), !canInstall(s)) {
                fun ready() = ctx.store[entityId]?.takeIf { supported(it) && canInstall(it) }
                // Also after the question: the update may have gone, or be under way, by the time it's answered.
                fun install(backup: Boolean) {
                    val now = ready() ?: return
                    ctx.callService("update", "install", JSONObject().put("entity_id", entityId).put("backup", backup && now.supports(UpdateFeatures.BACKUP)), null)
                }
                val now = ready()
                if (now != null && cfg.opt("backup") == "ask" && now.supports(UpdateFeatures.BACKUP)) UpdateBackupDialog.ask(ctx) {
                    when (it) {
                        UpdateBackupDialog.Answer.BACKUP -> install(backup = true)
                        UpdateBackupDialog.Answer.NO_BACKUP -> install(backup = false)
                        UpdateBackupDialog.Answer.NONE -> Unit
                    }
                } else install(backup = cfg.opt("backup") == "yes")
            },
        ))
    }
    return group
}

/** The latest version is the skipped one (`skippedVersion`). */
private fun skipped(s: EntityState): Boolean =
    s.attributes["latest_version"]?.toString().orEmpty().let { it.isNotEmpty() && it == s.attributes["skipped_version"]?.toString() }

/** `updateIsInstalling`: older integrations give how far it is, a number. */
private fun installing(s: EntityState): Boolean = when (val p = s.attributes["in_progress"]) {
    is Boolean -> p
    is Number -> p.toDouble() != 0.0
    else -> p != null && p.toString().isNotEmpty()
}

private fun active(s: EntityState) = s.state != "off" && s.state != "unknown"

private fun canInstall(s: EntityState) = s.state != "unavailable" && (active(s) || skipped(s)) && !installing(s)

private fun canSkip(s: EntityState) = s.state != "unavailable" && !skipped(s) && active(s) && !installing(s)
