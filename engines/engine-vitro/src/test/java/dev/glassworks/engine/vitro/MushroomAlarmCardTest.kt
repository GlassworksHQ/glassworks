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
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.MushroomAlarmControlPanelCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/** Mushroom 5.3.0's alarm card (`src/cards/alarm-control-panel-card/`): its state colors (#3472) and its pulse (#3471). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomAlarmCardTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val scale = AnimatorScale.reader

    @After fun restore() { AnimatorScale.reader = scale }

    private fun put(state: String) {
        store.putLocal(EntityState("alarm_control_panel.a", state, mapOf("friendly_name" to "House")))
        idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private val card by lazy {
        put("disarmed")
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-alarm-control-panel-card","entity":"alarm_control_panel.a"}"""))
        MushroomAlarmControlPanelCardView(testContext(activity, store), config).also {
            activity.setContentView(FrameLayout(activity).apply { addView(it) })
            idleMainLooper()
            showWindow(it)
            idleMainLooper()
            framesWithTime()
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private val icon get() = all(card).filterIsInstance<MdiIconView>().first()
    /** Mushroom's `.shape`, the circle with the icon in it: what `--shape-animation` moves. */
    private val shape get() = icon.parent as View

    @Test fun theIconTakesMushroomsStateColor() {
        for ((state, color) in listOf(
            "disarmed" to Color.rgb(33, 150, 243), "armed_away" to Color.rgb(76, 175, 80), "armed_custom_bypass" to Color.rgb(76, 175, 80),
            "triggered" to Color.rgb(244, 67, 54), "unavailable" to Color.rgb(255, 152, 0),
            "arming" to Color.rgb(158, 158, 158), "pending" to Color.rgb(158, 158, 158),
        )) {
            card
            put(state)
            assertEquals(state, color, icon.tintColor)
        }
    }

    @Test fun anAlarmThatNeedsAttentionPulsesAndStopsAtFullOpacity() {
        for ((state, pulses) in listOf("arming" to true, "armed_away" to false, "pending" to true, "disarmed" to false,
            "triggered" to true, "armed_home" to false, "unavailable" to true, "unknown" to false)) {
            card.pulse?.animator?.currentPlayTime = 400
            put(state)
            assertEquals(state, pulses, card.pulse?.animator != null)
            if (pulses) {
                card.pulse?.animator?.currentPlayTime = 500
                assertEquals("$state, half a second in", 0f, shape.alpha, 0.01f)
            } else {
                assertEquals(state, 1f, shape.alpha)
            }
        }
    }

    @Test fun thePulseWaitsWhileNobodyCanSeeIt() {
        card
        put("triggered")
        val root = card.parent as ViewGroup
        fun moves(why: String) { idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); assertNotNull(why, card.pulse?.animator); card.pulse?.animator?.currentPlayTime = 400 }
        fun still(why: String) { idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); assertNull(why, card.pulse?.animator); assertEquals(why, 1f, shape.alpha) }
        moves("shown")
        root.visibility = View.GONE
        still("hidden")
        root.visibility = View.VISIBLE
        moves("shown again")
        hideWindow(card)
        still("the window hidden")
        showWindow(card)
        moves("the window back")
        card.setViewHidden(true)
        still("the card waiting")
        card.setViewHidden(false)
        moves("the card back")
        root.removeView(card)
        still("detached")
        root.addView(card)
        showWindow(card)
        moves("attached again")
    }

    @Test fun withAnimationsOffItIsSteady() {
        AnimatorScale.reader = { 0f }
        card
        put("triggered")
        assertNull(card.pulse?.animator)
        assertEquals(1f, shape.alpha)
    }

    @Test fun mushroomDisarmsUnknownAndRetiresAnInterruptedPrompt() {
        val calls = mutableListOf<String>()
        val notices = mutableListOf<String>()
        fun change(state: String) {
            store.putLocal(EntityState("alarm_control_panel.a", state, mapOf("code_format" to "number")))
            idleMainLooper()
        }
        change("unknown")
        val ctx = testContext(activity, store, session = testSession(store,
            callService = { _, service, data, _ ->
                assertEquals("alarm_control_panel.a", data?.optString("entity_id"))
                assertTrue(data?.optString("code") == "1")
                calls += service
            },
            callWs = { _, done -> done(true, JSONObject(), null) },
            showToast = { notices += it.message },
        ))
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-alarm-control-panel-card","entity":"alarm_control_panel.a","states":["armed_home"]}"""))
        val alarm = MushroomAlarmControlPanelCardView(ctx, config)
        activity.setContentView(alarm)
        showWindow(alarm)
        idleMainLooper()
        val disarm = all(alarm).first { it.isClickable && it.contentDescription == "Disarm" }
        for (state in listOf("disarmed", "unavailable", "unknown")) {
            change("unknown")
            assertTrue(disarm.isShown && disarm.isEnabled)
            disarm.performClick()
            idleMainLooper()
            val dialog = HaCodeDialog.lastView!!
            dialog.keys.getValue("1").performClick()
            if (state == "unknown") dialog.keys.getValue("submit").performClick() else change(state)
            idleMainLooper()
            assertFalse(HaCodeDialog.lastShown!!.isShowing)
            assertTrue(dialog.code.isEmpty())
            if (state == "unavailable") assertFalse(disarm.isEnabled)
            if (state != "unknown") assertEquals(emptyList<String>(), calls)
        }
        assertEquals(1, notices.size)
        assertEquals(listOf("alarm_disarm"), calls)
    }

    /** A press waits for the registry's default code: under another sign-in or Home Assistant, its answer does nothing. */
    @Test fun aLookupThatEndsUnderAnotherSignInSendsAndAsksNothing() {
        store.putLocal(EntityState("alarm_control_panel.a", "disarmed", mapOf("code_format" to "number", "code_arm_required" to true, "supported_features" to 3)))
        val calls = ArrayList<String>()
        val held = ArrayList<() -> Unit>()
        var entry = JSONObject()
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { d, s, _, _ -> calls += "$d.$s" },
            callWs = { _, done -> val answer = entry; held += { done(true, answer, null) } },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-alarm-control-panel-card","entity":"alarm_control_panel.a","states":["armed_home"]}"""))
        val card = MushroomAlarmControlPanelCardView(ctx, config)
        activity.setContentView(card)
        idleMainLooper()
        HaCodeDialog.lastView = null
        val arm = all(card).first { it !== card && it.isClickable && it.contentDescription?.contains("home", ignoreCase = true) == true }
        for (answer in listOf("{}", """{"options": {"alarm_control_panel": {"default_code": "9999"}}}""")) {
            entry = JSONObject(answer)
            arm.performClick()
            assertEquals("it looks the code up", 1, held.size)
            HaConfirmDialog.forgetServer(activity, FakeHaServer.BASE)
            held.removeAt(0)()
            idleMainLooper()
            assertNull(answer, HaCodeDialog.lastView)
            assertEquals(answer, emptyList<String>(), calls)
        }
        // With no change, the same press sends.
        arm.performClick()
        held.removeAt(0)()
        idleMainLooper()
        assertEquals(listOf("alarm_control_panel.alarm_arm_home"), calls)
    }
}
