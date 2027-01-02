/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.view.InputDevice
import dev.glassworks.engine.vitro.model.MediaEnv
import dev.glassworks.engine.vitro.model.MediaQuery
import dev.glassworks.engine.vitro.theme.CssMedia
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.BrowserPointer
import dev.glassworks.engine.vitro.ui.DashboardThemes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Modern `@media` queries (ranges, em/rem, hover, prefers-color-scheme) and theme `card-mod-card` `@media` rules. */
class MediaQueryAndThemeMediaTest {
    @Test fun rangeSyntaxAndUnitsMatchCssMediaQueries4() {
        fun q(s: String, w: Float, h: Float = 800f) = MediaQuery.evaluate(s, w, h, canHover = false, prefersDark = false)
        assertEquals(true, q("(width >= 600px)", 600f))
        assertEquals(false, q("(width > 600px)", 600f))
        assertEquals(true, q("(width <= 600px)", 600f))
        assertEquals(false, q("(width < 600px)", 600f))
        assertEquals(true, q("(width = 600px)", 600f))
        assertEquals(true, q("(width: 600px)", 600f))
        assertEquals(false, q("(width: 600px)", 600.5f))
        assertEquals(true, q("(600px <= width)", 600f))
        assertEquals(false, q("(600px < width)", 600f))
        assertEquals(true, q("(400px <= width <= 800px)", 400f))
        assertEquals(true, q("(400px <= width <= 800px)", 800f))
        assertEquals(false, q("(400px < width < 800px)", 400f))
        assertEquals(true, q("(800px >= width >= 400px)", 600f))
        assertEquals(true, q("(400px <= height <= 800px)", 1000f, 600f))
        assertEquals(false, q("(height < 500px)", 1000f, 600f))
        // em and rem in @media always use 16px initial font-size (MQ4 §1.3), not HA's 14px root.
        assertEquals(true, q("(min-width: 40em)", 640f))
        assertEquals(false, q("(min-width: 40em)", 639.5f))
        assertEquals(true, q("(max-width: 37.5rem)", 600f))
        assertEquals(true, q("(width >= .5em)", 8f))
        assertEquals(true, q("(width > 0)", 1f))
        assertEquals(false, q("(width = 0.0)", 1f))
        assertEquals(true, q("only screen and (width >= 600px)", 600f))
        assertEquals(true, q("ONLY ALL AND (height >= 50rem)", 600f, 800f))
        // Invalid syntax returns null (unrecognized), never silently false.
        for (bad in listOf(
            "(400px < width > 200px)",
            "(400px <= width >= 200px)",
            "(400px <= width = 600px)",
            "(min-width >= 600px)",
            "(width >= 600)",
            "only (width >= 600px)",
            "(pointer: coarse)",
            "(prefers-contrast: more)",
        )) {
            assertNull(bad, q(bad, 600f))
        }
    }

    @Test fun hoverMatchesGeckoViewPointerCapabilities() {
        val touch = InputDevice.SOURCE_TOUCHSCREEN
        val stylus = InputDevice.SOURCE_STYLUS
        val mouse = InputDevice.SOURCE_MOUSE
        val touchpad = InputDevice.SOURCE_TOUCHPAD
        val emulatorTouch = touch or stylus // 0x5002
        assertFalse("no input devices", BrowserPointer.hover(emptyList()))
        assertFalse("plain touchscreen", BrowserPointer.hover(listOf(touch)))
        assertFalse("stylus alone is fine but cannot hover", BrowserPointer.hover(listOf(stylus)))
        assertFalse("emulator touchscreen+stylus", BrowserPointer.hover(listOf(emulatorTouch)))
        assertTrue("mouse hovers", BrowserPointer.hover(listOf(mouse)))
        assertTrue("touchpad hovers", BrowserPointer.hover(listOf(touchpad)))
        assertTrue("emulator touchscreen+stylus plus virtual mouse", BrowserPointer.hover(listOf(emulatorTouch, mouse)))
        assertFalse("coarse touchscreen drops hover from primary pointer (nsLookAndFeel.cpp:373)", BrowserPointer.hover(listOf(touch, mouse)))
    }

    @Test fun themeCardModEvaluatesMediaRulesAndLayers() {
        val sheet = """
            ha-card { background: #102030; isolation: isolate; }
            @media (width <= 600px) { ha-card { background: #00aa44; border-radius: 4px; --accent: #ff00ff; } }
            @media (hover: hover) { ha-card { background: #ff0000 !important; } }
            @media (prefers-color-scheme: dark) { :host(.type-tile) ha-card { border: 3px solid #00ff00; } }
            @supports (backdrop-filter: blur(1px)) { @media (min-width: 40em) { ha-card { opacity: 0.7; } } }
            @media (prefers-contrast: more) { ha-card { background: #ffffff !important; } }
        """.trimIndent()
        val catalog = ThemeCatalog(
            defaultTheme = "T",
            themes = mapOf("T" to ThemeCatalog.ThemeDefinition(base = mapOf("card-mod-theme" to "T", "card-mod-card" to sheet))),
        )
        val narrowTouchDark = MediaEnv(500f, 800f, canHover = false, prefersDark = true)
        val wideMouseLight = MediaEnv(800f, 600f, canHover = true, prefersDark = false)

        val t1 = ThemeResolver.resolve(catalog, dark = false, overrideTheme = "T", mediaAnswer = narrowTouchDark::matches)
        assertEquals(0xFF00AA44.toInt(), t1.cardBackgroundColor)
        assertEquals(4f, t1.cardBorderRadiusDp, 0f)
        assertNull("min-width: 40em (640px) is false at 500px", t1.cardMod.opacity)
        val tile1 = ThemeResolver.cardStyle(JSONObject("""{"type":"tile","entity":"light.a"}"""), t1.vars, theme = t1)
        val parsed1 = ThemeResolver.parseCardMod(tile1.orEmpty(), t1.vars, t1)
        assertEquals("prefers-color-scheme: dark class rule applies", 3f, parsed1.borderWidthDp!!, 0f)
        assertEquals("custom property from active @media", "#ff00ff", parsed1.customProperties["accent"])

        val t2 = ThemeResolver.resolve(catalog, dark = false, overrideTheme = "T", mediaAnswer = wideMouseLight::matches)
        assertEquals("hover: hover !important wins on mouse", 0xFFFF0000.toInt(), t2.cardBackgroundColor)
        assertEquals("min-width: 40em inside @supports holds at 800px", 0.7f, t2.cardMod.opacity!!, 0.001f)
        val tile2 = ThemeResolver.cardStyle(JSONObject("""{"type":"tile","entity":"light.a"}"""), t2.vars, theme = t2)
        val parsed2 = tile2?.let { ThemeResolver.parseCardMod(it, t2.vars, t2) }
        assertNull("dark class rule dropped when light", parsed2?.borderWidthDp)

        // CardModLayer: false @media touching ::before is dropped and keeps the base layer intact; true @media overrides it.
        val layered = "ha-card { isolation: isolate; background: red; } " +
            "ha-card::before { content: ''; position: absolute; inset: 0; z-index: -1; background: blue; } " +
            "@media (width <= 600px) { ha-card::before { background: green; } }"
        assertEquals(0xFF008000.toInt(), ThemeResolver.parseCardMod(mapOf("card-mod-card" to layered), mediaAnswer = narrowTouchDark::matches).backgroundColor)
        assertEquals(0xFF0000FF.toInt(), ThemeResolver.parseCardMod(mapOf("card-mod-card" to layered), mediaAnswer = wideMouseLight::matches).backgroundColor)

        // DashboardThemes tracks evaluated queries and only invalidates when an answer flips.
        val dt = DashboardThemes(catalog, dark = false, user = "T", media = narrowTouchDark)
        dt.profile
        assertTrue(dt.matches(catalog, false, "T", MediaEnv(550f, 800f, canHover = false, prefersDark = true)))
        assertFalse(dt.matches(catalog, false, "T", MediaEnv(700f, 800f, canHover = false, prefersDark = true)))
        assertFalse(dt.matches(catalog, false, "T", MediaEnv(500f, 800f, canHover = false, prefersDark = false)))
        assertFalse(dt.matches(catalog, false, "T", MediaEnv(500f, 800f, canHover = true, prefersDark = true)))
    }

    @Test fun resolveThemeDropsFalseUnwrapsTrueAndKeepsUnknown() {
        val css = "a{x:1}@media (width >= 600px){b{y:2}}@media (width < 600px){c{z:3}}@media (prefers-contrast: more){d{w:4}}"
        val env = MediaEnv(800f, 600f, canHover = false, prefersDark = false)
        assertEquals("a{x:1}b{y:2} @media (prefers-contrast: more){d{w:4}}", CssMedia.resolveTheme(css, env::matches))
    }
}
