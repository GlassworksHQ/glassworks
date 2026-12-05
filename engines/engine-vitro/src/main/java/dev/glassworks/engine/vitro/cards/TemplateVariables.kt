/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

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
private val CONFIG_VARIABLE = Regex("""\bconfig\b""")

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
 * it is. An `area` the card doesn't set isn't defined (Mushroom's strict render fails on it and shows the template's
 * own text; a plain render leaves it empty).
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
    if (c.optString("icon_color").isNotEmpty()) {
        val old = c.opt("icon_color")
        c.remove("icon_color")
        if (!c.has("color") || c.isNull("color")) c.put("color", old)
    }
    if (c.optString("layout").isNotEmpty()) {
        val old = c.optString("layout")
        c.remove("layout")
        if (!c.has("vertical") || c.isNull("vertical")) c.put("vertical", old == "vertical")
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
