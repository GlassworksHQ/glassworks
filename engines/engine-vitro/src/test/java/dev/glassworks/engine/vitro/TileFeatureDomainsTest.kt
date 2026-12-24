/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Which entities each tile feature draws for: HA's `supports…CardFeatureFromState` (frontend 20260930.5, 20261028.8 and
 * 20261125.5). One on any other entity draws nothing, so no tap on it calls a service: `toggle` on a lock unlocked it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileFeatureDomainsTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = ArrayList<String>()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun feature(entity: String, json: String, card: String = "tile"): View? {
        val ctx = testContext(activity, session = testSession(store = store, callService = { d, s, _, _ -> calls += "$d.$s" }))
        val tile = TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "$card", "entity": "$entity", "features": [$json]}""")))
        activity.setContentView(FrameLayout(activity).apply { addView(tile, FrameLayout.LayoutParams(600, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        shadowOf(Looper.getMainLooper()).idle()
        return all(tile).firstOrNull { it.tag == "tile-feature:" + JSONObject(json).getString("type") }
    }

    /** Every attribute a feature asks of its entity, so that only its domain can be what's missing. */
    private val attributes = mapOf(
        "supported_features" to 0x1FFFF, "supported_color_modes" to listOf("color_temp", "hs"), "options" to listOf("a", "b"),
        "source_list" to listOf("HDMI 1", "Spotify"), "sound_mode_list" to listOf("Music", "Movie"), "effect_list" to listOf("a", "b"), "has_date" to true,
        "hvac_modes" to listOf("off", "heat"), "fan_modes" to listOf("a", "b"), "preset_modes" to listOf("a", "b"),
        "swing_modes" to listOf("a", "b"), "swing_horizontal_modes" to listOf("a", "b"), "temperature" to 20, "min_temp" to 7, "max_temp" to 35,
        "min" to 0, "max" to 10, "step" to 1,
    )

    @Test
    fun aFeatureDrawsOnlyForTheEntitiesHaDrawsItFor() {
        val drawn = mapOf(
            "toggle" to setOf("switch", "input_boolean", "light", "fan", "siren", "automation"),
            "light-brightness" to setOf("light"), "light-color" to setOf("light"), "light-color-temp" to setOf("light"),
            "light-color-favorites" to setOf("light"), "light-effect" to setOf("light"),
            "cover-open-close" to setOf("cover"), "cover-position" to setOf("cover"), "cover-tilt" to setOf("cover"),
            "cover-tilt-position" to setOf("cover"), "cover-position-favorite" to setOf("cover"), "cover-tilt-favorite" to setOf("cover"),
            "valve-open-close" to setOf("valve"), "valve-position" to setOf("valve"), "valve-position-favorite" to setOf("valve"),
            "lock-commands" to setOf("lock"),
            "alarm-modes" to setOf("alarm_control_panel"), "fan-speed" to setOf("fan"), "fan-direction" to setOf("fan"),
            "fan-oscillate" to setOf("fan"), "fan-preset-modes" to setOf("fan"), "vacuum-commands" to setOf("vacuum"),
            "select-options" to setOf("select", "input_select"), "numeric-input" to setOf("number", "input_number"),
            "target-temperature" to setOf("climate", "water_heater"), "climate-hvac-modes" to setOf("climate"),
            "climate-fan-modes" to setOf("climate"), "climate-preset-modes" to setOf("climate"), "climate-swing-modes" to setOf("climate"),
            "climate-swing-horizontal-modes" to setOf("climate"), "media-player-playback" to setOf("media_player"),
            "media-player-source" to setOf("media_player"), "media-player-sound-mode" to setOf("media_player"),
            "media-player-volume-buttons" to setOf("media_player"),
            "media-player-volume-slider" to setOf("media_player"),
            "area-controls" to emptySet(), "button" to setOf("button", "input_button", "scene", "script"),
            "counter-actions" to setOf("counter"), "timer-actions" to setOf("timer"), "update-actions" to setOf("update"),
            "lawn-mower-commands" to setOf("lawn_mower"), "vacuum-fan-speed" to setOf("vacuum"), "lock-open-door" to setOf("lock"),
            // `input_datetime` with a date: [attributes] has one.
            "date-set" to setOf("date", "datetime", "input_datetime"),
            "temperature-forecast" to setOf("weather"), "precipitation-forecast" to setOf("weather"),
        )
        val domains = drawn.values.flatten().toSet() + setOf("valve", "humidifier", "remote", "script", "scene", "button", "group", "lawn_mower", "sensor", "weather")
        for (domain in domains) store.putLocal(EntityState("$domain.a", if (domain == "lock") "locked" else "on", attributes))
        for ((type, wanted) in drawn) {
            assertEquals(type, wanted, domains.filterTo(HashSet()) { feature("$it.a", """{"type": "$type"}""")?.visibility == View.VISIBLE })
        }
    }

    @Test
    fun aToggleFeatureOnAnythingThatOpensSendsNothing() {
        for ((id, state) in listOf("lock.front" to "locked", "cover.garage" to "closed", "valve.water" to "closed", "alarm_control_panel.house" to "armed_away", "script.open_gate" to "off")) {
            store.putLocal(EntityState(id, state, attributes))
            for (card in listOf("tile", "custom:mushroom-template-card")) {
                val bar = feature(id, """{"type": "toggle"}""", card)
                bar?.let(::all).orEmpty().forEach { it.performClick() }
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("$id on $card", emptyList<String>(), calls)
                assertEquals("$id on $card", View.GONE, bar?.visibility)
            }
        }
    }

    @Test
    fun aToggleFeatureGoesWithItsEntity() {
        store.putLocal(EntityState("switch.kettle", "on", emptyMap()))
        store.markSnapshot(setOf("switch.kettle"))
        val holder = feature("switch.kettle", """{"type": "toggle"}""") as ViewGroup
        assertEquals(View.VISIBLE, holder.visibility)
        holder.getChildAt(0).performClick()
        assertEquals(listOf("switch.turn_off"), calls)
    }
}
