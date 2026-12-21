/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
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
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.util.concurrent.TimeUnit

/** Mushroom 5.3.0's light and alarm-control-panel chips (`src/cards/chips-card/chips/`): what they do, say and look like. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomChipTypesTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity: Activity = controller.get()
    private val store = EntityStore()
    private val events = ArrayList<String>()
    private val theme = testTheme()
    private val ctx = testContext(activity, store, theme, session = testSession(
        store,
        callService = { domain, service, data, _ -> events += "$domain.$service ${data?.opt("entity_id")}" },
        openMoreInfo = { events += "more-info $it" },
    ))
    private val scale = AnimatorScale.reader

    @After fun restore() { AnimatorScale.reader = scale }

    private fun put(entity: String, state: String, vararg attributes: Pair<String, Any?>) {
        store.putLocal(EntityState(entity, state, mapOf("friendly_name" to "Name") + attributes))
        idleMainLooper()
    }

    private fun chip(fields: String): ViewGroup {
        val raw = JSONObject("""{"type":"custom:mushroom-chips-card","chips":[{$fields}]}""")
        val card = MushroomChipsCardView(ctx, LovelaceParser.parseCard(raw))
        activity.setContentView(FrameLayout(activity).apply { addView(card) })
        idleMainLooper()
        return card.getChildAt(0) as ViewGroup
    }

    private val ViewGroup.icon get() = getChildAt(0) as MdiIconView
    private val ViewGroup.text get() = (getChildAt(1) as TextView).takeIf { it.visibility == View.VISIBLE }?.text?.toString()

    @Test fun aLightChipTogglesOnATapAndHoldsToMoreInfo() {
        put("light.a", "on")
        val chip = chip(""""type":"light","entity":"light.a"""")
        chip.performClick()
        chip.performLongClick()
        assertEquals(listOf("light.toggle light.a", "more-info light.a"), events)
    }

    @Test fun aLightChipIsOrangeOnlyWhileTheLightIsOn() {
        val chip = chip(""""type":"light","entity":"light.a","icon":"mdi:lamp"""")
        for ((state, color) in listOf("on" to ORANGE, "off" to theme.primaryTextColor, "unavailable" to theme.primaryTextColor, "unknown" to theme.primaryTextColor)) {
            put("light.a", state)
            assertEquals(state, color, chip.icon.tintColor)
            assertEquals("mdi:lamp", chip.icon.icon)
        }
    }

    @Test fun useLightColorTakesTheLightsOwnColorWithMushroomsContrast() {
        val chip = chip(""""type":"light","entity":"light.a","use_light_color":true""")
        // improveColorContrast: a saturated color as it is, a pale one at saturation 0.4, a near white one at value 225.
        for ((rgb, want) in listOf(
            listOf(255, 129, 40) to Color.rgb(255, 129, 40),
            listOf(255, 204, 204) to Color.rgb(255, 153, 153),
            listOf(255, 250, 244) to Color.rgb(225, 221, 215),
        )) {
            put("light.a", "on", "rgb_color" to rgb)
            assertEquals("$rgb", want, chip.icon.tintColor)
        }
        // Only `rgb_color` counts: a light that reports a color temperature alone keeps the orange.
        put("light.a", "on", "color_temp_kelvin" to 2700)
        assertEquals(ORANGE, chip.icon.tintColor)
        put("light.a", "off", "rgb_color" to listOf(255, 129, 40))
        assertEquals(theme.primaryTextColor, chip.icon.tintColor)
    }

    @Test fun aLightAndAnAlarmChipSayTheirStateOrWhatContentInfoAsks() {
        put("light.a", "on")
        put("alarm_control_panel.a", "armed_away")
        assertEquals("On", chip(""""type":"light","entity":"light.a"""").text)
        assertEquals("Lamp", chip(""""type":"light","entity":"light.a","name":"Lamp","content_info":"name"""").text)
        assertEquals(null, chip(""""type":"light","entity":"light.a","content_info":"none"""").text)
        assertEquals("House", chip(""""type":"alarm-control-panel","entity":"alarm_control_panel.a","name":"House","content_info":"name"""").text)
    }

    @Test fun anAlarmChipTakesMushroomsStateColorAndOpensMoreInfo() {
        val chip = chip(""""type":"alarm-control-panel","entity":"alarm_control_panel.a"""")
        for ((state, color) in listOf(
            "disarmed" to Color.rgb(33, 150, 243), "armed_away" to Color.rgb(76, 175, 80), "armed_custom_bypass" to Color.rgb(76, 175, 80),
            "triggered" to Color.rgb(244, 67, 54), "unavailable" to ORANGE, "arming" to Color.rgb(158, 158, 158), "pending" to Color.rgb(158, 158, 158),
        )) {
            put("alarm_control_panel.a", state)
            assertEquals(state, color, chip.icon.tintColor)
        }
        chip.performClick()
        assertEquals(listOf("more-info alarm_control_panel.a"), events)
        assertFalse("no hold of its own", chip.isLongClickable)
    }

    /** The icon's opacities over a pulse. */
    private fun ViewGroup.fades(): Boolean = (1..10).map { idleMainLooper(100, TimeUnit.MILLISECONDS); icon.alpha }.any { it < 0.9f }

    @Test fun anAlarmThatNeedsAttentionPulsesAndStopsAtFullOpacity() {
        val chip = chip(""""type":"alarm-control-panel","entity":"alarm_control_panel.a"""")
        for ((state, pulses) in listOf("arming" to true, "armed_away" to false, "pending" to true, "disarmed" to false,
            "triggered" to true, "armed_home" to false, "unavailable" to true, "unknown" to false)) {
            put("alarm_control_panel.a", state)
            assertEquals(state, pulses, chip.fades())
            if (!pulses) assertEquals(state, 1f, chip.icon.alpha)
        }
    }

    @Test fun aPulseWaitsWhileNobodyCanSeeIt() {
        val chip = chip(""""type":"alarm-control-panel","entity":"alarm_control_panel.a"""")
        put("alarm_control_panel.a", "arming")
        val card = chip.parent as ViewGroup
        val root = card.parent as ViewGroup
        fun still(why: String) {
            idleMainLooper(50, TimeUnit.MILLISECONDS)
            assertFalse(why, chip.fades())
            assertEquals(why, 1f, chip.icon.alpha)
        }
        assertTrue(chip.fades())
        // Another view in front.
        root.visibility = View.GONE
        still("hidden")
        root.visibility = View.VISIBLE
        assertTrue("shown again", chip.fades())
        // The screen off, or another app: the activity stops.
        controller.pause().stop()
        still("stopped")
        controller.restart().start().resume()
        assertTrue("back", chip.fades())
        root.removeView(card)
        still("detached")
        root.addView(card)
        idleMainLooper()
        assertTrue("attached again", chip.fades())
    }

    @Test fun withAnimationsOffAPulseIsSteady() {
        AnimatorScale.reader = { 0f }
        val chip = chip(""""type":"alarm-control-panel","entity":"alarm_control_panel.a"""")
        put("alarm_control_panel.a", "triggered")
        assertFalse(chip.fades())
        assertEquals(1f, chip.icon.alpha)
    }

    private companion object {
        /** `--default-orange`, behind `--rgb-state-light` and `--rgb-warning`. */
        val ORANGE = Color.rgb(255, 152, 0)
    }
}
