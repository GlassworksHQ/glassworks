/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * HA's `conditional` picture element (`hui-conditional-element`, frontend 20261125.5): a container that keeps its place
 * in the element order, its children placed on the card by their own styles and removed while its conditions fail
 * (#3334).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PictureElementsConditionalTest {
    @get:Rule val pictures = PictureLoads()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private var now = NOW
    private var userId = "u1"
    private val opened = mutableListOf<String>()

    @After fun unfreeze() = VitroClock.reset()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(elements: String): PictureElementsCardView {
        val ctx = testContext(activity, store, session = testSession(store, now = { now },
            haUser = { JSONObject().put("id", userId) }, openMoreInfo = { opened += it }))
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "camera_image": "camera.floor_plan", "elements": [$elements]}""")))
        activity.setContentView(card)
        idleMainLooper()
        return card
    }

    /** The state label (the element around its text) whose text starts with [start] (a prefix, or the state itself; the unit's space is the formatter's). */
    private fun label(card: View, start: String): View {
        val labels = all(card).filterIsInstance<TextView>()
        return labels.singleOrNull { it.text.toString().startsWith(start) }?.let { it.parent as View }
            ?: throw AssertionError("no single label starting \"$start\" in ${labels.map { it.text.toString() }}")
    }

    @Test
    fun aConditionalElementIsDrawnNativelyWithoutAStyleOfItsOwn() {
        fun reason(elements: String) = WebFallback.cardReason(LovelaceParser.parseCard(JSONObject(
            """{"type": "picture-elements", "image": "/x.png", "elements": [$elements]}""")))
        assertNull(reason("""{"type": "conditional", "conditions": [{"entity": "light.a", "state": "on"}],
            "elements": [{"type": "state-icon", "entity": "light.a", "style": {"left": "10%", "top": "20%"}}]}"""))
        assertNotNull(reason("""{"type": "conditional", "conditions": [], "style": {"opacity": "0.5"}, "elements": []}"""))
        assertNotNull(reason("""{"type": "conditional", "conditions": []}"""))
        // HA's setConfig throws unless both are lists (Array.isArray), which shows an error: a single object isn't one.
        assertNotNull(reason("""{"type": "conditional", "conditions": {"entity": "light.a", "state": "on"},
            "elements": [{"type": "state-icon", "entity": "light.a"}]}"""))
        assertNotNull(reason("""{"type": "conditional", "conditions": [], "elements": {"type": "state-icon", "entity": "light.a"}}"""))
    }

    @Test
    fun andOrNotAndUserConditionsGateTheChildren() {
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val card = card("""
            {"type": "conditional", "conditions": [{"condition": "or", "conditions": [
                {"condition": "state", "entity": "light.a", "state": "off"}, {"condition": "numeric_state", "entity": "sensor.t", "above": 20}]}],
             "elements": [{"type": "state-label", "entity": "sensor.t", "prefix": "or ", "style": {"left": "20%", "top": "20%"}}]},
            {"type": "conditional", "conditions": [{"condition": "and", "conditions": [
                {"condition": "state", "entity": "light.a", "state": "on"}, {"condition": "not", "conditions": [
                    {"condition": "numeric_state", "entity": "sensor.t", "above": 20}]}]}],
             "elements": [{"type": "state-label", "entity": "sensor.t", "prefix": "andnot ", "style": {"left": "40%", "top": "40%"}}]},
            {"type": "conditional", "conditions": [{"condition": "user", "users": ["u2"]}],
             "elements": [{"type": "state-label", "entity": "sensor.t", "prefix": "user ", "style": {"left": "60%", "top": "60%"}}]}""")
        assertEquals(View.VISIBLE, label(card, "or ").visibility)
        assertEquals(View.GONE, label(card, "andnot ").visibility)
        assertEquals(View.GONE, label(card, "user ").visibility)
        store.putLocal(EntityState("sensor.t", "19", mapOf("unit_of_measurement" to "°C")))
        idleMainLooper()
        assertEquals(View.GONE, label(card, "or ").visibility)
        assertEquals(View.VISIBLE, label(card, "andnot ").visibility)
        // A user condition is checked again each second, as HA's is on a user change.
        userId = "u2"
        idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(View.VISIBLE, label(card, "user ").visibility)
    }

    @Test
    fun anIconWithNoTitleOrEntityIsNamedByItsActionsAsHasTooltipIs() {
        // computeTooltip (#3401 CI: the a11y corpus found picture-elements-conditional's icon without a name): the
        // icon element's setConfig defaults both actions to more-info; `none` adds nothing.
        val card = card("""
            {"type": "icon", "icon": "mdi:lightbulb-off", "style": {"left": "20%", "top": "20%"}},
            {"type": "icon", "icon": "mdi:home", "tap_action": {"action": "navigate", "navigation_path": "/lovelace/1"},
             "hold_action": {"action": "none"}, "style": {"left": "60%", "top": "60%"}},
            {"type": "icon", "icon": "mdi:power", "tap_action": {"action": "perform-action", "perform_action": "light.turn_off"},
             "hold_action": {"action": "call-service", "service": "scene.turn_on"}, "style": {"left": "80%", "top": "80%"}}""")
        val icons = all(card).filterIsInstance<MdiIconView>()
        assertEquals(listOf("Tap:Show more info: \nHold:Show more info: ", "Tap: Navigate to /lovelace/1",
            "Tap:Perform action light.turn_off\nHold:Perform action scene.turn_on"),
            icons.map { (it.parent as View).contentDescription?.toString() })
    }

    /** #3403: a rotation, and a split screen that only narrows the window, with no entity change. */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-hdpi")
    fun aScreenConditionFollowsTheWindowsWidth() {
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val card = card("""
            {"type": "conditional", "conditions": [{"condition": "screen", "media_query": "(min-width: 1024px)"}],
             "elements": [{"type": "state-label", "entity": "sensor.t", "prefix": "wide ", "style": {"left": "50%", "top": "50%"}}]},
            {"type": "conditional", "conditions": [{"condition": "not", "conditions": [{"condition": "screen", "media_query": "(min-width: 1024px)"}]}],
             "elements": [{"type": "state-label", "entity": "sensor.t", "prefix": "narrow ", "style": {"left": "50%", "top": "50%"}}]}""")
        fun shown() = listOf("wide ", "narrow ").map { label(card, it).visibility == View.VISIBLE }
        assertEquals(listOf(true, false), shown())
        for ((window, wide) in listOf("w800dp-h1280dp-port-hdpi" to false, "w1280dp-h800dp-land-hdpi" to true, "w960dp-h800dp-land-hdpi" to false)) {
            RuntimeEnvironment.setQualifiers(window)
            card.dispatchConfigurationChanged(activity.resources.configuration)
            idleMainLooper()
            assertEquals(window, listOf(wide, !wide), shown())
        }
        activity.setContentView(View(activity))
        RuntimeEnvironment.setQualifiers("w1280dp-h800dp-land-hdpi")
        activity.setContentView(card)
        idleMainLooper()
        assertEquals("back in a window that changed meanwhile", listOf(true, false), shown())
    }

    /** The window's height and its orientation, as it turns and as it's split (#3751). */
    @Test
    fun aScreenConditionFollowsTheWindowsHeightAndOrientation() {
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        fun element(query: String, prefix: String) = """{"type": "conditional", "conditions": [{"condition": "screen", "media_query": "$query"}],
             "elements": [{"type": "state-label", "entity": "sensor.t", "prefix": "$prefix ", "style": {"left": "50%", "top": "50%"}}]}"""
        val card = card(element("(orientation: landscape)", "wide") + "," + element("(max-height: 700px), (min-height: 1200px)", "height"))
        fun shown() = listOf("wide ", "height ").map { label(card, it).visibility == View.VISIBLE }
        for ((window, expected) in listOf(
            "w1280dp-h800dp-land-hdpi" to listOf(true, false), "w800dp-h1280dp-port-hdpi" to listOf(false, true),
            // Split top and bottom: as wide as before, and half as tall.
            "w800dp-h640dp-land-hdpi" to listOf(true, true), "w1280dp-h800dp-land-hdpi" to listOf(true, false),
        )) {
            RuntimeEnvironment.setQualifiers(window)
            card.dispatchConfigurationChanged(activity.resources.configuration)
            idleMainLooper()
            assertEquals(window, expected, shown())
        }
    }

    @Test
    fun aHiddenChildTakesNoTap() {
        store.putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "A")))
        val card = card("""{"type": "conditional", "conditions": [{"entity": "light.a", "state": "on"}], "elements": [
            {"type": "state-icon", "entity": "light.a", "style": {"left": "50%", "top": "50%"}}]}""")
        val icon = all(card).filterIsInstance<MdiIconView>().single().parent as View
        val floorplan = icon.parent as ViewGroup
        fun tapCenter() {
            val x = floorplan.width / 2f
            val y = floorplan.height / 2f
            val t = android.os.SystemClock.uptimeMillis()
            floorplan.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0))
            floorplan.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 50, android.view.MotionEvent.ACTION_UP, x, y, 0))
            idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        }
        tapCenter()
        assertEquals(emptyList<String>(), opened)
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        idleMainLooper()
        tapCenter()
        assertEquals(listOf("light.a"), opened)
    }

    @Test
    fun itsChildrenShowWhileItsConditionsPassInItsPlaceAndAtTheirOwnPositions() {
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val card = card("""
            {"type": "state-label", "entity": "sensor.t", "prefix": "first ", "style": {"left": "50%", "top": "50%"}},
            {"type": "conditional", "conditions": [{"entity": "light.a", "state": "on"}], "elements": [
                {"type": "state-icon", "entity": "light.a", "style": {"left": "10%", "top": "20%"}},
                {"type": "state-label", "entity": "sensor.t", "prefix": "inner ", "style": {"left": "80%", "top": "90%"}}]},
            {"type": "state-label", "entity": "sensor.t", "prefix": "last ", "style": {"left": "50%", "top": "50%"}}""")
        val icon = all(card).filterIsInstance<MdiIconView>().single().parent as View
        val inner = label(card, "inner 21")
        val floorplan = icon.parent as ViewGroup
        assertEquals(listOf("first", "icon", "inner", "last"),
            (1 until floorplan.childCount).map { floorplan.getChildAt(it) }.map { all(it).filterIsInstance<TextView>().singleOrNull()?.text?.toString()?.substringBefore(' ') ?: "icon" })
        assertEquals(View.VISIBLE, icon.visibility)
        assertEquals(View.VISIBLE, inner.visibility)
        assertEquals(0.1f * floorplan.width, icon.left + icon.width / 2f, 1f)
        assertEquals(0.9f * floorplan.height, inner.top + inner.height / 2f, 1f)

        store.putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "A")))
        idleMainLooper()
        assertEquals(View.GONE, icon.visibility)
        assertEquals(View.GONE, inner.visibility)
        assertEquals(View.VISIBLE, label(card, "first 21").visibility)

        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        idleMainLooper()
        assertEquals(View.VISIBLE, icon.visibility)
    }

    @Test
    fun aNestedConditionalShowsOnlyWhileBothPass() {
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        store.putLocal(EntityState("sensor.t", "18", mapOf("unit_of_measurement" to "°C")))
        val card = card("""{"type": "conditional", "conditions": [{"condition": "state", "entity": "light.a", "state": "on"}], "elements": [
            {"type": "conditional", "conditions": [{"condition": "numeric_state", "entity": "sensor.t", "above": 20}], "elements": [
                {"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%"}}]}]}""")
        assertEquals(View.GONE, label(card, "18").visibility)
        store.putLocal(EntityState("sensor.t", "22", mapOf("unit_of_measurement" to "°C")))
        idleMainLooper()
        assertEquals(View.VISIBLE, label(card, "22").visibility)
        store.putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "A")))
        idleMainLooper()
        assertEquals(View.GONE, label(card, "22").visibility)
    }

    @Test
    fun aTimeConditionIsCheckedAgainAsTheClockPassesItsBound() {
        VitroClock.freeze(now)
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val before = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(NOW + 60_000L))
        val card = card("""{"type": "conditional", "conditions": [{"condition": "time", "before": "$before"}], "elements": [
            {"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%"}}]}""")
        assertEquals(View.VISIBLE, label(card, "21").visibility)
        now = NOW + 2 * 60_000L
        VitroClock.freeze(now)
        idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(View.GONE, label(card, "21").visibility)
    }

    @Test
    fun aPausedCardChecksItsTimeConditionsAgainAsItResumes() {
        VitroClock.freeze(now)
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
        val before = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(NOW + 60_000L))
        val card = card("""{"type": "conditional", "conditions": [{"condition": "time", "before": "$before"}], "elements": [
            {"type": "state-label", "entity": "sensor.t", "style": {"left": "50%", "top": "50%"}}]}""")
        assertEquals(View.VISIBLE, label(card, "21").visibility)
        card.setCulled(true)
        now = NOW + 2 * 60_000L
        VitroClock.freeze(now)
        idleMainLooper(5, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("no checks while paused", View.VISIBLE, label(card, "21").visibility)
        card.setCulled(false)
        assertEquals("checked as it resumes", View.GONE, label(card, "21").visibility)
    }

    private companion object {
        /** 2026-11-12 10:08 UTC, on a whole minute. */
        const val NOW = 1_794_391_680_000L
    }
}
