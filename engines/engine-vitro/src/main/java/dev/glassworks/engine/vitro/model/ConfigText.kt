/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONObject

/**
 * A config string: null when the key is missing, empty or JSON `null` (a YAML `key:` with nothing after it, which the
 * compat rule passes as absent). `optString` alone turns that `null` into the text "null".
 */
fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key, "").ifEmpty { null }

/** The pictures of a `state_image` map, as configured (a URL, or a media picker's object). */
internal fun JSONObject.stateImages(): List<Any?> = optJSONObject("state_image")?.let { m -> m.keys().asSequence().map { m.opt(it) }.toList() }.orEmpty()

/**
 * `config.key ? … : …`: a missing key, a JSON null, "", the number 0 and `false` are all none (JavaScript's falsy
 * values); any other value is its text ("0" and "false" as strings are truthy, and shown).
 */
internal fun JSONObject.truthyText(key: String): String? = when (val v = opt(key)) {
    is Boolean -> if (v) "true" else null
    is Number -> v.toDouble().let { d -> if (d == 0.0 || d.isNaN()) null else text(key) }
    else -> text(key)
}

/**
 * [key]'s action as HA's `hasAction` and `handleAction` take it: its map, or for one written as text (`tap_action: toggle`)
 * an empty map, since it replaces the card's default and holds no `action` to run (#3680). Null without one: a missing
 * key, a blank one or "".
 */
internal fun JSONObject.actionOf(key: String): JSONObject? =
    optJSONObject(key) ?: (opt(key) as? String)?.takeIf { it.isNotEmpty() }?.let { JSONObject() }

/**
 * [key]'s action where the card spreads its config over a [default] of its own (`{ tap_action: { action: "toggle" },
 * ...config }`): only a missing key takes it. A blank one replaces it, and handleAction opens More Info (#3756).
 */
internal fun JSONObject.actionOr(key: String, default: String): ActionConfig =
    if (has(key)) ActionConfig.parse(actionOf(key)) else ActionConfig(default)

/** A display flag that HA defaults to true before spreading the config. Empty, zero and null override that default. */
internal fun JSONObject.defaultOn(key: String): Boolean = !has(key) || optBoolean(key, false)
