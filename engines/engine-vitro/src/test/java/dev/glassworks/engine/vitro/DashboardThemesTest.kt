/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.DashboardConfigRead
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.OriginalStatesStrategy
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ElementThemes
import dev.glassworks.engine.vitro.theme.HaRootVars
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardGlass
import dev.glassworks.engine.vitro.ui.DashboardThemes
import dev.glassworks.engine.vitro.ui.ThemedBubbles
import dev.glassworks.engine.vitro.ui.view
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DashboardThemesTest {
    private val catalog = ThemeCatalog(
        themes = (0..8).associate { "View $it" to ThemeCatalog.ThemeDefinition(mapOf("ha-card-border-width" to "${it}px")) } + mapOf(
            "Page" to ThemeCatalog.ThemeDefinition(mapOf("brand" to "#112233", "alias" to "var(--brand)", "invalid" to "red")),
            "Child" to ThemeCatalog.ThemeDefinition(mapOf("brand" to "#abcdef", "invalid" to "var(--missing)", "copy" to "var(--alias)")),
            "Empty" to ThemeCatalog.ThemeDefinition(emptyMap()),
            "Blue" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#123456", "rgb-primary-color" to "1,2,3")),
        ),
    )

    private fun sheets() = DashboardThemes(ThemeCatalog.parse(JSONObject("""{"themes":{
        "Page":{"primary-color":"#112233","card-mod-theme":"Page",
            "card-mod-card":"ha-card { background: var(--primary-color); border-radius: 24px; }"},
        "Clean":{"card-mod-theme":"Clean"},"Middle":{"primary-color":"#446688"},"Inner":{"primary-color":"#aa6677"}
    }}""")), false, "Page")

    @Test fun aNewCardModThemeWithoutASheetStopsTheProfilesSheet() {
        val cache = sheets()
        assertEquals(24f, cache.profile.cardBorderRadiusDp)
        for (theme in listOf(cache.view("Clean"), cache.card(cache.view("Middle"), "Clean"), cache.card(cache.view("Clean"), "Inner"))) {
            assertNull(theme.cardMod.backgroundColor)
            assertNull(theme.cardMod.borderRadiusDp)
            assertNull(theme.vars["card-mod-card"])
        }
    }

    @Test fun anInheritedCardModSheetUsesTheCardsVariablesEvenAfterAViewTheme() {
        val cache = sheets()
        val view = cache.view("Middle")
        assertEquals(0xff446688.toInt(), view.cardBackgroundColor)
        val card = cache.card(view, "Inner")
        assertEquals(0xffaa6677.toInt(), card.cardBackgroundColor)
        assertEquals(24f, card.cardBorderRadiusDp)
    }

    @Test fun anInvalidElementColorInheritsWhileAnInvalidRootKeepsItsInitialColor() {
        val themes = ThemeCatalog.parse(JSONObject("""{"themes":{"Paper":{"primary-text-color":"#ffdd99"},
            "Bad":{"primary-text-color":"banana"}}}"""))
        val cache = DashboardThemes(themes, true, "Paper")
        assertEquals(0xffffdd99.toInt(), cache.view("Bad").primaryTextColor)
        assertEquals(0xffffdd99.toInt(), cache.card(cache.profile, "Bad").primaryTextColor)
        assertEquals(0xff000000.toInt(), DashboardThemes(themes, true, "Bad").profile.primaryTextColor)
    }

    @Test fun theViewChangesTheVariableButItsHostStillInheritsThePageText() {
        val themes = ThemeCatalog.parse(JSONObject("""{"themes":{"Middle":{"primary-text-color":"#ddaa88"},
            "Bad":{"primary-text-color":"banana"}}}"""))
        val cache = DashboardThemes(themes, true, null)
        val view = cache.view("Middle")
        assertEquals(0xffddaa88.toInt(), view.primaryTextColor)
        assertEquals(cache.profile.primaryTextColor, cache.card(view, "Bad").primaryTextColor)
    }

    @Test fun bubbleRoutingReusesTheRenderedViewsBackgroundAndImageInTheEightViewCache() {
        for (background in listOf("#123456", JSONObject().put("image", "/local/sky.png"))) {
            val cache = DashboardThemes(catalog, false, "Page")
            val view = LovelaceParser.parseView(0, JSONObject("""{"theme":"Child","cards":[
                {"type":"custom:bubble-card","card_type":"button","button_type":"name","name":"One"}]}""").put("background", background))
            fun rendered() = cache.view(view.theme, view.background, view.backgroundObject)
            val first = rendered()
            repeat(7) { cache.view("View $it") }
            ThemedBubbles.of(view, IslandScripts.ANY).web(cache, view)
            assertTrue("routing evicted the rendered view for $background", first === rendered())
        }
    }

    @Test fun anEmptySelectionClearsLocalRulesAndOnlyASpecifiedNameSetsDarkRules() {
        for (dark in listOf(false, true)) {
            val cache = DashboardThemes(catalog, dark, "Page")
            val page = cache.profile
            for (name in listOf(null, "")) assertSame(page, cache.view(name))
            for (name in listOf("Absent", "Empty", "default")) {
                val local = cache.view(name)
                if (dark) {
                    assertEquals("#e1e1e1", local.vars["primary-text-color"])
                    assertTrue("ha-color-focus" in local.localRules)
                    assertEquals("#112233", local.vars["brand"])
                } else assertSame(page, local)
                assertSame(page, cache.view(null))
            }
        }
    }

    @Test fun invalidNamesShadowOuterValuesAndAliasesStayWhereTheyWereDeclared() {
        val cache = DashboardThemes(catalog, false, "Page")
        val child = cache.view("Child")
        assertNull(child.vars["invalid"])
        assertTrue("invalid" in child.localRules)
        assertEquals("#abcdef", child.vars["brand"])
        assertEquals("#112233", child.vars["alias"])
        assertEquals("#112233", child.vars["copy"])
        val vars = mapOf("brand" to "#987654", "invalid" to "green")
        val card = cache.card(child, "Child", vars)
        assertNull(card.vars["invalid"])
        assertEquals("#112233", card.vars["copy"])
        assertSame(card, cache.card(child, "Child", vars.toMap()))
        assertNotSame(card, cache.card(cache.profile, "Child", vars))
        assertNotSame(card, cache.card(child, "Child", emptyMap()))
    }

    @Test fun localInitialMasksAnInheritedValueEvenInsideAFallback() {
        val page = DashboardThemes(catalog, false, "Page").profile
        val local = mapOf("brand" to "initial", "fallback" to "var(--brand, red)", "bad" to "var(--brand)", "alias" to "inherit")
        val theme = ElementThemes.resolve(page, "Local", local, emptyMap())
        assertNull(theme.vars["brand"])
        assertEquals("red", theme.vars["fallback"])
        assertNull(theme.vars["bad"])
        assertEquals("#112233", theme.vars["alias"])
    }

    @Test fun elementDeclarationsAndTheDocumentUseTheSameFrontend() {
        val file = ElementThemes::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/theme/ha-element-vars.json")!!
        val table = file.bufferedReader().use { JSONObject(it.readText()) }
        val hint = "run node tools/vitro-parity/ha-element-vars.mjs > ha-element-vars.json.tmp && mv ha-element-vars.json.tmp engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/theme/ha-element-vars.json after moving the pin"
        assertEquals(hint, HaRootVars.frontend, table.getString("frontend"))
        val pins = java.io.File(dev.glassworks.testing.RepoFiles.root, "tools/vitro-parity/frontend_pin.py").readLines()
        val november = pins.single { it.trimStart().startsWith("\"2026.11\": (") }.split('"')[3]
        assertEquals(hint, november, table.getJSONObject("2026.11").getString("frontend"))
    }

    @Test fun declarationsFollowTheReleaseAndRgbIsDerivedOnlyWhenMissing() {
        for (version in listOf("2026.10.4", "2026.11.3", "2026.12.2")) {
            val cat = catalog.copy(haVersion = version)
            for (dark in listOf(false, true)) {
                val local = ElementThemes.rules(cat, dark, "Blue")
                assertEquals("1,2,3", local["rgb-primary-color"])
                assertEquals(!version.startsWith("2026.10"), "ha-picture-border-radius" in local)
                assertEquals(version.startsWith("2026.12"), "ha-content-gutter" in local)
                assertEquals(version.startsWith("2026.12"), "ha-color-primary-40" in local)
                assertEquals(if (dark) "225,225,225" else null, local["rgb-primary-text-color"])
                assertTrue("ha-color-text-disabled" in local)
            }
        }
    }

    @Test fun eightViewsReuseTheirResolutionAndTheNinthEvictsTheLeastRecentlyUsed() {
        val cache = DashboardThemes(catalog, false, "Page")
        val first = List(8) { cache.view("View $it") }
        repeat(2) { for (i in first.indices) assertSame(first[i], cache.view("View $i")) }
        assertSame(first[0], cache.view("View 0"))
        cache.view("View 8")
        assertSame(first[0], cache.view("View 0"))
        assertNotSame(first[1], cache.view("View 1"))
        assertSame(cache.profile, cache.view(null))
        assertTrue(cache.matches(catalog, false, "Page"))
        assertFalse(cache.matches(catalog, true, "Page"))
        assertFalse(cache.matches(catalog, false, "Blue"))
        assertFalse(cache.matches(catalog.copy(haVersion = "2026.10.4"), false, "Page"))
        assertFalse(cache.matches(catalog.copy(profile = ProfileTheme("Page", false)), false, "Page"))
    }

    @Test fun viewsInheritTheDashboardColorUnlessTheySupplyATruthyBackground() {
        val cache = DashboardThemes(catalog, true, "Page")
        // Both storage and YAML return the dashboard itself as the lovelace/config result.
        val raw = JSONObject("""{"background":"#224466","views":[{},{"background":""},{"background":null},
            {"background":"#334455"},{"background":{}},{"background":{"image":"/local/hall.png"}}]}""")
        val sent = raw.toString()
        val dash = DashboardConfigRead.parse(raw)
        assertEquals(sent, dash.sentText)
        assertFalse(raw.getJSONArray("views").getJSONObject(0).has("background"))
        for (view in dash.views.take(3)) {
            assertEquals(ThemeBackground.Solid(0xff224466.toInt()), cache.view(view).background)
        }
        assertEquals("#334455", cache.view(dash.views[3]).backgroundCss)
        assertEquals(cache.profile.background, cache.view(dash.views[4]).background)
        assertEquals("/local/hall.png", (cache.view(dash.views[5]).background as ThemeBackground.ImageUrl).url)
        assertEquals("#224466", LovelaceParser.parseDashboard(JSONObject(sent)).views.first().background)
    }

    @Test fun aSharedImageReachesTheViewThemeAndOnlyItsInheritorsWatchTheEntity() {
        val cache = DashboardThemes(catalog, false, "Page")
        val dash = LovelaceParser.parseDashboard(JSONObject("""{
            "background":{"image":{"media_content_id":"media-source://image/image.porch"},"opacity":60},
            "views":[{"theme":"Child"},{"background":""},{"background":"#123456"},{"background":{}}]}"""))
        for (view in dash.views.take(2)) {
            assertEquals(setOf("image.porch"), CardRouter.referencedEntities(view))
            val image = cache.view(view).background as ThemeBackground.ImageUrl
            assertEquals("media-source://image/image.porch", image.url)
            assertEquals(0.6f, image.style.opacity, 0.001f)
        }
        for (view in dash.views.drop(2)) assertTrue(CardRouter.referencedEntities(view).isEmpty())
        assertEquals("#123456", cache.view(dash.views[2]).backgroundCss)
    }

    @Test fun unsupportedDashboardImagesHandOffOnlyTheViewsThatUseThem() {
        val dash = LovelaceParser.parseDashboard(JSONObject("""{
            "background":{"image":"/local/hall.png","size":"75vw"},
            "views":[{},{"background":""},{"background":"#224466"},{"background":{}}]}"""))
        for (view in dash.views.take(2)) assertTrue(WebFallback.viewReason(view)?.contains("background") == true)
        for (view in dash.views.drop(2)) assertNull(WebFallback.viewReason(view))
    }

    @Test fun generatedViewsKeepTheSavedDashboardBackgroundAndTheirOwnOverrides() {
        val inputs = OriginalStatesStrategy.Inputs(emptyList(), emptyList(), emptyList(), emptyList(), { _, _ -> "" }, naturalOrder())
        val strategy = """{"type":"original-states"}"""
        fun expanded(config: String) = LovelaceParser.parseDashboard(OriginalStatesStrategy.expand(JSONObject(config), inputs))
        val generated = expanded("""{"background":"#224466","strategy":$strategy}""")
        assertEquals("#224466", generated.views.single().background)
        val mixed = expanded("""{"background":"#224466","views":[{"strategy":$strategy},
            {"strategy":$strategy,"background":"#334455"},{"strategy":{"type":"custom:other"}}]}""")
        assertEquals(listOf("#224466", "#334455"), mixed.views.take(2).map { it.background })
        assertTrue(WebFallback.viewReason(mixed.views.last()) != null)
        val other = LovelaceParser.parseDashboard(JSONObject("""{"background":"#224466","strategy":{"type":"custom:other"}}"""))
        assertTrue(WebFallback.dashboardReason(other) != null)
    }

    @Test fun aBackgroundChangeGetsAFreshViewAndTheHeaderKeepsTheProfile() {
        val cache = DashboardThemes(catalog, true, "Page")
        val a = cache.view("Child", "#123456")
        val b = cache.view("Child", "#654321")
        assertNotSame(a, b)
        assertEquals("#654321", b.backgroundCss)
        val image = JSONObject().put("image", "/local/one.png")
        val c = cache.view("Child", image = image)
        assertSame(c, cache.view("Child", image = JSONObject(image.toString())))
        image.put("image", "/local/two.png")
        assertNotSame(c, cache.view("Child", image = image))
        assertSame(a, cache.view("Child", "#123456"))
        assertEquals(ThemeResolver.resolve(catalog, true, "Page"), cache.profile)
    }

    @Test fun aSheetSeesTheStacksDeclaredRadiusEvenWhenItEqualsVitrosDefault() {
        val themes = ThemeCatalog.parse(JSONObject("""{"themes":{
            "Page":{"card-mod-theme":"Page","card-mod-card":"ha-card { border-radius: var(--ha-card-border-radius); }"},
            "Inner":{"primary-color":"#aa6677"}}}"""))
        val cache = DashboardThemes(themes, false, "Page")
        for (radius in listOf(20, 12)) {
            val card = cache.card(cache.profile, "Inner", mapOf("ha-card-border-radius" to "${radius}px"))
            assertEquals(radius.toFloat(), card.cardBorderRadiusDp)
        }
        assertEquals(0f, cache.card(cache.profile, "Inner").cardBorderRadiusDp)
    }

    @Test fun defaultAndMissingNamesShareRulesAndOldNamedRulesAreEvicted() {
        val custom = (1..40).associate { "Edge $it" to ThemeCatalog.ThemeDefinition(mapOf("edge" to "${it}px")) } +
            ("Empty" to ThemeCatalog.ThemeDefinition(emptyMap()))
        val cache = DashboardThemes(ThemeCatalog(themes = custom), true, null)
        val first = cache.view("Edge 1").localRules
        val defaults = cache.view("default").localRules
        assertSame(defaults, cache.view("Empty").localRules)
        for (i in 1..40) assertSame(defaults, cache.view("missing $i").localRules)
        for (i in 2..40) cache.view("Edge $i")
        assertNotSame(first, cache.view("Edge 1").localRules)
    }

    @Test fun aShapeOverrideCanRestoreTheOriginalValueOverAnInheritedShape() {
        val name = "ha-card-border-width"
        val page = DashboardThemes(catalog, false, null).view("View 3")
        val vars = CssVariables(emptyMap(), mapOf(name to "3px"))
        assertNull(vars.shape(name, page))
        assertEquals("3px", vars.shape(name, page.copy(cardShape = mapOf(name to "9px"))))
    }

    @Test fun invalidBackgroundValuesFromVariablesClearTheFill() {
        for (property in listOf("background", "background-color")) {
            for (value in listOf("42px", "#zzzzzz", "\"banana\"", "foo bar", "banana")) {
                val mod = ThemeResolver.parseCardMod("ha-card { --shade: $value; $property: var(--shade, lime); }")
                assertEquals("$property $value", 0, mod.backgroundColor)
            }
            val current = ThemeResolver.parseCardMod("ha-card { --shade: currentColor; $property: var(--shade); }")
            assertNull(current.backgroundColor)
        }
    }

    @Test fun aColorFunctionOrImageOutsideTheParserDoesNotClearTheCardsFill() {
        for (property in listOf("background", "background-color")) {
            for (value in listOf("oklch(0.7 0.15 200)", "light-dark(red,blue)", "rgb(from red r g b)")) {
                val mod = ThemeResolver.parseCardMod("ha-card { --shade: $value; $property: var(--shade); }")
                assertNull("$property $value", mod.backgroundColor)
            }
        }
        val image = ThemeResolver.parseCardMod("ha-card { --photo: url('/local/a.png'); background: var(--photo); }")
        assertNull(image.backgroundColor)
    }

    @Test fun prefixedBackgroundShorthandsWithVariablesKeepTheCardsFill() {
        for (decl in listOf(
            "#112233 var(--photo)",
            "no-repeat center/cover var(--photo)",
            "center / 50% 50% fixed var(--photo)",
            "var(--photo) var(--len) center",
        )) {
            val mod = ThemeResolver.parseCardMod("ha-card { --photo: url('/local/a.png'); --len: 10vi; background: $decl; }")
            assertNull(decl, mod.backgroundColor)
        }
        val sys = ThemeResolver.parseCardMod("ha-card { --c: CanvasText; background-color: var(--c); }")
        assertNull("CanvasText", sys.backgroundColor)
        val urlInColor = ThemeResolver.parseCardMod("ha-card { --img: url('/local/a.png'); background-color: var(--img); }")
        assertEquals(0, urlInColor.backgroundColor)
        val invalid = ThemeResolver.parseCardMod("ha-card { --bad: banana; background: #112233 var(--bad); }")
        assertEquals(0, invalid.backgroundColor)
    }

    @Test fun themeSheetsKeepTheSameParserWhenTheyUseVariables() {
        fun sheet(css: String): ResolvedTheme {
            val vars = mapOf("card-mod-theme" to "Page", "card-mod-card" to css, "brand" to "#ff0000",
                "f" to "none", "ha-card-backdrop-filter" to "blur(10px)")
            return DashboardThemes(ThemeCatalog(themes = mapOf("Page" to ThemeCatalog.ThemeDefinition(vars))), true, "Page").profile
        }
        fun check(css: String, expected: Int) {
            val theme = sheet(css)
            assertEquals(css, expected, theme.cardBackgroundColor)
            val surface = ThemeResolver.cardStyleForLayout(JSONObject().put("type", "entities"), theme.vars, theme)
            assertEquals(css, expected, surface.backgroundColor ?: theme.cardBackgroundColor)
        }
        val red = 0xffff0000.toInt()
        check("ha-card { background: rgb(from var(--brand) r g b / 0.5); }", 0x80ff0000.toInt())
        check("ha-card { background: var(--brand); } @supports (display: grid) { ha-card { background: blue; } }", 0xff0000ff.toInt())
        check("ha-card { background: var(--brand); isolation: isolate; } ha-card::before { background: blue; content: ''; position: absolute; inset: 0; z-index: -1; }", 0xff0000ff.toInt())
        check("ha-card { background: var(--brand); &:hover { opacity: .5; background: blue; } }", red)
        check("background: var(--brand);", red)
        assertNull(CardGlass.valueOf(sheet("ha-card { backdrop-filter: var(--f); }")))
    }
}
