/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.BadgeWrapRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildBadge
import dev.glassworks.engine.vitro.ui.buildBadgeBar
import dev.glassworks.engine.vitro.ui.setWaiting
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** HA's `power-total`, `gas-total` and `water-total` badges (#3829). EnergyOracleTest holds their numbers to HA's own code. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class EnergyBadgesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val asked = ArrayList<String>()
    private val opened = ArrayList<String>()
    private val watched = ArrayList<String>()
    private var refusal: String? = null
    private var version = "2026.12.2"

    /** Set: Home Assistant answers once these run. */
    private var late: ArrayList<() -> Unit>? = null

    private var january: JSONObject? = null

    private fun source(type: String, rate: String) = JSONObject().put("type", type).put("stat_rate", rate)
    private var sources = JSONArray().put(source("solar", "sensor.sun")).put(source("grid", "sensor.grid")).put(source("gas", "sensor.gas"))

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = { opened += it },
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, haConfig = { JSONObject().put("time_zone", "America/Chicago").put("version", version) },
            watchEntity = { watched += it },
            // On the hour: the energy is read again at 20 past, which a minute of waiting must not reach.
            now = { 1_800_000_000_000L },
            callWs = { msg, answer ->
                val done: (Boolean, Any?, JSONObject?) -> Unit = { ok, result, error -> late?.add { answer(ok, result, error) } ?: answer(ok, result, error) }
                asked += msg.getString("type")
                val code = refusal
                if (code != null) done(false, null, JSONObject().put("code", code))
                else if (msg.getString("type") == "energy/get_prefs") done(true, january ?: JSONObject().put("energy_sources", sources), null)
                else done(true, JSONObject(), null)
            },
        )
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun put(id: String, state: String, unit: String?) = store.putLocal(EntityState(id, state, if (unit == null) emptyMap() else mapOf("unit_of_measurement" to unit)))
    private fun home() {
        put("sensor.sun", "1.25", "kW")
        put("sensor.grid", "-250", "W")
        put("sensor.gas", "1.2", "m³/h")
    }

    private fun page() = VitroView(activity, store, 0xFF000000.toInt())
    private fun badge(json: String): View = page().buildBadge(JSONObject(json).let { CardConfig(it.getString("type"), it) }, ctx)!!.also(::show)
    private fun show(v: View) {
        activity.setContentView(FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        idle()
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString().replace('\u00A0', ' ') }

    @After fun words() = HaText.reset()

    @Test fun energyBadgesRestoreTheThemedPillAfterLoading() {
        home()
        val theme = ctx.theme.copy(vars = ctx.theme.vars + mapOf("ha-badge-size" to "52px", "ha-badge-icon-size" to "28px"))
        val c = VitroCardContext(ctx.session, ctx.scope.copy(theme = theme))
        val badge = page().buildBadge(CardConfig("power-total", JSONObject()), c)!!
        badge.measure(0, 0)
        assertEquals(0, badge.measuredHeight)
        assertEquals(0, badge.minimumWidth)
        show(badge)
        badge.measure(0, 0)
        assertEquals(c.px(52f), badge.measuredHeight)
        assertEquals(c.px(52f), badge.minimumWidth)
        assertEquals("1 kW", texts(badge).last())
    }

    @Test fun aBadgeSaysWhatTheHomeUsesNowAndFollowsItsSensors() {
        home()
        val power = badge("""{"type": "power-total"}""")
        assertEquals(listOf("Power usage", "1 kW"), texts(power))
        put("sensor.grid", "-1000", "W")
        idle()
        assertEquals(listOf("Power usage", "250 W"), texts(power))
        put("sensor.sun", "unavailable", "kW")
        put("sensor.grid", "80", "W")
        idle()
        assertEquals("an unavailable sensor is left out", listOf("Power usage", "80 W"), texts(power))
        assertEquals(listOf("sensor.sun", "sensor.grid"), watched.distinct())
        assertEquals("a title of its own", listOf("Gas now", "1.2 m³/h"), texts(badge("""{"type": "gas-total", "title": "Gas now"}""")))
        assertEquals("no sensor", listOf("Water flow rate", "0"), texts(badge("""{"type": "water-total"}""")))
    }

    /** Under the screensaver, or on a hidden page: no message for a changed sensor, and the number is right as it shows again. */
    @Test fun aBadgeThatWaitsDoesNothingAndIsRightAsItShows() {
        home()
        val power = badge("""{"type": "power-total"}""")
        assertEquals(listOf("Power usage", "1 kW"), texts(power))
        val asks = asked.size
        setWaiting(power, true)
        for (watts in 1..20) {
            put("sensor.grid", "$watts", "W")
            assertTrue("a message for $watts W", shadowOf(Looper.getMainLooper()).isIdle)
        }
        put("sensor.sun", "0", "kW")
        idle(60_000)
        assertEquals(listOf("Power usage", "1 kW"), texts(power))
        setWaiting(power, false)
        assertEquals("before anything else runs", listOf("Power usage", "20 W"), texts(power))
        assertEquals("nothing is asked again", asks, asked.size)
        put("sensor.grid", "30", "W")
        idle()
        assertEquals(listOf("Power usage", "30 W"), texts(power))
    }

    /** The sources come with an answer, so what follows them can be made while the badge already waits. */
    @Test fun aBadgeWhoseSourcesArriveUnderTheScreensaverRestsToo() {
        home()
        val answers = ArrayList<() -> Unit>()
        late = answers
        val power = badge("""{"type": "power-total"}""")
        setWaiting(power, true)
        assertTrue(answers.isNotEmpty())
        answers.forEach { it() }
        idle(1_000)
        for (watts in 1..10) {
            put("sensor.grid", "$watts", "W")
            assertTrue("a message for $watts W", shadowOf(Looper.getMainLooper()).isIdle)
        }
        setWaiting(power, false)
        assertEquals(listOf("Power usage", "1.26 kW"), texts(power))
    }

    @Test fun thePowerBadgeAddsGridSolarAndBatteryInThatOrderBeforeRounding() {
        sources = JSONArray().put(source("grid", "sensor.grid")).put(source("battery", "sensor.battery")).put(source("solar", "sensor.sun"))
        put("sensor.grid", "1000.3", "W")
        put("sensor.battery", "32.1", "W")
        put("sensor.sun", "22.6", "W")
        assertEquals(listOf("Power usage", "1.06 kW"), texts(badge("""{"type": "power-total"}""")))
    }

    @Test fun anExternalStatisticDoesNotDelayTheFirstNumber() {
        sources = JSONArray().put(source("grid", "source:meter")).put(source("solar", "sensor.sun"))
        put("sensor.sun", "1.25", "kW")
        val power = badge("""{"type": "power-total"}""")
        assertEquals(listOf("Power usage", "1.25 kW"), texts(power))
        assertEquals(listOf("sensor.sun"), watched)
    }

    @Test fun badgesAloneReadTheSettingsAndNoStatistics() {
        home()
        badge("""{"type": "power-total"}""")
        idle(3_700_000)
        assertEquals("nor an hour later", listOf("energy/get_prefs"), asked)
    }

    /** `ha-badge` without `type="button"`. */
    @Test fun aTapDoesNothing() {
        home()
        val power = badge("""{"type": "power-total"}""")
        power.performClick()
        assertFalse(power.isClickable)
        assertEquals(emptyList<String>(), opened)
    }

    /** Home Assistant's page has every state from the start: no "0 W" while they're on their way. */
    @Test fun itsFirstNumberWaitsForItsSensors() {
        put("sensor.sun", "1.25", "kW")
        val power = badge("""{"type": "power-total"}""")
        assertEquals(emptyList<String>(), texts(power))
        put("sensor.grid", "250", "W")
        idle()
        assertEquals(listOf("Power usage", "1.5 kW"), texts(power))
        val gas = badge("""{"type": "gas-total"}""")
        idle(4_000)
        assertEquals("one that never comes is done without", listOf("Gas flow rate", "0"), texts(gas))
    }

    /** A user who may not read the settings, or a Home Assistant still starting: nothing in it, and no error. */
    @Test fun aRefusedCallLeavesItEmptyBetweenItsGaps() {
        home()
        store.putLocal(EntityState("switch.fan", "off", emptyMap()))
        val row = """[{"type": "entity", "entity": "switch.fan"}, {"type": "power-total"}, {"type": "entity", "entity": "switch.fan"}]"""
        fun lefts(): List<Int> {
            val badges = JSONArray(row).let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { CardConfig(it.getString("type"), it) } } }
            val bar = page().buildBadgeBar(badges, ctx, wrap = true)
            show(bar)
            val rows = all(bar).filterIsInstance<BadgeWrapRow>().single()
            bar.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), 0)
            bar.layout(0, 0, 900, bar.measuredHeight)
            assertEquals("a 36 px row", ctx.px(36f), rows.height)
            return (0 until rows.childCount).map { rows.getChildAt(it).width }
        }
        refusal = "unauthorized"
        val (first, empty, last) = lefts()
        assertEquals("nothing in it", 0, empty)
        assertEquals(first, last)
        refusal = "not_found"
        // `EMPTY_PREFERENCES`: a home that never set its energy up.
        assertEquals(listOf("Power usage", "0 W"), texts(badge("""{"type": "power-total", "collection_key": "energy_other"}""")))
    }

    /** 2027.1's `energy-rate-total`: heat's meters add up as power, and an older badge can name another resource. */
    @Test fun aRateBadgeFollowsTheMetersOfTheResourceItNames() {
        januaryWords()
        version = "2027.1.0"
        january = JSONObject("""{"devices":[],"fixed_costs":[],"sources":[
            {"resource":"heat","type":"meter","stat_energy_from":"sensor.a","stat_rate":"sensor.boiler"},
            {"resource":"heat","type":"meter","stat_energy_from":"sensor.b","stat_rate":"sensor.pump"},
            {"resource":"heat","type":"meter","stat_energy_from":"sensor.c","stat_rate":"sensor.back"},
            {"resource":"gas","type":"meter","stat_energy_from":"sensor.d","stat_rate":"sensor.gas"}]}""")
        put("sensor.boiler", "1.5", "kW")
        put("sensor.pump", "1000", "BTU/h")
        put("sensor.back", "-400", "W")
        put("sensor.gas", "1.2", "m³/h")
        val heat = badge("""{"type": "energy-rate-total", "resource": "heat"}""")
        assertEquals("less than nothing is nothing", listOf("Heat power", "1.793 kW"), texts(heat))
        put("sensor.boiler", "unavailable", "kW")
        idle()
        assertEquals(listOf("Heat power", "293 W"), texts(heat))
        assertEquals(listOf("Gas flow rate", "1.2 m³/h"), texts(badge("""{"type": "energy-rate-total", "resource": "gas"}""")))
        assertEquals(listOf("Gas flow rate", "1.2 m³/h"), texts(badge("""{"type": "water-total", "resource": "gas"}""")))
        assertEquals("a title of its own", "Boiler", texts(badge("""{"type": "energy-rate-total", "resource": "heat", "title": "Boiler"}""")).first())
    }

    /** `getPowerFromState` takes a unit it doesn't know as watts, and a sensor that isn't there as nothing. */
    @Test fun aHeatBadgeWithAnUnknownUnitOrWithoutItsSensorStillHasANumber() {
        januaryWords()
        version = "2027.1.0"
        january = JSONObject("""{"devices":[],"fixed_costs":[],"sources":[{"resource":"heat","type":"meter","stat_energy_from":"sensor.a","stat_rate":"sensor.boiler"}]}""")
        val heat = badge("""{"type": "energy-rate-total", "resource": "heat"}""")
        idle(4_000)
        assertEquals(listOf("Heat power", "0 W"), texts(heat))
        put("sensor.boiler", "12", "zz")
        idle()
        assertEquals(listOf("Heat power", "12 W"), texts(heat))
        put("sensor.boiler", "unknown", null)
        idle()
        assertEquals(listOf("Heat power", "0 W"), texts(heat))
    }

    @Test fun aViewWithThemIsNative() {
        fun reason(badge: String) = WebFallback.viewReason(LovelaceParser.parseView(0, JSONObject("""{"badges": ["switch.fan", $badge], "cards": [{"type": "tile", "entity": "switch.fan"}]}""")))
        for (b in listOf("power-total", "gas-total", "water-total")) assertNull(b, reason("""{"type": "$b"}"""))
        assertNull(reason("""{"type": "power-total", "title": "Now", "collection_key": "energy_home", "visibility": [{"condition": "state", "entity": "switch.fan", "state": "off"}]}"""))
        assertNotNull("HA shows an error", reason("""{"type": "power-total", "collection_key": "home"}"""))
        assertNotNull(reason("""{"type": "entity-filter", "entities": ["switch.fan"]}"""))
    }
}
