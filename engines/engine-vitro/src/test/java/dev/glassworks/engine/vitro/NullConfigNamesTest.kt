/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.LegacyWeatherCardView
import dev.glassworks.engine.vitro.cards.MiniGraphConfig
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * #1659's remaining sites: a `name:`, `icon:` or `title:` left empty in YAML (JSON null, which Android's org.json reads
 * as the text "null") in the cards #1739 and #1746 didn't reach. Each draws as HA does: as the key left out where HA's
 * check is truthy, and as an empty title where it's `!== undefined` (the clock card's).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h600dp-land-mdpi")
class NullConfigNamesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun forget() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** [json] with every object, at every depth, reading a JSON null as Android's org.json does. */
    private fun android(json: String): JSONObject = deep(JSONObject(json)) as JSONObject

    private fun deep(v: Any?): Any? = when (v) {
        is JSONObject -> AndroidJson().also { o -> v.keys().forEach { k -> o.put(k, deep(v.get(k))) } }
        is JSONArray -> JSONArray().also { a -> for (i in 0 until v.length()) a.put(deep(v.get(i))) }
        else -> v
    }

    private fun card(json: String) = CardConfig(JSONObject(json).getString("type"), android(json))

    private fun lay(v: View, w: Int = 400): View {
        activity.setContentView(v)
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
        return v
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** What a card shows: its texts, its icons, and what it reads out. */
    private fun drawn(v: View): List<String> = all(v).mapNotNull {
        when {
            it.visibility != View.VISIBLE -> null
            it is TextView -> "text ${it.text}"
            it is MdiIconView -> "icon ${it.icon}"
            else -> it.contentDescription?.let { d -> "says $d" }
        }
    }

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any>) = store.putLocal(EntityState(id, state, mapOf(*attrs)))

    @Test fun aClockTitleLeftEmptyIsAnEmptyTitleAsHasIs() {
        // HA renders `.time-title` when `title !== undefined`, and Lit draws a null as nothing: an empty title.
        val empty = drawn(lay(ClockCardView(ctx(), card("""{"type": "clock", "title": ""}"""))))
        val nul = drawn(lay(ClockCardView(ctx(), card("""{"type": "clock", "title": null}"""))))
        assertTrue(nul.toString(), nul.none { "null" in it })
        assertEquals(empty, nul)
    }

    @Test fun anIframeTitleLeftEmptyIsNoHeader() {
        val absent = drawn(lay(IframeCardView(ctx(), card("""{"type": "iframe", "url": "https://example.com/"}"""))))
        val nul = drawn(lay(IframeCardView(ctx(), card("""{"type": "iframe", "url": "https://example.com/", "title": null}"""))))
        assertTrue(nul.toString(), nul.none { "null" in it })
        assertEquals(absent, nul)
    }

    @Test fun aWeatherCardsNameLeftEmptyIsNoTitle() {
        put("weather.home", "sunny", "temperature" to 21.0, "friendly_name" to "Home")
        val absent = drawn(lay(LegacyWeatherCardView(ctx(), card("""{"type": "custom:weather-card", "entity": "weather.home"}"""))))
        val nul = drawn(lay(LegacyWeatherCardView(ctx(), card("""{"type": "custom:weather-card", "entity": "weather.home", "name": null}"""))))
        assertTrue(nul.toString(), nul.none { "null" in it })
        assertEquals(absent, nul)
    }

    @Test fun aBubbleCardsNameAndIconLeftEmptyAreLeftOut() {
        put("light.desk", "on", "friendly_name" to "Desk")
        for (type in listOf("button", "separator")) {
            val absent = drawn(lay(BubbleCardView(ctx(), card("""{"type": "custom:bubble-card", "card_type": "$type", "entity": "light.desk"}"""))))
            val nul = drawn(lay(BubbleCardView(ctx(), card("""{"type": "custom:bubble-card", "card_type": "$type", "entity": "light.desk", "name": null, "icon": null}"""))))
            assertTrue("$type: $nul", nul.none { "null" in it })
            assertEquals(type, absent, nul)
        }
    }

    @Test fun aMushroomChipsNameAndIconLeftEmptyAreLeftOut() {
        put("light.desk", "on", "friendly_name" to "Desk")
        val chips = { extra: String ->
            """{"type": "custom:mushroom-chips-card", "chips": [
              {"type": "entity", "entity": "light.desk", "content_info": "name"$extra},
              {"type": "action"$extra},
              {"type": "template", "content": "Hi"$extra}]}"""
        }
        val absent = drawn(lay(MushroomChipsCardView(ctx(), card(chips("")))))
        val nul = drawn(lay(MushroomChipsCardView(ctx(), card(chips(""", "name": null, "icon": null""")))))
        assertTrue(nul.toString(), nul.none { "null" in it })
        assertEquals(absent, nul)
    }

    @Test fun aMiniGraphsNameAndIconLeftEmptyAreNone() {
        val config = MiniGraphConfig(android("""{"type": "custom:mini-graph-card", "entities": ["sensor.t"], "name": null, "icon": null}"""))
        assertNull(config.name)
        assertNull(config.icon)
    }
}
