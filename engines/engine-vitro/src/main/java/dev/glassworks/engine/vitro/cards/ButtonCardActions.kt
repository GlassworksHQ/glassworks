/* SPDX-License-Identifier: MIT
 *
 * Ported from button-card: custom-cards/button-card, tag v7.1.1. Copyright (c) 2018, Alexandre Garcia.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin; only which actions a card has and when it takes a gesture. */

package dev.glassworks.engine.vitro.cards

import android.view.MotionEvent
import android.view.View
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

/** A button-card's actions: [raw] is the card's config, [shut]: a script that isn't run here decides over them, so there are none. */
internal class ButtonCardActions(private val raw: JSONObject, private val entityId: String?, private val shut: Boolean) {
    val tap = of("tap_action", defaultTap())
    val hold = of("hold_action", null)
    val double = of("double_tap_action", null)
    val any: Boolean get() = tap != null || hold != null || double != null

    /** `_finishSetup`'s default `tap_action`: toggle, press, more-info, or nothing. */
    private fun defaultTap(): JSONObject = when {
        entityId == null -> JSONObject().put("action", "none")
        entityId.substringBefore('.') in TOGGLE_DOMAINS -> JSONObject().put("action", "toggle")
        entityId.substringBefore('.') == "input_button" -> JSONObject().put("action", "call-service")
            .put("service", "input_button.press").put("target", JSONObject().put("entity_id", entityId))
        else -> JSONObject().put("action", "more-info")
    }

    /** One of the card's actions as Vitro runs it, with the entity it acts on, or null when it does nothing. */
    private fun of(key: String, default: JSONObject?): Pair<ActionConfig, String?>? {
        // `_finishSetup` spreads the card over its default: a key that's there, blank or not an action, runs nothing.
        if (shut) return null
        val a = (if (raw.has(key)) raw.optJSONObject(key) else default) ?: return null
        val type = a.opt("action") as? String ?: ""
        if (type.isEmpty() || type == "none") return null
        // A PIN- or password-protected action only runs in an island, where button-card asks for it. A card that stays
        // native without its script (no Lovelace resource for it) never runs it unprotected.
        if (ButtonCardText.truthy(a.opt("protect")) || ButtonCardText.truthy(raw.opt("protect"))) return null
        val copy = JSONObject(a.toString())
        // button-card's `entity_id: entity` in the data is the card's entity.
        copy.optJSONObject("data")?.let { if (it.text("entity_id") == "entity") it.put("entity_id", entityId) }
        copy.optJSONObject("service_data")?.let { if (it.text("entity_id") == "entity") it.put("entity_id", entityId) }
        // `!confirmation && config.confirmation`: the card's, unless the action has one that asks.
        if (!ButtonCardText.truthy(copy.opt("confirmation")) && raw.has("confirmation")) copy.put("confirmation", raw.opt("confirmation"))
        // A toggle or more-info may name its own `entity`.
        val target = copy.text("entity")?.takeIf { type == "toggle" || type == "more-info" }
        return ActionConfig.parse(copy) to (target ?: entityId)
    }

    private companion object { val TOGGLE_DOMAINS = setOf("fan", "input_boolean", "light", "switch", "group", "automation", "humidifier") }
}

/**
 * Which gestures a button-card takes. One that begins where or when it takes none is ignored to its end: a tap on the empty box of a card
 * that waits for its scripts doesn't run once they have answered.
 */
internal class ButtonCardTouch(private val card: View, private val icon: View, private val picture: View) {
    /** The card has a look of its own. */
    var ready = true

    /**
     * Something lies over the card that takes every touch: the spinner. Vitro doesn't draw it. Styles of the card's own (`extra_styles`) may
     * block it too, and Vitro doesn't read those.
     */
    var covered = false

    /** `pointer-events: none` among the card's styles. The icon has an `auto` of its own (`#icon.enabled`), unless its styles say otherwise. */
    var through = false
    var iconToo = false

    private var ignoring = false

    /** Whether an action may run for an activation that touched nothing (TalkBack, a keyboard). */
    val takesAny: Boolean get() = ready && !covered && (!through || !iconToo && (icon.isShown || picture.isShown))

    /** [ev]'s answer when the card ignores it, or null for one it takes. */
    fun ignored(ev: MotionEvent): Boolean? {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) ignoring = !ready || covered || through && (iconToo || !at(icon, ev) && !at(picture, ev))
        // What's behind a card without touch gets it. An empty box, and a cover, keep it.
        return if (ignoring) !ready || covered else null
    }

    private fun at(what: View, ev: MotionEvent): Boolean {
        if (!what.isShown) return false
        var x = ev.x; var y = ev.y
        var v = what
        while (v !== card) {
            val p = v.parent as? View ?: return false
            x += p.scrollX - v.left - v.translationX; y += p.scrollY - v.top - v.translationY
            v = p
        }
        return x >= 0 && y >= 0 && x < what.width && y < what.height
    }
}
