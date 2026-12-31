/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.device.SlotClip
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** button-card with `styles.card: overflow: visible`, in a themed page whose cards each have a hardware layer: neither the layer nor the round outline may cut a field over the edge. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1200dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ButtonCardOverflowTest {
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private lateinit var view: VitroView

    @After fun close() { controller.close() }

    private fun settle() = repeat(4) {
        view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 960, 1200)
        view.viewTreeObserver.dispatchOnPreDraw()
        ShadowLooper.idleMainLooper(300, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** The card in a page, the second of two so that there's something over it. */
    private fun show(cardStyle: String, state: String = ""): CardSurface {
        val field = """[{"position": "absolute"}, {"top": "-12px"}, {"left": "0"}, {"padding": "4px 8px"}, {"background-color": "red"}]"""
        val card = """{"type": "custom:button-card", "entity": "light.a", "name": "N", "custom_fields": {"f": "F"}, "styles": {"card": [{"height": "80px"}$cardStyle], "custom_fields": {"f": $field}}$state}"""
        view = VitroView(controller.get(), store, 0xFF000000.toInt()).apply {
            useTestSession(haBase = "http://homeassistant.local:8123")
            holdFirstBuildForStatesMs = 0
            layerPool.cardLayers = LayerPool.CardLayers.ALL
            setThemes(ThemeCatalog("t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(mapOf("ha-card-border-radius" to "18px", "ha-card-background" to "rgb(30, 44, 66)")))))
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "masonry", "cards": [{"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.a"}, $card]}]}]}""")), null)
        }
        controller.get().setContentView(view)
        settle()
        return generateSequence(field() as View) { it.parent as? View }.filterIsInstance<CardSurface>().first()
    }

    private fun field() = ParityViews.all(view).filterIsInstance<TextView>().single { it.text.toString() == "F" }
    private fun layers(card: View) = generateSequence(card) { it.parent as? View }.takeWhile { it !== view }.count { it.layerType == View.LAYER_TYPE_HARDWARE }
    private fun shown() = SlotClip.visibleRect(field(), view)?.height() ?: 0

    private val picture = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="

    @Test fun nothingCutsWhatIsOverTheEdge() {
        for (look in listOf(
            "", """, {"border-radius": "20px 4px 20px 4px"}""", """, {"box-shadow": "inset 0 0 6px red"}""", """, {"border": "2px solid red"}""",
            """, {"background-image": "url($picture)"}""", """, {"background-image": "url($picture)"}, {"border": "2px solid red"}""",
        )) {
            val card = show(""", {"overflow": "visible"}$look""")
            assertFalse("$look: its outline", card.clipToOutline)
            assertEquals("$look: a layer that cuts it", 0, layers(card))
            assertEquals("$look: all of the field shows", field().height, shown())
        }
    }

    @Test fun aCardThatHidesItKeepsItsLayer() {
        val card = show("")
        assertEquals(1, layers(card))
        assertTrue("the outline clips the field at the corner", card.clipToOutline)
        assertFalse(card.contentSpills)
    }

    @Test fun aStateTakesItOffAgain() {
        val card = show("", """, "state": [{"value": "on", "styles": {"card": [{"overflow": "visible"}]}}]""")
        repeat(2) {
            assertEquals("on: no layer", 0, layers(card))
            store.putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "Lamp")))
            settle()
            assertEquals("off: its layer again", 1, layers(card))
            assertTrue(card.clipToOutline)
            store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp")))
            settle()
        }
    }
}
