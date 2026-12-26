/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** − and + on Mushroom's climate card: its `mushroom-input-number`'s wait (#3674) and rounding (#3675). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomClimateStepsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<String>()
    private val store = EntityStore()

    private fun state(vararg extra: Pair<String, Any?>, state: String = "heat") = EntityState("climate.hall", state, mapOf(
        "friendly_name" to "Hall", "hvac_modes" to listOf("off", "heat", "heat_cool"), "supported_features" to 3,
        "min_temp" to 7, "max_temp" to 30, "target_temp_step" to 0.5, "current_temperature" to 19,
    ) + extra)
    private fun single(v: Any?, vararg extra: Pair<String, Any?>) = state("temperature" to v, *extra)
    private fun range(low: Double, high: Double) = state("target_temp_low" to low, "target_temp_high" to high, state = "heat_cool")

    private fun card(s: EntityState, more: String = "", vars: Map<String, String> = emptyMap(), scope: Map<String, String> = emptyMap()): MushroomClimateCardView {
        calls.clear()
        store.putLocal(s)
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = if (vars.isEmpty()) testTheme() else testTheme(
                catalog = ThemeCatalog(themes = mapOf("Ember" to ThemeCatalog.ThemeDefinition(base = vars))), name = "Ember",
            ),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, data, _ -> calls += "$domain.$service $data" },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("unit_system", JSONObject().put("temperature", "°C")) },
        )
        ctx.cardVars = scope
        val raw = JSONObject("{type: 'custom:mushroom-climate-card', entity: 'climate.hall', show_temperature_control: true$more}")
        return MushroomClimateCardView(ctx, CardConfig(raw.getString("type"), raw)).also {
            activity.setContentView(FrameLayout(activity).apply { addView(it, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT)) })
            ShadowLooper.idleMainLooper()
        }
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun tap(card: View, name: String) { all(card).single { it.contentDescription?.toString() == name }.performClick() }
    private fun value(card: View, text: String) = all(card).filterIsInstance<TextView>().filter { it.isShown && it.text.toString() == text }.map { it.alpha }
    private fun after(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun one(v: String) = """climate.set_temperature {"entity_id":"climate.hall","temperature":$v}"""
    private fun both(low: String, high: String) = """climate.set_temperature {"entity_id":"climate.hall","target_temp_low":$low,"target_temp_high":$high}"""

    @Test
    fun modeAndActionUseSeparateColorsAndModeOverridesWin() {
        val vars = mapOf("mush-rgb-state-climate-heat" to "10, 20, 30", "mush-rgb-deep-orange" to "90, 80, 70",
            "mush-rgb-state-climate-idle" to "40, 50, 60", "mush-rgb-grey" to "70, 80, 90", "mush-rgb-state-climate-off" to "1, 2, 3")
        val c = card(state("hvac_action" to "idle"), ", hvac_modes: ['heat', 'off']", vars)
        fun shape() = all(c.iconView).filterIsInstance<MdiIconView>().first().tintColor
        fun button(mode: String) = all(all(c).single { it.contentDescription == mode }).filterIsInstance<MdiIconView>().single()
        assertEquals(0xFF0A141E.toInt(), shape())
        assertEquals(shape(), button("heat").tintColor)
        val clock = all(c).filterIsInstance<MdiIconView>().single { it.icon == "mdi:clock-outline" }
        assertEquals(0xFF28323C.toInt(), ((clock.parent as View).background as GradientDrawable).color?.defaultColor)
        store.putLocal(state(state = "off"))
        ShadowLooper.idleMainLooper()
        assertEquals(0xFF010203.toInt(), shape())
        assertEquals(0xFF46505A.toInt(), button("off").tintColor)
    }

    @Test
    fun climateTriplesResolveAliasesInTheCardScopeBeforeTheTheme() {
        val c = card(range(19.0, 24.0), vars = mapOf("warm" to "40, 50, 60", "mush-rgb-blue" to "1, 2, 3"),
            scope = mapOf("mush-rgb-state-climate-heat" to "var(--warm)", "warm" to "10, 20, 30",
                "mush-rgb-blue" to "var(--cold)", "cold" to "70, 80, 90"))
        val values = all(c).filterIsInstance<TextView>()
        assertEquals(0xFF0A141E.toInt(), values.single { it.text.toString() == "19.0" }.currentTextColor)
        assertEquals(0xFF46505A.toInt(), values.single { it.text.toString() == "24.0" }.currentTextColor)
    }

    @Test
    fun rangeValuesAndSteppersUseTheHeatAndCoolColors() {
        val c = card(range(19.0, 24.0), vars = mapOf("mush-rgb-deep-orange" to "251, 122, 60", "mush-rgb-state-climate-cool" to "45, 212, 191"))
        for ((text, tint) in listOf("19.0" to 0xFFFB7A3C.toInt(), "24.0" to 0xFF2DD4BF.toInt())) {
            val value = all(c).filterIsInstance<TextView>().single { it.text.toString() == text }
            assertEquals(tint, value.currentTextColor)
            assertEquals(listOf(tint, tint), all(value.parent as View).filterIsInstance<MdiIconView>().map { it.tintColor })
        }
    }

    @Test
    fun fiveQuickPressesAreOneCallTwoSecondsAfterTheLast() {
        val c = card(single(20.0))
        repeat(5) { tap(c, "Increase"); after(300) }
        assertEquals("shown at once, at half strength", listOf(0.5f), value(c, "22.5"))
        after(1500)
        assertEquals(emptyList<String>(), calls)
        after(400)
        assertEquals(listOf(one("22.5")), calls)
        assertEquals(listOf(1f), value(c, "22.5"))
        after(9000)
        assertEquals("only once", 1, calls.size)
    }

    @Test
    fun aPressRoundsAsMushroomDoes() {
        for ((from, step, want) in listOf(Triple(20.3, 0.5, "20.8"), Triple(20.5, 1.0, "22"), Triple(20.04, 0.1, "20.1"), Triple(29.8, 0.5, "30"), Triple(20.0, 2.0, "22"))) {
            val c = card(single(from, "target_temp_step" to step))
            tap(c, "Increase")
            after(2000)
            assertEquals("$from and $step", listOf(one(want)), calls)
        }
        assertEquals("a step of 2 keeps a decimal", 1, value(card(single(20.0, "target_temp_step" to 2)), "20.0").size)
        assertEquals("a step of 1 has none", 1, value(card(single(20.0, "target_temp_step" to 1)), "20").size)
    }

    @Test
    fun theEndsOfARangeGoTogether() {
        val c = card(range(20.0, 24.0))
        tap(c, "Increase lower target temperature")
        after(1000)
        tap(c, "Increase upper target temperature")
        tap(c, "Increase upper target temperature")
        assertEquals(emptyList<String>(), calls)
        after(1000)
        assertEquals("two seconds after the first", listOf(both("20.5", "25")), calls)
        after(5000)
        assertEquals("and only once", 1, calls.size)
        // The low one stops where the high one waits.
        val near = card(range(20.0, 21.0))
        tap(near, "Decrease upper target temperature")
        repeat(3) { tap(near, "Increase lower target temperature") }
        after(2000)
        assertEquals(both("20.5", "20.5"), calls.last())
        // The low one was pressed up to where the high one waits, and is due first.
        val far = card(range(20.0, 21.0))
        tap(far, "Increase upper target temperature")
        after(100)
        repeat(3) { tap(far, "Increase lower target temperature") }
        after(100)
        tap(far, "Increase upper target temperature")
        after(5000)
        assertEquals(listOf(both("21.5", "22")), calls)
        val closed = card(range(20.0, 21.0))
        tap(closed, "Increase upper target temperature")
        repeat(3) { tap(closed, "Increase lower target temperature") }
        (closed.parent as ViewGroup).removeView(closed)
        assertEquals("a card that goes away", listOf(both("21.5", "21.5")), calls)
    }

    /** Some devices start heating on a new target, so a press doesn't outlive the thermostat being turned off. */
    @Test
    fun turningOffDropsThePressesThatWait() {
        val off = state("temperature" to 20.0, state = "off")
        val offRange = range(20.0, 24.0).copy(state = "off")
        for (closes in listOf(false, true)) {
            val c = card(single(20.0))
            tap(c, "Increase")
            store.putLocal(off)
            if (closes) (c.parent as ViewGroup).removeView(c) else after(100)
            if (!closes) assertEquals("the target it has", listOf(1f), value(c, "20.0"))
            after(5000)
            assertEquals("closes: $closes", emptyList<String>(), calls)
            val r = card(range(20.0, 24.0))
            tap(r, "Increase lower target temperature")
            tap(r, "Increase upper target temperature")
            store.putLocal(offRange)
            if (closes) (r.parent as ViewGroup).removeView(r)
            after(5000)
            assertEquals("a range, closes: $closes", emptyList<String>(), calls)
        }
        val c = card(off)
        tap(c, "Increase")
        store.putLocal(off.copy(attributes = off.attributes + ("current_temperature" to 18)))
        after(5000)
        assertEquals("pressed while it's off", listOf(one("20.5")), calls)
    }

    @Test
    fun aPressStaysWithinTheLimitsAtTheTimeItsSent() {
        val c = card(single(29.0))
        tap(c, "Increase")
        store.putLocal(single(29.0, "max_temp" to 29))
        after(100)
        assertEquals("shown as it's sent", listOf(0.5f), value(c, "29.0"))
        after(5000)
        assertEquals(listOf(one("29")), calls)
        val hidden = card(single(20.0))
        tap(hidden, "Increase")
        hidden.setViewHidden(true)
        store.putLocal(single(20.0, "min_temp" to 22))
        after(5000)
        assertEquals("in a view that isn't shown", listOf(one("22")), calls)
    }

    @Test
    fun theThemeAndCardModSetTheWait() {
        val style = ", card_mod: {style: ':host { --input-number-debounce: %s; }'}"
        val now = card(single(20.0), style.format("0"))
        tap(now, "Increase")
        assertEquals("0 is at once", listOf(one("20.5")), calls)
        val soon = card(single(20.0), style.format("500ms"))
        tap(soon, "Increase")
        after(300)
        assertEquals("not within 500 ms", emptyList<String>(), calls)
        after(300)
        assertEquals("500ms is 500", listOf(one("20.5")), calls)
        val none = card(single(20.0), style.format("soon"))
        tap(none, "Increase")
        after(1500)
        assertEquals("no number is 2 s", emptyList<String>(), calls)
        after(700)
        assertEquals("and then it's sent", 1, calls.size)
    }

    @Test
    fun aCardThatGoesAwaySendsOnce() {
        val c = card(single(20.0))
        tap(c, "Decrease")
        (c.parent as ViewGroup).removeView(c)
        after(5000)
        assertEquals(listOf(one("19.5")), calls)
    }

    @Test
    fun nothingIsSentToAThermostatThatCantTakeIt() {
        for (next in listOf(state("temperature" to 20.0, state = "unavailable"), state(state = "off"), range(20.0, 24.0))) {
            val c = card(single(20.0))
            tap(c, "Increase")
            store.putLocal(next)
            after(5000)
            assertEquals(next.state, emptyList<String>(), calls)
        }
        val c = card(range(20.0, 24.0))
        tap(c, "Increase lower target temperature")
        store.putLocal(single(22.0))
        after(5000)
        assertEquals("a range that became one target", emptyList<String>(), calls)
    }

    @Test
    fun aReadingThatChangesLeavesThePress() {
        val c = card(single(20.0))
        tap(c, "Increase")
        store.putLocal(single(20.0, "current_temperature" to 19.5))
        after(100)
        assertEquals(listOf(0.5f), value(c, "20.5"))
        after(2000)
        assertEquals(listOf(one("20.5")), calls)
        // There and back is sent as well.
        val d = card(single(20.0))
        tap(d, "Increase")
        tap(d, "Decrease")
        after(2000)
        assertEquals(listOf(one("20")), calls)
    }
}
