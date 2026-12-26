/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import org.json.JSONObject

/**
 * Home Assistant's own CSS variables, as its frontend declares them on the page's `<html>` with its default theme in
 * light and dark mode (`ha-root-vars.json`, written by tools/vitro-parity/ha-root-vars.mjs from the pinned frontend,
 * which checks that they compute to exactly what HA's page does): HA's color tokens, `--rgb-disabled-color`,
 * `--ha-space-*`, `--ha-font-*` and the rest. Declared, not computed: many name others (`--mdc-theme-primary:
 * var(--primary-color)`), so they follow a theme put over them. Every card in HA's page inherits them. An island page
 * has no HA frontend, so it starts its `:root` from them ([ResolvedTheme.toCssRootBlock]), and a theme value that names
 * one resolves through them ([ThemeResolver.resolve]).
 *
 * The table is ~55 KB of JSON: [warm] reads it off the main thread when the engine starts, before a view resolves a
 * theme.
 */
object HaRootVars {
    private const val RESOURCE = "/dev/glassworks/engine/vitro/theme/ha-root-vars.json"

    private class Table(val light: Map<String, String>, val dark: Map<String, String>, val frontend: String)

    private val table: Table by lazy {
        val json = HaRootVars::class.java.getResourceAsStream(RESOURCE)?.use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
        fun mode(name: String): Map<String, String> {
            val o = json?.optJSONObject(name) ?: return emptyMap()
            val out = HashMap<String, String>(o.length() * 2)
            for (k in o.keys()) out[k] = o.optString(k)
            return out
        }
        Table(mode("light"), mode("dark"), json?.optString("frontend").orEmpty())
    }

    /** Reads the table now, on the calling thread (a background one), so the first theme on the main thread needn't. */
    fun warm() {
        table
    }

    /** HA's variables in [dark] mode or light, name (no `--`) to value; empty when the table is missing. */
    fun of(dark: Boolean): Map<String, String> = if (dark) table.dark else table.light

    /**
     * What HA sets on a card that takes a theme of its own in dark mode, whatever the theme: its dark values
     * (`darkSemanticVariables`, `darkColorVariables` and their `rgb-`, apply_themes_on_element.ts), the names that differ from light.
     */
    internal val setInDark: Set<String> by lazy { table.dark.filter { (name, value) -> table.light[name] != value }.keys }

    /** The frontend build the table was read from. */
    val frontend: String get() = table.frontend
}
