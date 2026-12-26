/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsItem
import dev.glassworks.settings.LampThemes
import dev.glassworks.settings.settingsText

/**
 * The Appearance page's own parts (Uplight, #4449), as the panel's: the themes with a lamp each over the page, and a choice of
 * two on its row. Every lamp and every choice is a button that posts its option. The markup is appearance.html's.
 */
internal object ManageAppearance {
    private val HTML = Fragments("/dev/glassworks/manage/appearance.html")

    /** The page's own styles, over the Manage page's. */
    val CSS: String by lazy {
        ManageAppearance::class.java.getResourceAsStream("/dev/glassworks/manage/appearance.css")!!.use { it.readBytes().toString(Charsets.UTF_8) }.substringAfter("*/")
    }

    /** The themes over the page. [id]: the form's, [fields]: what it sends besides the picked option. */
    fun stage(over: LampThemes, id: String, fields: String): String {
        val s = over.now()
        val swatch = checkNotNull(over.choice.swatch)
        val themes = s.themes.withIndex().joinToString("") { (i, t) ->
            val night = swatch(t.darkId)
            val day = swatch(t.lightId)
            HTML.fill(
                "theme", "on" to if (i == s.at) " on" else "", "value" to s.id(t), "picked" to (i == s.at).toString(), "said" to t.said, "name" to t.name,
                "lights" to ManageOverview.night(night.a, night.b, "n") + ";" + ManageOverview.day(day.a, day.b, "d"), "lamp_html" to if (i == s.at) HTML.fill("lamp") else "",
            )
        }
        return HTML.fill("stage", "id" to id, "title" to over.choice.title, "fields_html" to fields, "count" to s.themes.size.toString(),
            // A word longer than this would break in the middle on a phone, four to a row.
            "row" to (if (s.themes.any { t -> t.name.split(' ').any { it.length > LONG } }) 3 else 4).toString(), "themes_html" to themes)
    }

    /** The picked theme's light or dark variant; grayed out while Home Assistant decides. */
    fun variants(over: LampThemes, id: String, fields: String): String {
        val s = over.now()
        val t = s.picked ?: return ""
        val options = listOf(t.lightId to settingsText("settings.appearance.variantLight"), t.darkId to settingsText("settings.appearance.variantDark"))
        return two(settingsText("settings.appearance.variant"), "", options, if (s.dark) 1 else 0, s.fixed, id, fields)
    }

    /** Whether [item] is two options with a line about each: both on the row, as on the panel. */
    fun isTwo(item: SettingsItem.Choice) = item.cards != null && item.swatch == null && runCatching { item.options() }.getOrNull()?.size == 2

    /** Such a choice, with the picked one's line under its name. */
    fun choice(item: SettingsItem.Choice, id: String, fields: String): String {
        val now = item.value()
        val options = item.options()
        return two(item.title, item.cards?.invoke(now).orEmpty(), options, options.indexOfFirst { it.first == now }, fixed = false, id, fields)
    }

    private const val LONG = 11

    private fun two(title: String, line: String, options: List<Pair<String, String>>, at: Int, fixed: Boolean, id: String, fields: String) = HTML.fill(
        "choice", "id" to id, "title" to title, "line_html" to if (line.isEmpty()) "" else HTML.fill("line", "text" to line), "fields_html" to fields,
        "options_html" to options.withIndex().joinToString("") { (i, o) ->
            HTML.fill("option", "value" to o.first, "picked" to (i == at).toString(), "fixed_html" to if (fixed) " disabled" else "", "name" to o.second)
        },
    )
}
