/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.theme.HaRootVars
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeDefaults
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The theme colors' one set of defaults ([ThemeDefaults], #3050), and how a theme's own values go over them. Pure JVM. */
class ThemeDefaultsTest {

    private fun haDefault(dark: Boolean): ResolvedTheme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject("{}")), dark)

    private fun theme(vars: String, dark: Boolean = false): ResolvedTheme =
        ThemeResolver.resolve(ThemeCatalog.parse(JSONObject("""{"themes": {"t": $vars}}""")), dark, "t")

    @Test
    fun everyDefaultIsHasValueAtThePinnedFrontend() {
        for (dark in listOf(false, true)) {
            val ha = HaRootVars.of(dark)
            for ((name, value) in ThemeDefaults.ha(dark)) {
                val declared = ha[name]
                assertNotNull("HA's page declares --$name", declared)
                val computed = ThemeResolver.resolveValue(declared!!, ha, 0)
                val expected = ThemeResolver.parseColor(computed)
                if (expected != null) {
                    assertEquals("--$name, dark=$dark", expected, ThemeResolver.parseColor(value))
                } else {
                    assertEquals("--$name, dark=$dark", computed.replace(" ", ""), value.replace(" ", ""))
                }
            }
        }
    }

    @Test
    fun hasDefaultThemeDrawsHasColors() {
        val light = haDefault(false)
        val dark = haDefault(true)
        // Read before with hard-coded fallbacks that weren't HA's: a calendar's and a filled row button's label
        // (#006787), a tile's loading skeleton (10 % and 20 % black), a chip picked in the target picker (20 % of the
        // primary color), and a missing entity in the History sources pane (#b45309 on #fff0e5, #2a0800 in dark).
        assertEquals(0xFF009AC7.toInt(), light.color("ha-color-on-primary-normal"))
        assertEquals(0xFF37C8FD.toInt(), dark.color("ha-color-on-primary-normal"))
        assertEquals(0xFFE6E6E6.toInt(), light.color("ha-color-fill-neutral-normal-resting"))
        assertEquals(0xFFCCCCCC.toInt(), light.color("ha-color-fill-neutral-normal-hover"))
        assertEquals(0xFF202020.toInt(), dark.color("ha-color-fill-neutral-normal-resting"))
        assertEquals(0xFF363636.toInt(), dark.color("ha-color-fill-neutral-normal-hover"))
        assertEquals(0xFFB9E6FC.toInt(), light.color("ha-color-fill-primary-normal-hover"))
        assertEquals(0xFF004156.toInt(), dark.color("ha-color-fill-primary-normal-hover"))
        assertEquals(0xFF9D3800.toInt(), light.color("ha-color-on-warning-normal"))
        assertEquals(0xFFFFF0E4.toInt(), light.color("ha-color-fill-warning-quiet-resting"))
        assertEquals(0xFF280700.toInt(), dark.color("ha-color-fill-warning-quiet-resting"))
    }

    @Test
    fun aThemesOwnColorWins() {
        val t = theme("""{"error-color": "#123456", "disabled-color": "var(--my-grey)", "my-grey": "#777777"}""")
        assertEquals(0xFF123456.toInt(), t.color("error-color"))
        assertEquals(0xFF777777.toInt(), t.color("disabled-color"))
        // A theme that moves a color HA's own follow moves those too: `--ha-color-on-primary-normal` is primary 40.
        assertEquals(0xFF2244AA.toInt(), theme("""{"ha-color-primary-40": "#2244aa"}""").color("ha-color-on-primary-normal"))
    }

    // Pinned HA frontend, an entities card with the user theme applied to the page (#3093).
    @Test
    fun aNonColorPrimaryTextValueUsesTheInitialPageColor() {
        for (dark in listOf(false, true)) {
            val t = theme("""{"primary-text-color":"banana"}""", dark)
            assertEquals(0xFF000000.toInt(), t.primaryTextColor)
            assertEquals(t.primaryTextColor, t.color("primary-text-color"))
            assertEquals("banana", t.vars["primary-text-color"])
        }
    }

    @Test
    fun aCyclicPrimaryTextValueUsesThePageVariableFallback() {
        for (dark in listOf(false, true)) {
            val t = theme("""{"primary-text-color":"var(--loop)", "loop":"var(--primary-text-color)"}""", dark)
            assertEquals(if (dark) 0xFFE1E1E1.toInt() else 0xFF212121.toInt(), t.primaryTextColor)
            assertEquals(t.primaryTextColor, t.color("primary-text-color"))
            assertTrue("primary-text-color" !in t.vars)
        }
    }

    @Test
    fun aValidPrimaryTextValueCanBeANamedCssColorOrAVarFallback() {
        val t = theme("""{"primary-text-color":"var(--missing, rebeccapurple)"}""")
        assertEquals(0xFF663399.toInt(), t.primaryTextColor)
        assertEquals(t.primaryTextColor, t.color("primary-text-color"))
    }

    @Test
    fun aColorFunctionOutsideTheParserKeepsTheDarkPageDefault() {
        for (value in listOf("rgb(50 90 170)", "rgb(225 225 225 / .87)", "hsl(0 0% 88%)", "light-dark(white, black)")) {
            val t = theme("""{"primary-text-color":"$value"}""", dark = true)
            assertEquals(value, 0xFFE1E1E1.toInt(), t.primaryTextColor)
            assertEquals(value, t.primaryTextColor, t.color("primary-text-color"))
        }
    }

    @Test
    fun rejectedPageDeclarationsLeaveTheStockColorInPlace() {
        for (value in listOf("", "#e1e1e1 !important", "red; blue", "red]", "rgb(1,2,3")) {
            for (dark in listOf(false, true)) {
                val t = theme("""{"primary-text-color":"$value"}""", dark)
                assertEquals(value, haDefault(dark).primaryTextColor, t.primaryTextColor)
                assertTrue(value, "primary-text-color" !in t.themeDeclared)
            }
        }
    }

    @Test
    fun aRejectedVariableIsMissingDuringSubstitution() {
        for (value in listOf("", "#e1e1e1 !important")) {
            val t = theme("""{"x":"$value","primary-text-color":"var(--x)"}""", dark = true)
            assertEquals(value, 0xFFE1E1E1.toInt(), t.primaryTextColor)
            val fallback = theme("""{"x":"$value","primary-text-color":"var(--x, #123456)"}""", dark = true)
            assertEquals(value, 0xFF123456.toInt(), fallback.primaryTextColor)
        }
    }

    @Test
    fun nestedAndQuotedPunctuationStillBelongsToTheTheme() {
        for (value in listOf("url(data:image/png;base64,AA)", "'!;]'", "[a;b]", "{a: b !important;}", "red /* ! */")) {
            assertEquals(value, theme("""{"x":"$value"}""").themeDeclared["x"])
        }
    }

    @Test
    fun cssWideKeywordsTakeThePageFallback() {
        for (value in listOf("initial", "inherit", "unset")) {
            for (dark in listOf(false, true)) {
                val t = theme("""{"primary-text-color":"$value"}""", dark)
                assertEquals(value, if (dark) 0xFFE1E1E1.toInt() else 0xFF212121.toInt(), t.primaryTextColor)
            }
        }
    }

    @Test
    fun otherUnparseableThemeColorsKeepTheirDefaults() {
        val t = theme(
            """{"secondary-text-color": "12px", "disabled-text-color": "nope",
               |"primary-color": "var(--nowhere)", "card-background-color": "#zzz", "error-color": "banana"}""".trimMargin(),
        )
        assertEquals(0xFF5E5E5E.toInt(), t.secondaryTextColor)
        assertEquals(0xFFBDBDBD.toInt(), t.disabledTextColor)
        assertEquals(0xFF009AC7.toInt(), t.primaryColor)
        assertEquals(0xFFFFFFFF.toInt(), t.cardBackgroundColor)
        assertEquals(0xFFDB4437.toInt(), t.color("error-color"))
        val dark = theme("""{"disabled-text-color": "nope"}""", dark = true)
        assertEquals(0xFF6F6F6F.toInt(), dark.disabledTextColor)
    }

    @Test
    fun everyColorVitroReadsHasADefault() {
        val read = Regex("""\b(?:theme|t)\.color\("([a-z0-9_-]+)"\)""")
        val names = java.io.File("src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> read.findAll(f.readText()).map { it.groupValues[1] } }
            .toSortedSet()
        assertTrue("the scan finds the reads", names.size > 40)
        for (name in names) for (dark in listOf(false, true)) {
            assertNotNull("--$name has a default (dark=$dark)", ThemeDefaults.color(name, dark))
        }
    }
}
