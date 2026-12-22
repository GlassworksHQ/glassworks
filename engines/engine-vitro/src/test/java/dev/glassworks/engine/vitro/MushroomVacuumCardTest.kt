/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.MushroomVacuumCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/** `custom:mushroom-vacuum-card`'s buttons as Mushroom 5.3.0 picks them (`controls/vacuum-commands-control.ts`, `VACUUM_BUTTONS`). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomVacuumCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store, callService = { d, s, data, _ -> calls += "$d.$s ${data?.opt("entity_id")}" }))
    }

    private fun put(state: String, features: Int?) {
        store.putLocal(EntityState("vacuum.robot", state, mapOf("friendly_name" to "Robot") + listOfNotNull(features?.let { "supported_features" to it })))
        idleMainLooper()
    }

    private fun card(commands: List<String> = ALL_REVERSED, extra: String = "") = MushroomVacuumCardView(ctx, LovelaceParser.parseCard(JSONObject(
        """{"type":"custom:mushroom-vacuum-card","entity":"vacuum.robot","commands":${commands.map { "\"$it\"" }}$extra}""",
    )))

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    /** The buttons on screen, in order, each its icon and whether it can be tapped. */
    private fun MushroomVacuumCardView.buttons(): List<FrameLayout> = all().filterIsInstance<FrameLayout>().filter { b ->
        b.contentDescription != null && b.childCount == 1 && b.getChildAt(0) is MdiIconView &&
            generateSequence(b as View) { it.parent as? View }.takeWhile { it !== this }.all { it.visibility == View.VISIBLE }
    }
    private fun MushroomVacuumCardView.icons() = buttons().map { (it.getChildAt(0) as MdiIconView).icon.removePrefix("mdi:") }
    private fun MushroomVacuumCardView.dead() = buttons().filter { !it.isEnabled }.map { (it.getChildAt(0) as MdiIconView).icon.removePrefix("mdi:") }

    private fun MushroomVacuumCardView.tap(icon: String): List<String> {
        calls.clear()
        buttons().single { (it.getChildAt(0) as MdiIconView).icon == "mdi:$icon" }.performClick()
        idleMainLooper()
        return calls.toList()
    }

    @Test fun theButtonsComeInMushroomsOrderWhateverTheConfigs() {
        put("docked", EVERYTHING)
        assertEquals(listOf("power", "play", "stop", "target-variant", "map-marker", "home-map-marker"), card().icons())
        assertEquals(listOf("play", "home-map-marker"), card(listOf("return_home", "start_pause")).icons())
        assertEquals("beside the info too", listOf("play", "home-map-marker"), card(listOf("return_home", "start_pause"), ""","layout":"horizontal"""").icons())
        assertEquals("a command twice is one button", listOf("stop"), card(listOf("stop", "stop")).icons())
    }

    @Test fun aVacuumWithoutACommandHasNoButtonForIt() {
        val card = card()
        for ((features, icons) in listOf(
            START or PAUSE or RETURN_HOME to listOf("play", "home-map-marker"),
            STOP or LOCATE to listOf("stop", "map-marker"),
            TURN_ON to listOf("power"),
            // Turning off is all it can do, and it's docked: nothing to show, and no row for it.
            TURN_OFF to emptyList(),
            0 to emptyList(),
            null to emptyList(),
        )) {
            put("docked", features)
            assertEquals("$features", icons, card.icons())
        }
    }

    @Test fun powerStartAndPauseFollowTheState() {
        val card = card(listOf("start_pause", "on_off"))
        put("docked", EVERYTHING)
        assertEquals(listOf("vacuum.turn_on vacuum.robot"), card.tap("power"))
        assertEquals(listOf("vacuum.start vacuum.robot"), card.tap("play"))
        put("cleaning", EVERYTHING)
        assertEquals(listOf("power", "pause"), card.icons())
        assertEquals(listOf("vacuum.turn_off vacuum.robot"), card.tap("power"))
        assertEquals(listOf("vacuum.pause vacuum.robot"), card.tap("pause"))
        // Paused counts as off for the power button (Mushroom's isActive), an error doesn't.
        put("paused", EVERYTHING)
        assertEquals(listOf("vacuum.turn_on vacuum.robot"), card.tap("power"))
        put("error", EVERYTHING)
        assertEquals(listOf("vacuum.turn_off vacuum.robot"), card.tap("power"))
        assertEquals(listOf("vacuum.start vacuum.robot"), card.tap("play"))
        // Without `start` one button does both, and without `pause` a cleaning vacuum has none.
        for (state in listOf("on", "off")) {
            put(state, PAUSE)
            assertEquals(state, listOf("vacuum.start_pause vacuum.robot"), card.tap("play-pause"))
        }
        put("cleaning", START)
        assertEquals(emptyList<String>(), card.icons())
    }

    @Test fun aButtonThatCantActIsDisabledAndSendsNothing() {
        val card = card()
        for ((state, dead) in listOf(
            "docked" to listOf("stop"), "idle" to listOf("stop"), "off" to listOf("stop"), "returning" to listOf("stop", "map-marker"),
            "cleaning" to emptyList(), "paused" to emptyList(), "error" to emptyList(),
        )) {
            put(state, EVERYTHING)
            assertEquals(state, dead, card.dead())
            for (icon in dead) assertEquals("$state $icon", emptyList<String>(), card.tap(icon))
        }
        // An unavailable vacuum keeps its buttons, all disabled.
        put("unavailable", EVERYTHING)
        assertEquals(listOf("power", "play", "stop", "target-variant", "map-marker", "home-map-marker"), card.icons())
        assertEquals(card.icons(), card.dead())
        put("docked", EVERYTHING)
        assertEquals(listOf("vacuum.clean_spot vacuum.robot"), card.tap("target-variant"))
        assertEquals(listOf("vacuum.locate vacuum.robot"), card.tap("map-marker"))
        assertEquals(listOf("vacuum.return_to_base vacuum.robot"), card.tap("home-map-marker"))
    }

    private companion object {
        const val TURN_ON = 1
        const val TURN_OFF = 2
        const val PAUSE = 4
        const val STOP = 8
        const val RETURN_HOME = 16
        const val LOCATE = 512
        const val CLEAN_SPOT = 1024
        const val START = 8192
        const val EVERYTHING = TURN_ON or TURN_OFF or PAUSE or STOP or RETURN_HOME or LOCATE or CLEAN_SPOT or START
        val ALL_REVERSED = listOf("return_home", "locate", "clean_spot", "stop", "start_pause", "on_off")
    }
}
