/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import dev.glassworks.engine.vitro.cards.HaGraphColors
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.of
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A color's name (#4217): in CSS, a theme's variables included, it's the browser's; as a card's color option it's one of
 * Home Assistant's palette; and in a variable that its graphs and energy charts read (`theme2hex`) it's the palette's first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ColorNamesTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun theme(vararg vars: Pair<String, String>): ResolvedTheme =
        ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(mapOf(*vars)))).put("default_theme", "T")), true, "T")

    private fun check(what: String, want: Long, got: Int?) = assertEquals(what, java.lang.Long.toHexString(want), got?.let(Integer::toHexString))

    @Test
    fun aThemesNamedColorIsTheBrowsers() {
        val named = theme("primary-color" to "red", "accent-color" to "Crimson", "divider-color" to "steelblue", "state-light-active-color" to "yellow", "error-color" to "green")
        check("red", 0xFFFF0000, named.primaryColor)
        check("one that isn't in Home Assistant's palette", 0xFFDC143C, named.accentColor)
        check("steelblue", 0xFF4682B4, named.dividerColor)
        check("yellow", 0xFFFFFF00, named.color("state-light-active-color"))
        check("green", 0xFF008000, named.color("error-color"))
        val own = theme()
        check("amber is no CSS color: Home Assistant's own", own.primaryColor.toLong() and 0xFFFFFFFF, theme("primary-color" to "amber").primaryColor)
    }

    @Test
    fun aCardsColorOptionIsHomeAssistantsPalette() {
        val ctx = testContext(activity, theme = theme("primary-color" to "red"))
        check("red", 0xFFF44336, HaStateColor.cssColor(ctx, "red"))
        check("yellow", 0xFFFFEB3B, HaStateColor.cssColor(ctx, "Yellow"))
        check("amber", 0xFFFFC107, HaStateColor.cssColor(ctx, "amber"))
        check("the theme's", 0xFFFF0000, HaStateColor.cssColor(ctx, "primary"))
        check("a name that isn't in the palette", 0xFFDC143C, HaStateColor.cssColor(ctx, "crimson"))
        val red = testContext(activity, theme = theme("red-color" to "maroon"))
        check("a theme's own red", 0xFF800000, HaStateColor.cssColor(red, "red"))
    }

    @Test
    fun aChartsVariableIsHomeAssistantsPaletteFirst() {
        val named = theme("graph-color-1" to "red", "color-2" to "blue", "graph-color-3" to "crimson", "energy-solar-color" to "blue", "energy-solar-color-1" to "red", "energy-gas-color" to "crimson")
        check("--graph-color-1", 0xFFF44336, HaGraphColors.byIndex(named, 0))
        check("--color-2", 0xFF2196F3, HaGraphColors.byIndex(named, 1))
        check("a name that isn't in the palette", 0xFFDC143C, HaGraphColors.byIndex(named, 2))
        check("--energy-solar-color", 0xFF2196F3, EnergyColor("--energy-solar-color").of(named))
        check("the second array's", 0xFFF44336, EnergyColor("--energy-solar-color", 1).of(named))
        check("--energy-gas-color", 0xFFDC143C, EnergyColor("--energy-gas-color").of(named))
        check("the same variable where a card reads it as CSS", 0xFF0000FF, named.color("energy-solar-color"))
    }
}
