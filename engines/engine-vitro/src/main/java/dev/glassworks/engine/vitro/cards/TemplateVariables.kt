/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONObject

/** True when [s] holds Jinja2 that has to go through HA's `render_template`. */
internal fun isTemplate(s: String?): Boolean = s != null && ("{{" in s || "{%" in s)

private val ENTITY_VARIABLE = Regex("""\bentity\b""")

/**
 * Mushroom templates see the card's `entity` as a variable. HA's `render_template` has no card context, so a
 * `{% set entity = … %}` prefix supplies it when the template uses it.
 */
internal fun withEntityVariable(template: String, entityId: String?): String =
    if (entityId != null && ENTITY_VARIABLE.containsMatchIn(template)) "{% set entity = '$entityId' %}$template" else template

private val USER_VARIABLE = Regex("""\buser\b""")
private val AREA_VARIABLE = Regex("""\barea\b""")
/**
 * Named here, or maybe by a template this one includes or extends, or a macro it imports with its context. The
 * directive itself counts, not a word in a file's name (`{% import 'include.jinja' as a %}` hands nothing on).
 */
private val CONFIG_VARIABLE = Regex("""\bconfig\b|\{%[-+]?\s*(include|extends)\b|\{%[-+]?\s*(import|from)\b((?!%\})[\s\S])*\bwith\s+context\s*[-+]?%\}""")

/** [s] as a double-quoted Jinja (Python) string literal. */
private fun jinjaString(s: String): String = buildString {
    append('"')
    for (c in s) when (c) {
        '\\' -> append("\\\\")
        '"' -> append("\\\"")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        else -> append(c)
    }
    append('"')
}

/**
 * Mushroom 5.3.0's template card renders each template with the variables `config` (its config, migrated), `user`
 * (the signed-in user's name), `entity` and `area` (`template-card.ts` _tryConnectKey). HA's `render_template` gets
 * them as `{% set %}` lines before the template, only for the names it uses, so a template that uses none is sent as
 * it is. An `area` the card doesn't set isn't defined. A plain render leaves it empty.
 */
internal fun withTemplateCardVariables(template: String, entityId: String?, area: String?, userName: String?, config: JSONObject?): String {
    val head = StringBuilder()
    if (userName != null && USER_VARIABLE.containsMatchIn(template)) head.append("{% set user = ").append(jinjaString(userName)).append(" %}")
    if (area != null && AREA_VARIABLE.containsMatchIn(template)) head.append("{% set area = ").append(jinjaString(area)).append(" %}")
    if (config != null && CONFIG_VARIABLE.containsMatchIn(template)) {
        head.append("{% set config = ").append(jinjaString(config.toString())).append(" | from_json %}")
    }
    return head.toString() + withEntityVariable(template, entityId)
}

/**
 * The template card's `this._config` as its templates see it: `migrateTemplateCardConfig` (`icon_color` becomes
 * `color` unless that's set, `layout` becomes `vertical` unless that's set, `fill_container` goes), then setConfig's
 * defaults for a card with an entity (`tap_action` more-info, `icon_tap_action` toggle or none).
 */
internal fun templateCardConfigVariable(raw: JSONObject): JSONObject {
    val c = JSONObject(raw.toString())
    if (c.text("icon_color") != null) {
        val old = c.opt("icon_color")
        c.remove("icon_color")
        if (!c.has("color") || c.isNull("color")) c.put("color", old)
    }
    val oldLayout = c.text("layout")
    if (oldLayout != null) {
        c.remove("layout")
        if (!c.has("vertical") || c.isNull("vertical")) c.put("vertical", oldLayout == "vertical")
    }
    c.remove("fill_container")
    val entity = if (c.isNull("entity")) "" else c.optString("entity")
    if (entity.isNotEmpty()) {
        if (c.opt("tap_action").let { it == null || it == JSONObject.NULL || it == false || it == "" }) c.put("tap_action", JSONObject().put("action", "more-info"))
        if (c.opt("icon_tap_action").let { it == null || it == JSONObject.NULL || it == false || it == "" }) {
            c.put("icon_tap_action", JSONObject().put("action", TileCardView.mushroomIconDefault(entity)))
        }
    }
    return c
}

/**
 * Mushroom 5.3 title-card.ts and template-chip.ts send their config after setConfig's defaults. Only
 * chips pass entity. Neither defines area. HA accepts strict subscriptions but sends no event for an
 * undefined variable without report_errors. Keep the last result, initially empty. Mushroom's catch
 * displays the source text only when the subscription itself is rejected.
 */
internal fun VitroCardContext.subscribeMushroomField(
    template: String,
    raw: JSONObject,
    render: (String) -> Unit,
): () -> Unit {
    val chip = raw.opt("type") == "template"
    val usesUser = USER_VARIABLE.containsMatchIn(template)
    val config = JSONObject(raw.toString())
    fun defaultAction(key: String, action: String) {
        if (!config.has(key)) config.put(key, JSONObject().put("action", action))
    }
    if (chip) {
        defaultAction("tap_action", "toggle")
        defaultAction("hold_action", "more-info")
    } else {
        defaultAction("title_tap_action", "none")
        defaultAction("subtitle_tap_action", "none")
    }

    // The signed-in name can arrive after the card. Ignore events queued before a change or detach.
    var generation = 0
    var name: String? = null
    var cancel: (() -> Unit)? = null
    fun subscribe() {
        val current = haUser().opt("name") as? String
        if (cancel != null && current == name) return
        name = current
        val version = ++generation
        cancel?.invoke()
        cancel = null
        if (usesUser && current == null) return
        val vars = JSONObject().put("config", config).put("user", current)
        if (chip) vars.put("entity", raw.opt("entity"))
        val request = JSONObject().put("type", "render_template").put("template", template)
            .put("variables", vars).put("strict", true)
        // `entity_ids: this._config.entity_id`: more entities whose changes render it again. Left out, as undefined is.
        if (!raw.isNull("entity_id")) request.put("entity_ids", raw.opt("entity_id"))
        fun deliver(value: String) {
            main.post { if (generation == version) render(value) }
        }
        cancel = whileShown.subscribeWs(request, { event ->
            deliver(event.opt("result")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty())
        }, { error -> if (error != null) deliver(template) })
    }
    val unwatch = if (usesUser) watchToken { main.post { if (generation >= 0) subscribe() } } else null
    subscribe()
    return {
        generation = -1
        unwatch?.invoke()
        cancel?.invoke()
    }
}
