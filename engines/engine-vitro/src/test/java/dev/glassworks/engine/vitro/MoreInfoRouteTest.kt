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

    // HA 2026.11: the release whose cover dialog the sheet draws (2026.12 redrew it).
    private fun native(id: String, vararg attrs: Pair<String, Any?>) = assertNull(id, MoreInfoRoute.handOff(id, s(id, *attrs), "2026.11.3"))
    private fun web(id: String, vararg attrs: Pair<String, Any?>) = assertNotNull(id, MoreInfoRoute.handOff(id, s(id, *attrs)))

    @Test
    fun theDefaultDialogAndTheControlsTheSheetHasStayNative() {
        listOf("sensor.temp", "binary_sensor.door", "device_tracker.phone", "zone.home", "number.volume", "input_number.target",
            "light.desk", "cover.blind",
            "climate.hall", "lock.door", "select.mode", "input_select.mode", "scene.movie", "script.bed", "button.ring",
            "switch.plug", "fan.ceiling", "media_player.tv", "alarm_control_panel.home", "camera.door", "siren.hall",
        ).forEach { native(it) }
        // No state yet: decided by the domain.
        assertNull(MoreInfoRoute.handOff("sensor.temp", null))
    }

    @Test
    fun domainsWithADialogTheSheetDoesntDrawGoToHomeAssistant() {
        listOf("weather.home", "timer.tea", "person.alex", "water_heater.tank", "valve.main", "lawn_mower.lawn",
            "counter.visits", "input_datetime.alarm", "input_text.note", "text.label", "remote.tv", "sun.sun",
            "calendar.home", "group.all", "automation.night", "humidifier.bedroom", "date.day", "time.at",
            "datetime.when", "image.map", "conversation.ha",
            // HA 2026.12's timer list.
            "timer_list.kitchen",
        ).forEach { web(it) }
        assertNotNull(MoreInfoRoute.handOff("timer.tea", null))
    }

    @Test
    fun featuresTheSheetLeavesOutGoToHomeAssistant() {
        // Cleaning by area is a view of its own; the rest of the vacuum's dialog is the sheet's.
        native("vacuum.robot", "supported_features" to (4 or 8 or 16 or 8192))
        web("vacuum.robot", "supported_features" to (8192 or 16384))
        // The backup switch reads the Supervisor's settings.
        native("update.fw", "supported_features" to (1 or 4 or 16))
        web("update.fw", "supported_features" to (1 or 8))
        // A siren's tones, volume or duration ("More controls").
        web("siren.hall", "supported_features" to (3 or 4))
        // A group's members, listed under its control.
        web("light.kitchen", "entity_id" to listOf("light.a", "light.b"))
        // A custom more-info element.
        web("sensor.temp", "custom_ui_more_info" to "my-more-info")
    }

    @Test
    fun theCoverDialogFollowsTheReleaseHaRuns() {
        val blind = s("cover.blind", "supported_features" to 15)
        // Before 2026.12: the sheet's cover dialog is HA's.
        assertNull(MoreInfoRoute.handOff("cover.blind", blind, "2026.11.3"))
        // HA 2026.12 (its betas too) redrew it, and an unknown release counts as the newest.
        assertNotNull(MoreInfoRoute.handOff("cover.blind", blind, "2026.12.0b2"))
        assertNotNull(MoreInfoRoute.handOff("cover.blind", blind, "2027.1.0"))
        assertNotNull(MoreInfoRoute.handOff("cover.blind", blind, null))
    }

    @Test
    fun aMediaPlayersDialogStaysNativeInEveryRelease() {
        // HA 2026.12's secondary Stop is drawn by the sheet itself (MediaControlCardView.secondaryStop), so a playing
        // player with Stop never leaves for HA's web dialog. PAUSE 1, STOP 4096, PLAY 16384.
        val playing = EntityState("media_player.tv", "playing", mapOf("supported_features" to (1 or 4096 or 16384)))
        assertNull(MoreInfoRoute.handOff("media_player.tv", playing, "2026.11.3"))
        assertNull(MoreInfoRoute.handOff("media_player.tv", playing, "2026.12.0"))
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
