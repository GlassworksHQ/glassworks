/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GlanceBar
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Per-entity and card-level `show_state` on `picture-glance` cards (#3355). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureGlanceShowStateTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun makeCtx(store: EntityStore): VitroCardContext {
        val session = VitroSession(
            haBase = "http://homeassistant.local:8123",
            store = store,
            accessToken = { "test-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
        )
        return VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))
    }

    private fun layout(v: View, w: Int = 600, h: Int = 340) {
        activity.setContentView(v)
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST),
        )
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun allViews(root: View): List<View> = buildList {
        add(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) addAll(allViews(root.getChildAt(i)))
        }
    }

    private fun visibleTexts(root: View): List<String> = allViews(root)
        .filterIsInstance<TextView>()
        .filter { it.visibility == View.VISIBLE && !it.text.isNullOrEmpty() }
        .map { it.text.toString() }

    @Test
    fun theIconSpeaksTheConfiguredNameAndCurrentStateEvenWithNoVisibleStateLine() {
        val store = EntityStore()
        fun update(state: String) = store.putLocal(EntityState("light.desk", state, mapOf("friendly_name" to "Desk")))
        update("off")
        val json = """{"type":"picture-glance","image":"/local/a.png","entities":[{"entity":"light.desk","name":"Lamp"}]}"""
        val card = PictureCardView(makeCtx(store), LovelaceParser.parseCard(JSONObject(json)))
        layout(card)
        val button = allViews(card).single { it.isClickable && it.contentDescription == "Lamp : Off" }
        update("on")
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("Lamp : On", button.contentDescription)
        assertFalse("On" in visibleTexts(card))
    }

    @Test
    fun aBarTallerThanItsCardKeepsItsStateLine() {
        val store = EntityStore().apply { putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"))) }
        val json = """{"type": "picture-glance", "title": "A", "image": "/local/a.png", "aspect_ratio": "3:1", "show_state": true, "entities": ["light.desk"]}"""
        val card = PictureCardView(makeCtx(store), LovelaceParser.parseCard(JSONObject(json)))
        layout(card, w = 120)
        val bar = allViews(card).filterIsInstance<GlanceBar>().single()
        val state = allViews(card).filterIsInstance<TextView>().single { it.text.toString() == "On" }
        assertTrue("the card is lower than the bar: ${card.height} and ${bar.height}", card.height < bar.height)
        assertEquals("the bar ends with the card", card.height - card.paddingBottom, bar.bottom)
        var bottom = state.bottom
        var v = state.parent as View
        while (v !== bar) { bottom += v.top; v = v.parent as View }
        assertTrue("the state is in the bar: $bottom of ${bar.height}", bottom <= bar.height)
    }

    @Test
    fun cardLevelShowStateShowsFormattedStateEvenWhenEntitySetsFalse() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
            putLocal(EntityState("sensor.room_temp", "21.5", mapOf("friendly_name" to "Temp", "unit_of_measurement" to "°C")))
        }
        val card = PictureCardView(
            makeCtx(store),
            LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type": "picture-glance",
                        "title": "Office",
                        "image": "/local/office.png",
                        "show_state": true,
                        "entities": [
                            {"entity": "light.desk", "show_state": false},
                            "sensor.room_temp"
                        ]
                    }""",
                ),
            ),
        )
        layout(card)
        val texts = visibleTexts(card)
        assertTrue(texts.toString(), "Office" in texts)
        assertTrue(texts.toString(), "On" in texts)
        assertTrue(texts.toString(), "21.5\u00A0°C" in texts)
    }

    @Test
    fun perEntityShowStateShowsOnlySelectedEntityAndTopAlignsIcons() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp")))
            putLocal(EntityState("switch.fan", "off", mapOf("friendly_name" to "Fan")))
            putLocal(EntityState("sensor.temp", "20", mapOf("friendly_name" to "Temp", "unit_of_measurement" to "°C")))
        }
        val card = PictureCardView(
            makeCtx(store),
            LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type": "picture-glance",
                        "title": "Lounge",
                        "image": "/local/lounge.png",
                        "entities": [
                            "sensor.temp",
                            {"entity": "light.lamp", "show_state": true},
                            "switch.fan"
                        ]
                    }""",
                ),
            ),
        )
        layout(card)
        val texts = visibleTexts(card)
        assertEquals(listOf("Lounge", "On"), texts)

        val bar = allViews(card).filterIsInstance<GlanceBar>().single()
        val rows = (0 until bar.childCount).map { bar.getChildAt(it) }.filterIsInstance<LinearLayout>()
        assertEquals(2, rows.size)
        // Both icon rows start at the bar's top padding so icons align across rows.
        assertEquals(bar.paddingTop, rows[0].top)
        assertEquals(bar.paddingTop, rows[1].top)
        // Inside the toggle row, the wrapped icon (with state) and bare icon both start at top 0.
        assertEquals(2, rows[1].childCount)
        assertEquals(0, rows[1].getChildAt(0).top)
        assertEquals(0, rows[1].getChildAt(1).top)
        // The wrapped icon is taller than the bare 40px icon because of the 12px state line.
        assertTrue(rows[1].getChildAt(0).measuredHeight > rows[1].getChildAt(1).measuredHeight)
    }

    @Test
    fun attributeWithPrefixAndSuffixFormatsCleanlyAndHidesWhenEmptyOrMissing() {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "climate.living",
                    "heat",
                    mapOf("friendly_name" to "Living", "current_temperature" to 22.0, "empty_attr" to null),
                ),
            )
            markSnapshot(setOf("climate.living"))
        }
        val card = PictureCardView(
            makeCtx(store),
            LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type": "picture-glance",
                        "image": "/local/living.png",
                        "entities": [
                            {"entity": "climate.living", "show_state": true, "attribute": "current_temperature", "prefix": "~", "suffix": "°"},
                            {"entity": "climate.living", "show_state": true, "attribute": "empty_attr"},
                            {"entity": "sensor.missing", "show_state": true}
                        ]
                    }""",
                ),
            ),
        )
        layout(card)
        // Whole double 22.0 renders as "22", null attribute with no prefix/suffix stays hidden, missing entity hides state.
        assertEquals(listOf("~22°"), visibleTexts(card))
    }

    @Test
    fun showStateFalseCreatesNoExtraStateLabels() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp")))
        }
        val card = PictureCardView(
            makeCtx(store),
            LovelaceParser.parseCard(
                JSONObject(
                    """{
                        "type": "picture-glance",
                        "title": "Bedroom",
                        "image": "/local/bed.png",
                        "show_state": false,
                        "entities": ["light.lamp"]
                    }""",
                ),
            ),
        )
        layout(card)
        // Only the title TextView (caption) and stateCaption (not attached) — inside the card, only caption exists.
        val textViews = allViews(card).filterIsInstance<TextView>()
        assertEquals(1, textViews.size)
        assertEquals("Bedroom", textViews.single().text.toString())
    }

    @Test
    fun nativeOptionsClaimsBooleanShowStateAndRejectsNonBoolean() {
        val cardTrue = JSONObject("""{"type":"picture-glance","image":"/local/a.png","show_state":true,"entities":["light.a"]}""")
        val entityTrue = JSONObject("""{"type":"picture-glance","image":"/local/a.png","entities":[{"entity":"light.a","show_state":true,"attribute":"brightness","prefix":"","suffix":"%"}]}""")
        val badCard = JSONObject("""{"type":"picture-glance","image":"/local/a.png","show_state":"true","entities":["light.a"]}""")
        val badEntity = JSONObject("""{"type":"picture-glance","image":"/local/a.png","entities":[{"entity":"light.a","show_state":"yes"}]}""")
        assertTrue(NativeOptions.cardReasons("picture-glance", cardTrue).isEmpty())
        assertTrue(NativeOptions.cardReasons("picture-glance", entityTrue).isEmpty())
        assertFalse(NativeOptions.cardReasons("picture-glance", badCard).isEmpty())
        assertFalse(NativeOptions.cardReasons("picture-glance", badEntity).isEmpty())
    }
}
