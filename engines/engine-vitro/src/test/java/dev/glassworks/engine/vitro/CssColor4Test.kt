/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.mushroomRgbColor
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** CSS Color 4 (`rgb()`/`hsl()` space syntax, angle units, `hwb()`), `theme2hex`, gauge release gate and Mushroom colors (#3373). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CssColor4Test {
    @Test fun aDecimalPointNeedsAFollowingDigit() {
        for (bad in listOf("rgb(1., 2, 3)", "hsl(180., 50%, 50%)", "rgb(1 2 3 / 1.)", "hwb(3 0.% 0%)")) {
            assertNull(bad, CssColors.parse(bad))
        }
        assertEquals(0xff010203.toInt(), CssColors.parse("rgb(1.0, 2, 3)"))
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("sensor.temp", "50", mapOf("friendly_name" to "Temp")))
    }

    private fun ctx(dark: Boolean = true, haVersion: String = "2026.12.0", vars: Map<String, String> = emptyMap()): VitroCardContext {
        val theme = ThemeResolver.resolve(ThemeCatalog(defaultTheme = "t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(vars))), dark = dark)
        return VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme,
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("version", haVersion) },
        )
    }

    private fun argb(v: Long): Int = v.toInt()

    @Test
    fun spaceSeparatedRgbAndRgbaWithSlashAlpha() {
        assertEquals(argb(0xFFFF7800), ThemeResolver.parseColor("rgb(255 120 0)"))
        assertEquals(argb(0xCCFF7800), ThemeResolver.parseColor("rgb(255 120 0 / 80%)"))
        assertEquals(argb(0xCCFF7800), ThemeResolver.parseColor("rgb(255 120 0 / 0.8)"))
        assertEquals(argb(0xCCFF7800), ThemeResolver.parseColor("rgba(255 120 0/80%)"))
        assertEquals(argb(0x80FF8000), ThemeResolver.parseColor("rgb(100% 50% 0% / 50%)"))
        // Space syntax allows mixing numbers, percentages, and `none`.
        assertEquals(argb(0xFFFF8000), ThemeResolver.parseColor("rgb(255 50% none)"))
        assertEquals(argb(0x00FF0000), ThemeResolver.parseColor("rgb(255 0 0 / none)"))

        // Legacy comma syntax rejects mixed units and rejects slash alpha.
        assertNull(ThemeResolver.parseColor("rgb(255, 50%, 0)"))
        assertNull(ThemeResolver.parseColor("rgb(255, 120, 0 / 80%)"))
        assertNull(ThemeResolver.parseColor("rgb(255,\u00a0120, 0)"))
        assertNull(ThemeResolver.parseColor("rgb(255 120 / 0.5)"))
    }

    @Test
    fun hslSupportsSpaceSyntaxAndAllCssAngleUnits() {
        assertEquals(argb(0xFFFF0000), ThemeResolver.parseColor("hsl(0 100% 50%)"))
        assertEquals(argb(0x8000FF00), ThemeResolver.parseColor("hsl(120 100% 50% / 50%)"))
        assertEquals(argb(0xFF00FFFF), ThemeResolver.parseColor("hsl(0.5turn 100% 50%)"))
        assertEquals(argb(0xFF00FFFF), ThemeResolver.parseColor("hsl(200grad, 100%, 50%)"))
        assertEquals(argb(0xFF00FFFF), ThemeResolver.parseColor("hsl(3.14159265rad 100% 50%)"))
        // Negative hue wraps modulo 360: -120 == 240 (pure blue).
        assertEquals(argb(0xFF0000FF), ThemeResolver.parseColor("hsl(-120 100% 50%)"))
        // Modern space hsl() allows unitless S/L and `none`.
        assertEquals(argb(0xFFFF0000), ThemeResolver.parseColor("hsl(none 100 50)"))

        // Legacy comma hsl() rejects missing % on S/L and rejects slash alpha.
        assertNull(ThemeResolver.parseColor("hsl(0, 100, 50)"))
        assertNull(ThemeResolver.parseColor("hsla(0, 100%, 50% / 50%)"))
    }

    @Test
    fun hwbFollowsCssColor4() {
        assertEquals(argb(0xFFFF0000), ThemeResolver.parseColor("hwb(0 0% 0%)"))
        assertEquals(argb(0xFF00FF00), ThemeResolver.parseColor("hwb(120 0% 0%)"))
        assertEquals(argb(0xFF0000FF), ThemeResolver.parseColor("hwb(240 0% 0%)"))
        assertEquals(argb(0xFF00FFFF), ThemeResolver.parseColor("hwb(0.5turn 0% 0%)"))
        assertEquals(argb(0xFF993333), ThemeResolver.parseColor("hwb(0 20% 40%)"))
        assertEquals(argb(0x80993333), ThemeResolver.parseColor("hwb(0 20% 40% / 0.5)"))
        // When W + B >= 100%, result is achromatic gray W / (W + B).
        assertEquals(argb(0xFFFFFFFF), ThemeResolver.parseColor("hwb(0 100% 0%)"))
        assertEquals(argb(0xFF000000), ThemeResolver.parseColor("hwb(0 0% 100%)"))
        assertEquals(argb(0xFF808080), ThemeResolver.parseColor("hwb(120 50% 50%)"))
        // hwb() has no comma syntax.
        assertNull(ThemeResolver.parseColor("hwb(120, 10%, 20%)"))
    }

    @Test
    fun computeCssColorPrefersHaThemeNamesAndFallsBackToCssColorsAndHaVars() {
        val c = ctx(dark = true)
        // HA theme names win over CSS color names (`red` is Material #f44336, `grey` is #9e9e9e).
        assertEquals(argb(0xFFF44336), HaStateColor.cssColor(c, "red"))
        assertEquals(argb(0xFF9E9E9E), HaStateColor.cssColor(c, "grey"))
        // `gray` is NOT an HA theme color name -> falls through to CSS gray (#808080).
        assertEquals(argb(0xFF808080), HaStateColor.cssColor(c, "gray"))
        // Non-HA CSS Color 4 names & functions work.
        assertEquals(argb(0xFF663399), HaStateColor.cssColor(c, "rebeccapurple"))
        assertEquals(argb(0xCCFF7800), HaStateColor.cssColor(c, "rgb(255 120 0 / 80%)"))
        assertEquals(argb(0xFF993333), HaStateColor.cssColor(c, "hwb(0 20% 40%)"))
        // HA root var() resolves from HaRootVars.
        assertEquals(argb(0xFF039BE5), HaStateColor.cssColor(c, "var(--info-color)"))
        // CssColors itself always uses CSS values (not Material).
        assertEquals(argb(0xFFFF0000), CssColors.parse("red"))
        assertEquals(argb(0xFF663399), CssColors.parse("RebeccaPurple"))
    }

    @Test
    fun theme2hexMatchesHomeAssistantForHistoryGraph() {
        val c = ctx(dark = true)
        // Hex drops alpha.
        assertEquals(Color.rgb(0xFF, 0x88, 0x00), HaStateColor.theme2hex(c.theme, "#f808"))
        assertEquals(Color.rgb(0xFF, 0x88, 0x00), HaStateColor.theme2hex(c.theme, "#ff880080"))
        // HA theme color name resolves --<name>-color.
        assertEquals(argb(0xFFFFC107), HaStateColor.theme2hex(c.theme, "amber"))
        // CSS named color resolves via color-name table (not transparent).
        assertEquals(argb(0xFF663399), HaStateColor.theme2hex(c.theme, "rebeccapurple"))
        assertNull(HaStateColor.theme2hex(c.theme, "transparent"))
        // Comma integer rgb()/rgba() drops alpha.
        assertEquals(Color.rgb(255, 120, 0), HaStateColor.theme2hex(c.theme, "rgba(255, 120, 0, 0.25)"))
        // Unconverted CSS functions return null.
        assertNull(HaStateColor.theme2hex(c.theme, "hwb(120 10% 20%)"))
    }

    @Test
    fun theme2hexUsesThemeCssColor4OverrideInsteadOfStockFallback() {
        val c = ctx(
            dark = true,
            vars = mapOf(
                "red-color" to "hwb(0 20% 40%)",
                "blue-color" to "rgb(200 100 50 / 80%)",
                "green-color" to "transparent",
            ),
        )
        assertEquals(argb(0xFF993333), HaStateColor.theme2hex(c.theme, "red"))
        assertEquals(Color.rgb(200, 100, 50), HaStateColor.theme2hex(c.theme, "blue"))
        assertNull(HaStateColor.theme2hex(c.theme, "green"))
    }

    @Test
    fun gaugeSegmentColorFollowsHomeAssistantRelease() {
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"gauge","entity":"sensor.temp","segments":[{"from":0,"color":"red"},{"from":40,"color":"var(--error-color)"},{"from":60,"color":"rgb(255 120 0 / 80%)"},{"from":80,"color":"amber"}]}"""))
        val v12 = GaugeCardView(ctx(haVersion = "2026.12.0"), cfg)
        val v11 = GaugeCardView(ctx(haVersion = "2026.11.3"), cfg)
        val l12 = v12.levels()
        val l11 = v11.levels()
        // HA 2026.12 uses computeCssColor (`red` -> Material #f44336); 2026.11 uses raw CSS (`red` -> #ff0000).
        assertEquals(argb(0xFFF44336), l12[0].color)
        assertEquals(argb(0xFFFF0000), l11[0].color)
        // CSS var(--error-color) resolves in both releases (never falls back to info-blue on 2026.11).
        assertEquals(argb(0xFFDB4437), l12[1].color)
        assertEquals(argb(0xFFDB4437), l11[1].color)
        // CSS Color 4 literal matches in both releases.
        assertEquals(argb(0xCCFF7800), l12[2].color)
        assertEquals(argb(0xCCFF7800), l11[2].color)
        // HA theme name `amber` (not a CSS color) resolves on 2026.12, falls back to info-blue on 2026.11.
        assertEquals(argb(0xFFFFC107), l12[3].color)
        assertEquals(GaugeCardView.INFO, l11[3].color)
    }

    @Test
    fun mushroomRgbColorAcceptsTripletsAndAllMushroomColors() {
        val dark = ctx(dark = true)
        val light = ctx(dark = false)
        assertEquals(Color.rgb(255, 120, 0), mushroomRgbColor(dark, "255, 120, 0"))
        assertEquals(Color.rgb(189, 189, 189), mushroomRgbColor(dark, "light-grey"))
        assertEquals(Color.rgb(96, 96, 96), mushroomRgbColor(dark, "dark-grey"))
        assertEquals(Color.rgb(111, 111, 111), mushroomRgbColor(dark, "disabled"))
        assertEquals(Color.rgb(189, 189, 189), mushroomRgbColor(light, "disabled"))
        assertEquals(Color.rgb(0xFF, 0x88, 0x00), mushroomRgbColor(dark, "#ff880080"))
        // Non-Mushroom CSS names are invalid inside rgb(...) in Mushroom.
        assertNull(mushroomRgbColor(dark, "rebeccapurple"))
    }
}
