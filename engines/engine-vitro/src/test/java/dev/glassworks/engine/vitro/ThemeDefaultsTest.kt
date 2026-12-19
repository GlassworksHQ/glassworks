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

    @Test
    fun aValueThatIsNotAColorTakesHasDefault() {
        val t = theme(
            """{"primary-text-color": "banana", "secondary-text-color": "12px", "disabled-text-color": "nope",
               |"primary-color": "var(--nowhere)", "card-background-color": "#zzz", "error-color": "banana"}""".trimMargin(),
        )
        assertEquals(0xFF141414.toInt(), t.primaryTextColor)
        assertEquals(0xFF5E5E5E.toInt(), t.secondaryTextColor)
        assertEquals(0xFFBDBDBD.toInt(), t.disabledTextColor)
        assertEquals(0xFF009AC7.toInt(), t.primaryColor)
        assertEquals(0xFFFFFFFF.toInt(), t.cardBackgroundColor)
        assertEquals(0xFFDB4437.toInt(), t.color("error-color"))
        val dark = theme("""{"primary-text-color": "banana", "disabled-text-color": "nope"}""", dark = true)
        assertEquals(0xFFE1E1E1.toInt(), dark.primaryTextColor)
        assertEquals(0xFF6F6F6F.toInt(), dark.disabledTextColor)
    }

    @Test
    fun aNameWithNoDefaultIsTransparentNotAnError() {
        // An undefined `var()` leaves a background transparent; Vitro no longer throws while building the card (#3093).
        assertEquals(android.graphics.Color.TRANSPARENT, ThemeResolver.resolve(ThemeCatalog(), false).color("no-such-color"))
    }

    @Test
    fun vitrosOwnNamesAreOnesHasPageDoesntDeclare() {
        // A name HA declares takes HA's value ([HaRootVars]): one listed as Vitro's own would hide a wrong value (#3093).
        for (dark in listOf(false, true)) {
            val declared = HaRootVars.of(dark).keys
            for (name in ThemeDefaults.ownNames) assertTrue("--$name is Vitro's own (dark=$dark)", name !in declared)
        }
    }

    private fun sources() = java.io.File("src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }

    @Test
    fun everyIndirectColorReadHasAKnownSource() {
        // Count by file and receiver so even another call through the same helper needs its names checked below.
        val indirect = Regex("""(?:\b(\w+)\s*)?\.\s*color\s*\((?!\s*"[a-z0-9_-]+"\s*[,)])""")
        val calls = sources().flatMap { file ->
            indirect.findAll(file.readText()).map { file.name + "/" + it.groupValues[1] }
        }.groupingBy { it }.eachCount()
        val known = mapOf(
            "CameraStreamInfo.kt/theme" to 1, "CardSurface.kt/theme" to 1, "ErrorCard.kt/theme" to 1,
            "HaButton.kt/theme" to 1, "HaHistory.kt/theme" to 1, "HaSwitchView.kt/theme" to 1,
            "HomeAdminCards.kt/theme" to 1, "ThemeResolver.kt/ThemeDefaults" to 2,
            // The card CSS parser and the graph's series colors have the same method name.
            "BarCard.kt/ButtonCardCss" to 2, "CustomButtonCard.kt/ButtonCardCss" to 1,
            "MiniGraphCompat.kt/ButtonCardCss" to 2, "MiniGraphCard.kt/ButtonCardCss" to 1,
            "MoreInfoScrim.kt/ButtonCardCss" to 1, "MiniGraphCard.kt/colors" to 6,
        )
        assertEquals("Cover new indirect reads in everyColorVitroReadsHasADefault", known, calls)
    }

    @Test
    fun everyColorVitroReadsHasADefault() {
        // Literal calls, including activeColor's bare calls in ThemeResolver, and the names that reach
        // `color()` through a variable (#3093): HaSwitchView's `pick(var, token)`, HaButton's `v(name)`, the history
        // card's `ModeConfig` colors, the admin cards' `Kind` and the error card's `HaErrorSeverity` colors.
        val reads = listOf(
            Regex("""\.\s*color\s*\(\s*"([a-z0-9_-]+)"\s*[,)]"""),
            Regex("""\bcolorOf\("([a-z0-9_-]+)"\)"""),
            Regex("""\bpick\("[a-z0-9_-]+",\s*"([a-z0-9_-]+)"\)"""),
            Regex("""\bModeConfig\("[^"]*",\s*"[^"]*",\s*"([a-z0-9_-]+)""""),
            Regex("""^\s*[A-Z_]+\("[^"]*",\s*"mdi:[^"]*",\s*"([a-z0-9_-]+-color)"""", RegexOption.MULTILINE),
            Regex("""^\s*[A-Z_]+\("mdi:[^"]*",\s*"([a-z0-9_-]+-color)"\)""", RegexOption.MULTILINE),
        )
        // A bare `color("…")` is the theme's only where these files define it so (BubbleCard's reads the card's own).
        val bare = Regex("""(?<![.\w])color\("([a-z0-9_-]+)"\)""")
        val themeColorFiles = setOf("CameraStreamInfo.kt", "DashboardHeader.kt", "ThemeResolver.kt")
        // HaButton's `v(name)` is the theme's color (VitroCardBuilder's `v` reads a card variable).
        val themeV = Regex("""\bv\("([a-z0-9_-]+)"\)""")
        val names = sources()
            .flatMap { f ->
                val text = f.readText()
                val all = reads + (if (f.name in themeColorFiles) listOf(bare) else emptyList()) + (if (f.name == "HaButton.kt") listOf(themeV) else emptyList())
                all.asSequence().flatMap { r -> r.findAll(text).map { it.groupValues[1] } }
            }
            .toSortedSet()
        for (indirect in listOf("ha-color-fill-disabled-quiet-resting", "state-climate-heat-color", "info-color", "error-color", "card-background-color", "state-person-home-color")) {
            assertTrue("the scan finds $indirect", indirect in names)
        }
        assertTrue("the scan finds the reads", names.size > 40)
        for (name in names) for (dark in listOf(false, true)) {
            assertNotNull("--$name has a default (dark=$dark)", ThemeDefaults.color(name, dark))
        }
    }
}
