/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import dev.glassworks.engine.vitro.cards.CalendarFeed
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
        ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars.toMap()))).put("default_theme", "T")), true, "T")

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
        check("yellow", 0xFFFFEB3B, HaStateColor.cssColor(ctx, "yellow"))
        check("a capital, which Home Assistant's list doesn't have", 0xFFFFFF00, HaStateColor.cssColor(ctx, "Yellow"))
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

    @Test
    fun aCalendarTakesThePlainColorNotTheGraphs() {
        val ctx = testContext(activity, theme = theme("graph-color-1" to "#ff00ff", "graph-color-3" to "#ff00ff", "color-1" to "#00c853", "color-2" to "red", "color-4" to "crimson", "crimson-color" to "#ffffff"))
        val feed = CalendarFeed(ctx, listOf("calendar.a", "calendar.b", "calendar.c", "calendar.d")) {}
        check("--color-1", 0xFF00C853, feed.colorOf("calendar.a"))
        check("a name", 0xFFF44336, feed.colorOf("calendar.b"))
        check("Home Assistant's default", 0xFFFF725C, feed.colorOf("calendar.c"))
        check("a name that isn't Home Assistant's, whatever the theme has for it", 0xFFDC143C, feed.colorOf("calendar.d"))
        check("a graph's", 0xFFFF00FF, HaGraphColors.byIndex(ctx.theme, 0))
    }

    @Test
    fun aChartLooksUpOnlyHomeAssistantsOwnNames() {
        // `THEME_COLORS` (compute-color.ts): a theme's variable of another name's color isn't asked.
        val own = theme("graph-color-1" to "transparent", "transparent-color" to "#ffffff", "graph-color-2" to "crimson", "crimson-color" to "#ffffff")
        check("transparent", 0, HaGraphColors.byIndex(own, 0))
        check("crimson", 0xFFDC143C, HaGraphColors.byIndex(own, 1))
        val ctx = testContext(activity, theme = own)
        check("nor by a card's color option", 0xFFDC143C, HaStateColor.cssColor(ctx, "crimson"))
    }

    @Test
    fun aChartFollowsAPaletteNameToTheThemesOwn() {
        // theme2hex reads `--red-color` and starts over with what it says.
        val named = theme("graph-color-1" to "red", "graph-color-2" to "var(--red-color)", "red-color" to "blue", "energy-solar-color" to "red")
        check("red, which is blue", 0xFF2196F3, HaGraphColors.byIndex(named, 0))
        check("the same by var()", 0xFF2196F3, HaGraphColors.byIndex(named, 1))
        check("an energy chart's", 0xFF2196F3, EnergyColor("--energy-solar-color").of(named))
        check("a hex", 0xFF800000, HaGraphColors.byIndex(theme("graph-color-1" to "red", "red-color" to "#800000"), 0))
        check("none", 0, HaGraphColors.byIndex(theme("graph-color-1" to "red", "red-color" to "transparent"), 0))
        check("its own name is the browser's", 0xFFFF0000, HaGraphColors.byIndex(theme("graph-color-1" to "red", "red-color" to "red"), 0))
    }

    @Test
    fun aColorHomeAssistantReadsStraightIsTheBrowsers() {
        // `getPropertyValue("--primary-color")`: an energy flow's home, its sources drawn as one, a power graph's lines.
        val named = theme("primary-color" to "red", "energy-solar-color" to "blue")
        check("straight", 0xFFFF0000, EnergyColor("--primary-color", css = true).of(named))
        check("by getEnergyColor", 0xFFF44336, EnergyColor("--primary-color").of(named))
        check("one source of several", 0xFF2196F3, EnergyColor("--energy-solar-color", 0).of(named))
        check("the sources as one", 0xFF0000FF, EnergyColor("--energy-solar-color", css = true).of(named))
        check("a theme without it", theme().primaryColor.toLong() and 0xFFFFFFFF, EnergyColor("--primary-color", css = true).of(theme()))
    }
}
