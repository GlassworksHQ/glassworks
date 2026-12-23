/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A button inside a card runs card code from its own click listener, which Android calls from the main looper outside
 * every card guard. Mushroom's climate − and + did math there that threw on a state HA can send (a `min_temp` above
 * `max_temp`), ending the app. The math now takes any state, and a click that still throws turns the card into HA's
 * error card ([dev.glassworks.engine.vitro.ui.setGuardedClickListener]) instead of reaching the looper.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardClickGuardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<JSONObject>()
    private val contained = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()

    @Before fun listen() {
        VitroFailures.resetForTest()
        VitroFailures.listener = { where, type, _ -> contained += where to type }
    }

    @After fun stopListening() {
        VitroFailures.listener = null
    }

    private fun context(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, service, data, _ -> if (service == "set_temperature") calls += (data ?: JSONObject()) },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun heat(attrs: Map<String, Any?>) = EntityState("climate.hall", "heat", attrs)

    private fun attrs(vararg extra: Pair<String, Any?>): Map<String, Any?> = mapOf(
        "friendly_name" to "Hall", "hvac_modes" to listOf("off", "heat"), "supported_features" to 385,
        "current_temperature" to 19.0, "temperature" to 20.0, "min_temp" to 7.0, "max_temp" to 35.0,
    ) + extra

    private fun climate(store: EntityStore): MushroomClimateCardView {
        val raw = JSONObject("""{"type": "custom:mushroom-climate-card", "entity": "climate.hall", "show_temperature_control": true}""")
        return MushroomClimateCardView(context(store), CardConfig(raw.getString("type"), raw)).also { ShadowLooper.idleMainLooper() }
    }

    private fun View.all(): List<View> =
        listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    private fun View.byDescription(d: String): View = all().single { it.contentDescription?.toString() == d }

    /** Clicks [v] as Android does: whatever escapes the listener would reach the main looper and end the app. */
    private fun click(v: View): Throwable? = runCatching { v.performClick() }.exceptionOrNull()

    @Test fun aMinTempAboveMaxTempStepsWithoutCrashing() {
        val store = EntityStore().also { it.putLocal(heat(attrs("min_temp" to 30.0, "max_temp" to 10.0))) }
        val card = climate(store)
        assertNull("the click reached the main looper", click(card.byDescription("Increase")))
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertNull("the card stays", card.failure)
        val sent = calls.single().getDouble("temperature")
        assertTrue("$sent", sent.isFinite())
    }

    @Test fun aZeroStepTakesHomeAssistantsDefaultStep() {
        // HA's frontend reads `target_temp_step || default`: 0 is no step, so 0.5 in °C.
        val store = EntityStore().also { it.putLocal(heat(attrs("target_temp_step" to 0.0))) }
        val card = climate(store)
        assertNull(click(card.byDescription("Increase")))
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(20.5, calls.single().getDouble("temperature"), 1e-9)
        assertNull(click(card.byDescription("Decrease")))
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        // Optimistic: the second press steps from the first one's value.
        assertEquals(20.0, calls.last().getDouble("temperature"), 1e-9)
    }

    @Test fun aNegativeOrEndlessStepNeverSendsNaN() {
        for (step in listOf(-0.5, Double.NaN, Double.POSITIVE_INFINITY)) {
            calls.clear()
            val store = EntityStore().also { it.putLocal(heat(attrs("target_temp_step" to step))) }
            val card = climate(store)
            assertNull("step $step", click(card.byDescription("Increase")))
            ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("step $step", 20.5, calls.single().getDouble("temperature"), 1e-9)
        }
    }

    /** Attributes that throw on any read once [armed]: a state the card's code can't take. */
    private class ThrowingAttrs(private val base: Map<String, Any?>) : AbstractMap<String, Any?>() {
        var armed = false
        private fun check() { if (armed) throw IllegalStateException("a state the click can't take") }
        override val entries: Set<Map.Entry<String, Any?>> get() { check(); return base.entries }
        override fun get(key: String): Any? { check(); return base[key] }
        override fun containsKey(key: String): Boolean { check(); return base.containsKey(key) }
    }

    @Test fun aClickThatThrowsTurnsTheCardIntoItsErrorCard() {
        val bad = ThrowingAttrs(attrs())
        val store = EntityStore().also { it.putLocal(heat(bad)) }
        val card = climate(store)
        val plus = card.byDescription("Increase")
        assertNull(card.failure)
        bad.armed = true
        assertNull("the click reached the main looper", click(plus))
        assertNotNull("the card is HA's error card", card.failure)
        assertEquals(listOf("click"), contained.map { it.first })
        // The error card replaces the card's views: a click already on its way reaches no card (its throw is logged
        // and dropped, as any guarded callback's outside a card is) and still never reaches the looper.
        ShadowLooper.idleMainLooper()
        assertNull(click(plus))
        assertTrue(calls.isEmpty())
    }
}
