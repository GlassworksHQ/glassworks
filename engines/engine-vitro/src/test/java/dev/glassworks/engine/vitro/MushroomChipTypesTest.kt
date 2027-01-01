/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.time.Duration

/** Mushroom 5.3.0's light and alarm-control-panel chips (`src/cards/chips-card/chips/`): what they do, say and look like. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // PathInterpolator's real curve
class MushroomChipTypesTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val events = ArrayList<String>()
    private val theme = testTheme()
    private val ctx = testContext(activity, store, theme, session = testSession(
        store,
        callService = { domain, service, data, _ -> events += "$domain.$service ${data?.opt("entity_id")}" },
        openMoreInfo = { events += "more-info $it" },
        now = { clock },
    ))
    private var clock = 1_800_000_000_000L
    private val scale = AnimatorScale.reader

    @After fun restore() { AnimatorScale.reader = scale }

    private fun put(entity: String, state: String, vararg attributes: Pair<String, Any?>) {
        store.putLocal(EntityState(entity, state, mapOf("friendly_name" to "Name") + attributes))
        idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private fun chip(fields: String): ViewGroup {
        val raw = JSONObject("""{"type":"custom:mushroom-chips-card","chips":[{$fields}]}""")
        val card = MushroomChipsCardView(ctx, LovelaceParser.parseCard(raw))
        activity.setContentView(FrameLayout(activity).apply { addView(card) })
        idleMainLooper()
        showWindow(card)
        idleMainLooper()
        framesWithTime()
        return card.getChildAt(0) as ViewGroup
    }

    private val ViewGroup.icon get() = getChildAt(0) as MdiIconView
    private val ViewGroup.text get() = (getChildAt(1) as TextView).takeIf { it.visibility == View.VISIBLE }?.text?.toString()

    @Test fun quickBarHasOnlyAnIconInTheChipsTextColor() {
        val key = "ui.panel.lovelace.menu.search_home_assistant"
        try {
            HaText.install("de", mapOf(
                key to "Home Assistant durchsuchen",
                "ui.components.target-picker.type.entities" to "Entitäten",
                "ui.components.target-picker.type.devices" to "Geräte",
                "ui.dialogs.quick-bar.commands_title" to "Befehle",
            ))
            for (icon in listOf(null, "", "mdi:devices")) {
                val chip = chip(""""type":"quickbar","icon":${icon?.let { JSONObject.quote(it) }},"icon_color":"red","content":"ignored"""")
                assertEquals(icon?.ifEmpty { null } ?: "mdi:magnify", chip.icon.icon)
                assertEquals(theme.primaryTextColor, chip.icon.tintColor)
                assertEquals("Home Assistant durchsuchen, Entitäten", chip.contentDescription)
                assertNull(chip.text)
            }
            for ((mode, label) in listOf("entity" to "Entitäten", "device" to "Geräte", "command" to "Befehle")) {
                assertEquals("Home Assistant durchsuchen, $label", chip(""""type":"quickbar","mode":"$mode"""").contentDescription)
            }
        } finally {
            HaText.reset()
        }
    }

    @Test fun aLightChipTogglesOnATapAndHoldsToMoreInfo() {
        put("light.a", "on")
        val chip = chip(""""type":"light","entity":"light.a"""")
        chip.performClick()
        chip.performLongClick()
        assertEquals(listOf("light.turn_off light.a", "more-info light.a"), events)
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

    @Test fun aRelativeTimeOnAChipKeepsCounting() {
        for (type in listOf("light", "entity", "alarm-control-panel")) for (info in listOf("last-changed", "last-updated")) {
            clock = 1_800_000_000_000L
            store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Name"), lastChanged = clock / 1000.0 - 600, lastUpdated = clock / 1000.0))
            val chip = chip(""""type":"$type","entity":"light.a","content_info":"$info"""")
            assertEquals("$type $info", if (info == "last-updated") "Now" else "10 minutes ago", chip.text)
            clock += 5 * 60_000L
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
            assertEquals("$type $info", if (info == "last-updated") "5 minutes ago" else "15 minutes ago", chip.text)
        }
    }

    @Test fun anIconAloneIsNamedForTalkBack() {
        put("light.a", "on")
        put("alarm_control_panel.a", "disarmed")
        for ((type, entity) in listOf("light" to "light.a", "alarm-control-panel" to "alarm_control_panel.a")) {
            assertEquals(type, "Name", chip(""""type":"$type","entity":"$entity","content_info":"none"""").contentDescription)
            assertEquals(type, "House", chip(""""type":"$type","entity":"$entity","name":"House","content_info":"none"""").contentDescription)
            assertEquals("an empty name says nothing", "Name", chip(""""type":"$type","entity":"$entity","name":"","content_info":"name"""").contentDescription)
        }
        try {
            HaText.install("de", mapOf("ui.common.back" to "Zurück", "ui.sidebar.sidebar_toggle" to "Seitenleiste umschalten"))
            assertEquals("Zurück", chip(""""type":"back"""").contentDescription)
            assertEquals("Seitenleiste umschalten", chip(""""type":"menu"""").contentDescription)
        } finally {
            HaText.reset()
        }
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

    /** The pulse under way, or null while the icon stands still. */
    private fun ViewGroup.pulse() = (parent as MushroomChipsCardView).pulseForTests(this)?.animator

    @Test fun aPulseFadesOutAndBackEachSecondWithCssEase() {
        val chip = chip(""""type":"alarm-control-panel","entity":"alarm_control_panel.a"""")
        put("alarm_control_panel.a", "arming")
        val pulse = requireNotNull(chip.pulse())
        assertEquals(1000L, pulse.duration)
        // ease(0.5) = 0.802, on each half.
        for ((ms, alpha) in listOf(0L to 1f, 250L to 0.198f, 500L to 0f, 750L to 0.802f, 999L to 1f)) {
            pulse.currentPlayTime = ms
            assertEquals("$ms ms", alpha, chip.icon.alpha, 0.01f)
        }
    }

    @Test fun anAlarmThatNeedsAttentionPulsesAndStopsAtFullOpacity() {
        val chip = chip(""""type":"alarm-control-panel","entity":"alarm_control_panel.a"""")
        for ((state, pulses) in listOf("arming" to true, "armed_away" to false, "pending" to true, "disarmed" to false,
            "triggered" to true, "armed_home" to false, "unavailable" to true, "unknown" to false)) {
            chip.pulse()?.currentPlayTime = 400
            put("alarm_control_panel.a", state)
            assertEquals(state, pulses, chip.pulse() != null)
            if (!pulses) assertEquals(state, 1f, chip.icon.alpha)
        }
    }

    @Test fun aPulseWaitsWhileNobodyCanSeeIt() {
        val chip = chip(""""type":"alarm-control-panel","entity":"alarm_control_panel.a"""")
        put("alarm_control_panel.a", "arming")
        val card = chip.parent as MushroomChipsCardView
        val root = card.parent as ViewGroup
        fun moves(why: String) { idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); assertNotNull(why, chip.pulse()); chip.pulse()?.currentPlayTime = 400 }
        fun still(why: String) {
            idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertNull(why, chip.pulse())
            assertEquals(why, 1f, chip.icon.alpha)
        }
        moves("shown")
        // Another view in front, or HA's frontend.
        root.visibility = View.GONE
        still("hidden")
        root.visibility = View.VISIBLE
        moves("shown again")
        // The screen off, or another app in front.
        hideWindow(card)
        still("the window hidden")
        showWindow(card)
        moves("the window back")
        // Scrolled away.
        card.translationX = 10_000f
        card.viewTreeObserver.dispatchOnGlobalLayout()
        chip.pulse()?.currentPlayTime = 450
        still("off the screen")
        card.translationX = 0f
        card.viewTreeObserver.dispatchOnGlobalLayout()
        moves("on the screen")
        root.removeView(card)
        still("detached")
        root.addView(card)
        showWindow(card)
        moves("attached again")
    }

    @Test fun withAnimationsOffAPulseIsSteady() {
        AnimatorScale.reader = { 0f }
        val chip = chip(""""type":"alarm-control-panel","entity":"alarm_control_panel.a"""")
        put("alarm_control_panel.a", "triggered")
        assertNull(chip.pulse())
        assertEquals(1f, chip.icon.alpha)
    }

    private companion object {
        /** `--default-orange`, behind `--rgb-state-light` and `--rgb-warning`. */
        val ORANGE = Color.rgb(255, 152, 0)
    }
}
