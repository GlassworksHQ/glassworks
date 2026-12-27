/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import dev.glassworks.engine.vitro.data.HaChange
import org.json.JSONObject

/** applyThemesOnElement on a view or card. Only the document root receives profile settings. */
internal object ElementThemes {
    private class Modes(val light: Map<String, String>, val dark: Map<String, String>)

    private fun Map<String, String>.patch(changes: JSONObject) = toMutableMap().apply {
        for (key in changes.keys()) {
            if (changes.isNull(key)) remove(key) else put(key, changes.getString(key))
        }
    }

    private val modes by lazy {
        val json = ElementThemes::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/theme/ha-element-vars.json")!!
            .use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
        val light = emptyMap<String, String>().patch(json.getJSONObject("light"))
        val dark = light.patch(json.getJSONObject("dark"))
        fun earlier(version: String) = json.getJSONObject(version).let {
            Modes(light.patch(it.getJSONObject("light")), dark.patch(it.getJSONObject("dark")))
        }
        listOf(Modes(light, dark), earlier("2026.11"), earlier("2026.10"))
    }

    private fun base(catalog: ThemeCatalog): Modes = when {
        catalog.has(HaChange.ELEMENT_CONTENT_GUTTER) -> modes[0]
        catalog.has(HaChange.ELEMENT_PICTURE_RADII) -> modes[1]
        else -> modes[2]
    }

    /** A selected name in dark mode writes the dark rules even for a missing or empty theme. */
    fun rules(catalog: ThemeCatalog, dark: Boolean, name: String): Map<String, String> {
        if (name.isEmpty()) return emptyMap()
        val definition = if (name == "default") null else catalog.themes[name]
        val custom = definition?.let { it.base + if (dark) it.dark else it.light }.orEmpty()
        if (!dark && custom.isEmpty()) return emptyMap()
        val stock = base(catalog)
        val rules = (if (dark) stock.dark else stock.light).toMutableMap()
        if (custom.isNotEmpty()) {
            if (catalog.has(HaChange.THEME_PRIMARY_PALETTE)) {
                rules.putAll(HaPalette.rulesFor(custom, dark, ThemeResolver::parseColor))
            }
            rules.putAll(ThemeResolver.cardModTheme(custom, catalog))
        }
        rules.putAll(ThemeResolver.derivedRgb(rules))
        return rules.filter { (key, value) -> key.startsWith("card-mod-") || ThemeResolver.acceptsThemeValue(value) }
    }

    fun inherited(parent: ResolvedTheme): Map<String, String> {
        val inherited = parent.vars.toMutableMap()
        for (key in HaRootVars.of(parent.dark).keys) {
            if (key !in inherited) parent.pageVar(key)?.let { inherited[key] = it }
        }
        // These are Vitro fallbacks, not actual CSS declarations on the parent.
        for (key in ThemeDefaults.ownNames) if (key !in parent.themeDeclared) inherited.remove(key)
        return inherited
    }

    /** CSS-wide initial hides an inherited name and makes a reference to it take its fallback. */
    fun invalid(own: Map<String, String>, inherited: Set<String>): Set<String> {
        val initial = own.filterValues { it.equals("initial", true) }.keys
        return if (initial.isEmpty()) ThemeResolver.invalidNames(own, inherited)
            else initial + ThemeResolver.invalidNames(own - initial, inherited - initial)
    }

    /** Inherit computed values. In particular a new --primary-text-color cannot recolor an inherited alias. */
    fun resolve(
        parent: ResolvedTheme, name: String, local: Map<String, String>, around: Map<String, String>,
        background: String? = null, image: JSONObject? = null, hostText: Int = parent.primaryTextColor,
    ): ResolvedTheme {
        if (local.isEmpty() && background == null && image == null) return parent
        val inherited = parent.elementInputs + around
        val own = local.filterValues { !it.equals("inherit", true) && !it.equals("unset", true) }
        val invalid = invalid(own, inherited.keys)
        val scope = (inherited + own) - invalid
        val resolved = inherited.toMutableMap()
        for ((key, value) in own) {
            if (key in invalid) resolved.remove(key)
            else resolved[key] = CssColorFrom.fillIn(ThemeResolver.resolveValue(value, scope, 0))
        }
        // card-mod looks up the raw stylesheet by the selected name. Only its ordinary variables
        // inherit computed values. Selecting a theme with no sheet clears the old one.
        val sheet = if ("card-mod-theme" in own) own["card-mod-card"] else parent.themeDeclared["card-mod-card"]
        val declared = parent.themeDeclared.mapValuesTo(mutableMapOf()) { parent.vars[it.key] ?: "initial" }
        declared.putAll(own)
        if (sheet == null) {
            declared.remove("card-mod-card")
            resolved.remove("card-mod-card")
        } else {
            declared["card-mod-card"] = sheet
            resolved["card-mod-card"] = CssColorFrom.fillIn(ThemeResolver.resolveValue(sheet, scope, 0))
        }
        return ThemeResolver.finish(name, parent.dark, resolved, declared, parent.themeVarNames.orEmpty() + own.keys,
            own, scope, background, image, hostText)
    }
}
