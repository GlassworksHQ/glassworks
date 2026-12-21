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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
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
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private var now = NOW

    @After fun unfreeze() = VitroClock.reset()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(elements: String): PictureElementsCardView {
        val ctx = testContext(activity, store, session = testSession(store, now = { now }))
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "/x.png", "elements": [$elements]}""")))
        activity.setContentView(card)
        idleMainLooper()
        return card
    }

    /** The state label whose text starts with [start] (a prefix, or the state itself; the unit's space is the formatter's). */
    private fun label(card: View, start: String): TextView {
        val labels = all(card).filterIsInstance<TextView>()
        return labels.singleOrNull { it.text.toString().startsWith(start) }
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
            (1 until floorplan.childCount).map { floorplan.getChildAt(it) }.map { (it as? TextView)?.text?.toString()?.substringBefore(' ') ?: "icon" })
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

    private companion object {
        /** 2026-11-12 10:08 UTC, on a whole minute. */
        const val NOW = 1_794_391_680_000L
    }
}
