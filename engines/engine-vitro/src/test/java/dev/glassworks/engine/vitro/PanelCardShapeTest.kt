/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import dev.glassworks.engine.vitro.cards.ModCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.forPanel
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelCardShapeTest {
    private val light = """{"type":"custom:mushroom-light-card","entity":"light.lounge","show_brightness_control":true}"""
    private val entity = """{"type":"custom:mushroom-entity-card","entity":"light.lounge"}"""
    private val stack = """{"type":"vertical-stack","cards":[$light,{"type":"grid","columns":1,"cards":[$entity]}]}"""

    private fun cards(root: String, type: String = "panel", page: Map<String, String> = emptyMap()): List<CardSurface> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply { putLocal(EntityState("light.lounge", "on", mapOf("brightness" to 150))) }
        val view = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            val tint = ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#006655"))
            val frame = ThemeCatalog.ThemeDefinition(mapOf("ha-card-border-width" to "2px", "ha-card-border-radius" to "4px"))
            val themes = mapOf("Tint" to tint, "Frame" to frame, "Page" to ThemeCatalog.ThemeDefinition(page))
            setThemes(ThemeCatalog(defaultTheme = "Page", themes = themes))
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"$type","cards":[$root]}]}""")), null)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return ParityViews.all(view).filterIsInstance<CardSurface>().filterNot { it is ModCardView }.toList()
    }

    private fun assertShape(card: CardSurface, radius: Float, border: Int) {
        assertEquals(radius, (card.background as GradientDrawable).cornerRadius, 0.01f)
        assertArrayEquals(IntArray(4) { border }, card.drawnBorderSides)
    }

    @Test fun modCardPanelKeepsNestedMushroomCardsSquareAndBorderless() {
        val wrapped = """{"type":"custom:mod-card","card":$stack}"""
        val panel = cards(wrapped)
        assertEquals(2, panel.size)
        panel.forEach { assertShape(it, 0f, 0) }
        val masonry = cards(wrapped, "masonry")
        assertEquals(2, masonry.size)
        masonry.forEach { assertShape(it, 18f, 1) }
    }

    @Test fun onlyTheDirectPanelStackRestoresTheUsualCardShape() {
        for (type in listOf("grid", "horizontal-stack", "vertical-stack")) {
            val root = """{"type":"$type","cards":[$entity]}"""
            assertShape(cards(root).single(), 18f, 1)
        }
        assertShape(cards(entity).single(), 0f, 0)
    }

    @Test fun aConditionalDoesNotForwardPanelLayoutToItsStack() {
        val nested = cards("""{"type":"conditional","conditions":[],"card":$stack}""")
        assertEquals(2, nested.size)
        nested.forEach { assertShape(it, 0f, 0) }
    }

    @Test fun theFrontendHandlesAnEntityFilterThatForwardsPanelLayoutToAStack() {
        fun reason(inner: String): String? {
            val filter = """{"type":"entity-filter","entities":["light.lounge"],"state_filter":["on"],"card":$inner}"""
            return WebFallback.viewReason(LovelaceParser.parseView(0, JSONObject("""{"type":"panel","cards":[$filter]}""")))
        }
        assertNull(reason("""{"type":"entities"}"""))
        for (type in listOf("grid", "horizontal-stack", "vertical-stack")) {
            assertNotNull(type, reason("""{"type":"$type","cards":[$entity]}"""))
        }
    }

    @Test fun onlyTheDirectStackRestoresThePageShadow() {
        val page = mapOf("ha-card-box-shadow" to "0px 2px 6px #000")
        val wrapped = """{"type":"custom:mod-card","card":$stack}"""
        assertEquals(7.5f, cards(stack, page = page).first().elevation, 0.01f)
        assertEquals(0f, cards(wrapped, page = page).first().elevation, 0.01f)
    }

    @Test fun thePanelRadiusUsesTheWholeCalculatedThemeLength() {
        val page = mapOf("corner" to "2px", "ha-border-radius-square" to "calc(var(--corner) + 4px)")
        val wrapped = """{"type":"custom:mod-card","card":$entity}"""
        assertShape(cards(wrapped, page = page).single(), 9f, 0)
        val relative = mapOf("ha-border-radius-square" to "calc(1rem - 2px)")
        assertShape(cards(wrapped, page = relative).single(), 18f, 0)
    }

    @Test fun aColorThemeOnTheChildKeepsThePanelShape() {
        val tinted = """{"type":"button","theme":"Tint","entity":"light.lounge"}"""
        assertShape(cards("""{"type":"custom:mod-card","card":$tinted}""").single(), 0f, 0)
    }

    @Test fun theChildThemeCanExplicitlySetItsOwnBorderAndRadius() {
        val framed = """{"type":"button","theme":"Frame","entity":"light.lounge"}"""
        assertShape(cards("""{"type":"custom:mod-card","card":$framed}""").single(), 6f, 3)
    }

    @Test fun theStacksRadiusVariableReachesItsCards() {
        val root = """{"type":"vertical-stack","card_mod":{"style":":host { --ha-card-border-radius: 20px 4px; }"},"cards":[$entity]}"""
        val child = cards(root, "masonry").single()
        assertArrayEquals(floatArrayOf(20f, 20f, 4f, 4f, 20f, 20f, 4f, 4f),
            child.surfaceCorners!!.css.radii(200f, 100f, 1f), 0.01f)
    }

    /** A button, an entity card, a tile and a Mushroom card with [theme] in a stack whose card_mod sets a radius of 2 px, on a page whose theme sets 8 px. */
    private fun themed(theme: String): List<CardSurface> {
        val inner = listOf("button", "entity", "tile", "custom:mushroom-entity-card").joinToString { """{"type":"$it","theme":"$theme","entity":"light.lounge"}""" }
        val stack = """{"type":"vertical-stack","card_mod":{"style":":host { --ha-card-border-radius: 2px }"},"cards":[$inner]}"""
        return cards(stack, "masonry", mapOf("ha-card-border-radius" to "8px"))
    }

    private fun radii(cards: List<CardSurface>) = cards.map { (it.background as GradientDrawable).cornerRadius / 1.5f }

    /** Home Assistant sets a card's theme on the card itself, and only some cards take one (applyThemesOnElement). */
    @Test fun aCardsOwnThemeWinsOverTheCardModAroundItIfTheCardTakesOne() {
        assertEquals("the theme sets a radius", listOf(4f, 4f, 2f, 2f), radii(themed("Frame")))
        assertEquals("it sets none", listOf(2f, 2f, 2f, 2f), radii(themed("Tint")))
        assertEquals("the page's own theme, named again", listOf(8f, 8f, 2f, 2f), radii(themed("Page")))
    }

    @Test fun nearerCardModPropertiesWinOverThePanelDefaults() {
        val wrapper = """{"type":"custom:mod-card","card":$entity,
            "card_mod":{"style":"ha-card { --ha-card-border-radius: 6px; --ha-card-border-width: 2px; }"}}"""
        assertShape(cards(wrapper).single(), 9f, 3)
        val styled = """{"type":"custom:mushroom-entity-card","entity":"light.lounge",
            "card_mod":{"style":"ha-card { border-radius: 8px; border: 2px solid red; }"}}"""
        assertShape(cards(styled).single(), 12f, 3)
    }

    @Test
    fun panelIslandInheritsZeroBorderWidthUnlessTheEnclosingCardOverridesIt() {
        val ctx = testContext(Robolectric.buildActivity(Activity::class.java).setup().get())
        fun css(inherited: Map<String, String>) =
            WebIslandCardView.themeCss(ctx, fillViewport = false, inherited = inherited)
        val zero = "--ha-card-border-width: 0;"
        assertFalse(css(ctx.cardVars).contains(zero))
        ctx.viewType = "panel"
        // mod-card-panel-shape: Mushroom subtracts this width on each side. With the 1px
        // fallback its 112px light card shrinks to 110px, moving Loft up 3 device px at hdpi.
        val panel = ctx.forPanel("custom:mod-card")
        val inherited = css(panel.cardVars)
        assertTrue(inherited.contains(zero))
        assertTrue(inherited.contains("--ha-card-border-radius: 0;"))
        assertTrue(inherited.contains("--ha-card-box-shadow: none;"))
        assertFalse(css(ctx.forPanel("grid").cardVars).contains(zero))
        val override = css(panel.cardVars + ("ha-card-border-width" to "2px"))
        assertTrue(override.contains("--ha-card-border-width: 2px;"))
        assertFalse(override.contains(zero))
    }
}
