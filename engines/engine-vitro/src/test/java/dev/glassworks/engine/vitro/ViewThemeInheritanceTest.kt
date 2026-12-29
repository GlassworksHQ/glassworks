/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackDecision
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Computed properties on hui-view-container and hui-entities-card in GeckoView, frontend 20261125.5 (#4652, #4607). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewThemeInheritanceTest {
    private fun paper(dark: Boolean): VitroView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val page = VitroView(activity, EntityStore(), Color.BLACK)
        page.holdFirstBuildForStatesMs = 0
        page.useTestSession()
        activity.setContentView(page)
        val colors = JSONObject(
            """{"primary-background-color":"#f3e3cf","card-background-color":"#fff8ee",
                "primary-text-color":"#7a2e0b","amber-color":"#7c3aed","probe-alias":"var(--primary-text-color)"}""",
        )
        val themes = JSONObject(
            """{"Thick edge":{"ha-card-border-width":"3px"},"Probe":{"ha-card-border-width":"2px"},
                "Switch check":{"ha-card-border-width":"5px","primary-text-color":"#113355","amber-color":"#bc6504"}}""",
        )
        themes.put("Paper", JSONObject().put("modes", JSONObject().put("light", colors).put("dark", colors)))
        page.setThemes(ThemeCatalog.parse(JSONObject().put("themes", themes)))
        page.setUserTheme("Paper", dark)
        return page
    }

    private fun VitroView.show(theme: String?): ResolvedTheme {
        val view = JSONObject("""{"type":"sections","path":"home","sections":[]}""").put("theme", theme)
        val dashboard = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view)))
        lateinit var resolved: ResolvedTheme
        onThemeResolved = { resolved = it }
        setDashboard(dashboard, "home")
        return resolved
    }

    private fun stackBackgrounds(dark: Boolean): List<Int?> {
        val page = paper(dark)
        // Make each computed value visible on its own card. The last card has no theme.
        val names = listOf("primary-color", "ha-color-focus", "ha-color-text-disabled", "probe-other")
        fun card(name: String) = JSONObject(
            """{"type":"entities","entities":[],"title":"Test",
                "card_mod":{"style":"ha-card { background: var(--$name); }"}}""",
        )
        val cards = JSONArray()
        for (name in names) cards.put(card(name).put("theme", "Probe"))
        cards.put(card("primary-color"))
        val style = ":host { --primary-color:#fb0145; --ha-color-focus:#fb0145; " +
            "--ha-color-text-disabled:#fb0145; --probe-other:#bb4466; }"
        val stack = JSONObject().put("type", "vertical-stack").put("cards", cards)
            .put("card_mod", JSONObject().put("style", style))
        val view = JSONObject("""{"type":"sections","sections":[{"type":"grid"}]}""")
        view.getJSONArray("sections").getJSONObject(0).put("cards", JSONArray().put(stack))
        page.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        shadowOf(Looper.getMainLooper()).idle()
        return ParityViews.all(page).filterIsInstance<CardSurface>().map { it.activeCardMod.backgroundColor }.toList()
    }

    @Test
    fun aThemedEntitiesCardRedefinesThreeStackColorsAndInheritsTheOther() {
        val expected = listOf(0xff009ac7, 0xff989898, 0xff989898, 0xffbb4466, 0xfffb0145).map { it.toInt() }
        assertEquals(listOf(expected, expected), listOf(stackBackgrounds(dark = false), stackBackgrounds(dark = true)))
    }

    @Test
    fun lightViewDerivesTextButInheritsTheProfilesRgbTriple() {
        val edge = paper(dark = false).show("Thick edge")
        assertEquals(0xff141414.toInt(), edge.primaryTextColor)
        assertEquals("122,46,11", edge.vars["rgb-primary-text-color"])
        assertEquals(0xfff3e3cf.toInt(), edge.backgroundColor)
        assertEquals(0xfffff8ee.toInt(), edge.cardBackgroundColor)
        assertEquals("#7c3aed", edge.vars["state-light-active-color"])
    }

    @Test
    fun darkViewSetsTextAndRgbAndKeepsTheProfilesLamp() {
        val edge = paper(dark = true).show("Thick edge")
        assertEquals(0xffe1e1e1.toInt(), edge.primaryTextColor)
        assertEquals("225,225,225", edge.vars["rgb-primary-text-color"])
        assertEquals(0xff111111.toInt(), edge.backgroundColor)
        assertEquals(0xff1c1c1c.toInt(), edge.cardBackgroundColor)
        assertEquals("#7c3aed", edge.vars["state-light-active-color"])
    }

    @Test
    fun onlyMatchedNamedRowColorsUseTheProfileInheritedThroughTheViewAndCard() {
        val page = paper(dark = false)
        fun decision(color: String) = page.fallbackDecision(LovelaceParser.parseView(0, JSONObject(
            """{"theme":"Thick edge","cards":[{"type":"custom:auto-entities","card":{"type":"entities","theme":"Probe"},
                "filter":{"include":[{"domain":"weather","options":{"color":"$color"}}]}}]}""",
        )))
        val readable = page.themeCatalog
        val literal = "oklch(0.7 0.1 150)"
        val unreadable = ThemeCatalog.ThemeDefinition(mapOf("amber-color" to literal))
        page.setThemes(readable.copy(themes = readable.themes + ("Paper" to unreadable)))
        assertNull("no weather row yet", decision("amber"))
        assertNull("no literal to draw yet", decision(literal))

        page.store.putLocal(EntityState("weather.example", "sunny", emptyMap()))
        assertEquals("the row inherits Paper's amber through Thick edge and Probe", "entities", decision("amber")?.cardType)
        assertNull("a supported literal bypasses the theme", decision("#bc6504"))
        // A matched oklch literal fails the ordinary row check, independently of the inherited theme.
        assertEquals("custom:auto-entities", decision(literal)?.cardType)
        page.setThemes(readable)
        assertNull("the same row inherits a readable amber again", decision("amber"))
    }

    @Test
    fun theMountedViewFollowsChangesToTheProfileAndItsDefinition() {
        val page = paper(dark = false)
        var current = page.show("Thick edge")
        page.onThemeResolved = { current = it }
        val changed = ThemeCatalog.ThemeDefinition(mapOf("amber-color" to "#31724e"))
        page.setThemes(page.themeCatalog.copy(themes = page.themeCatalog.themes + ("Paper" to changed)))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("#31724e", current.vars["state-light-active-color"])
        page.setUserTheme("Switch check", false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("#bc6504", current.vars["state-light-active-color"])
        assertEquals("#113355", page.headerTheme().vars["primary-text-color"])
        assertEquals("#141414", current.vars["primary-text-color"])
        assertEquals("3px", current.vars["ha-card-border-width"])
    }

    @Test
    fun switchingTheViewThemeKeepsTheAliasComputedAtTheProfile() {
        val page = paper(dark = false)
        val profile = page.show(null)
        val edge = page.show("Thick edge")
        val switched = page.show("Switch check")
        assertEquals(0xff113355.toInt(), switched.primaryTextColor)
        assertEquals("17,51,85", switched.vars["rgb-primary-text-color"])
        assertEquals("#7a2e0b", switched.vars["probe-alias"])
        assertEquals("#7a2e0b", edge.vars["probe-alias"])
        assertEquals("#7a2e0b", profile.vars["probe-alias"])
        assertEquals(0xff7a2e0b.toInt(), page.headerTheme().primaryTextColor)
        val restored = page.show(null)
        assertEquals(0xff7a2e0b.toInt(), restored.primaryTextColor)
        assertEquals("#7a2e0b", restored.vars["probe-alias"])
    }
}
