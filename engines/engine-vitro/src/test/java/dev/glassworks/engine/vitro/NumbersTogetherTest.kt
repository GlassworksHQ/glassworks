/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.StateDraws
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** [StateDraws] on a dashboard: which cards' numbers wait for each other, and what shows at once whatever waits. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NumbersTogetherTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to id.substringAfter('.')) + attrs.toMap()))

    private fun watts(id: String, state: String) = put(id, state, "unit_of_measurement" to "W", "device_class" to "power")
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun shows(v: View, words: String) = all(v).filter { it.isShown }.flatMap(::drawnWords).any { words in it }

    /** A dashboard of [cards], quiet for longer than any wait. */
    private fun dashboard(vararg cards: String): VitroView {
        watts("sensor.other", "1")
        watts("sensor.power", "100")
        put("switch.fan", "off")
        put("lock.door", "locked")
        put("alarm_control_panel.home", "armed_away")
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "One", "path": "one", "cards": [
            {"type": "tile", "entity": "sensor.other"}, ${cards.joinToString()}]}, {"title": "Two", "path": "two", "cards": []}]}""")), null)
        activity.setContentView(vv)
        pass(10_000)
        return vv
    }

    /** Opens the time in which numbers wait: another sensor's came first, longer ago than one report takes. */
    private fun anotherNumberCame() {
        watts("sensor.other", (SystemClock.uptimeMillis() % 1000).toString())
        idle()
        pass(StateDraws.TOGETHER_MS + 10)
    }

    private val waits = mapOf(
        "tile" to """{"type": "tile", "entity": "sensor.power"}""",
        "entities row" to """{"type": "entities", "entities": ["sensor.power"]}""",
        "entities row with a second line" to """{"type": "entities", "entities": [{"entity": "sensor.power", "secondary_info": "entity-id"}]}""",
        "glance" to """{"type": "glance", "entities": ["sensor.power"]}""",
        "entity card" to """{"type": "entity", "entity": "sensor.power"}""",
        "sensor card" to """{"type": "sensor", "entity": "sensor.power"}""",
    )

    @Test
    fun theCardsThatOnlyShowANumberWaitForTheWindowAtMost() {
        for ((what, card) in waits) {
            val vv = dashboard(card)
            assertTrue("$what shows its first number at once", shows(vv, "100"))
            anotherNumberCame()
            watts("sensor.power", "200")
            idle()
            assertFalse("$what waits", shows(vv, "200"))
            watts("sensor.power", "300")
            pass(StateDraws.WINDOW_MS)
            assertTrue("$what shows the newest", shows(vv, "300"))
            assertFalse("$what never shows the one before", shows(vv, "200"))
        }
    }

    @Test
    fun theOtherCardsDontWait() {
        val cards = mapOf(
            "gauge" to """{"type": "gauge", "entity": "sensor.power", "max": 1000, "severity": {"green": 0, "red": 150}}""",
            "bar-card" to """{"type": "custom:bar-card", "entity": "sensor.power", "max": 1000}""",
            "button-card" to """{"type": "custom:button-card", "entity": "sensor.power", "show_state": true}""",
            "a tile with card_mod" to """{"type": "tile", "entity": "sensor.power", "card_mod": {"style": "ha-card { color: red }"}}""",
            "an entities card with card_mod" to """{"type": "entities", "entities": ["sensor.power"], "card_mod": {"style": "ha-card { color: red }"}}""",
            "an entity filter" to """{"type": "entity-filter", "state_filter": [{"operator": ">", "value": 50}], "entities": ["sensor.power"]}""",
        )
        for ((what, card) in cards) {
            val vv = dashboard(card)
            val others = all(vv).filterIsInstance<CardSurface>().filter { !shows(it, "other") }
            assertTrue(what, others.isNotEmpty())
            anotherNumberCame()
            val renders = others.sumOf { it.rendersRun }
            watts("sensor.power", "200")
            idle()
            assertTrue("$what draws it at once", others.sumOf { it.rendersRun } > renders)
        }
    }

    @Test
    fun whatSwitchesShowsAtOnceAndTakesTheNumbersAlong() {
        val vv = dashboard(waits.getValue("tile"), """{"type": "tile", "entity": "switch.fan"}""", """{"type": "tile", "entity": "lock.door"}""",
            """{"type": "tile", "entity": "alarm_control_panel.home"}""")
        for ((id, state) in listOf("switch.fan" to "on", "lock.door" to "unlocked", "alarm_control_panel.home" to "triggered")) {
            anotherNumberCame()
            val number = "${300 + id.length}"
            watts("sensor.power", number)
            idle()
            assertFalse(shows(vv, number))
            val card = all(vv).filterIsInstance<CardSurface>().single { shows(it, id.substringAfter('.')) }
            val renders = card.rendersRun
            put(id, state)
            idle()
            assertEquals("$id at once", renders + 1, card.rendersRun)
            assertTrue("with the number that waited", shows(vv, number))
            pass(1_000)
        }
    }

    @Test
    fun asMoreInfoComesInNumbersWaitAndWhatSwitchesDoesnt() {
        val vv = dashboard(waits.getValue("tile"), """{"type": "tile", "entity": "switch.fan"}""", """{"type": "tile", "entity": "lock.door"}""",
            """{"type": "tile", "entity": "alarm_control_panel.home"}""")
        // Frame by frame: the looper's own frames run the entrance to its end at once.
        fun frames(n: Int) = repeat(n) { pass(16) }
        val coming = { checkNotNull(vv.moreInfo).isEntering }
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        try {
            for ((id, state) in listOf("switch.fan" to "on", "lock.door" to "unlocked", "alarm_control_panel.home" to "triggered")) {
                val card = all(vv).filterIsInstance<CardSurface>().single { shows(it, id.substringAfter('.')) }
                vv.openMoreInfo("sensor.other", null)
                val number = "${400 + id.length}"
                watts("sensor.power", number)
                frames(3)
                assertTrue("it's still coming in", coming())
                assertFalse("the number waits", shows(vv, number))
                val renders = card.rendersRun
                put(id, state)
                frames(2)
                assertTrue("and still", coming())
                assertEquals("$id at once", renders + 1, card.rendersRun)
                vv.closeMoreInfo()
                frames(60)
            }
        } finally {
            ShadowChoreographer.setPaused(false)
        }
    }

    @Test
    fun theNumbersThatWaitedForMoreInfoShowBehindItsLastFrame() {
        val vv = dashboard(waits.getValue("tile"))
        vv.openMoreInfo("sensor.other", null)
        watts("sensor.power", "500")
        val came = SystemClock.uptimeMillis()
        val sheet = checkNotNull(vv.moreInfo)
        val end = checkNotNull(sheet.onEnterEnd)
        var early: Boolean? = null
        sheet.onEnterEnd = {
            end()
            vv.viewTreeObserver.dispatchOnPreDraw()
            early = shows(vv, "500")
        }
        while (sheet.isEntering) pass(5)
        assertEquals("the number in the entrance's last frame", false, early)
        pass(40)
        assertTrue("before the cap", SystemClock.uptimeMillis() - came < StateDraws.HOLD_MAX_MS)
        assertTrue("the number shows once the dialog is there", shows(vv, "500"))
    }

    @Test
    fun unavailableShowsAtOnceBothWays() {
        val vv = dashboard(waits.getValue("tile"))
        val tile = all(vv).filterIsInstance<CardSurface>().single { shows(it, "power") }
        for (state in listOf("unavailable", "150", "unknown", "160")) {
            anotherNumberCame()
            val renders = tile.rendersRun
            watts("sensor.power", state)
            idle()
            assertEquals("to $state", renders + 1, tile.rendersRun)
            pass(1_000)
        }
    }

    @Test
    fun aNumberAfterUnavailableShowsAtOnceThoughTheCardWasAwayInBetween() {
        val vv = dashboard(waits.getValue("tile"))
        val tile = all(vv).filterIsInstance<CardSurface>().single { shows(it, "power") }
        val home = tile.parent as ViewGroup
        val at = home.indexOfChild(tile)
        val lp = tile.layoutParams
        home.removeView(tile)
        idle()
        watts("sensor.power", "unavailable")
        idle()
        home.addView(tile, at, lp)
        idle()
        anotherNumberCame()
        val renders = tile.rendersRun
        watts("sensor.power", "150")
        idle()
        assertEquals("back from unavailable", renders + 1, tile.rendersRun)
        assertTrue(shows(vv, "150"))
    }

    @Test
    fun aConditionOnANumberIsCheckedAtOnce() {
        val vv = dashboard("""{"type": "conditional", "conditions": [{"condition": "numeric_state", "entity": "sensor.power", "above": 150}],
            "card": {"type": "tile", "entity": "switch.fan", "name": "Too much"}}""", waits.getValue("tile"))
        assertFalse(shows(vv, "Too much"))
        anotherNumberCame()
        watts("sensor.power", "200")
        idle()
        assertTrue("the card it shows", shows(vv, "Too much"))
        pass(StateDraws.WINDOW_MS)
        anotherNumberCame()
        watts("sensor.power", "120")
        idle()
        assertFalse("and hides", shows(vv, "Too much"))
    }

    @Test
    fun theAnswerToATouchOrAKeyDoesntWait() {
        val vv = dashboard(waits.getValue("tile"))
        val acts = listOf<Pair<String, () -> Unit>>(
            "a touch" to {
                val t = SystemClock.uptimeMillis()
                for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) vv.dispatchTouchEvent(MotionEvent.obtain(t, t, a, 1f, 1f, 0))
            },
            "a key" to { vv.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)) },
        )
        for ((n, act) in acts.withIndex()) {
            pass(StateDraws.ANSWER_MS + 1_000)
            act.second()
            pass(1_000)
            anotherNumberCame()
            watts("sensor.power", "${700 + n}")
            idle()
            assertTrue(act.first, shows(vv, "${700 + n}"))
        }
    }

    @Test
    fun aCountdownShowsEachSecondAtOnce() {
        put("sensor.oven", "30", "unit_of_measurement" to "s", "device_class" to "duration")
        put("sensor.attempts_left", "3")
        val vv = dashboard("""{"type": "tile", "entity": "sensor.oven"}""", """{"type": "entities", "entities": ["sensor.attempts_left"]}""")
        for ((id, attrs) in mapOf("sensor.oven" to mapOf("unit_of_measurement" to "s", "device_class" to "duration"), "sensor.attempts_left" to emptyMap())) {
            val card = all(vv).filterIsInstance<CardSurface>().single { shows(it, id.substringAfter('.')) }
            for (left in listOf("2", "1", "0")) {
                anotherNumberCame()
                val renders = card.rendersRun
                store.putLocal(EntityState(id, left, mapOf("friendly_name" to id.substringAfter('.')) + attrs))
                idle()
                assertEquals("$id at $left", renders + 1, card.rendersRun)
                pass(1_000)
            }
        }
    }

    @Test
    fun aHiddenPageDrawsNothingAndShowsTheNewestAsItComesBack() {
        val vv = dashboard(waits.getValue("tile"))
        val tile = all(vv).filterIsInstance<CardSurface>().single { shows(it, "power") }
        anotherNumberCame()
        watts("sensor.power", "200")
        val renders = tile.rendersRun
        vv.activityShown = false
        watts("sensor.power", "300")
        pass(10_000)
        assertEquals("nothing is drawn behind", renders, tile.rendersRun)
        vv.activityShown = true
        assertTrue("current before its first frame", shows(vv, "300"))
        pass(1_000)
        assertEquals("once", renders + 1, tile.rendersRun)
    }

    @Test
    fun aNumberThatComesBackInsideTheWindowIsDrawnOnceAsItIs() {
        val vv = dashboard(waits.getValue("tile"))
        val tile = all(vv).filterIsInstance<CardSurface>().single { shows(it, "power") }
        anotherNumberCame()
        val renders = tile.rendersRun
        val heard = ArrayList<String?>()
        val stop = store.subscribe("sensor.power") { heard += it?.state }
        for (v in listOf("500", "100")) watts("sensor.power", v)
        pass(StateDraws.WINDOW_MS)
        assertEquals("one render", renders + 1, tile.rendersRun)
        assertTrue(shows(vv, "100"))
        assertEquals("whoever listens to the store heard both", listOf("500", "100"), heard)
        stop()
    }
}
