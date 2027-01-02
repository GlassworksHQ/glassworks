/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GraphTurns
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/** When history graphs draw the data that comes in (#4436): not while the page scrolls ([GraphTurns]), nor out of sight. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h700dp-mdpi")
class GraphTurnsTest {
    private val main = shadowOf(Looper.getMainLooper())
    private var now = 1_765_382_400_000L
    private val store = EntityStore()
    private val streams = ArrayList<(JSONObject, Boolean) -> Unit>()
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store = store, now = { now }, haConfig = { JSONObject().put("version", "2026.12.1") },
            subscribeWsFresh = { _, onEvent, _ -> streams += onEvent; { } }, callWs = { _, done -> done(false, null, null) }), viewIndex = -1)
    }
    private val left = graphWorkLeft()
    private val cards = ArrayList<HistoryGraphCardView>()
    private lateinit var scroll: ScrollView

    /** Each chart built, by its card's number, in order. */
    private val built = ArrayList<Int>()
    private var last = emptyList<Any?>()

    private fun content(i: Int): Any? = ReflectionHelpers.getField(cards[i], "content")
    private fun end(i: Int): Long = ReflectionHelpers.getField(content(i)!!, "end")

    private fun look() {
        val all = cards.indices.map(::content)
        for (i in all.indices) if (last.getOrNull(i) !== all[i]) built += i
        last = all
    }

    /** [ms] go by on the main thread, a frame at a time; the graph threads' work is waited for. */
    private fun pass(ms: Long, each: () -> Unit = {}) {
        repeat((ms / FRAME).toInt()) {
            each()
            main.idleFor(Duration.ofMillis(FRAME))
            val late = System.nanoTime() + 10_000_000_000
            while (GraphWork.pending.get() > left || !main.isIdle) {
                check(System.nanoTime() < late) { "the graph threads never got done" }
                if (main.isIdle) Thread.sleep(1) else main.idle()
            }
            look()
        }
    }

    private fun value(id: String, at: Long) = JSONObject().put("states", JSONObject().put(id, JSONArray().put(JSONObject().put("s", (20 + at / 1000 % 7).toString()).put("lu", at / 1000.0))))

    /** A new value for every graph, a second later. */
    private fun send() {
        now += 1_000
        for (i in cards.indices) streams[i](value("sensor.s$i", now), false)
    }

    private fun scrolls() = ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")

    /** A page of [n] graphs, 24 hours each, of which two or three are on the screen; drawn, and at rest. */
    private fun page(n: Int, data: Boolean = true) {
        for (i in 0 until n) store.putLocal(EntityState("sensor.s$i", "20", mapOf("friendly_name" to "S$i", "unit_of_measurement" to "°C")))
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for (i in 0 until n) {
            cards += HistoryGraphCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "history-graph").put("entities", JSONArray().put("sensor.s$i"))))
            column.addView(cards[i], LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (data) ViewGroup.LayoutParams.WRAP_CONTENT else 260))
        }
        scroll = ScrollView(activity).also { it.addView(column) }
        activity.setContentView(scroll)
        main.idle()
        if (data) {
            for (i in 0 until n) streams[i](value("sensor.s$i", now - 3_600_000), true)
            pass(500)
            assertEquals("all drawn", n, last.count { it != null })
        } else pass(500)
        if (n > 3) assertTrue("some out of sight", cards.last().top > scroll.height)
        built.clear()
        // The frames a page gives, each of which takes its time: else one that's asked for comes at once, and all of them in one step of [pass].
        ctx.session.graphTurns.frames = VitroView(activity, store, 0).scheduler
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME))
        ShadowChoreographer.setPaused(true)
    }

    @After fun framesAsBefore() = try { awaitGraphWork(left) } finally { ShadowChoreographer.setPaused(false) }

    /** Their first data comes while the page moves: who sees a graph gets it at once, the others wait for the page to rest. */
    @Test fun aFirstDrawingOutOfSightWaitsForThePageToRest() {
        page(8, data = false)
        val seen = cards.indices.filter { cards[it].getGlobalVisibleRect(android.graphics.Rect()) }.toSet()
        assertTrue("some are in sight and some aren't: $seen", seen.isNotEmpty() && seen.size < 8)
        scrolls()
        for (i in cards.indices) streams[i](value("sensor.s$i", now - 3_600_000), true)
        pass(480) { scrolls() }
        assertEquals(seen, built.toSet())
        pass(800)
        assertEquals("the rest, once each", cards.indices.toList(), built.sorted())
    }

    @Test fun noGraphIsBuiltWhileThePageScrollsAndEachOnceAfterIt() {
        page(8)
        var frames = 0
        // A second and a half of a scroll, with a new value for each graph every quarter of a second.
        pass(1_500) {
            scrolls()
            if (frames++ % 15 == 0) send()
        }
        assertEquals("none while it moves", emptyList<Int>(), built)
        pass(500)
        assertEquals("each once at rest", (0 until 8).toList(), built.sorted())
        for (i in 0 until 8) assertEquals("with the latest", now, end(i))
    }

    @Test fun atRestTheyTakeTurnsAndThoseOnTheScreenAreFirst() {
        page(8)
        scroll.scrollTo(0, cards[4].top)
        pass(FRAME)
        send()
        pass(80) { scrolls() }
        val each = ArrayList<Int>()
        pass(600) { each += built.size }
        assertTrue("one a frame: $each", each.zipWithNext().all { (a, b) -> b - a <= 1 })
        assertEquals("the ones on the screen first: $built", listOf(4, 5), built.take(2))
        assertEquals(8, built.size)
    }

    @Test fun whatNeverStopsScrollingHoldsThemUpForTwoSecondsAtMost() {
        page(3)
        send()
        built.clear()
        val from = now
        pass(100) { scrolls() }
        send()
        pass(GraphTurns.MOST_MS - 200) { scrolls() }
        assertEquals(emptyList<Int>(), built)
        pass(1_200) { scrolls() }
        assertEquals("each once, though it still moves", listOf(0, 1, 2), built.sorted())
        assertTrue(end(0) > from)
    }

    /** Five seconds of it, and a new value for each graph every second: never two hitches close to each other. */
    @Test fun inALongScrollTheyreFarApartAndEachIsUpToDateAfterIt() {
        page(8)
        val at = ArrayList<Long>()
        var frames = 0
        pass(5_000) {
            if (built.size > at.size) at += SystemClock.uptimeMillis()
            assertEquals("never two in a frame", built.size, at.size)
            scrolls()
            if (frames++ % 62 == 0) send()
        }
        assertTrue("some meanwhile: $built", built.size >= 5)
        assertTrue("far apart: $at", at.zipWithNext().all { (a, b) -> b - a >= 300 })
        assertTrue("those on the screen first: $built", built.first() in 0..2)
        send()
        scrolls()
        built.clear()
        pass(600)
        assertEquals("each once at rest", (0 until 8).toList(), built.sorted())
        for (i in 0 until 8) assertEquals("with the latest", now, end(i))
    }

    @Test fun onAPageAtRestNewDataIsDrawnAtOnce() {
        page(3)
        now += 1_000
        streams[1](value("sensor.s1", now), false)
        pass(FRAME)
        assertEquals(listOf(1), built)
        assertEquals(now, end(1))
    }

    /** As [dev.glassworks.engine.vitro.ui.ViewportCull] leaves a card out of its column's drawing. */
    @Test fun aGraphOutOfSightIsBuiltOnlyWhenItWouldLookDifferent() {
        page(3)
        cards[2].setCulled(true)
        repeat(5) { send(); pass(100) }
        assertTrue("$built", 2 !in built && built.count { it == 0 } == 5)
        // More than a two-hundredth of its day.
        now += 8 * 60_000
        send()
        pass(100)
        assertEquals("up to date for a scroll back", 1, built.count { it == 2 })
        send()
        pass(100)
        val before = content(2)
        cards[2].setCulled(false)
        pass(100)
        assertNotSame("the last one as it comes back", before, content(2))
        assertEquals(now, end(2))
    }

    @Test fun oneThatComesBackInAScrollWaitsUnlessItsWellBehind() {
        page(3)
        for (i in 1..2) cards[i].setCulled(true)
        send()
        pass(100) { scrolls() }
        val before = content(1)
        cards[1].setCulled(false)
        pass(300) { scrolls() }
        assertSame("a second behind, which nobody sees", before, content(1))
        now += 3 * 3_600_000
        cards[2].setCulled(false)
        pass(32) { scrolls() }
        assertEquals("three hours behind", now, end(2))
        pass(500)
        assertEquals(now, end(1))
    }

    @Test fun oneThatLeavesTheScreenWhileItWaitsIsBuiltAsItComesBack() {
        page(3)
        send()
        pass(100) { scrolls() }
        cards[2].setCulled(true)
        pass(500)
        assertEquals("not the one nobody sees", listOf(0, 1), built.sorted())
        cards[2].setCulled(false)
        pass(100)
        assertEquals(listOf(0, 1, 2), built.sorted())
        assertEquals(now, end(2))
    }

    @Test fun oneThatsTakenOutWhileItWaitsIsDrawnWhenItsBack() {
        page(3)
        send()
        pass(100) { scrolls() }
        val parent = cards[2].parent as ViewGroup
        val before = content(2)
        parent.removeView(cards[2])
        pass(500)
        assertSame(before, content(2))
        parent.addView(cards[2])
        pass(100)
        assertEquals(now, end(2))
    }

    private companion object {
        const val FRAME = 16L
    }
}
