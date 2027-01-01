/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClimateTargets
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MushroomAlarmControlPanelCardView
import dev.glassworks.engine.vitro.cards.MushroomCoverCardView
import dev.glassworks.engine.vitro.cards.MushroomEntityCardView
import dev.glassworks.engine.vitro.cards.MushroomLockCardView
import dev.glassworks.engine.vitro.cards.MushroomVacuumCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.i18n.Language
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What Vitro says itself, on screen and to TalkBack, is in the panel's language: HA's word where it has one, else ours (#4470). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroWordsLanguageTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @Before fun german() {
        Language.setProfile("de")
        HaText.install("de", mapOf(
            "ui.notification_toast.connection_lost" to "Verbindung getrennt. Wird erneut verbunden …",
            "ui.card.common.entity_not_found" to "Entität nicht gefunden",
            "ui.card.media_player.media_next_track" to "Nächster Titel",
            "ui.card.media_player.media_pause" to "Pause",
            "ui.card.lock.lock" to "Verriegeln",
            "ui.card.alarm_control_panel.arm_home" to "Aktivieren (Zuhause)",
            "ui.card.alarm_control_panel.arm_away" to "Aktivieren (Abwesend)",
            "ui.card.alarm_control_panel.arm_night" to "Aktivieren (Nacht)",
            "ui.card.alarm_control_panel.arm_vacation" to "Aktivieren (Urlaub)",
            "ui.card.alarm_control_panel.arm_custom_bypass" to "Aktivieren (Mit Bypass)",
            "ui.dialogs.more_info_control.vacuum.locate" to "Lokalisieren",
        ))
    }

    @After fun back() {
        Language.reset()
        HaText.reset()
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    /** What the card [json] shows and says, with [states]. */
    private fun said(json: String, card: (VitroCardContext, CardConfig) -> View, vararg states: EntityState): List<String> {
        val store = EntityStore().apply {
            states.forEach(::putLocal)
            // Home Assistant has answered for the card's entity: one without a state doesn't exist.
            val owner = Any()
            resetSnapshot(owner)
            markSnapshot(setOf(JSONObject(json).getString("entity")), owner)
            states.forEach(::putLocal)
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), haConfig = { JSONObject("""{"unit_system": {"temperature": "°C"}}""") },
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        return all(card(ctx, LovelaceParser.parseCard(JSONObject(json))).also(activity::setContentView))
            .flatMap { listOfNotNull(it.contentDescription, (it as? TextView)?.text) }.map { it.toString() }
    }

    private fun assertSays(texts: List<String>, vararg wanted: String) =
        assertEquals(wanted.toList(), wanted.filter { it in texts }.ifEmpty { texts })

    @Test fun theLostConnectionIsInHomeAssistantsWords() {
        var banner: String? = null
        DashboardEntities(
            main = Handler(Looper.getMainLooper()), client = { null }, disposed = { false }, sidebarEntities = { emptySet() },
            isAttached = { false }, postOnAnimation = {}, setAwaitingOtherViews = { _, _ -> }, connectionBanner = { banner = it },
        ).onDisconnected()
        assertEquals("Verbindung getrennt. Wird erneut verbunden …", banner)
    }

    @Test fun theThermostatsButtonsAndHandles() {
        assertEquals("Temperatur erhöhen", ThermostatCardView.stepperLabel(1, null))
        assertEquals("Untere Soll-Temperatur", ClimateTargets.lowName)
        assertEquals("Obere Soll-Temperatur", ClimateTargets.highName)
    }

    @Test fun theAlarmsButtons() {
        fun arm() = said("""{"type":"custom:mushroom-alarm-control-panel-card","entity":"alarm_control_panel.x","states":["armed_home","armed_away","armed_night","armed_vacation","armed_custom_bypass"]}""",
            ::MushroomAlarmControlPanelCardView, EntityState("alarm_control_panel.x", "disarmed", emptyMap()))
        assertSays(arm(), "Aktivieren (Zuhause)", "Aktivieren (Abwesend)", "Aktivieren (Nacht)", "Aktivieren (Urlaub)", "Aktivieren (Mit Bypass)")
        Language.setProfile("en")
        HaText.install("en", mapOf("ui.card.alarm_control_panel.arm_home" to "Arm home", "ui.card.alarm_control_panel.arm_custom_bypass" to "Custom bypass"))
        assertSays(arm(), "Arm home", "Arm away", "Arm night", "Arm vacation", "Arm custom bypass")
    }

    @Test fun mushroomsButtons() {
        val controls = 1 or 2 or 8 // open, close, stop
        assertSays(said("""{"type":"custom:mushroom-cover-card","entity":"cover.x","show_buttons_control":true}""", ::MushroomCoverCardView,
            EntityState("cover.x", "open", mapOf("supported_features" to controls))), "Öffnen", "Stoppen", "Schließen")
        assertSays(said("""{"type":"custom:mushroom-lock-card","entity":"lock.x"}""", ::MushroomLockCardView, EntityState("lock.x", "unlocked", emptyMap())), "Verriegeln")
        assertSays(said("""{"type":"custom:mushroom-vacuum-card","entity":"vacuum.x","commands":["locate","on_off"]}""", ::MushroomVacuumCardView,
            EntityState("vacuum.x", "docked", mapOf("supported_features" to (512 or 1)))), "Lokalisieren", "Ein/Aus")
        assertSays(said("""{"type":"custom:mushroom-entity-card","entity":"sensor.gone"}""", ::MushroomEntityCardView), "Entität nicht gefunden")
    }

    @Test fun theMiniMediaPlayersButtons() = assertSays(
        said("""{"type":"custom:mini-media-player","entity":"media_player.x"}""", ::MiniMediaPlayerCardView,
            EntityState("media_player.x", "playing", mapOf("supported_features" to 0xFFFF, "volume_level" to 0.3))),
        "Nächster Titel", "Pause", "Ein/Aus")
}
