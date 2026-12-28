/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.RgbColorWheelView
import dev.glassworks.engine.vitro.cards.VerticalSliderPillView
import dev.glassworks.engine.vitro.cards.VerticalTogglePillView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A sheet opened before its entity has a state (one outside the dashboard's, whose state comes once the sheet follows
 * it) builds its dialog again when the state comes, as HA's dialog renders what the state says: a dimmable colour
 * light gets its brightness slider and colour wheel, not the plain toggle a light without a state gets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoLateStateTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        // The logbook without the history: the History button shows only once there's a state for the logbook to read.
        haConfig = { JSONObject().put("components", JSONArray().put("logbook")) },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.history(): View = ((surface as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(2)

    /**
     * An entity whose first state is `unknown` (an input_button never pressed) is built again when it comes, though
     * it's no available state: the Activity section needs a state to show, and a sheet built before it had none
     * (device parity `dialog/more-info-input-button`, on CI whenever the sheet opened before the state reached the store).
     */
    @Test
    fun aButtonWhoseUnknownStateComesLaterGetsItsActivity() {
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(BUTTON)
        idle()
        assertTrue("no state yet: no Activity", all(sheet).none { it is dev.glassworks.engine.vitro.cards.MoreInfoLogbookView })
        store.putLocal(EntityState(BUTTON, "unknown", mapOf("friendly_name" to "Ring doorbell")))
        idle()
        assertTrue("the Activity section, as a sheet opened with the state has", all(sheet).any { it is dev.glassworks.engine.vitro.cards.MoreInfoLogbookView })
        val opened = MoreInfoSheet(ctx()) {}.also { it.show(BUTTON); idle() }
        assertTrue(all(opened).any { it is dev.glassworks.engine.vitro.cards.MoreInfoLogbookView })
    }

    @Test
    fun aColourLightWhoseStateComesLaterGetsItsBrightnessAndColour() {
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(LIGHT)
        idle()
        // more-info-light renders nothing without a stateObj (#1908).
        assertTrue("no state yet: no control", all(sheet).none { it is VerticalTogglePillView || it is VerticalSliderPillView })
        assertEquals("no History button without a state", View.GONE, sheet.history().visibility)
        store.putLocal(colourLight())
        idle()
        assertTrue("the brightness slider", all(sheet).any { it is VerticalSliderPillView })
        assertTrue("the colour wheel", all(sheet).any { it is RgbColorWheelView })
        assertTrue("no toggle left from before", all(sheet).none { it is dev.glassworks.engine.vitro.cards.HaControlSwitchView && it.isShown })
        // The History button is what a sheet opened with the state shows.
        val opened = MoreInfoSheet(ctx()) {}.also { it.show(LIGHT); idle() }
        assertEquals(opened.history().visibility, sheet.history().visibility)
        assertEquals(View.VISIBLE, sheet.history().visibility)
    }

    @Test
    fun aFanWhoseStateComesLaterGetsItsSpeedSlider() {
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(FAN)
        idle()
        assertTrue(all(sheet).none { it is VerticalSliderPillView })
        store.putLocal(EntityState(FAN, "on", mapOf("friendly_name" to "Ceiling", "percentage" to 50, "supported_features" to 1)))
        idle()
        assertTrue("the speed slider", all(sheet).any { it is VerticalSliderPillView })
    }

    @Test
    fun aColourLightOpenedUnavailableGetsItsBrightnessAndColourWhenItComesBack() {
        store.putLocal(EntityState(LIGHT, "unavailable", mapOf(
            "friendly_name" to "Desk", "supported_color_modes" to emptyList<String>(),
        )))
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(LIGHT)
        idle()
        // more-info-light: an unavailable light with no color modes has no brightness: ha-state-control-toggle (#1908).
        assertTrue("opened unavailable: starts with the toggle", all(sheet).any { it is dev.glassworks.engine.vitro.cards.HaControlSwitchView })
        assertTrue("opened unavailable: no colour wheel yet", all(sheet).none { it is RgbColorWheelView })
        store.putLocal(colourLight())
        idle()
        assertTrue("the brightness slider", all(sheet).any { it is VerticalSliderPillView })
        assertTrue("the colour wheel", all(sheet).any { it is RgbColorWheelView })
        assertTrue("no toggle left from before", all(sheet).none { it is dev.glassworks.engine.vitro.cards.HaControlSwitchView && it.isShown })
    }

    @Test
    fun aFanOpenedUnavailableGetsItsSpeedSliderWhenItComesBack() {
        store.putLocal(EntityState(FAN, "unavailable", mapOf(
            "friendly_name" to "Ceiling", "supported_features" to 0,
        )))
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(FAN)
        idle()
        assertTrue("opened unavailable: no speed slider yet", all(sheet).none { it is VerticalSliderPillView })
        store.putLocal(EntityState(FAN, "on", mapOf("friendly_name" to "Ceiling", "percentage" to 50, "supported_features" to 1)))
        idle()
        assertTrue("the speed slider", all(sheet).any { it is VerticalSliderPillView })
    }

    @Test
    fun aLightWhoseColorModesExpandRebuildsItsControls() {
        store.putLocal(EntityState(LIGHT, "on", mapOf(
            "friendly_name" to "Desk", "brightness" to 128, "supported_color_modes" to listOf("brightness"),
        )))
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(LIGHT)
        idle()
        assertTrue("starts with brightness slider", all(sheet).any { it is VerticalSliderPillView })
        assertTrue("no colour wheel for brightness-only light", all(sheet).none { it is RgbColorWheelView })
        store.putLocal(colourLight())
        idle()
        assertTrue("colour wheel appears once color modes expand", all(sheet).any { it is RgbColorWheelView })
    }

    @Test
    fun aMediaPlayerWhoseSupportedFeaturesChangeDoesNotRebuild() {
        val player = "media_player.cast"
        store.putLocal(EntityState(player, "playing", mapOf(
            "friendly_name" to "Cast", "volume_level" to 0.5, "supported_features" to 152463,
        )))
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(player)
        idle()
        val volume = all(sheet).single { it is SeekBar }
        store.putLocal(EntityState(player, "paused", mapOf(
            "friendly_name" to "Cast", "volume_level" to 0.5, "supported_features" to 152511,
        )))
        idle()
        assertTrue("changing supported_features on media_player does not rebuild", all(sheet).single { it is SeekBar } === volume)
    }

    @Test
    fun aFanWithSetSpeedKeepsItsSliderWhenPercentageIsNullOnOff() {
        store.putLocal(EntityState(FAN, "on", mapOf(
            "friendly_name" to "Ceiling", "percentage" to 50, "supported_features" to 1,
        )))
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(FAN)
        idle()
        val slider = all(sheet).single { it is VerticalSliderPillView }
        store.putLocal(EntityState(FAN, "off", mapOf(
            "friendly_name" to "Ceiling", "supported_features" to 1,
        )))
        idle()
        assertTrue("turning off with null percentage keeps the speed slider without rebuilding", all(sheet).single { it is VerticalSliderPillView } === slider)
    }

    @Test
    fun availableToUnavailableToAvailableWithSameShapeDoesNotRebuild() {
        store.putLocal(colourLight())
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(LIGHT)
        idle()
        val wheel = all(sheet).single { it is RgbColorWheelView }
        // HA keeps supported_color_modes on unavailable entities.
        store.putLocal(EntityState(LIGHT, "unavailable", mapOf(
            "friendly_name" to "Desk", "supported_color_modes" to listOf("rgb"),
        )))
        idle()
        assertTrue("going unavailable keeps the mounted colour wheel", all(sheet).single { it is RgbColorWheelView } === wheel)
        store.putLocal(colourLight())
        idle()
        assertTrue("coming back with the same shape does not rebuild", all(sheet).single { it is RgbColorWheelView } === wheel)
    }

    @Test
    fun addingCustomMoreInfoToAnOpenLightHandsOffWithoutAFeatureChange() {
        val light = colourLight()
        store.putLocal(light)
        val handedOff = mutableListOf<String>()
        val sheet = MoreInfoSheet(ctx()) {}.apply { inFrontend = { id, view, _ -> handedOff += "$id $view" } }
        sheet.show(LIGHT)
        val custom = light.copy(attributes = light.attributes + ("custom_ui_more_info" to "custom-light"))
        store.putLocal(custom)
        store.putLocal(light)
        idle()
        assertTrue("a removed override must not win over the live state", handedOff.isEmpty())
        store.putLocal(custom)
        idle()
        assertEquals(listOf("$LIGHT info"), handedOff)
        sheet.dismiss()
    }

    @Test
    fun updatesWhileHistoryIsShowingDoNotHandOffOrRebuildHistory() {
        val group = "light.group"
        store.putLocal(EntityState(group, "unavailable", mapOf("friendly_name" to "Group")))
        val handedOff = ArrayList<String>()
        val sheet = MoreInfoSheet(ctx()) {}.apply { inFrontend = { _, _, reason -> handedOff += reason } }
        sheet.show(group)
        idle()
        sheet.history().performClick()
        idle()
        val historyChild = (((sheet.surface as ViewGroup).getChildAt(1) as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(0)
        store.putLocal(EntityState(group, "on", mapOf(
            "friendly_name" to "Group",
            "supported_color_modes" to listOf("rgb"),
            "entity_id" to listOf("light.a", "light.b"),
        )))
        idle()
        assertTrue("no hand-off while History tab is open, got $handedOff", handedOff.isEmpty())
        val afterChild = (((sheet.surface as ViewGroup).getChildAt(1) as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(0)
        assertTrue("History tab body is not rebuilt on state update", afterChild === historyChild)
    }

    @Test
    fun laterStatesUpdateTheDialogWithoutBuildingItAgain() {
        store.putLocal(colourLight())
        val sheet = MoreInfoSheet(ctx()) {}
        sheet.show(LIGHT)
        idle()
        val wheel = all(sheet).single { it is RgbColorWheelView }
        store.putLocal(colourLight().copy(state = "off"))
        idle()
        assertTrue("the same wheel", all(sheet).single { it is RgbColorWheelView } === wheel)
    }

    private fun colourLight() = EntityState(LIGHT, "on", mapOf(
        "friendly_name" to "Desk", "brightness" to 128, "color_mode" to "rgb",
        "supported_color_modes" to listOf("rgb"), "rgb_color" to listOf(255, 120, 0),
    ))

    private companion object {
        const val LIGHT = "light.desk"
        const val BUTTON = "input_button.ring_doorbell"
        const val FAN = "fan.ceiling"
    }
}
