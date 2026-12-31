/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.MarkdownInline
import dev.glassworks.engine.vitro.theme.CardModClasses
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import dev.glassworks.engine.vitro.theme.hostThemeMessage
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/** Theme catalog parsing, `var()` resolution, CSS color/background parsing and card-mod extraction. Pure JVM. */
class ThemeResolverTest {

    private fun argb(v: Long): Int = v.toInt()

    private fun catalog(json: String): ThemeCatalog = ThemeCatalog.parse(JSONObject(json))

    private fun resolveWith(vars: String, dark: Boolean = true, themeName: String? = "t", viewBackground: String? = null): ResolvedTheme =
        ThemeResolver.resolve(catalog("""{"themes": {"t": $vars}}"""), dark, themeName, viewBackground)

    private val twoThemes = """{
      "default_theme": "paper",
      "default_dark_theme": "midnight_glass",
      "themes": {
        "midnight_glass": {
          "primary-color": "#ff5722",
          "primary-background-color": "#001122",
          "ha-card-border-radius": "20px",
          "ha-card-border-width": "0px",
          "modes": {"dark": {"primary-text-color": "#ffffff"}, "light": {"primary-text-color": "#000000"}}
        },
        "paper": {
          "primary-color": "rgb(10, 20, 30)",
          "opacity-num": 0.5,
          "nullish": null,
          "modes": {"light": {"card-background-color": "#f0f0f0"}}
        },
        "weird": "not an object"
      }
    }"""

    // ---- The catalog ----

    @Test
    fun catalogParseHandlesMissingPieces() {
        assertEquals(ThemeCatalog(), ThemeCatalog.parse(null))
        assertEquals(ThemeCatalog("default", null, emptyMap()), ThemeCatalog.parse(JSONObject("{}")))
        val onlyNames = ThemeCatalog.parse(JSONObject("""{"default_theme": "", "default_dark_theme": "night"}"""))
        assertEquals("default", onlyNames.defaultTheme) // an empty name falls back
        assertEquals("night", onlyNames.defaultDarkTheme)
        assertTrue(onlyNames.themes.isEmpty())
    }

    @Test
    fun catalogParseSplitsModesFromTheBaseAndKeepsOnlyObjectThemes() {
        val c = catalog(twoThemes)
        assertEquals("paper", c.defaultTheme)
        assertEquals("midnight_glass", c.defaultDarkTheme)
        assertEquals(setOf("midnight_glass", "paper"), c.themes.keys) // "weird" is not a theme

        val glass = c.themes.getValue("midnight_glass")
        assertEquals("#ff5722", glass.base["primary-color"])
        assertFalse("modes is not a variable", "modes" in glass.base)
        assertEquals("#ffffff", glass.dark["primary-text-color"])
        assertEquals("#000000", glass.light["primary-text-color"])

        val paper = c.themes.getValue("paper")
        assertEquals("0.5", paper.base["opacity-num"]) // numbers become their text
        assertFalse("null values are dropped", "nullish" in paper.base)
        assertTrue(paper.dark.isEmpty())
        assertEquals("#f0f0f0", paper.light["card-background-color"])
    }

    @Test
    fun profileColorsUseTheThemeColorParserAndProduceRgbVariables() {
        val profile = ProfileTheme.parse(JSONObject("""{"primaryColor":"rgb(18, 52, 86)","accentColor":"white"}"""))
        val style = ThemeResolver.resolve(ThemeCatalog(profile = profile), false)
        assertEquals(argb(0xff123456), style.primaryColor)
        assertEquals("18,52,86", style.vars["rgb-primary-color"])
        assertEquals(argb(0xffffffff), style.accentColor)
        assertEquals("#212121", style.vars["text-accent-color"])
        assertNull(ProfileTheme.parse(JSONObject("""{"primaryColor":"unknown"}""")).primaryColor)
    }

    @Test
    fun profileAlphaStaysOnTheColorsButNotTheDerivedRgbOrHeaderTint() {
        // getUserColorRules keeps the CSS colors. hex2rgb and hexBlend use culori's opaque formatHex.
        val profile = ProfileTheme.parse(JSONObject("""{"primaryColor":"#1238","accentColor":"#abcdef04"}"""))
        val style = ThemeResolver.resolve(ThemeCatalog(profile = profile), true)
        assertEquals(argb(0x88112233), style.primaryColor)
        assertEquals(argb(0x04abcdef), style.accentColor)
        assertEquals("17,34,51", style.vars["rgb-primary-color"])
        assertEquals("171,205,239", style.vars["rgb-accent-color"])
        assertEquals("#111314", style.vars["app-header-background-color"])
        assertEquals(profile, ProfileTheme.parse(profile.json()))
    }

    @Test
    fun aYamlThemeNamedDefaultDoesNotReplaceStockColors() {
        val catalog = catalog("""{"themes":{"default":{"primary-color":"#112233","accent-color":"#335577"}}}""")
        val stock = ThemeResolver.resolve(catalog.copy(profile = ProfileTheme(primaryColor = "#345678")), false)
        assertEquals(argb(0xff345678), stock.primaryColor)
        assertEquals(ThemeResolver.resolve(ThemeCatalog(), false).accentColor, stock.accentColor)
    }

    @Test
    fun aThemeCanSupplyEitherColorOrItsOwnPrimaryPalette() {
        val c = catalog("""{"themes":{"Paper":{
            "modes":{"light":{"accent-color":"#abcabc"},"dark":{"ha-color-primary-50":"#defdef"}}
        }}}""").copy(profile = ProfileTheme(primaryColor = "#123456", accentColor = "#ffee55"))
        val light = ThemeResolver.resolve(c, dark = false, overrideTheme = "Paper")
        assertEquals(argb(0xff123456), light.primaryColor)
        assertEquals(argb(0xffabcabc), light.accentColor)
        assertEquals("#022443", light.vars["ha-color-text-link"])
        assertEquals("#123456", light.themeDeclared["primary-color"])
        val dark = ThemeResolver.resolve(c, dark = true, overrideTheme = "Paper")
        assertEquals("#defdef", dark.vars["ha-color-primary-50"])
        assertFalse("the palette owns primary", "primary-color" in dark.themeDeclared)
        assertEquals(argb(0xffffee55), dark.accentColor)
        assertFalse("only stock dark tints the header", "app-header-background-color" in dark.themeDeclared)
    }

    @Test
    fun hostThemeMessageReportsWhetherAccentWasChosen() {
        fun accentChosen(catalog: ThemeCatalog, dark: Boolean = true): Boolean =
            catalog.hostThemeMessage(ThemeResolver.resolve(catalog, dark)).getBoolean("accentChosen")

        // Untouched default theme, or profile with primaryColor only: accent was not chosen.
        assertFalse(accentChosen(ThemeCatalog()))
        assertFalse(accentChosen(ThemeCatalog(profile = ProfileTheme(primaryColor = "#2e9e5b"))))

        // Profile with explicit accent (violet, stock orange, or equal to primary): chosen.
        assertTrue(accentChosen(ThemeCatalog(profile = ProfileTheme(primaryColor = "#2e9e5b", accentColor = "#7c3aed"))))
        assertTrue(accentChosen(ThemeCatalog(profile = ProfileTheme(primaryColor = "#009ac7", accentColor = "#ff9800"))))
        assertTrue(accentChosen(ThemeCatalog(profile = ProfileTheme(primaryColor = "#2e9e5b", accentColor = "#2e9e5b"))))

        // Recovery and safe mode warning themes choose both colors.
        assertTrue(accentChosen(ThemeCatalog(profile = ProfileTheme.warning(JSONObject().put("recovery_mode", true)))))
        assertTrue(accentChosen(ThemeCatalog(profile = ProfileTheme.warning(JSONObject().put("safe_mode", true)))))

        // Custom YAML theme: true when it defines accent-color in base or active mode, false when only primary-color.
        val partial = catalog("""{"default_theme":"Partial","themes":{"Partial":{"primary-color":"#2e9e5b"}}}""")
        assertFalse(accentChosen(partial))
        assertTrue(accentChosen(partial.copy(profile = ProfileTheme(accentColor = "#7c3aed"))))
        val modeOnly = catalog("""{"default_theme":"M","themes":{"M":{"modes":{"light":{"accent-color":"#7c3aed"},"dark":{"primary-color":"#2e9e5b"}}}}}""")
        assertFalse(accentChosen(modeOnly, dark = true))
        assertTrue(accentChosen(modeOnly, dark = false))
    }

    // ---- Defaults and modes ----

    @Test
    fun darkDefaultsMatchHomeAssistantsDarkTheme() {
        val t = ThemeResolver.resolve(ThemeCatalog(), dark = true)
        assertEquals("default", t.name)
        assertTrue(t.dark)
        assertEquals(argb(0xFF009AC7), t.primaryColor)
        assertEquals(argb(0xFFFF9800), t.accentColor)
        assertEquals(argb(0xFF111111), t.backgroundColor)
        assertEquals(argb(0xFF282828), t.secondaryBackgroundColor)  // HA's darkColorStyles, not neutral-10
        assertEquals(argb(0xFF1C1C1C), t.cardBackgroundColor) // ha-card-background -> var(--card-background-color)
        assertEquals(argb(0xFFE1E1E1), t.primaryTextColor)
        assertEquals(argb(0xFF9B9B9B), t.secondaryTextColor)
        assertEquals(argb(0xFF6F6F6F), t.disabledTextColor)
        assertEquals("#464646", t.vars["disabled-color"])
        assertEquals(argb(0x1FE1E1E1), t.dividerColor) // rgba(225, 225, 225, 0.12)
        // ha-card.ts: var(--ha-card-border-color, var(--divider-color)), and HA's page declares no ha-card-border-color.
        assertEquals(argb(0x1FE1E1E1), t.cardBorderColor)
        assertFalse("ha-card-border-color" in t.vars)
        assertEquals(argb(0xFF44739E), t.stateIconColor)
        assertEquals(argb(0xFF9E9E9E), t.stateInactiveColor)
        assertEquals(1f, t.cardBorderWidthDp, 0.001f)
        assertEquals(12f, t.cardBorderRadiusDp, 0.001f)
        assertEquals(ThemeBackground.Solid(argb(0xFF111111)), t.background)
        assertEquals(CardModStyle(), t.cardMod)
    }

    @Test
    fun lightDefaultsMatchHomeAssistantsLightTheme() {
        val t = ThemeResolver.resolve(ThemeCatalog(), dark = false)
        assertFalse(t.dark)
        assertEquals(argb(0xFFFAFAFA), t.backgroundColor)
        assertEquals(argb(0xFFE5E5E5), t.secondaryBackgroundColor)
        assertEquals(argb(0xFFFFFFFF), t.cardBackgroundColor)
        // HA's own declarations (var(--ha-color-text-primary) and -secondary), as its light page computes them.
        assertEquals(argb(0xFF141414), t.primaryTextColor)
        assertEquals(argb(0xFF5E5E5E), t.secondaryTextColor)
        assertEquals(argb(0xFFBDBDBD), t.disabledTextColor)
        assertEquals("#bdbdbd", t.vars["disabled-color"])
        assertEquals(argb(0x1F000000), t.dividerColor)
        assertEquals(argb(0x1F000000), t.cardBorderColor) // the divider color, as ha-card.ts falls back to it
        assertFalse("ha-card-border-color" in t.vars)
        assertEquals(ThemeBackground.Solid(argb(0xFFFAFAFA)), t.background)
    }

    @Test
    fun cardBorderFollowsTheDividerColorUnlessTheThemeSetsOne() {
        fun theme(vars: Map<String, String>) = ThemeCatalog(
            defaultTheme = "t",
            themes = mapOf("t" to ThemeCatalog.ThemeDefinition(vars)),
        )
        // A theme's own divider color moves the border with it, as ha-card.ts's fallback does.
        assertEquals(argb(0x33FF0000), ThemeResolver.resolve(theme(mapOf("divider-color" to "rgba(255, 0, 0, 0.2)")), dark = true).cardBorderColor)
        // An explicit ha-card-border-color wins over the divider color, in both modes.
        val set = theme(mapOf("ha-card-border-color" to "#123456", "divider-color" to "#ff0000"))
        assertEquals(argb(0xFF123456), ThemeResolver.resolve(set, dark = true).cardBorderColor)
        assertEquals(argb(0xFF123456), ThemeResolver.resolve(set, dark = false).cardBorderColor)
    }

    @Test
    fun darkModePicksTheDefaultDarkThemeAndItsDarkMode() {
        val t = ThemeResolver.resolve(catalog(twoThemes), dark = true)
        assertEquals("midnight_glass", t.name)
        assertEquals(argb(0xFFFF5722), t.primaryColor)
        assertEquals(argb(0xFF001122), t.backgroundColor)
        assertEquals(argb(0xFFFFFFFF), t.primaryTextColor) // modes.dark
        assertEquals(20f, t.cardBorderRadiusDp, 0.001f)
        assertEquals(0f, t.cardBorderWidthDp, 0.001f)
        assertEquals("#ff5722", t.vars["primary-color"])
    }

    @Test
    fun lightModeUsesTheDefaultThemeAndItsLightMode() {
        val t = ThemeResolver.resolve(catalog(twoThemes), dark = false)
        assertEquals("paper", t.name)
        assertEquals(argb(0xFF0A141E), t.primaryColor) // rgb(10, 20, 30)
        assertEquals(argb(0xFFF0F0F0), t.cardBackgroundColor) // modes.light, through ha-card-background
        assertEquals(argb(0xFF141414), t.primaryTextColor) // not overridden: HA's light page's own
        assertEquals("0.5", t.vars["opacity-num"])
    }

    @Test
    fun overrideThemePicksThatThemeInEitherMode() {
        val light = ThemeResolver.resolve(catalog(twoThemes), dark = false, overrideTheme = "midnight_glass")
        assertEquals("midnight_glass", light.name)
        assertEquals(argb(0xFF000000), light.primaryTextColor) // modes.light
        assertEquals(argb(0xFF001122), light.backgroundColor)

        val dark = ThemeResolver.resolve(catalog(twoThemes), dark = true, overrideTheme = "paper")
        assertEquals("paper", dark.name)
        assertEquals(argb(0xFF0A141E), dark.primaryColor)
        assertEquals(argb(0xFF1C1C1C), dark.cardBackgroundColor) // paper has no dark mode: dark default stays
    }

    @Test
    fun blankAndBackendSelectedOverridesAreIgnored() {
        for (o in listOf("", "   ", "Backend-selected")) {
            assertEquals("override '$o'", "midnight_glass", ThemeResolver.resolve(catalog(twoThemes), dark = true, overrideTheme = o).name)
        }
        assertEquals("paper", ThemeResolver.resolve(catalog(twoThemes), dark = false, overrideTheme = "Backend-selected").name)
    }

    @Test
    fun unknownThemeNameKeepsTheModeDefaults() {
        val t = ThemeResolver.resolve(catalog(twoThemes), dark = true, overrideTheme = "does_not_exist")
        assertEquals("does_not_exist", t.name)
        assertEquals(argb(0xFF009AC7), t.primaryColor)
        assertEquals(argb(0xFF111111), t.backgroundColor)
    }

    // ---- var() chains ----

    @Test
    fun varChainsResolveThroughFallbacks() {
        val map = mapOf("a" to "var(--b)", "b" to "var(--c, red)", "c" to "#00ff00")
        assertEquals("#00ff00", ThemeResolver.resolveValue("var(--a)", map, 0))
        assertEquals("1px solid #00ff00", ThemeResolver.resolveValue("1px solid var(--c)", map, 0))
        assertEquals("#123456", ThemeResolver.resolveValue("var(--missing, #123456)", map, 0))
        assertEquals("", ThemeResolver.resolveValue("var(--missing)", map, 0))
        assertEquals("plain", ThemeResolver.resolveValue("  plain ", map, 0))
        assertEquals("#00ff00 #00ff00", ThemeResolver.resolveValue("var(--c) var(--a)", map, 0))
    }

    @Test
    fun rgbTriplesFeedRgbaFunctions() {
        val map = mapOf("rgb-primary-color" to "3, 169, 244")
        val css = ThemeResolver.resolveValue("rgba(var(--rgb-primary-color), 0.2)", map, 0)
        assertEquals("rgba(3, 169, 244, 0.2)", css)
        assertEquals(argb(0x3303A9F4), ThemeResolver.parseColor(css))
    }

    @Test(timeout = 5_000)
    fun varCyclesStopInsteadOfLooping() {
        val cycle = mapOf("a" to "var(--b)", "b" to "var(--a)")
        assertTrue("var(" in ThemeResolver.resolveValue("var(--a)", cycle, 0))
        assertTrue("var(" in ThemeResolver.resolveValue("var(--a)", mapOf("a" to "var(--a)"), 0))
    }

    @Test
    fun varResolutionIsCappedAtEightHops() {
        val shortChain = (0 until 4).associate { "v$it" to "var(--v${it + 1})" } + ("v4" to "#abcdef")
        assertEquals("#abcdef", ThemeResolver.resolveValue("var(--v0)", shortChain, 0))
        val longChain = (0 until 20).associate { "v$it" to "var(--v${it + 1})" } + ("v20" to "#abcdef")
        assertTrue("var(" in ThemeResolver.resolveValue("var(--v0)", longChain, 0))
    }

    @Test
    fun resolveSubstitutesVarsAcrossTheWholeTheme() {
        val t = resolveWith(
            """{"card-background-color": "rgba(var(--rgb-primary-color), 0.2)", "primary-color": "var(--brand, #00ff00)", "brand": "var(--brand-base)", "brand-base": "#112233"}""",
        )
        assertEquals(argb(0x33009AC7), t.cardBackgroundColor)
        assertEquals(argb(0xFF112233), t.primaryColor)
        assertEquals("#112233", t.vars["brand"])
        assertEquals("rgba(0, 154, 199, 0.2)", t.vars["card-background-color"])
    }

    @Test(timeout = 5_000)
    fun resolveSurvivesCyclesInATheme() {
        val t = resolveWith("""{"primary-color": "var(--accent-color)", "accent-color": "var(--primary-color)"}""")
        // Unresolvable, so the color falls back to HA 2026's default blue (#009ac7) and orange.
        assertEquals(argb(0xFF009AC7), t.primaryColor)
        assertEquals(argb(0xFFFF9800), t.accentColor)
    }

    // ---- Colors ----

    @Test
    fun parseColorReadsHexForms() {
        assertEquals(argb(0xFFFFFFFF), ThemeResolver.parseColor("#fff"))
        assertEquals(argb(0xFFFF0000), ThemeResolver.parseColor("#f00"))
        assertEquals(argb(0xFF00FF88), ThemeResolver.parseColor("#0f8"))
        assertEquals(argb(0xFFFF8800), ThemeResolver.parseColor("#ff8800"))
        assertEquals(argb(0xFFFF8800), ThemeResolver.parseColor("#FF8800"))
        assertEquals(argb(0xFFFF8800), ThemeResolver.parseColor("  #ff8800  "))
        // CSS #rrggbbaa becomes Android 0xaarrggbb.
        assertEquals(argb(0x80FF8800), ThemeResolver.parseColor("#ff880080"))
        assertEquals(argb(0x44112233), ThemeResolver.parseColor("#11223344"))
        assertEquals(argb(0x88FF8800), ThemeResolver.parseColor("#f808")) // #rgba
    }

    @Test
    fun parseColorReadsPercentageRgbChannelsAndRejectsMixedCommaUnits() {
        assertEquals(argb(0xFF0000FF), ThemeResolver.parseColor("rgb(0%, 0%, 100%)"))
        assertEquals(argb(0x808040FF), ThemeResolver.parseColor("rgba(50%, 25%, 120%, 50%)"))
        assertNull(ThemeResolver.parseColor("rgb(0%, 0, 100%)"))
    }

    @Test
    fun parseColorReadsRgbAndRgba() {
        assertEquals(argb(0xFFFF8000), ThemeResolver.parseColor("rgb(255, 128, 0)"))
        assertEquals(argb(0x80000000), ThemeResolver.parseColor("rgba(0, 0, 0, 0.5)"))
        assertEquals(argb(0x80FF0000), ThemeResolver.parseColor("rgba(255,0,0,50%)"))
        assertEquals(argb(0x80FF0000), ThemeResolver.parseColor("RGBA(255, 0, 0, .5)"))
        assertEquals(argb(0xFFFF0000), ThemeResolver.parseColor("rgb(300, 0, 0)")) // clamped
        assertEquals(argb(0x00FF0000), ThemeResolver.parseColor("rgba(255, 0, 0, 0)"))
        assertEquals(argb(0xFFFF0000), ThemeResolver.parseColor("rgba(255, 0, 0, 7)")) // alpha clamped
    }

    @Test
    fun parseColorReadsHslAndHsla() {
        assertEquals(argb(0xFFFF0000), ThemeResolver.parseColor("hsl(0, 100%, 50%)"))
        assertEquals(argb(0xFF00FF00), ThemeResolver.parseColor("hsl(120, 100%, 50%)"))
        assertEquals(argb(0xFF0000FF), ThemeResolver.parseColor("hsl(240, 100%, 50%)"))
        assertEquals(argb(0x80FFFFFF), ThemeResolver.parseColor("hsla(0, 0%, 100%, 0.5)"))
        assertEquals(argb(0xFF336699), ThemeResolver.parseColor("hsl(210deg, 50%, 40%)"))
        assertEquals(argb(0xFFFF0000), ThemeResolver.parseColor("hsl(360, 100%, 50%)")) // hue wraps
        // CodeRabbit's #3417 review: a hue too big for a double is no color, where NaN reached roundToInt and threw.
        assertEquals(null, ThemeResolver.parseColor("hsl(1${"0".repeat(400)}, 100%, 50%)"))
    }

    @Test
    fun cardModUsesCssNamedColors() {
        val style = ThemeResolver.parseCardMod(
            "ha-card { background: var(--ink); color: red; border: 2px solid RebeccaPurple }",
            mapOf("ink" to "papayawhip"),
        )
        assertEquals(argb(0xFFFFEFD5), style.backgroundColor)
        assertEquals(argb(0xFFFF0000), style.textColor)
        assertEquals(argb(0xFF663399), style.borderColor)
        assertNull(ThemeResolver.parseCardMod("ha-card { background: amber }").backgroundColor)
    }

    @Test
    fun aBorderColorCanPrecedeItsStyleOrWidthOnTheCardAndInTheTheme() {
        for ((value, expected) in listOf(
            "rebeccapurple solid 2px" to argb(0xFF663399),
            "2px teal solid" to argb(0xFF008080),
            "rgb(102, 51, 153) 2px solid" to argb(0xFF663399),
        )) {
            val css = "ha-card { border: $value; }"
            val card = ThemeResolver.parseCardMod(css)
            val theme = ThemeResolver.parseCardMod(mapOf("card-mod-card" to css))
            for (style in listOf(card, theme)) {
                assertEquals(value, expected, style.borderColor)
                assertEquals(value, 2f, style.borderWidthDp)
            }
        }
    }

    @Test
    fun aCardModGradientUsesTheSameCssNamesAsASolidFill() {
        val style = ThemeResolver.parseCardMod("ha-card { background: linear-gradient(red, rebeccapurple) }")
        assertArrayEquals(intArrayOf(argb(0xFFFF0000), argb(0xFF663399)), style.backgroundGradient?.colors)
    }

    @Test
    fun aThemeCardModUsesTheSameCssNamesAsAPerCardStyle() {
        val theme = ThemeResolver.parseCardMod(
            mapOf("card-mod-card" to "ha-card { background-color: grey; border: 1px solid PaleTurquoise; }"),
        )
        assertEquals(argb(0xFF808080), theme.backgroundColor)
        assertEquals(argb(0xFFAFEEEE), theme.borderColor)
    }

    @Test
    fun markdownResolvesCssColorNamesEvenWhenTheyAlsoNameAnHaPaletteColor() {
        assertEquals(argb(0xFF008000), MarkdownInline.parseCssColor("green"))
        assertEquals(argb(0xFF663399), MarkdownInline.parseCssColor("RebeccaPurple !important"))
        assertEquals(0, MarkdownInline.parseCssColor("transparent"))
        assertNull(MarkdownInline.parseCssColor("amber"))
    }

    @Test
    fun parseColorReadsTheBrowsersNames() {
        assertEquals(argb(0xFFFF0000), ThemeResolver.parseColor("red"))
        assertEquals(argb(0xFFFFFFFF), ThemeResolver.parseColor("WHITE"))
        assertEquals(argb(0xFF000000), ThemeResolver.parseColor("black"))
        assertEquals(0, ThemeResolver.parseColor("transparent"))
        assertEquals(ThemeResolver.parseColor("gray"), ThemeResolver.parseColor("grey"))
        assertEquals(argb(0xFF0000FF), ThemeResolver.parseColor(" Blue "))
        assertEquals(argb(0xFFDC143C), ThemeResolver.parseColor("crimson"))
        assertNull("a name of Home Assistant's palette only", ThemeResolver.parseColor("amber"))
    }

    @Test
    fun parseColorRejectsWhatItCannotRead() {
        for (bad in listOf(null, "", "   ", "notacolor", "#12", "#12345", "#gggggg", "#1234567", "rgb(a, b, c)", "var(--x)", "linear-gradient(red, blue)")) {
            assertNull("'$bad' is not a color", ThemeResolver.parseColor(bad))
        }
    }

    @Test
    fun parseDimensionConvertsRemAndEm() {
        assertEquals(12f, ThemeResolver.parseDimensionDp("12px", 0f), 0.001f)
        assertEquals(8f, ThemeResolver.parseDimensionDp("0.5rem", 0f), 0.001f)
        assertEquals(24f, ThemeResolver.parseDimensionDp("1.5em", 0f), 0.001f)
        assertEquals(3f, ThemeResolver.parseDimensionDp("3", 0f), 0.001f)
        assertEquals(7f, ThemeResolver.parseDimensionDp(null, 7f), 0.001f)
        assertEquals(7f, ThemeResolver.parseDimensionDp("", 7f), 0.001f)
        assertEquals(7f, ThemeResolver.parseDimensionDp("auto", 7f), 0.001f)
    }

    // ---- Backgrounds ----

    @Test
    fun backgroundWithNothingIsTheFallbackColor() {
        assertEquals(ThemeBackground.Solid(0x11), ThemeResolver.parseBackground(null, 0x11))
        assertEquals(ThemeBackground.Solid(0x11), ThemeResolver.parseBackground("  ", 0x11))
        assertEquals(ThemeBackground.Solid(0x11), ThemeResolver.parseBackground("not css", 0x11))
    }

    @Test
    fun backgroundColorIsSolid() {
        assertEquals(ThemeBackground.Solid(argb(0xFF112233)), ThemeResolver.parseBackground("#112233", 0))
        assertEquals(ThemeBackground.Solid(argb(0xFFFF0000)), ThemeResolver.parseBackground("red", 0))
    }

    @Test
    fun backgroundUrlIsAnImageWithTheFallbackColor() {
        val cover = ThemeResolver.parseBackground("url('/local/bg.jpg') center / cover", 0x22) as ThemeBackground.ImageUrl
        assertEquals("/local/bg.jpg", cover.url)
        assertEquals(0x22, cover.fallbackColor)
        assertEquals(ViewImageBackground.Size.Cover, cover.style.size)
        assertEquals(ViewImageBackground.Align.Fraction(0.5f), cover.style.alignX)
        assertEquals(ViewImageBackground.Align.Fraction(0.5f), cover.style.alignY)
        assertTrue(cover.style.repeatX && cover.style.repeatY)

        val plain = ThemeResolver.parseBackground("""url("/local/bg.png")""", 0x22) as ThemeBackground.ImageUrl
        assertEquals("/local/bg.png", plain.url)
        assertEquals(0x22, plain.fallbackColor)
        assertEquals(ViewImageBackground.Size.Auto, plain.style.size)
        assertEquals(ViewImageBackground.Align.Fraction(0f), plain.style.alignX)
        assertEquals(ViewImageBackground.Align.Fraction(0f), plain.style.alignY)

        val unquoted = ThemeResolver.parseBackground("url(/local/bg.webp)", 0x22) as ThemeBackground.ImageUrl
        assertEquals("/local/bg.webp", unquoted.url)
        assertEquals(0x22, unquoted.fallbackColor)

        val upper = ThemeResolver.parseBackground("URL( 'http://192.0.2.10:8123/local/bg.jpg' )", 0x22) as ThemeBackground.ImageUrl
        assertEquals("http://192.0.2.10:8123/local/bg.jpg", upper.url)
        assertEquals(0x22, upper.fallbackColor)
    }

    @Test
    fun backgroundLinearGradientKeepsAngleAndColorStops() {
        val g = ThemeResolver.parseBackground("linear-gradient(135deg, #ff0000 0%, rgba(0, 0, 255, 0.5) 100%)", 0) as ThemeBackground.LinearGradient
        assertEquals(135f, g.angleDeg, 0.001f)
        assertArrayEquals(intArrayOf(argb(0xFFFF0000), argb(0x800000FF)), g.colors)

        val noAngle = ThemeResolver.parseBackground("linear-gradient(#000000, #ffffff)", 0) as ThemeBackground.LinearGradient
        assertEquals(180f, noAngle.angleDeg, 0.001f) // CSS default: to bottom
        assertArrayEquals(intArrayOf(argb(0xFF000000), argb(0xFFFFFFFF)), noAngle.colors)

        val threeStops = ThemeResolver.parseBackground("linear-gradient(90deg, #111111, hsl(0, 100%, 50%), blue)", 0) as ThemeBackground.LinearGradient
        assertEquals(3, threeStops.colors.size)
        assertEquals(argb(0xFFFF0000), threeStops.colors[1])

        // A direction keyword is not a color stop and is skipped.
        val keyword = ThemeResolver.parseBackground("linear-gradient(to bottom, #000000, #ffffff)", 0) as ThemeBackground.LinearGradient
        assertEquals(2, keyword.colors.size)
    }

    @Test
    fun theLaterOfBackgroundAndBackgroundImageWins() {
        // A later shorthand resets the image (and sets the color)...
        val reset = ThemeResolver.parseCardMod("ha-card { background-image: linear-gradient(#000, #fff); background: #123456; }")
        assertNull(reset.backgroundLayers)
        assertEquals(argb(0xFF123456), reset.backgroundColor)
        // ...a later longhand keeps its gradient, on the shorthand's color.
        val keep = ThemeResolver.parseCardMod("ha-card { background: #123456; background-image: linear-gradient(#000, #fff); }")
        assertEquals(1, keep.backgroundLayers?.layers?.size)
        assertEquals(argb(0xFF123456), keep.backgroundColor)
        // `!important` beats order.
        val important = ThemeResolver.parseCardMod("ha-card { background-image: linear-gradient(#000, #fff) !important; background: #123456; }")
        assertEquals(1, important.backgroundLayers?.layers?.size)
        // A lone background-image lies on the card's own fill: no color of its own here (the theme's shows).
        val lone = ThemeResolver.parseCardMod("ha-card { background-color: #224466; background-image: linear-gradient(transparent, #fff); }")
        assertEquals(argb(0xFF224466), lone.backgroundColor)
    }

    @Test
    fun aGradientLayerKeepsTheColorAfterIt() {
        val bg = CssBackground.parse("linear-gradient(transparent, #fff) #123456")!!
        assertEquals(1, bg.layers.size)
        assertEquals(argb(0xFF123456), bg.color)
    }

    @Test
    fun theBorderShorthandAndItsLonghandsCompeteInCascadeOrder() {
        val later = ThemeResolver.parseCardMod("ha-card { border-width: 8px; border: 0px solid #123456; }")
        assertEquals(0f, later.borderWidthDp!!, 0f)
        val longhand = ThemeResolver.parseCardMod("ha-card { border: 0px solid #123456; border-width: 8px; }")
        assertEquals(8f, longhand.borderWidthDp!!, 0f)
        assertEquals(argb(0xFF123456), longhand.borderColor)
        val important = ThemeResolver.parseCardMod("ha-card { border-color: #ff0000 !important; border: 2px solid #00ff00; }")
        assertEquals(argb(0xFFFF0000), important.borderColor)
        assertEquals(2f, important.borderWidthDp!!, 0f)
    }

    @Test
    fun aThemesCardModBorderCascadesTheSameWay() {
        val later = ThemeResolver.parseCardMod(mapOf("card-mod-card" to "ha-card { border-width: 8px; border: 0px solid #123456; }"))
        assertEquals(0f, later.borderWidthDp!!, 0f)
        val longhand = ThemeResolver.parseCardMod(mapOf("card-mod-card" to "ha-card { border: 0px solid #123456; border-width: 8px; }"))
        assertEquals(8f, longhand.borderWidthDp!!, 0f)
        val important = ThemeResolver.parseCardMod(mapOf("card-mod-card" to "ha-card { border-width: 4px !important; border: 1px solid #00ff00; }"))
        assertEquals(4f, important.borderWidthDp!!, 0f)
    }

    @Test
    fun anInvalidBorderDeclarationIsDroppedBeforeTheCascade() {
        val css = "ha-card { border-width: 8px; border: nonsense; }"
        assertEquals(8f, ThemeResolver.parseCardMod(mapOf("card-mod-card" to css)).borderWidthDp!!, 0f)
        assertEquals(8f, ThemeResolver.parseCardMod(css).borderWidthDp!!, 0f)
        // A color name Vitro doesn't know, beside a width and a style, is still a valid shorthand: it wins.
        val unknownColor = "ha-card { border-width: 8px; border: 2px solid rebeccapurple; }"
        assertEquals(2f, ThemeResolver.parseCardMod(mapOf("card-mod-card" to unknownColor)).borderWidthDp!!, 0f)
        assertEquals(2f, ThemeResolver.parseCardMod(unknownColor).borderWidthDp!!, 0f)
        // An invalid width longhand doesn't beat the shorthand before it.
        assertEquals(3f, ThemeResolver.parseCardMod("ha-card { border: 3px solid #123456; border-width: wide; }").borderWidthDp!!, 0f)
        // A zero may drop its unit, decimals too; any other length may not.
        val zero = "ha-card { border-width: 0.0; }"
        assertEquals(0f, ThemeResolver.parseCardMod(mapOf("card-mod-card" to zero)).borderWidthDp!!, 0f)
        assertEquals(0f, ThemeResolver.parseCardMod(zero).borderWidthDp!!, 0f)
        assertEquals(3f, ThemeResolver.parseCardMod("ha-card { border: 3px solid #123456; border-width: 2; }").borderWidthDp!!, 0f)
        // A later shorthand with a unitless decimal zero beats an earlier width.
        val shorthandZero = "ha-card { border-width: 3px; border: 0.0 solid #123456; }"
        assertEquals(0f, ThemeResolver.parseCardMod(mapOf("card-mod-card" to shorthandZero)).borderWidthDp!!, 0f)
        assertEquals(0f, ThemeResolver.parseCardMod(shorthandZero).borderWidthDp!!, 0f)
    }

    @Test
    fun aCardVariableThatNeedsAMissingOneTakesTheFallback() {
        // `--fill` needs `--missing`, defined nowhere: it's invalid, so `var(--fill, …)` takes its fallback.
        val s = ThemeResolver.parseCardMod("ha-card { --fill: var(--missing); background-color: var(--fill, #123456); }")
        assertEquals(argb(0xFF123456), s.backgroundColor)
        // One that the theme defines is fine.
        val ok = ThemeResolver.parseCardMod("ha-card { --fill: var(--accent); background-color: var(--fill, #123456); }", mapOf("accent" to "#00ff00"))
        assertEquals(argb(0xFF00FF00), ok.backgroundColor)
    }

    @Test
    fun aGradientThatIsInvalidOrUnsupportedIsRejected() {
        // Invalid CSS, which the browser drops too: an invalid stop position, three positions.
        assertNull(CssBackground.parse("linear-gradient(#fff bogus, #000)"))
        assertNull(CssBackground.parse("linear-gradient(#fff 0% 10% 20%, #000)"))
        // Valid CSS that Vitro doesn't place yet (the four-value edge-offset position): rejected rather than drawn in
        // the wrong place, so an earlier valid background stays.
        assertNull(CssBackground.parse("radial-gradient(circle at right 20px bottom 30px, #fff, #000)"))
        // Their valid forms still parse: one or two positions, a one- or two-token place.
        assertNotNull(CssBackground.parse("linear-gradient(#fff 0% 10%, #000)"))
        assertNotNull(CssBackground.parse("radial-gradient(circle at right bottom, #fff, #000)"))
        assertNotNull(CssBackground.parse("radial-gradient(circle at 20px 30%, #fff, #000)"))
    }

    @Test
    fun aCornerDirectionDependsOnTheBox() {
        val bg = CssBackground.parse("linear-gradient(to top right, #000, #fff)")!!
        val g = bg.geometry(bg.layers[0], 200f, 100f, 1f)!!
        // The top-left and bottom-right corners sit at the midpoint: equal distance along the ray from its center.
        fun along(x: Float, y: Float) = (x - g.x0) * (g.x1 - g.x0) + (y - g.y0) * (g.y1 - g.y0)
        assertEquals(along(0f, 0f), along(200f, 100f), 0.5f)
        // An explicit angle stays fixed.
        val fixed = CssBackground.parse("linear-gradient(45deg, #000, #fff)")!!
        assertEquals(45f, (fixed.layers[0] as CssBackground.Linear).angleDeg)
        assertNull((fixed.layers[0] as CssBackground.Linear).corner)
    }

    @Test
    fun aTransitionHintMovesTheMidpoint() {
        val bg = CssBackground.parse("linear-gradient(#000000 0%, 20%, #ffffff 100%)")!!
        val stops = bg.layers[0].stops
        assertEquals(3, stops.size)
        assertEquals(0.2f, stops[1].pos!!, 0.0001f)
        assertEquals(argb(0xFF7F7F7F), stops[1].color)
        // A hint with no stop after it is invalid: no gradient.
        assertNull(CssBackground.parse("linear-gradient(#000, #fff, 20%)"))
    }

    @Test
    fun aSingleLinearBackdropKeepsItsParsedAngleAndPixelStops() {
        val g = ThemeResolver.parseBackground("linear-gradient(.25turn, #000 10px, #fff 90px)", 0) as ThemeBackground.LinearGradient
        assertEquals(90f, g.angleDeg, 0.001f)
        assertEquals(10f, g.stops!![0].px!!, 0.001f)
    }

    @Test
    fun aCyclicThemeVariableTakesItsFallback() {
        val t = resolveWith("""{"a": "var(--a)", "primary-color": "var(--a, #123456)"}""")
        assertEquals(argb(0xFF123456), t.primaryColor)
        // An island gets it as HA's page does, as written: its browser finds the cycle and takes the fallback itself
        // (never `--a: ;`, a valid empty value that would hide it).
        assertTrue(t.toCssRootBlock(), "  --a: var(--a);\n" in t.toCssRootBlock())
        // A name that needs the invalid one without a fallback is invalid too; one with a fallback stays.
        val chained = resolveWith("""{"a": "var(--a)", "b": "var(--a)", "c": "var(--a, #222222)", "primary-color": "var(--b, #123456)"}""")
        assertEquals(argb(0xFF123456), chained.primaryColor)
        assertFalse("invalid natively", "b" in chained.vars)
        assertEquals("#222222", chained.vars["c"])
        // A stylesheet with one missing reference keeps its other declarations.
        val sheet = resolveWith("""{"card-mod-theme": "t", "card-mod-card": "ha-card { color: var(--missing); background: #123456; border-radius: 24px; }"}""")
        assertEquals(argb(0xFF123456), sheet.cardBackgroundColor)
        assertEquals(24f, sheet.cardBorderRadiusDp, 0.01f)
    }

    @Test
    fun varExpansionIsBoundedWhileItGrows() {
        // 4 KiB referenced 4,096 times would build 16 MiB before the old check; now it stops at the budget.
        val big = "x".repeat(4096)
        val refs = (1..4096).joinToString(" ") { "var(--big)" }
        assertEquals("", ThemeResolver.resolveValue(refs, mapOf("big" to big), 0))
        // A long value that doesn't grow stays whole.
        val long = "a".repeat(100_000) + " var(--c)"
        assertEquals("a".repeat(100_000) + " red", ThemeResolver.resolveValue(long, mapOf("c" to "red"), 0))
        // A big substitution that a later, shrinking part of the same value pays back is fine.
        val shrinks = "var(--big) var(--drop, ${"y".repeat(30_000)})"
        assertEquals("x".repeat(20_000), ThemeResolver.resolveValue(shrinks, mapOf("big" to "x".repeat(20_000), "drop" to ""), 0))
    }

    @Test
    fun backgroundGradientWithOneStopIsNotAGradient() {
        assertEquals(ThemeBackground.Solid(0x33), ThemeResolver.parseBackground("linear-gradient(90deg, #ff0000)", 0x33))
    }

    @Test
    fun viewBackgroundBeatsTheThemesLovelaceBackground() {
        val vars = """{"lovelace-background": "linear-gradient(180deg, #000000, #ffffff)", "primary-background-color": "#0a0a14"}"""
        val themed = resolveWith(vars)
        assertTrue(themed.background is ThemeBackground.LinearGradient)
        assertEquals(argb(0xFF0A0A14), themed.backgroundColor)

        val view = resolveWith(vars, viewBackground = "url(/local/x.png)")
        val img = view.background as ThemeBackground.ImageUrl
        assertEquals("/local/x.png", img.url)
        assertEquals(argb(0xFF0A0A14), img.fallbackColor)

        // A blank view background does not hide the theme's.
        assertTrue(resolveWith(vars, viewBackground = "  ").background is ThemeBackground.LinearGradient)
        // Neither: a solid in the theme's primary background.
        assertEquals(ThemeBackground.Solid(argb(0xFF0A0A14)), resolveWith("""{"primary-background-color": "#0a0a14"}""").background)
    }

    // ---- card-mod ----

    @Test
    fun cardModContainerPropertiesAreExtracted() {
        val css = "ha-card { background: rgba(10, 20, 30, 0.8); border-radius: 24px; opacity: 0.9; backdrop-filter: blur(12px); border: 2px solid #ff0000; }"
        val m = ThemeResolver.parseCardMod(mapOf("card-mod-card" to css))
        assertEquals(argb(0xCC0A141E), m.backgroundColor)
        assertEquals(24f, m.borderRadiusDp!!, 0.001f)
        assertEquals(0.9f, m.opacity!!, 0.0001f)
        assertEquals(12f, m.blurRadiusDp!!, 0.001f)
        assertEquals(2f, m.borderWidthDp!!, 0.001f)
        assertEquals(argb(0xFFFF0000), m.borderColor)
        assertFalse(m.hasComplexSelectors)
    }

    /** #4385: the first `background` anywhere in the sheet took visionOS its tint, the first `border` Frosted Glass its line. */
    @Test
    fun aThemesSheetGoesByTheElementARuleIsFor() {
        fun of(css: String) = ThemeResolver.parseCardMod(mapOf("card-mod-card" to css))
        for (some in listOf(
            "ha-card::before", "ha-card:after", "ha-card:hover", "ha-card .content", "ha-card > h1", "ha-card.text-only", "ha-card[style*='x: y']", "ha-card:has(.title)",
            ":host(hui-heading-card) ha-card", ":host(.type-tile) ha-card", ":host(:not(.a):hover) ha-card", ":host([hidden]) ha-card", "ha-card:not(.a).b", ".navbar ha-card",
            "ha-card-header", ":host-context(.x) ha-card", ":where(ha-card:hover)", "h1",
        )) {
            assertEquals(some, CardModStyle(), of("$some { background: red; border: 5px solid red; opacity: 0.1; border-radius: 3px; }"))
            assertEquals("$some, beside the card", argb(0xFF0000FF), of("$some { background: red !important; } ha-card { background: blue; }").backgroundColor)
        }
        for (any in listOf("ha-card", ":host", ":host ha-card", ":host > ha-card", "HA-CARD", "h1, ha-card", ":where(ha-card)", ":is(h1, ha-card)", "ha-card:not(.a)", ":host(:not(.type-a):not(b-card)) ha-card")) {
            assertEquals(any, argb(0xFFFF0000), of("$any { background: red; }").backgroundColor)
        }
        val visionOs = of("ha-card { backdrop-filter: unset !important; } ha-card::before { content: ''; background: transparent; } :host(hui-heading-card) ha-card { background: none !important; }")
        assertNull("the theme's own color stays", visionOs.backgroundColor)
        val frosted = of("ha-card { background: transparent; } :host(hui-heading-card) ha-card, ha-card.text-only { border: none !important; }")
        assertEquals(0, frosted.backgroundColor)
        assertNull(frosted.borderWidthDp)
        // A rule nested in the card's is for something else, and what comes after it is the card's again.
        val nested = of("ha-card { background: blue; &:hover { background: red; } .content { opacity: 0.1; span { border-radius: 1px } } border-radius: 9px; & > p { border: 3px solid red } }")
        assertEquals(argb(0xFF0000FF), nested.backgroundColor)
        assertEquals(9f, nested.borderRadiusDp!!, 0f)
        assertNull(nested.opacity)
        assertNull(nested.borderWidthDp)
        assertEquals(argb(0xFF0000FF), of("ha-card { &:hover { background: red !important } background: blue }").backgroundColor)
        assertEquals(CardModStyle(), of("ha-card { @media (hover: hover) { background: red; } }"))
        // `@media` isn't judged, a dark or light one neither. `@supports` is taken to hold.
        for (query in listOf("(prefers-contrast: more)", "(hover: hover)", "(prefers-color-scheme: dark)", "(max-width: 600px)")) {
            assertEquals(query, argb(0xFF0000FF), of("ha-card { background: blue; } @media $query { ha-card { background: red !important; } }").backgroundColor)
        }
        assertEquals(argb(0xFFFF0000), of("ha-card { background: blue; } @supports (backdrop-filter: blur(1px)) { ha-card { background: red; } .x { opacity: 0 } }").backgroundColor)
        // The cascade among the card's own: the last one, an important one first.
        assertEquals(argb(0xFF0000FF), of("ha-card { background: red; } ha-card { background: blue; }").backgroundColor)
        assertEquals(argb(0xFFFF0000), of("ha-card { background-color: red !important; } ha-card { background: blue; }").backgroundColor)
    }

    /** Matched card by card too, once a sheet has a rule with a class: Frosted Glass's took every card its border so (#4385). */
    @Test
    fun aRuleForSomeCardsIsntEveryCardsWhereClassesAreMatched() {
        val sheet = "ha-card { background: blue; } ha-card.text-only { border: 3px solid red; } ha-card[style*=\"background: transparent\"] { border: none; } ha-card::before { opacity: 0; }"
        fun of(card: String) = ThemeResolver.parseCardMod(CardModClasses.select(sheet, null, null, JSONObject(card)).orEmpty())
        val tile = of("""{"type": "tile"}""")
        assertEquals(argb(0xFF0000FF), tile.backgroundColor)
        assertNull("no border of its own, so the theme's stays", tile.borderWidthDp)
        assertNull(tile.opacity)
        assertEquals("the class still matches", 3f, of("""{"type": "markdown", "text_only": true}""").borderWidthDp!!, 0f)
    }

    @Test
    fun aRadiusCompetesBeforeItsVariablesAreResolved() {
        fun radius(css: String) = ThemeResolver.parseCardMod(mapOf("card-mod-card" to "ha-card { border-radius: 28px; border-radius: $css; }")).borderRadiusDp
        assertEquals(28f, radius("4px / !important"))
        assertEquals(10f, radius("calc(6px + 4px)"))
        val substituted = ThemeResolver.parseCardMod("ha-card { --r: 4px /; border-radius: 28px; border-radius: var(--r); }")
        assertEquals(0f, substituted.borderRadiusDp)
    }

    @Test
    fun cardModReadsPlainDeclarations() {
        val m = ThemeResolver.parseCardMod(mapOf("card-mod-card" to "background-color: #123456\nborder-radius: 0.5rem\nopacity: 1.5\nborder-width: 4px\nborder-color: #00ff00"))
        assertEquals(argb(0xFF123456), m.backgroundColor)
        assertEquals("0.5rem on Home Assistant's 14px root", 7f, m.borderRadiusDp!!, 0.001f)
        assertEquals(1f, m.opacity!!, 0.001f) // clamped
        assertEquals(4f, m.borderWidthDp!!, 0.001f)
        assertEquals(argb(0xFF00FF00), m.borderColor)
        assertNull(m.blurRadiusDp)

        val important = ThemeResolver.parseCardMod(mapOf("card-mod-card" to "ha-card { opacity: 0.5 !important; }"))
        assertEquals(0.5f, important.opacity!!, 0.001f)
    }

    @Test
    fun cardCustomPropertiesHonorImportant() {
        // Per name, the last `!important` declaration wins, else the last one, as in HA.
        val m = ThemeResolver.parseCardMod(
            "ha-card { --vertical-stack-card-gap: 12px !important; --vertical-stack-card-gap: 4px; --grid-card-gap: 2px; --grid-card-gap: 6px }",
        )
        assertEquals("12px", m.customProperties["vertical-stack-card-gap"])
        assertEquals("6px", m.customProperties["grid-card-gap"])
    }

    @Test
    fun cardModBackgroundColorBeatsBackgroundShorthand() {
        val m = ThemeResolver.parseCardMod(mapOf("card-mod-card" to "ha-card { background: #111111; background-color: #222222; }"))
        assertEquals(argb(0xFF222222), m.backgroundColor)
    }

    @Test
    fun cardModWithNothingUsableIsEmpty() {
        assertEquals(CardModStyle(), ThemeResolver.parseCardMod(emptyMap()))
        assertEquals(CardModStyle(), ThemeResolver.parseCardMod(mapOf("card-mod-card" to "   ")))
        val bgImage = ThemeResolver.parseCardMod(mapOf("card-mod-card" to "ha-card { background: url(/local/x.png); }"))
        assertNull(bgImage.backgroundColor) // only colors apply natively
    }

    @Test
    fun cardModFlagsShadowDomPartAndKeyframeRules() {
        val complex = listOf(
            "ha-card { background: #000000; } \$ .header { color: red; }",
            "ha-card::part(content) { color: red; }",
            "@keyframes pulse { from { opacity: 0 } to { opacity: 1 } } ha-card { animation: pulse 1s; }",
            "ha-card { --x: {{ states('sensor.kitchen_temp') }}; }",
            "ha-state-icon { color: red; }",
        )
        for (css in complex) {
            assertTrue("complex: $css", ThemeResolver.parseCardMod(mapOf("card-mod-card" to css)).hasComplexSelectors)
        }
        // The simple parts of a complex rule still apply.
        assertEquals(argb(0xFF000000), ThemeResolver.parseCardMod(mapOf("card-mod-card" to complex[0])).backgroundColor)
        assertFalse(ThemeResolver.parseCardMod(mapOf("card-mod-card" to "ha-card { background: #000000; }")).hasComplexSelectors)
    }

    @Test
    fun cardModOverridesTheCardLookInAResolvedTheme() {
        val t = resolveWith(
            """{"card-mod-theme": "t", "card-mod-card": "ha-card { background: rgba(10, 20, 30, 0.8); border-radius: 24px; opacity: 0.9; backdrop-filter: blur(12px); border: 3px solid #00ff00; }"}""",
        )
        assertEquals(argb(0xCC0A141E), t.cardBackgroundColor)
        assertEquals(24f, t.cardBorderRadiusDp, 0.001f)
        assertEquals(3f, t.cardBorderWidthDp, 0.001f)
        assertEquals(argb(0xFF00FF00), t.cardBorderColor)
        assertEquals(0.9f, t.cardMod.opacity!!, 0.0001f)
        assertEquals(12f, t.cardMod.blurRadiusDp!!, 0.001f)
        assertFalse(t.cardMod.hasComplexSelectors)
    }

    @Test
    fun complexCardModIsReportedOnTheResolvedTheme() {
        val t = resolveWith("""{"card-mod-theme": "t", "card-mod-card": "ha-card::part(content) { color: red; } ha-card { border-radius: 8px; }"}""")
        assertTrue(t.cardMod.hasComplexSelectors)
        assertEquals(8f, t.cardBorderRadiusDp, 0.001f)
    }

    // ---- Exports ----

    @Test
    fun aThemeValueThatNamesOneOfHasOwnVariablesTakesHasValue() {
        // HA's page defines its tokens around the theme, so `var(--ha-color-…)` in a theme is valid there. Without them
        // the name was missing, the theme's card background invalid, and an island fell back to `white`.
        // HA's dark --ha-color-fill-disabled-normal-resting is var(--ha-color-neutral-20), which computes to #363636.
        val t = resolveWith("""{"card-background-color": "var(--ha-color-fill-disabled-normal-resting)", "ha-card-background": "var(--card-background-color)"}""")
        assertEquals("#363636", t.vars["card-background-color"])
        assertEquals(argb(0xFF363636), t.cardBackgroundColor)
        // Light mode reads light mode's.
        val light = ThemeResolver.resolve(catalog("""{"themes": {"t": {"x": "var(--disabled-color)"}}}"""), false, "t")
        assertEquals("#bdbdbd", light.vars["x"])
        assertEquals("#464646", resolveWith("""{"x": "var(--disabled-color)"}""").vars["x"])
    }

    @Test
    fun hasVariablesThatNameTheThemesFollowIt() {
        // HA declares --mdc-theme-primary and --slider-color as var(--primary-color): with a theme's primary color, HA's
        // page computes them to it. They stay declared in the island (its browser resolves them), and resolve natively.
        val t = resolveWith("""{"primary-color": "#ff5722", "x": "var(--mdc-theme-primary)", "y": "var(--slider-color)"}""")
        val css = t.toCssRootBlock()
        assertTrue(css, css.contains("  --mdc-theme-primary: var(--primary-color);\n"))
        assertTrue(css, css.contains("  --primary-color: #ff5722;\n"))
        assertEquals("#ff5722", t.vars["x"])
        assertEquals("#ff5722", t.vars["y"])
        // And the rgb HA derives from the theme's hex color, natively too.
        assertEquals("255,87,34", t.vars["rgb-primary-color"])
        assertTrue(css, css.contains("  --rgb-primary-color: 255,87,34;\n"))
    }

    @Test
    fun aCycleThroughOneOfHasVariablesIsACycle() {
        // HA declares --mdc-theme-primary: var(--primary-color), so a theme's primary-color: var(--mdc-theme-primary) is a
        // cycle in HA's page: invalid, and a var() of it takes its fallback (the island's browser does the same).
        val t = resolveWith("""{"primary-color": "var(--mdc-theme-primary)", "card-background-color": "var(--primary-color, #123456)", "ha-card-background": "var(--card-background-color)"}""")
        assertEquals(argb(0xFF123456), t.cardBackgroundColor)
        assertFalse("primary-color" in t.vars)
    }

    @Test
    fun hasTokensMoveTheNamesThatFollowThemNativelyAndInTheIsland() {
        // HA declares --primary-color: var(--ha-color-primary-40): a theme that sets the token sets the primary color.
        val t = resolveWith("""{"ha-color-primary-40": "#ff0000"}""")
        assertEquals(argb(0xFFFF0000), t.primaryColor)
        val css = t.toCssRootBlock()
        assertTrue(css, css.contains("  --ha-color-primary-40: #ff0000;\n"))
        assertTrue(css, css.contains("  --primary-color: var(--ha-color-primary-40);\n"))
        // With no theme, native colors are HA's own, as its page computes them (dark: #009ac7, #1c1c1c, #e1e1e1).
        val plain = ThemeResolver.resolve(ThemeCatalog(), true)
        assertEquals(argb(0xFF009AC7), plain.primaryColor)
        assertEquals(argb(0xFF1C1C1C), plain.cardBackgroundColor)
        assertEquals(argb(0xFFE1E1E1), plain.primaryTextColor)
        assertTrue(plain.toCssRootBlock().contains("  --primary-color: var(--ha-color-primary-40);\n"))
    }

    @Test
    fun rgbIsDerivedAsHasApplyThemesDoesIt() {
        // processTheme (frontend 20261028.5): every `#` value that parses, unless the theme sets that rgb- name itself.
        assertEquals(
            mapOf("rgb-a" to "255,87,34", "rgb-b" to "17,34,51", "rgb-c" to "16,32,48"),
            ThemeResolver.derivedRgb(mapOf("a" to "#ff5722", "b" to "#123", "c" to "#10203080", "d" to "rgb(1, 2, 3)", "e" to "#xyz", "f" to "#ff0000", "rgb-f" to "1,1,1")),
        )
        assertNull(ThemeResolver.hexRgb("#12345"))
    }

    @Test
    fun anIslandsRootStartsFromHasVariablesThenTheThemeThenTheCardsAroundIt() {
        val ha = dev.glassworks.engine.vitro.theme.HaRootVars.of(true)
        assertTrue("HA's page has hundreds", ha.size > 400)
        val t = resolveWith("""{"primary-color": "#ff5722"}""")
        val css = t.toCssRootBlock(mapOf("primary-text-color" to "#abcdef"))
        fun count(name: String) = Regex("\\s--" + Regex.escape(name) + ":").findAll(css).count()
        assertTrue("one of HA's own", css.contains("  --rgb-disabled-color: ${ha.getValue("rgb-disabled-color")};\n"))
        assertTrue("the theme over HA's", css.contains("  --primary-color: #ff5722;\n"))
        assertEquals("each name once", 1, count("primary-color"))
        assertTrue("an enclosing card's variable over the theme", css.contains("  --primary-text-color: #abcdef;\n"))
        assertEquals(1, count("primary-text-color"))
        // Vitro's own defaults stay native: the island has HA's, as HA declares them.
        assertTrue(css.contains("  --primary-background-color: ${ha.getValue("primary-background-color")};\n"))
        // Direction-bound names and the header aren't in the table.
        assertFalse(css.contains("--direction:"))
        assertFalse(css.contains("--header-height:"))
    }

    @Test
    fun hasVariablesComeFromThePinnedFrontend() {
        // The parity harness's own release (frontend_pin.py's DEFAULT), the HA release Vitro follows.
        val pin = java.io.File(dev.glassworks.testing.RepoFiles.root, "tools/vitro-parity/frontend_pin.py").readText()
        val release = Regex("^DEFAULT = \"([^\"]+)\"", RegexOption.MULTILINE).find(pin)!!.groupValues[1]
        val frontend = Regex("\"" + Regex.escape(release) + "\": \\(\"([^\"]+)\"").find(pin)!!.groupValues[1]
        assertEquals("run node tools/vitro-parity/ha-root-vars.mjs after moving the pin", frontend, dev.glassworks.engine.vitro.theme.HaRootVars.frontend)
    }

    @Test
    fun cssRootBlockExportsVariablesAndSkipsCardMod() {
        val t = resolveWith(
            """{"primary-color": "#ff5722", "card-mod-card": "ha-card { opacity: 0.9; }", "card-mod-card-yaml": "opacity: 0.9", "multi": "a;b\nc"}""",
        )
        assertFalse("setProperty rejects the unquoted semicolon", t.toCssRootBlock().contains("--multi:"))
        // Inherited card styles still go through the serializer's escaping, outside the page theme.
        val css = t.toCssRootBlock(mapOf("multi" to "a;b\nc"))
        assertTrue(css.startsWith(":root {\n"))
        assertTrue(css.endsWith("}\n"))
        assertTrue(css.contains("  --primary-color: #ff5722;\n"))
        assertTrue("HA's own default, as HA declares it", css.contains("  --primary-background-color: #111;\n"))
        assertTrue("HA derives the rgb of a theme's hex color", css.contains("  --rgb-primary-color: 255,87,34;\n"))
        assertTrue("; and newlines in values cannot break out of the declaration", css.contains("  --multi: ab c;\n"))
        assertFalse(css.contains("card-mod"))
    }

    @Test
    fun hexFormatsAnAndroidColorForTheOverlayTheme() {
        val t = ThemeResolver.resolve(ThemeCatalog())
        assertEquals("#009ac7", t.hex(t.primaryColor))
        assertEquals("#ffffff", t.hex(argb(0x80FFFFFF))) // alpha dropped
        assertEquals("#000000", t.hex(0))
    }

    @Test
    fun activeColorFollowsTheDomainKeyThenAHomeAssistantDefault() {
        val t = resolveWith("""{"state-light-active-color": "#ff00ff", "state-lock-active-color": "#00ffff"}""")
        assertEquals(argb(0xFFFF00FF), t.activeColor("light"))
        assertEquals(argb(0xFF00FFFF), t.activeColor("lock")) // a domain the table does not list
        assertEquals(argb(0xFFFF6F22), t.activeColor("climate")) // heat color
        assertEquals(argb(0xFFFFC107), t.activeColor("switch"))
        assertEquals(argb(0xFFFFC107), t.activeColor("input_boolean"))
        assertEquals(argb(0xFFFFC107), t.activeColor("binary_sensor"))
        assertEquals(argb(0xFF00BCD4), t.activeColor("fan")) // HA 2026 cyan
        // HA 2026.12's base theme (a theme catalog that doesn't say its HA counts as the newest); purple before.
        assertEquals(argb(0xFF2196F3), t.activeColor("cover"))
        assertEquals(argb(0xFF4CAF50), t.activeColor("person"))
        assertEquals(argb(0xFF4CAF50), t.activeColor("device_tracker"))
        assertEquals(argb(0xFF2196F3), t.activeColor("sensor")) // HA blue
        assertEquals(t.primaryColor, t.activeColor("weather")) // no rule: the primary color
    }

    // ---- Deeper HA theme support ----

    @Test
    fun cardBoxShadowBecomesAnElevation() {
        assertEquals(0f, ThemeResolver.resolve(ThemeCatalog()).cardElevationDp, 0.001f) // no shadow in the defaults
        assertEquals(0f, resolveWith("""{"ha-card-box-shadow": "none"}""").cardElevationDp, 0.001f)
        assertEquals(0f, resolveWith("""{"ha-card-box-shadow": ""}""").cardElevationDp, 0.001f)
        // blur / 2 + y offset
        assertEquals(5f, resolveWith("""{"ha-card-box-shadow": "0px 2px 6px rgba(0,0,0,0.2)"}""").cardElevationDp, 0.001f)
        assertEquals(6f, resolveWith("""{"ha-card-box-shadow": "0 2px 8px rgba(0, 0, 0, 0.3)"}""").cardElevationDp, 0.001f)
        assertEquals(6f, resolveWith("""{"ha-card-box-shadow": "0 2px 8px #00000033"}""").cardElevationDp, 0.001f)
        // clamped to 1..12, and only the first of several shadows counts
        assertEquals(12f, resolveWith("""{"ha-card-box-shadow": "0 20px 60px rgba(0,0,0,0.5)"}""").cardElevationDp, 0.001f)
        assertEquals(1f, resolveWith("""{"ha-card-box-shadow": "0 0 0 1px rgba(0,0,0,0.1)"}""").cardElevationDp, 0.001f)
        assertEquals(5f, resolveWith("""{"ha-card-box-shadow": "0 2px 6px rgba(0,0,0,0.2), 0 20px 60px #000"}""").cardElevationDp, 0.001f)
        assertEquals(0f, resolveWith("""{"ha-card-box-shadow": "inset 0 2px 6px #000"}""").cardElevationDp, 0.001f)
        // A fully transparent shadow draws nothing.
        assertEquals(0f, resolveWith("""{"ha-card-box-shadow": "0 4px 8px transparent"}""").cardElevationDp, 0.001f)
        assertEquals(0f, resolveWith("""{"ha-card-box-shadow": "0 4px 8px rgba(0, 0, 0, 0)"}""").cardElevationDp, 0.001f)
        assertEquals(0f, ThemeResolver.parseBoxShadowElevationDp("0 4px 8px hsla(0, 0%, 0%, 0)"), 0.001f)
        assertEquals(8f, ThemeResolver.parseBoxShadowElevationDp("0 4px 8px rgba(0, 0, 0, 0.01)"), 0.001f)
        // The first visible outer layer counts: a transparent or inset one before it is skipped.
        assertEquals(8f, ThemeResolver.parseBoxShadowElevationDp("0 2px 6px transparent, 0 4px 8px #000"), 0.001f)
        assertEquals(5f, ThemeResolver.parseBoxShadowElevationDp("inset 0 0 4px #000, 0 2px 6px #000"), 0.001f)
        assertEquals(0f, ThemeResolver.parseBoxShadowElevationDp("0 2px 6px transparent, inset 0 4px 8px #000"), 0.001f)
    }

    @Test
    fun linearGradientKeepsEveryStop() {
        val g = ThemeResolver.parseBackground(
            "linear-gradient(45deg, #ff0000 0%, rgba(0, 255, 0, 0.5) 50%, #0000ff 100%)", 0,
        ) as ThemeBackground.LinearGradient
        assertEquals(45f, g.angleDeg, 0.001f)
        assertArrayEquals(intArrayOf(argb(0xFFFF0000), argb(0x8000FF00), argb(0xFF0000FF)), g.colors)
    }

    @Test
    fun radialGradientIsParsedWithItsStopsShapeAndPosition() {
        val bg = ThemeResolver.parseBackground("radial-gradient(circle at top left, #112233 0%, #445566 60%, rgba(0, 0, 0, 0.8) 100%)", 0)
            as ThemeBackground.Layers
        val g = bg.css.layers.single() as CssBackground.Radial
        assertTrue(g.circle)
        assertEquals(CssBackground.Length(0f, true), g.posX)
        assertEquals(CssBackground.Length(0f, true), g.posY)
        assertEquals(listOf(argb(0xFF112233), argb(0xFF445566), argb(0xCC000000)), g.stops.map { it.color })
        assertEquals(listOf(0f, 0.6f, 1f), g.stops.map { it.pos })

        val plain = ThemeResolver.parseBackground("radial-gradient(#000000, #ffffff)", 0) as ThemeBackground.Layers
        assertEquals(2, plain.css.layers.single().stops.size)

        assertEquals(ThemeBackground.Solid(0x44), ThemeResolver.parseBackground("radial-gradient(#ff0000)", 0x44))
        val themed = resolveWith("""{"lovelace-background": "radial-gradient(circle, #101020, #000000)"}""")
        assertTrue(themed.background is ThemeBackground.Layers)
    }

    @Test
    fun gradientStopsFollowCssOrderAcrossLinesAndFunctionalColors() {
        // An explicit position under an earlier one is raised first; the missing ones then spread between them.
        val bg = ThemeResolver.parseBackground("linear-gradient(red 90%, green, white 50%, black, blue 100%), #000000", 0)
            as ThemeBackground.Layers
        val layer = bg.css.layers.single()
        val geo = bg.css.geometry(layer, 100f, 100f, 1f)!!
        assertEquals(listOf(0.9f, 0.9f, 0.9f, 0.95f, 1f), geo.positions.toList().map { (it * 100).roundToInt() / 100f })
        // A theme can fold the value over lines.
        val folded = ThemeResolver.parseBackground("radial-gradient(\n  circle at top left,\n  #112233,\n  #445566\n)", 0)
        assertTrue(folded is ThemeBackground.Layers)
        // A first stop written as rgba() with spaces is a color stop, not a shape.
        val functional = CssBackground.parse("radial-gradient(rgba(0, 0, 0, 0.5) 10%, transparent)")!!.layers.single()
        assertEquals(2, functional.stops.size)
        assertEquals(0.1f, functional.stops[0].pos)
        // A single linear gradient keeps its stop positions for painting.
        val single = ThemeResolver.parseBackground("linear-gradient(90deg, red 20%, blue 80%)", 0) as ThemeBackground.LinearGradient
        assertEquals(listOf(0.2f, 0.8f), single.stops!!.map { it.pos })
    }

    @Test
    fun layeredBackgroundsKeepEveryLayerTheColorAndTheirGeometry() {
        val bg = ThemeResolver.parseBackground(
            "radial-gradient(1200px 700px at -10% -20%, rgba(56, 189, 248, 0.13), transparent 60%), " +
                "radial-gradient(900px 600px at 110% 120%, rgba(167, 139, 250, 0.14), transparent 60%), #0a0b0f",
            0,
        ) as ThemeBackground.Layers
        assertEquals(argb(0xFF0A0B0F), bg.css.color)
        val top = bg.css.layers[0] as CssBackground.Radial
        assertEquals(1200f, top.sizeX)
        assertEquals(700f, top.sizeY)
        assertEquals(CssBackground.Length(-10f, true), top.posX)
        // A 1280 x 800 box at 2x: the ellipse's center and radii, and `transparent` taking the color's RGB at alpha 0.
        val geo = bg.css.geometry(top, 2560f, 1600f, 2f)!!
        assertEquals(-256f, geo.x0, 0.01f)
        assertEquals(-320f, geo.y0, 0.01f)
        assertEquals(2400f, geo.rx, 0.01f)
        assertEquals(1400f, geo.ry, 0.01f)
        assertEquals(listOf(0f, 0.6f), geo.positions.toList())
        assertEquals(0x0038BDF8, geo.colors[1])

        val linear = CssBackground.parse("linear-gradient(to right, red 10px, blue)")!!.layers.single()
        val lg = CssBackground(listOf(linear), null).geometry(linear, 200f, 100f, 1f)!!
        assertEquals(0f, lg.x0, 0.01f)
        assertEquals(200f, lg.x1, 0.01f)
        assertEquals(0.05f, lg.positions[0], 0.001f)
    }

    @Test
    fun stateActiveColorReachesOnlyDomainsHaLeavesUncolored() {
        val t = resolveWith("""{"state-light-active-color": "#ff00ff", "state-active-color": "#00ff00"}""")
        assertEquals(argb(0xFFFF00FF), t.activeColor("light")) // the domain key wins
        // HA's base theme colors these domains itself, so the theme-wide key never reaches them (measured in HA).
        assertEquals(argb(0xFFFFC107), t.activeColor("switch"))
        assertEquals(argb(0xFF00BCD4), t.activeColor("fan"))
        assertEquals(argb(0xFF2196F3), t.activeColor("cover")) // HA 2026.12's blue (purple before)
        assertEquals(argb(0xFFFF6F22), t.activeColor("climate"))
        assertEquals(argb(0xFFFFC107), t.activeColor("binary_sensor"))
        assertEquals(argb(0xFF03A9F4), t.activeColor("media_player"))
        assertEquals(argb(0xFF00FF00), t.activeColor("automation")) // no base color: the theme-wide key applies
        assertEquals(argb(0xFF123456), resolveWith("""{"state-climate-heat-color": "#123456"}""").activeColor("climate"))
        assertEquals(argb(0xFF2196F3), t.activeColor("sensor")) // sensors and people keep their own colors
        assertEquals(argb(0xFF4CAF50), t.activeColor("person"))
    }

    @Test
    fun stateOnColorIsAnAlternativeToTheActiveColor() {
        val t = resolveWith("""{"state-switch-on-color": "#123456", "state-fan-active-color": "#abcdef", "state-fan-on-color": "#654321"}""")
        assertEquals(argb(0xFF123456), t.activeColor("switch"))
        assertEquals(argb(0xFFABCDEF), t.activeColor("fan")) // active-color is checked first
        assertEquals(argb(0xFFFFC107), t.activeColor("light")) // untouched domains keep HA's default
    }

    @Test
    fun cardGapFollowsTheViewMarginVariablesAndIsClamped() {
        assertEquals(8f, ThemeResolver.resolve(ThemeCatalog()).cardGapDp, 0.001f)
        assertEquals(12f, resolveWith("""{"masonry-view-card-margin": "12px"}""").cardGapDp, 0.001f)
        assertEquals(16f, resolveWith("""{"ha-view-sections-column-gap": "1rem"}""").cardGapDp, 0.001f)
        assertEquals(12f, resolveWith("""{"masonry-view-card-margin": "12px", "ha-view-sections-column-gap": "20px"}""").cardGapDp, 0.001f)
        assertEquals(4f, resolveWith("""{"masonry-view-card-margin": "0px"}""").cardGapDp, 0.001f)
        assertEquals(24f, resolveWith("""{"masonry-view-card-margin": "60px"}""").cardGapDp, 0.001f)
    }

    @Test fun invalidPaddingNeverDisplacesAnEarlierDeclaration() {
        fun left(css: String) = ThemeResolver.parseCardMod("ha-card { $css }").paddingInsets?.left
        for (bad in listOf("-1px", "8px -1px", "2xyz", "1px 2px 3px 4px 5px")) {
            assertEquals(bad, 24f, left("padding-left: 24px; padding: $bad"))
            assertEquals(bad, 24f, left("padding: 24px; padding: $bad !important"))
            assertEquals(bad, 24f, left("padding-left: 24px; padding-left: $bad"))
        }
        // Percentages and expressions without a known basis leave the readable longhand in place.
        for (value in listOf("10%", "calc(1px + 2vw)", "var(--size)", "1vh")) {
            assertEquals(value, 24f, left("padding-left: 24px; padding: $value"))
            // As before, don't revive a superseded shorthand when its valid replacement needs the browser.
            assertNull(value, left("padding: 24px; padding: $value"))
        }
        assertEquals(8f, left("padding-left: 24px; padding: 4px 8px"))
        assertEquals(24f, left("padding-left: 24px !important; padding: 4px 8px"))
        assertEquals(6f, left("--p: 6px; padding-left: 24px; padding: var(--p)"))
    }

    @Test
    fun aShorthandWithAValueVitroCantTakeIsDroppedWholeNotShifted() {
        val all = ThemeResolver.parseCardMod("ha-card { padding: 4px 8px 12px 16px; }").paddingInsets!!
        assertEquals(listOf(16f, 4f, 8f, 12f), listOf(all.left, all.top, all.right, all.bottom))
        // `10%` can't become dp: the whole padding stays unapplied rather than read as top 4, right 12, …
        assertEquals(null, ThemeResolver.parseCardMod("ha-card { padding: 4px 10% 12px 16px; }").paddingInsets)
    }

    @Test
    fun cardCustomPropertiesReferToEachOther() {
        val mod = ThemeResolver.parseCardMod("ha-card { --spacing: 16px; --inset: var(--spacing, 4px); padding: var(--inset); }")
        assertEquals(16f, mod.paddingInsets!!.top, 0.001f)
        assertEquals("16px", mod.customProperties["inset"])
    }

    @Test
    fun cyclicCardPropertiesAreInvalidAndExpansionIsBounded() {
        // Doubles on every pass with no theme: invalid, not 134 million references on the main thread.
        val t0 = System.nanoTime()
        val doubling = ThemeResolver.parseCardMod("ha-card { --a: var(--a) var(--a); padding: var(--a); }")
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2_000)
        assertEquals(null, doubling.paddingInsets)
        // A mutual cycle falls back like a missing variable.
        val mutual = ThemeResolver.parseCardMod("ha-card { --a: var(--b); --b: var(--a); padding: var(--a, 12px); }")
        assertEquals(12f, mutual.paddingInsets!!.top, 0.001f)
        // A deep chain that isn't a cycle still resolves.
        val chain = (1..6).joinToString(" ") { "--v$it: var(--v${it + 1});" } + " --v7: 9px;"
        val deep = ThemeResolver.parseCardMod("ha-card { $chain padding: var(--v1); }")
        assertEquals(9f, deep.paddingInsets!!.top, 0.001f)
        // Growth past the cap in one pass is empty, as an invalid value.
        assertEquals("", ThemeResolver.resolveValue("var(--x)", mapOf("x" to "y".repeat(20_000)), 0))
    }

    @Test
    fun aLongThemeCardModStylesheetKeepsItsStyling() {
        // A theme's card-mod-card over 16 KiB (a long comment first) with one short variable: it must survive whole.
        val sheet = "/* " + "x".repeat(17_000) + " */ ha-card { background-color: var(--brand); }"
        val theme = resolveWith("""{"brand": "#ff0000", "card-mod-theme": "t", "card-mod-card": ${org.json.JSONObject.quote(sheet)}}""")
        assertEquals(0xFFFF0000.toInt(), theme.cardMod.backgroundColor)
    }

    @Test
    fun cardModFontFamily() {
        // A list that runs over a line break is read whole.
        assertEquals("Missing, Pacifico, serif", ThemeResolver.parseCardMod("ha-card { font-family: Missing,\n    Pacifico, serif; }").fontFamily)
        // inherit (and unset) keeps the font the card would get anyway; initial is the browser's default font.
        assertEquals(null, ThemeResolver.parseCardMod("ha-card { font-family: inherit; }").fontFamily)
        assertEquals(null, ThemeResolver.parseCardMod("ha-card { font-family: unset; }").fontFamily)
        assertEquals(ThemeResolver.INITIAL_FONT_FAMILY, ThemeResolver.parseCardMod("ha-card { font-family: initial; }").fontFamily)
        assertEquals("Pacifico, cursive", ThemeResolver.parseCardMod("ha-card { font-family: Pacifico, cursive; color: red }").fontFamily)
    }

    @Test
    fun aQuotedCommentOpenerIsTextNotAComment() {
        // As the browser reads it: the string holds a slash-star, and the rule after it still applies.
        assertEquals("""a { content: "/*" }   b { c: d }""", ThemeResolver.stripCssComments("""a { content: "/*" } /* x */ b { c: d }"""))
        assertEquals("a { content: '*/ /*' }  ", ThemeResolver.stripCssComments("a { content: '*/ /*' } /* never closed"))
        // An escaped quote doesn't end the string; a newline does.
        assertEquals("""a { content: "\" /*" }""", ThemeResolver.stripCssComments("""a { content: "\" /*" }"""))
        assertEquals("a { content: \"x\n   b { c: d }", ThemeResolver.stripCssComments("a { content: \"x\n /**/ b { c: d }"))
        val rules = ThemeResolver.cssRules("""ha-card { --label: "/*" } ha-card .x { color: red } /* note */""")
        assertEquals(listOf("ha-card", "ha-card .x"), rules.map { it.first })
        assertEquals(listOf("--label" to "\"/*\""), rules.first().second)
    }

    @Test
    fun quotedBracesAndSemicolonsAreNotStructure() {
        // The string keeps its `/* { */` (it's no comment), and its brace doesn't open a block: the rule still applies.
        val quotedBrace = """ha-card { --label: "/* { */"; opacity: .5 }"""
        assertEquals(0.5f, ThemeResolver.parseCardMod(quotedBrace).opacity)
        assertEquals(listOf("--label" to "\"/* { */\"", "opacity" to ".5"), ThemeResolver.cssRules(quotedBrace).single().second)
        // A `;` in a string, or inside parentheses, doesn't end the declaration.
        val rules = ThemeResolver.cssRules("""ha-card { content: 'a;b}'; background: url(data:image/png;base64,AA); opacity: .5 } b { c: d }""")
        assertEquals(listOf("ha-card", "b"), rules.map { it.first })
        assertEquals(listOf("content" to "'a;b}'", "background" to "url(data:image/png;base64,AA)", "opacity" to ".5"), rules.first().second)
        // An escaped quote doesn't end the string.
        assertEquals(listOf("ha-card"), ThemeResolver.cssRules("""ha-card { content: "\" }"; opacity: .5 }""").map { it.first })
    }

    @Test
    fun aQuotedDeclarationIsTextNotAnotherDeclaration() {
        // The real `opacity` comes first; the string holds a fake one, which the browser reads as text.
        assertEquals(0.5f, ThemeResolver.parseCardMod("""ha-card { opacity: .5; --label: "x; opacity: 0.1" }""").opacity)
        assertEquals(0.5f, ThemeResolver.parseCardMod("""ha-card { opacity: .5; content: 'a; opacity: 0.1; b' }""").opacity)
        // Nor does a quoted custom property define one.
        assertNull(ThemeResolver.parseCardMod("""ha-card { --label: "a; --fill: red"; background: var(--fill) }""").backgroundColor)
        // Duplicates keep the cascade: the last one wins, an `!important` one before it beats it.
        assertEquals(0.5f, ThemeResolver.parseCardMod("ha-card { opacity: .3; opacity: .5 }").opacity)
        assertEquals(0.2f, ThemeResolver.parseCardMod("ha-card { opacity: .2 !important; opacity: .5 }").opacity)
        assertEquals(0.4f, ThemeResolver.parseCardMod("ha-card { opacity: .2 } :host { opacity: .4 }").opacity)
    }

    /** `get_theme` (card-mod 4.2.1, helpers/themes.ts): the style of the theme `card-mod-theme` names (#3810, #3811). */
    @Test
    fun cardModStylesComeFromTheThemeThatIsNamed() {
        fun radius(vars: String, others: String = "") = ThemeResolver.resolve(catalog("""{"themes": {"t": $vars$others}}"""), true, "t").cardBorderRadiusDp
        val other = """, "other": {"card-mod-card": "ha-card { border-radius: 5px; }"}"""
        val css = """"card-mod-card": "ha-card { border-radius: 24px; }""""
        val own = radius("{}")
        assertEquals("its own", 24f, radius("""{"card-mod-theme": "t", $css}"""), 0f)
        assertEquals("none named", own, radius("""{$css}"""), 0f)
        assertEquals("an empty name", own, radius("""{"card-mod-theme": "", $css}"""), 0f)
        assertEquals("a theme that isn't there", own, radius("""{"card-mod-theme": "gone", $css}"""), 0f)
        assertEquals("another theme's", 5f, radius("""{"card-mod-theme": "other", $css}""", other), 0f)
        assertEquals("another theme without a style", own, radius("""{"card-mod-theme": "other", $css}""", """, "other": {}"""), 0f)
        val yaml = """"card-mod-card-yaml": ".: |\n  ha-card { border-width: 7px; }\nha-tile-icon$: |\n  .x { color: red; }""""
        val both = ThemeResolver.resolve(catalog("""{"themes": {"t": {"card-mod-theme": "t", $css, $yaml}}}"""), true, "t")
        assertEquals("the YAML form alone", own, both.cardBorderRadiusDp, 0f)
        assertEquals(7f, both.cardBorderWidthDp, 0f)
        assertEquals("a YAML form without a sheet for the card", own, radius("""{"card-mod-theme": "t", $css, "card-mod-card-yaml": "ha-tile-icon$: 'a {}'"}"""), 0f)
        assertEquals("an empty one doesn't count", 24f, radius("""{"card-mod-theme": "t", $css, "card-mod-card-yaml": ""}"""), 0f)
    }
}
