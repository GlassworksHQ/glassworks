/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Activity
import android.app.Application
import android.graphics.PointF
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.MiniGraphChart
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A case's `card_tap` lands where `tools/vitro-parity/lib/cardtap.mjs` puts it (test/cardtap.test.mjs), on both sides. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardTapStepTest {
    private fun tap(json: String) = CardTapStep.of(JSONObject(json))
    private val slot = JSONObject("""{"x": 10, "y": 20, "w": 400, "h": 200}""")

    @Test
    fun itLandsAtAShareOfTheHeightOrSoManyWidthsOverTheBottom() {
        fun at(json: String) = tap(json).point(10f, 20f, 400f, 200f).let { it.x to it.y }
        assertEquals(110f to 120f, at("""{"x": 0.25, "y": 0.5}"""))
        assertEquals(110f to 180f, at("""{"x": 0.25, "up": 0.1}"""))
        assertEquals("the top edge isn't the bottom's", 110f to 20f, at("""{"x": 0.25, "y": 0}"""))
    }

    @Test
    fun aPagesSlotIsInCssPxInItsViewAndVitrosInPxOnTheScreen() {
        val tap = tap("""{"x": 0.25, "up": 0.1}""")
        val page = JSONObject("""{"viewX": 5, "viewY": 7, "dpr": 1.5}""")
        assertEquals(170f to 277f, tap.onScreen(page, slot).let { it.x to it.y })
        assertEquals(110f to 180f, tap.onScreen(JSONObject(), slot).let { it.x to it.y })
    }

    /** A page whose graph comes at [graphAt] ms and moves the tap's place down, and which answers the tap number [answers]. */
    private inner class Page(private val graphAt: Long = 0, private val answers: Int = 1, private val dialog: Boolean = false, private val after: Long = 300, private val once: Boolean = false, private val silentAfterTap: Boolean = false) {
        var now = 0L
        val taps = ArrayList<Pair<Long, Float>>()
        private fun state(): JSONObject {
            val drawn = now >= graphAt
            val took = taps.getOrNull(answers - 1)?.let { now >= it.first + after } == true
            return JSONObject().put("at", JSONObject().put("x", 100).put("y", if (drawn) 222.3 else 123.9)).put("aimed", drawn).put("on", if (drawn) "rect.bar" else "ha-spinner.")
                .put("once", once).put("touched", took && !dialog).put("dialog", took && dialog)
        }
        fun run() = CardTapStep.tapPage({ if (silentAfterTap && taps.isNotEmpty()) null else state() }, { taps += now to it.y }, { now }, { now += it }).let { it.taps to it.problem }
    }

    /** #3950: a card is shorter while its spinner stands where the graph will, and a tap goes by its bottom. */
    @Test
    fun thePageIsTappedOnceItsBarIsThere() {
        val page = Page(graphAt = 6_000)
        assertEquals(1 to null, page.run())
        assertEquals("where the bar is, seen twice", listOf(6_100L to 222.3f), page.taps)
        val never = Page(graphAt = Long.MAX_VALUE)
        assertEquals(0 to "web: no bar or point came under the tap, but ha-spinner.", never.run())
        assertEquals(0, never.taps.size)
    }

    @Test
    fun aPageThatMissesATapGetsOneMoreAndIsNeverComparedUntouched() {
        assertEquals("late, but the first tap's", 1 to null, Page(after = 3_800).run())
        assertEquals("the first one was lost", 2 to null, Page(answers = 2).run())
        assertEquals("both were", 2 to "web: the page didn't answer the tap", Page(answers = 3).run())
        val once = Page(answers = 2, once = true)
        assertEquals("a chart a second tap zooms", 1 to "web: the page didn't answer the tap", once.run())
        assertEquals(1, once.taps.size)
        val silent = Page(answers = 9, once = true, silentAfterTap = true)
        assertEquals("nor when the page says nothing any more", 1 to "web: the page didn't answer the tap", silent.run())
        assertEquals(1, silent.taps.size)
        val dialog = Page(dialog = true)
        assertEquals("a dialog is a tap that went elsewhere", 1 to "web: the tap opened a dialog", dialog.run())
        assertEquals("and isn't tapped through", 1, dialog.taps.size)
    }

    /** #5675: a box for the bar next to the one under the tap gets one more tap, and is never compared if that doesn't help. */
    @Test
    fun aBoxForAnotherBarIsTappedAgainAndNeverComparedWhileItsWrong() {
        /** Taps a timeline whose box is for the bar under the tap from the tap number [rightFrom] on. */
        fun run(rightFrom: Int, taps: ArrayList<PointF> = ArrayList()): Pair<CardTapStep.Outcome, Int> {
            var now = 0L
            val done = CardTapStep.tapPage({
                JSONObject("""{"at": {"x": 146, "y": 49}, "aimed": true, "once": true, "dialog": false}""").put("touched", taps.isNotEmpty())
                    .put("bars", if (taps.isEmpty()) JSONObject.NULL else JSONObject().put("same", taps.size >= rightFrom).put("box", "bar ${taps.size}"))
            }, { taps += it }, { now }, { now += it })
            return done to taps.size
        }
        val (agree, once) = run(1)
        assertEquals(listOf(1, null, 1, 1), listOf(agree.taps, agree.problem, agree.bars.size, once))
        val places = ArrayList<PointF>()
        val (fixed, twice) = run(2, places)
        assertEquals(listOf(2, null, 2), listOf(fixed.taps, fixed.problem, twice))
        assertEquals("both are kept", listOf("bar 1", "bar 2"), fixed.bars.map { it.getString("box") })
        assertEquals("at the same place", places[0], places[1])
        val (wrong, still) = run(9)
        assertEquals(listOf(2, 2), listOf(wrong.taps, still))
        assertTrue(wrong.problem, wrong.problem!!.startsWith("harness: ") && "bar 1" in wrong.problem!! && "bar 2" in wrong.problem!!)
    }

    /** Vitro's one tap waits for the graph, not for its place: a graph without its history takes no tap. */
    @Test
    fun vitroIsTappedOnceItsGraphIsDrawn() {
        var now = 0L
        fun wait(drawn: () -> Boolean) = CardTapStep.awaitGraph(drawn, { now }, { now += it }).let { it to now }
        assertEquals(true to 0L, wait { true })
        assertEquals(true to 3_000L, wait { now >= 3_000 })
        now = 0
        assertEquals("tapped all the same", false to CardTapStep.TARGET_MS, wait { false })

        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
        val card = FrameLayout(activity).also(activity::setContentView)
        assertEquals("no graph at all", false, CardTapStep.graphDrawn(card))
        val chart = MiniGraphChart(activity, 0).also(card::addView)
        assertEquals("its place, without its history", false, CardTapStep.graphDrawn(card))
        chart.setGraph(listOf(MiniGraphChart.Series(null, null, null, 0, null, null)), 100.0, 5.0, true, false)
        assertEquals(true, CardTapStep.graphDrawn(card))
    }

    @Test
    fun vitrosPlaceIsTheCardsOnceItHasItsHeight() {
        var now = 0L
        // Its history made the card taller after 250 ms: 47 px down was above the chart (a run on the emulator).
        val at = CardTapStep.settledPlace({ android.graphics.PointF(799f, if (now < 250) 47f + now / 100 else 109f) }, { now }, { now += it })!!
        assertEquals(109f, at.y, 0f)
        now = 0
        assertEquals("no card", null, CardTapStep.settledPlace({ null }, { now }, { now += it }))
    }

    @Test
    fun aTapIsAFingerDownAndUpThere() {
        val sent = ArrayList<List<Any>>()
        CardTapStep.send(tap("""{"x": 0, "y": 0}""").point(3f, 4f, 10f, 10f)) { sent += listOf(it.actionMasked, it.x, it.y, it.source) }
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).map { listOf(it, 3f, 4f, InputDevice.SOURCE_TOUCHSCREEN) }, sent)
    }
}
