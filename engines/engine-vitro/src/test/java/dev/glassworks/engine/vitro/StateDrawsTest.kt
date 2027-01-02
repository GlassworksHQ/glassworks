/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.StateDraws
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Which states wait for each other before they're drawn, how long, and what never waits ([StateDraws]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class StateDrawsTest {
    private val draws = StateDraws(Handler(Looper.getMainLooper()))

    /** What was drawn, and when, ms since the test began. */
    private val drawn = ArrayList<Pair<String, Long>>()
    private val renders = HashMap<String, Runnable>()
    private var start = 0L

    @Before
    fun setUp() {
        pass(1_000)
        start = SystemClock.uptimeMillis()
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun now() = SystemClock.uptimeMillis() - start
    private fun change(card: String, waits: Boolean = true) {
        draws.draw(renders.getOrPut(card) { Runnable { drawn += card to now() } }, waits)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun sensor(state: String, id: String = "sensor.power", attrs: Map<String, Any?> = mapOf("unit_of_measurement" to "W")) =
        EntityState(id, state, attrs)

    @Test
    fun aNumberAfterAQuietWindowIsDrawnAtOnce() {
        repeat(3) {
            change("a")
            pass(5_000)
        }
        assertEquals(listOf("a" to 0L, "a" to 5_000L, "a" to 10_000L), drawn)
    }

    @Test
    fun aBurstIsDrawnAsItComes() {
        for (i in 1..20) {
            change("card $i")
            pass(2)
        }
        assertEquals("each of the twenty at once", (1..20).map { "card $it" to (it - 1) * 2L }, drawn)
    }

    @Test
    fun tenNumbersASecondShareAFrameAndNoneWaitsLongerThanTheWindow() {
        val came = HashMap<String, Long>()
        for (i in 0 until 50) {
            came["card $i"] = now()
            change("card $i")
            pass(100)
        }
        pass(300)
        assertEquals("every one is drawn, once", (0 until 50).map { "card $it" }, drawn.map { it.first })
        assertTrue("${drawn.map { it.second }.distinct().size} frames", drawn.map { it.second }.distinct().size <= 26)
        for ((card, at) in drawn) assertTrue("$card waited ${at - came.getValue(card)} ms", at - came.getValue(card) <= StateDraws.WINDOW_MS)
    }

    @Test
    fun fiveHzNumbersDoNotPhaseBeatIntoWaitingAFullWindow() {
        val came = HashMap<String, Long>()
        for (i in 0 until 20) {
            came["sensor $i"] = now()
            change("sensor $i")
            pass(200)
        }
        pass(StateDraws.WINDOW_MS)
        assertEquals(20, drawn.size)
        for ((card, at) in drawn) {
            assertEquals("$card draws without phase-beat stall", 0L, at - came.getValue(card))
        }
    }

    @Test
    fun whatSwitchesIsDrawnAtOnceAndTakesTheNumbersAlong() {
        change("a")
        pass(100)
        change("b")
        change("c")
        pass(20)
        change("lock", waits = false)
        assertEquals(setOf("b" to 120L, "c" to 120L, "lock" to 120L), drawn.drop(1).toSet())
        pass(1_000)
        assertEquals("nothing is drawn twice", 4, drawn.size)
    }

    @Test
    fun aWaitingCardThatSwitchesIsDrawnAtOnceAndOnce() {
        change("a")
        pass(100)
        change("b")
        change("b", waits = false)
        assertEquals(listOf("a" to 0L, "b" to 100L), drawn)
        pass(1_000)
        assertEquals(2, drawn.size)
    }

    @Test
    fun nothingWaitsForSecondsAfterATouch() {
        change("a")
        pass(100)
        change("b")
        draws.acted()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("what waited is drawn with the touch", "b" to 100L, drawn.last())
        for (i in 1..40) {
            pass(100)
            change("answer $i")
            assertEquals("answer $i" to now(), drawn.last())
        }
        pass(StateDraws.ANSWER_MS)
        change("x")
        pass(100)
        change("y")
        assertEquals("they wait again after", "x", drawn.last().first)
    }

    @Test
    fun aFrameThatComesAnywayTakesThemAlong() {
        change("a")
        pass(100)
        change("b")
        assertTrue(draws.frame())
        assertEquals("b" to 100L, drawn.last())
        assertFalse("nothing waits any more", draws.frame())
        pass(1_000)
        assertEquals(2, drawn.size)
    }

    @Test
    fun updatesThatNeverStopDontPushTheEndBack() {
        change("a")
        pass(60)
        val first = now()
        change("b")
        // One every 20 ms, for a second: the first that waits is still drawn WINDOW_MS after it came at the latest.
        for (i in 1..50) {
            pass(20)
            change("c$i")
        }
        val at = drawn.first { it.first == "b" }.second
        assertTrue("b waited ${at - first} ms", at - first <= StateDraws.WINDOW_MS)
        pass(250)
        val came = (1..50).associate { "c$it" to 60L + it * 20L }
        for ((card, drawnAt) in drawn.filter { it.first in came }) assertTrue(card, drawnAt - came.getValue(card) <= StateDraws.WINDOW_MS)
        assertEquals(52, drawn.size)
    }

    @Test
    fun nothingWaitsWhileAFingerHoldsSomething() {
        change("a")
        pass(100)
        draws.touched(down = true)
        // A slider held still for longer than an answer may take.
        pass(StateDraws.ANSWER_MS + 1_000)
        change("b")
        pass(100)
        change("c")
        assertEquals("c" to now(), drawn.last())
        draws.touched(down = false)
        pass(StateDraws.ANSWER_MS - 100)
        change("d")
        pass(60)
        change("e")
        assertEquals("the answer to letting go", "e" to now(), drawn.last())
    }

    @Test
    fun nothingWaitsUnderAnOpenSheet() {
        var open = false
        draws.sheetOpen = { open }
        change("a")
        pass(100)
        open = true
        change("b")
        assertEquals("b" to 100L, drawn.last())
        open = false
        pass(60)
        change("c")
        assertEquals("closed again, it waits", "b", drawn.last().first)
    }

    @Test
    fun whatRunsAfterADrawWaitsForIt() {
        change("a")
        pass(100)
        change("b")
        draws.afterDraw { drawn += "after b" to now() }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("not yet", "a", drawn.last().first)
        pass(250)
        assertEquals(listOf("b", "after b"), drawn.takeLast(2).map { it.first })
        assertEquals(drawn[drawn.size - 2].second, drawn.last().second)
        draws.afterDraw { drawn += "after nothing" to now() }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("after nothing" to now(), drawn.last())
    }

    @Test
    fun onlyASensorsNewNumberMayWait() {
        assertTrue(StateDraws.mayWait(sensor("21.4"), sensor("21.5")))
        assertTrue("its attributes alone", StateDraws.mayWait(sensor("-3"), sensor("-3")))
        val atOnce = listOf(
            "gone unavailable" to (sensor("21.5") to sensor("unavailable")), "back from unavailable" to (sensor("unavailable") to sensor("21.5")),
            "gone unknown" to (sensor("21.5") to sensor("unknown")), "back from unknown" to (sensor("unknown") to sensor("21.5")),
            "new" to (null to sensor("21.5")), "removed" to (sensor("21.5") to null), "from blank" to (sensor("") to sensor("1")),
            "a text" to (sensor("running") to sensor("done")), "a date" to (sensor("2026-12-23") to sensor("2026-12-24")),
            "a version" to (sensor("1.2.3") to sensor("1.2.4")),
            "a code, not a quantity" to (sensor("1", attrs = emptyMap()) to sensor("2", attrs = emptyMap())),
            "a countdown in seconds" to (sensor("30", attrs = mapOf("unit_of_measurement" to "s", "device_class" to "duration")) to
                sensor("29", attrs = mapOf("unit_of_measurement" to "s", "device_class" to "duration"))),
            "attempts left, with a state class" to (sensor("3", "sensor.door_attempts_left", mapOf("state_class" to "measurement")) to
                sensor("2", "sensor.door_attempts_left", mapOf("state_class" to "measurement"))),
            "a numeric device class without a unit" to (sensor("3", attrs = mapOf("device_class" to "power")) to sensor("2", attrs = mapOf("device_class" to "power"))),
            "a blank unit" to (sensor("3", attrs = mapOf("unit_of_measurement" to " ")) to sensor("2", attrs = mapOf("unit_of_measurement" to " "))),
            "a point in time" to (sensor("1766476800", attrs = mapOf("device_class" to "timestamp")) to
                sensor("1766476801", attrs = mapOf("device_class" to "timestamp"))),
            "a door code's attempts left" to (sensor("3", "sensor.door_attempts_left", emptyMap()) to sensor("2", "sensor.door_attempts_left", emptyMap())),
            "a battery" to (sensor("21", attrs = mapOf("unit_of_measurement" to "%", "device_class" to "battery")) to
                sensor("20", attrs = mapOf("unit_of_measurement" to "%", "device_class" to "battery"))),
        )
        for ((what, states) in atOnce) assertFalse(what, StateDraws.mayWait(states.first, states.second))
        for (unit in listOf("s", "min", "h", "d", "ms", "\u03BCs", "\u00B5s", "w", "y")) {
            val of = mapOf("unit_of_measurement" to unit)
            assertFalse("a countdown in $unit without a device class", StateDraws.mayWait(sensor("30", attrs = of), sensor("29", attrs = of)))
        }
        // Months share their unit with meters, which are what a sensor measures in.
        for (unit in listOf("m", "W", "%", "\u00B0C", "km/h", "kWh")) {
            val of = mapOf("unit_of_measurement" to unit)
            assertTrue(unit, StateDraws.mayWait(sensor("30", attrs = of), sensor("29", attrs = of)))
        }
        for (d in listOf("light", "switch", "lock", "alarm_control_panel", "binary_sensor", "timer", "number", "input_number", "climate", "cover", "valve", "siren", "person")) {
            assertFalse(d, StateDraws.mayWait(sensor("1", "$d.x"), sensor("2", "$d.x")))
        }
    }

    @Test
    fun aCardItsNumbersMayStyleDoesntWait() {
        assertTrue(StateDraws.mayWait(LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "sensor.power"}"""))))
        assertFalse(StateDraws.mayWait(LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "sensor.power", "card_mod": {"style": "ha-card { color: red }"}}"""))))
    }

    @Test
    fun aHoldKeepsNumbersUntilItsReleaseOrTheCap() {
        var held = true
        draws.hold = { held }
        change("sensor")
        assertTrue("a number waits", drawn.isEmpty())
        assertFalse("no frame takes it along", draws.frame())
        draws.acted()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("nor does a touch", drawn.isEmpty())
        held = false
        draws.releaseHold()
        assertEquals(listOf("sensor"), drawn.map { it.first })

        drawn.clear()
        held = true
        change("never released")
        assertTrue(drawn.isEmpty())
        pass(StateDraws.HOLD_MAX_MS)
        assertEquals(listOf("never released"), drawn.map { it.first })
    }

    @Test
    fun whatSwitchesIsDrawnAtOnceDuringAHold() {
        draws.hold = { true }
        change("sensor")
        pass(20)
        change("lock", waits = false)
        assertEquals("with the number that waited", setOf("sensor" to 20L, "lock" to 20L), drawn.toSet())
    }

    @Test
    fun aWaitThatBeganBeforeTheHoldGoesOnWithIt() {
        change("a")
        pass(100)
        change("b")
        draws.hold = { true }
        pass(StateDraws.WINDOW_MS)
        assertEquals("its window ended during the hold", listOf("a"), drawn.map { it.first })
        pass(StateDraws.HOLD_MAX_MS)
        assertEquals("b", drawn.last().first)
        assertTrue("b waited ${drawn.last().second - 100} ms", drawn.last().second - 100 <= StateDraws.HOLD_MAX_MS)
    }
}
