/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.drawsShadow
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * What a card in a theme with a wide shadow costs to draw. On an NSPanel (Android 8.1), which can't show that shadow, each see-through
 * card lost its layer for it all the same, and clipped its content to a path on every frame.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], application = Application::class, qualifiers = "w960dp-h1200dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardLayerInAShadowThemeTest {
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private lateinit var view: VitroView

    @After fun close() { controller.close() }

    private class Clips : Canvas(Bitmap.createBitmap(960, 1200, Bitmap.Config.ARGB_8888)) {
        var paths = 0
        override fun clipPath(path: Path): Boolean { paths++; return super.clipPath(path) }
    }

    private val three = """{"type":"masonry","cards":[{"type":"tile","entity":"light.a"},
        {"type":"markdown","content":"Bins"},{"type":"picture","image":"data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="}]}"""

    private fun cards(fill: String, shown: String = three): List<CardSurface> {
        val shadow = "0 14px 38px rgba(0,0,0,0.34), 0 2px 10px rgba(0,0,0,0.24)"
        val theme = mapOf("ha-card-background" to fill, "ha-card-box-shadow" to shadow, "ha-card-border-width" to "1px", "ha-card-border-color" to "rgba(234,235,238,0.22)", "ha-card-border-radius" to "18px")
        view = VitroView(controller.get(), store, 0xFF000000.toInt()).apply {
            useTestSession(haBase = "http://homeassistant.local:8123")
            holdFirstBuildForStatesMs = 0
            layerPool.cardLayers = LayerPool.CardLayers.ALL
            setThemes(ThemeCatalog("t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(theme))))
            // The picture reaches the card's corners.
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$shown]}""")), null)
        }
        controller.get().setContentView(view)
        settle()
        return tiles().also { if (shown == three) assertEquals(3, it.size) }
    }

    private fun tiles() = ParityViews.all(view).filterIsInstance<CardSurface>().toList()

    private fun settle() {
        repeat(4) {
            view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 1200)
            ShadowLooper.idleMainLooper(300, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }

    @Test fun aSeeThroughCardHasItsLayerAndNoPathToClipTo() {
        val cards = cards("transparent")
        assertEquals("each card's layer", List(3) { View.LAYER_TYPE_HARDWARE }, cards.map { it.layerType })
        assertEquals("paths clipped to as the page is drawn", 0, Clips().also(view::draw).paths)
        assertTrue("the picture stays in the card's corners, by its outline", cards.last().clipToOutline)
    }

    /** A card_mod template fills a card while it's shown, and takes the fill away again. */
    @Test fun aCardThatIsFilledLaterGivesItsLayerUp() {
        val card = cards("transparent").first()
        repeat(2) {
            card.applyStyleCss("ha-card { background: rgb(30, 44, 66); }")
            assertTrue("Android's shadow, past its edges", card.elevation > 0f)
            assertEquals("so no layer that cuts it", View.LAYER_TYPE_NONE, card.layerType)
            card.applyStyleCss("ha-card { background: transparent; }")
            assertEquals(0f, card.elevation, 0f)
            assertEquals("and its layer again", View.LAYER_TYPE_HARDWARE, card.layerType)
        }
    }

    /**
     * A stack of a set height isn't laid out anew for a card that's made later, as auto-entities does for a new match: the card says itself
     * that its shadow is past the edges.
     */
    @Test fun aFilledCardThatComesLaterTakesTheStacksLayerOff() {
        val first = cards("transparent", """{"type":"sections","sections":[{"cards":[{"type":"vertical-stack","grid_options":{"rows":6},"cards":[{"type":"tile","entity":"light.a"}]}]}]}""").single()
        fun layers() = generateSequence(first as View) { it.parent as? View }.takeWhile { it !== view }.count { it.layerType == View.LAYER_TYPE_HARDWARE }
        assertEquals("the stack's layer", 1, layers())
        val filled = LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.a","card_mod":{"style":"ha-card { background: rgb(30, 44, 66); }"}}"""))
        val late = TileCardView(testContext(controller.get(), store = store, theme = first.cardScope.theme), filled).apply { applyCardMod(filled) }
        assertTrue("Android's shadow, before it's anywhere", late.elevation > 0f)
        (first.parent as ViewGroup).addView(late)
        settle()
        assertEquals("none that cuts the new card's shadow", 0, layers())
        late.applyStyleCss("ha-card { background: transparent; }")
        assertEquals("and again once it has none", 1, layers())
    }

    /**
     * From Android 9 the shadow shows. What the cards stand on draws it, so they keep their layers. One that lies on another draws its
     * own: a layer or the outline would cut it, so it has neither, and only the content that reaches the corners is clipped.
     */
    @Config(sdk = [28])
    @Test fun whereTheShadowShowsItStaysWhole() {
        val cards = cards("transparent")
        assertTrue("none draws its own", cards.none { it.drawsShadow || it.elevation > 0f })
        assertEquals("each card's layer", List(3) { View.LAYER_TYPE_HARDWARE }, cards.map { it.layerType })
        val (first, _, picture) = cards
        fun at(c: View) = Rect(0, 0, c.width, c.height).also { view.offsetDescendantRectToMyCoords(c, it) }
        picture.translationX = (at(first).left - at(picture).left).toFloat()
        picture.translationY = (at(first).top - at(picture).top).toFloat()
        settle()
        assertTrue("on another, it draws its own", picture.drawsShadow)
        assertEquals("no layer", View.LAYER_TYPE_NONE, picture.layerType)
        // A card settles it as it's drawn.
        view.draw(Clips())
        assertTrue("nor an outline to cut it", !picture.clipToOutline)
        assertEquals("the others as before", List(2) { View.LAYER_TYPE_HARDWARE }, cards.take(2).map { it.layerType })
    }

    /** An elevation is drawn past the card's edges: a layer would cut it. */
    @Test fun aFilledCardKeepsItsShadowAndHasNoLayer() {
        val cards = cards("rgb(30, 44, 66)")
        assertTrue(cards.all { it.elevation > 0f })
        assertEquals(List(3) { View.LAYER_TYPE_NONE }, cards.map { it.layerType })
    }
}
