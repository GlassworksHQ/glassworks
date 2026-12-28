/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.MoreInfoRoute
import dev.glassworks.engine.vitro.data.EntityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which More Info dialogs the sheet draws, and which go to HA's frontend because the sheet can't draw them as HA does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MoreInfoRouteTest {
    private fun s(id: String, vararg attrs: Pair<String, Any?>) = EntityState(id, "on", attrs.toMap())

    private fun native(id: String, vararg attrs: Pair<String, Any?>) = assertNull(id, MoreInfoRoute.handOff(id, s(id, *attrs)))
    private fun web(id: String, vararg attrs: Pair<String, Any?>) = assertNotNull(id, MoreInfoRoute.handOff(id, s(id, *attrs)))

    @Test
    fun theDefaultDialogAndTheControlsTheSheetHasStayNative() {
        listOf("sensor.temp", "binary_sensor.door", "device_tracker.phone", "zone.home", "number.volume", "input_number.target",
            "light.desk", "cover.blind",
            "climate.hall", "lock.door", "select.mode", "input_select.mode", "scene.movie", "script.bed", "button.ring",
            "switch.plug", "fan.ceiling", "media_player.tv", "alarm_control_panel.home", "siren.hall",
        ).forEach { native(it) }
        // No state yet: decided by the domain.
        assertNull(MoreInfoRoute.handOff("sensor.temp", null))
    }

    @Test
    fun domainsWithADialogTheSheetDoesntDrawGoToHomeAssistant() {
        listOf("person.alex", "valve.main", "lawn_mower.lawn",
            "counter.visits", "input_datetime.alarm", "input_text.note", "text.label", "remote.tv", "sun.sun",
            "calendar.home", "group.all", "date.day", "time.at",
            "datetime.when", "image.map", "conversation.ha",
            // HA 2026.12's timer list.
            "timer_list.kitchen",
        ).forEach { web(it) }
        assertNotNull(MoreInfoRoute.handOff("person.alex", null))
    }

    @Test
    fun humidifierOffersPowerAndOptionalModesButNoUnknownControls() {
        val id = "humidifier.bedroom"
        native(id)
        native(id, "humidity" to 50)
        native(id, "supported_features" to 1)
        native(id, "supported_features" to 1, "available_modes" to listOf("auto", "sleep"))
        web(id, "supported_features" to 3)
        web(id, "supported_features" to 1, "available_modes" to listOf("auto", 4))
        web(id, "min_humidity" to 40, "max_humidity" to 20)
        web(id, "target_humidity_step" to 0)
        web(id, "custom_ui_more_info" to "custom-humidity")
    }

    @Test
    fun waterHeaterAcceptsItsFourBitsAndHandsOffUnknownControls() {
        val id = "water_heater.tank"
        native(id)
        native(id, "supported_features" to 15, "operation_list" to listOf("eco", "off"))
        native(id, "supported_features" to 1, "temperature" to 120, "min_temp" to 90, "max_temp" to 140)
        native(id, "supported_features" to 8, "temperature" to 120)
        web(id, "supported_features" to 1, "temperature" to 120)
        web(id, "supported_features" to 1, "temperature" to 120, "min_temp" to 90)
        web(id, "supported_features" to 1, "temperature" to 120, "max_temp" to 140)
        web(id, "supported_features" to 16)
        web(id, "supported_features" to 2, "operation_list" to listOf(1, "gas"))
        web(id, "supported_features" to 4, "away_mode" to "vacation")
        web(id, "custom_ui_more_info" to "custom-tank")
    }

    @Test
    fun climateHandsOffWritableTemperatureWithoutLimits() {
        val id = "climate.hall"
        native(id, "supported_features" to 1, "temperature" to 72, "min_temp" to 50, "max_temp" to 90)
        web(id, "supported_features" to 1, "temperature" to 72)
        web(id, "supported_features" to 1, "temperature" to 72, "min_temp" to 50)
        web(id, "supported_features" to 2, "target_temp_low" to 68, "target_temp_high" to 74)
    }

    @Test
    fun featuresTheSheetLeavesOutGoToHomeAssistant() {
        web("camera.door") // A still also has HA's zoom and fullscreen controls.
        // A vacuum's whole dialog is the sheet's, cleaning by area included (its child view, #1907).
        native("vacuum.robot", "supported_features" to (4 or 8 or 16 or 8192))
        native("vacuum.robot", "supported_features" to (8192 or 16384))
        // The backup switch reads the Supervisor's settings.
        native("update.fw", "supported_features" to (1 or 4 or 16))
        web("update.fw", "supported_features" to (1 or 8))
        // Only the More controls action hands off.
        native("siren.hall", "supported_features" to 31, "available_tones" to listOf("Chime"))
        // A group's members, listed under its control: the sheet's own since #1894 (MoreInfoMembers).
        native("light.kitchen", "entity_id" to listOf("light.a", "light.b"))
        native("light.kitchen", "group_entities" to listOf("light.a", "light.b"))
        native("scene.movie", "entity_id" to listOf("light.a", "switch.b"))
        // A custom more-info element.
        web("sensor.temp", "custom_ui_more_info" to "my-more-info")
    }

    @Test
    fun aWeatherEntitysDialogIsTheSheets() {
        for (features in listOf(0, 1, 2, 3, 4, 7)) {
            assertNull("$features", MoreInfoRoute.handOff("weather.home", EntityState("weather.home", "sunny", mapOf("supported_features" to features))))
        }
        assertNull(MoreInfoRoute.handOff("weather.home", null))
        web("weather.home", "custom_ui_more_info" to "my-more-info")
    }

    @Test
    fun anAutomationsDialogIsTheSheets() {
        for (state in listOf("on", "off", "unavailable")) assertNull(state, MoreInfoRoute.handOff("automation.porch", EntityState("automation.porch", state, emptyMap())))
        web("automation.porch", "custom_ui_more_info" to "my-more-info")
    }

    @Test
    fun aTimersDialogIsTheSheets() {
        // more-info-timer (MoreInfoTimerPresenter): every state, with or without a state yet.
        for (state in listOf("idle", "active", "paused", "unavailable")) {
            assertNull(state, MoreInfoRoute.handOff("timer.tea", EntityState("timer.tea", state, mapOf("duration" to "0:05:00"))))
        }
        assertNull(MoreInfoRoute.handOff("timer.tea", null))
        // What every dialog leaves to HA: a custom element. A group's members are the sheet's (#1894).
        web("timer.tea", "custom_ui_more_info" to "my-more-info")
        native("timer.all", "entity_id" to listOf("timer.a", "timer.b"))
    }

    @Test
    fun aCoversRedesignedDialogIsTheSheetsForEveryFeatureSet() {
        // Unknown versions use HA 2026.12's dialog (MoreInfoCoverView). MoreInfoCoverTest covers older releases.
        for (features in listOf(3, 11, 15, 240, 255, 4)) {
            for (deviceClass in listOf(null, "shade", "blind", "curtain", "garage", "gate", "awning", "shutter", "door", "window")) {
                for (state in listOf("open", "closed", "opening", "closing", "unavailable", "unknown")) {
                    val cover = EntityState("cover.c", state, mapOf("supported_features" to features, "device_class" to deviceClass, "current_position" to 40))
                    assertNull("$features $deviceClass $state", MoreInfoRoute.handOff("cover.c", cover))
                }
            }
        }
        assertNull(MoreInfoRoute.handOff("cover.c", null))
        // What still goes to HA for every domain does for a cover too: a custom element. Its group members are the
        // sheet's (#1894).
        native("cover.all", "entity_id" to listOf("cover.a", "cover.b"))
        web("cover.c", "custom_ui_more_info" to "my-more-info")
    }

    @Test
    fun aMediaPlayersDialogStaysNativeInEveryRelease() {
        // HA 2026.12's secondary Stop is drawn by the sheet itself (MediaControlCardView.secondaryStop), so a playing
        // player with Stop never leaves for HA's web dialog. PAUSE 1, STOP 4096, PLAY 16384.
        val playing = EntityState("media_player.tv", "playing", mapOf("supported_features" to (1 or 4096 or 16384)))
        assertNull(MoreInfoRoute.handOff("media_player.tv", playing))
    }

    @Test
    fun theSecondaryStopIsTheOneRemoveSecondaryStopTookOut() {
        fun s(state: String, features: Int, assumed: Boolean = false) =
            EntityState("media_player.tv", state, mapOf("supported_features" to features) + if (assumed) mapOf("assumed_state" to true) else emptyMap())
        val all = 1 or 4096 or 16384
        assertEquals(true, dev.glassworks.engine.vitro.cards.MediaControlCardView.secondaryStop(s("playing", all)))
        assertEquals(true, dev.glassworks.engine.vitro.cards.MediaControlCardView.secondaryStop(s("paused", all)))
        // No Stop, idle (no Stop offered), or an assumed-state player (Stop stays a main control): none.
        assertEquals(false, dev.glassworks.engine.vitro.cards.MediaControlCardView.secondaryStop(s("playing", 1 or 16384)))
        assertEquals(false, dev.glassworks.engine.vitro.cards.MediaControlCardView.secondaryStop(s("idle", all)))
        assertEquals(false, dev.glassworks.engine.vitro.cards.MediaControlCardView.secondaryStop(s("playing", all, assumed = true)))
        // Paused without Play or Pause: Stop is the main control, not a secondary one.
        assertEquals(false, dev.glassworks.engine.vitro.cards.MediaControlCardView.secondaryStop(s("paused", 4096)))
    }
}
