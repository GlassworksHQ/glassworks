/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.LegacyWeatherCardView
import dev.glassworks.engine.vitro.cards.MiniGraphConfig
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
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
class NullConfigNamesTest : NullConfigFixture() {
    /** What a card shows: its texts, its icons, and what it reads out. */
    private fun drawn(v: View): List<String> = all(v).mapNotNull {
        when {
            it.visibility != View.VISIBLE -> null
            it is TextView -> "text ${it.text}"
            it is MdiIconView -> "icon ${it.icon}"
            else -> it.contentDescription?.let { d -> "says $d" }
        }
    }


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

    @Test fun chipsWaitForTheirFirstStateAndDisappearWhenTheStoreClears() {
        val chips = MushroomChipsCardView(ctx(), card(
            """{"type":"custom:mushroom-chips-card","chips":[
                {"type":"entity","entity":"light.desk"},
                {"type":"weather","entity":"weather.home","show_temperature":true},
                {"type":"action"}]}""",
        ))
        lay(chips)
        val entity = chips.getChildAt(0)
        val weather = chips.getChildAt(1)
        val action = chips.getChildAt(2)
        for (chip in listOf(entity, weather)) {
            assertEquals(View.INVISIBLE, chip.visibility)
            assertEquals(0, chip.width)
            assertEquals(0, chip.height)
        }
        assertEquals(chips.paddingLeft + 16, action.left) // two 8 px flex gaps, even with both chips empty
        put("light.desk", "on")
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, entity.visibility)
        assertTrue(entity.width > 0 && entity.height > 0)
        assertEquals(View.INVISIBLE, weather.visibility)
        put("weather.home", "sunny", "temperature" to 21, "temperature_unit" to "°C")
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, weather.visibility)
        assertTrue("text 21 °C" in drawn(weather))
        store.clear()
        ShadowLooper.idleMainLooper()
        assertEquals(View.INVISIBLE, entity.visibility)
        assertEquals(View.INVISIBLE, weather.visibility)
        assertEquals(0, entity.width)
        assertEquals(0, entity.height)
    }

    @Test fun nullAndAbsentChipNamesUseTheDeviceAndRegistryNames() {
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"light.sunset","di":"lamp","np":"device","en":"Sunset"}]}"""))
        HaDisplay.applyDevices(JSONArray("""[{"id":"lamp","name":"Sunset Lamp"}]"""))
        put("light.sunset", "on")
        val chips = MushroomChipsCardView(ctx(), card(
            """{"type":"custom:mushroom-chips-card","chips":[
                {"type":"entity","entity":"light.sunset","content_info":"name"},
                {"type":"entity","entity":"light.sunset","content_info":"name","name":null},
                {"type":"entity","entity":"light.sunset","content_info":"name","name":""},
                {"type":"entity","entity":"light.sunset","content_info":"name","name":[]}]}""",
        ))
        lay(chips)
        fun labels(index: Int) = drawn(chips.getChildAt(index)).filter { it.startsWith("text ") }
        assertEquals(listOf("text Sunset Lamp Sunset"), labels(0))
        assertEquals(labels(0), labels(1))
        assertTrue(labels(2).isEmpty())
        assertTrue(labels(3).isEmpty())
    }

    @Test fun emptyNameWithDefaultContentStillShowsTheState() {
        put("light.desk", "on")
        val chips = MushroomChipsCardView(ctx(), card(
            """{"type":"custom:mushroom-chips-card","chips":[{"type":"entity","entity":"light.desk","name":""}]}""",
        ))
        assertTrue("text On" in drawn(lay(chips)))
    }

    @Test fun queuedClearCannotHideAReattachedChipWithFreshState() {
        put("light.desk", "off", "friendly_name" to "Old")
        val chips = MushroomChipsCardView(ctx(), card(
            """{"type":"custom:mushroom-chips-card","chips":[
                {"type":"entity","entity":"light.desk","content_info":"name"}]}""",
        ))
        val host = FrameLayout(activity)
        host.addView(chips)
        lay(host)
        val chip = chips.getChildAt(0)
        assertTrue("text Old" in drawn(chip))

        store.clear() // Queues a null state on the old subscription. Leave the main looper paused.
        host.removeView(chips)
        put("light.desk", "on", "friendly_name" to "New")
        host.addView(chips)
        assertEquals(View.VISIBLE, chip.visibility)
        assertTrue("text New" in drawn(chip))

        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, chip.visibility)
        assertTrue("text New" in drawn(chip))
    }

    private fun entityChip(content: String?, name: Any? = null): List<String> {
        put("light.desk", "on", "friendly_name" to "Desk")
        val chip = JSONObject().put("type", "entity").put("entity", "light.desk")
            .put("content_info", content ?: JSONObject.NULL).put("name", name)
        val config = card("""{"type":"custom:mushroom-chips-card","chips":[$chip]}""")
        return drawn(lay(MushroomChipsCardView(ctx(), config)))
    }

    @Test fun emptyContentInfoShowsOnlyTheIconWhileNullShowsTheState() {
        val iconOnly = entityChip("none")
        assertTrue(iconOnly.any { it.startsWith("icon ") })
        assertEquals(iconOnly, entityChip(""))
        assertEquals(entityChip("state"), entityChip(null))
        assertTrue(entityChip(null).any { it.startsWith("text ") })
    }

    @Test fun emptyChipNamesHideTheLabelWhileNullKeepsTheFriendlyName() {
        val iconOnly = entityChip("none")
        assertEquals(iconOnly, entityChip("name", ""))
        assertEquals(iconOnly, entityChip("name", JSONArray()))
        assertTrue("text Desk" in entityChip("name", JSONObject.NULL))
        assertTrue("text Reading" in entityChip("name", "Reading"))
    }

    @Test fun aMiniGraphsNameAndIconLeftEmptyAreNone() {
        val config = MiniGraphConfig(android("""{"type": "custom:mini-graph-card", "entities": ["sensor.t"], "name": null, "icon": null}"""))
        assertNull(config.name)
        assertNull(config.icon)
    }
}
