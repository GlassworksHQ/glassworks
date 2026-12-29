/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.StatisticsGraphCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class StatisticsGraphLiveTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val opened = mutableListOf<String>()
    private val result = JSONObject()
    private var reads = 0
    private val start = 1_765_382_400_000L
    private var now = start + 360_000
    private val main = shadowOf(Looper.getMainLooper())
    // Robolectric can discard another test's posted answer. Count only work started here.
    private val left = graphWorkLeft()
    private val pending get() = GraphWork.pending.get() - left
    private lateinit var legend: ChartLegendView
    private lateinit var chart: ChartView
    private lateinit var card: StatisticsGraphCardView

    @After fun close() {
        ChartTips.close()
        // Toggling a legend can still be sampling when the test ends.
        awaitGraphWork(left)
    }

    private fun sensor(state: String, name: String = "Inside", unit: String = "°C") {
        store.putLocal(EntityState("sensor.in", state, mapOf("friendly_name" to name, "unit_of_measurement" to unit)))
    }

    private fun readings(id: String, meanOnly: Boolean = false) {
        result.put(id, JSONArray(listOf(start - 300_000, start).map { time ->
            JSONObject().put("start", time).put("end", time + 300_000).put("mean", 17).apply {
                if (!meanOnly) put("min", 16).put("max", 18)
            }
        }))
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) {
        (0 until v.childCount).flatMap { views(v.getChildAt(it)) }
    } else emptyList()

    private fun waitFor(what: String, ready: () -> Boolean) {
        repeat(200) {
            main.idleFor(Duration.ofMillis(20))
            if (ready()) return
            Thread.sleep(5)
        }
        error("Timed out waiting for $what")
    }

    private fun show(ids: List<String>, types: List<String> = listOf("mean")) {
        val ctx = testContext(activity, store, session = testSession(store = store, now = { now },
            openMoreInfo = { opened += it }, callWs = { msg, done ->
                if (msg.optString("type") == "recorder/statistics_during_period") {
                    reads++
                    done(true, result, null)
                } else done(true, JSONArray(), null)
            }), viewIndex = -1)
        val config = JSONObject().put("type", "statistics-graph").put("period", "5minute")
            .put("stat_types", JSONArray(types)).put("entities", JSONArray(ids))
        card = StatisticsGraphCardView(ctx, LovelaceParser.parseCard(config))
        activity.setContentView(FrameLayout(activity).apply {
            addView(card, FrameLayout.LayoutParams(650, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
        legend = views(card).filterIsInstance<ChartLegendView>().single()
        chart = views(card).filterIsInstance<ChartView>().single()
        waitFor("the recorder graph") { chart.builtScene?.plot != null && legend.width > 0 }
    }

    private fun lastValue(value: Int) {
        chart.performClick()
        main.idle()
        val tip = ChartTips.showing?.words.orEmpty()
        assertTrue(tip, tip.contains(": $value"))
        ChartTips.close()
    }

    private fun change(state: String, unit: String = "°C") {
        val before = chart.builtScene
        now += 60_000
        sensor(state, "Office", unit)
        waitFor("the new live reading") { chart.builtScene !== before }
        assertEquals(1, reads)
    }

    @Test fun theLivePointAndNameFollowTheSensorWithoutFetchingAgain() {
        sensor("20")
        readings("sensor.in")
        show(listOf("sensor.in"))
        lastValue(20)
        change("25")
        lastValue(25)
        assertTrue(labels().any { it.text.startsWith("Office") })
        change("unavailable")
        lastValue(17)
        change("73", "°F")
        lastValue(17)
        change("23")
        lastValue(23)
        change("24")
        lastValue(17)
    }

    private fun labels() = views(legend).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }

    private fun holdWorker(changes: () -> Unit) {
        waitFor("idle graph worker") { pending == 0 }
        val release = CountDownLatch(1)
        GraphWork.run(Handler(Looper.getMainLooper()), { release.await(10, TimeUnit.SECONDS) }) {}
        try {
            changes()
        } finally {
            release.countDown()
        }
    }

    @Test fun fastReadingsLetTheFirstBuildFinishThenDrawTheLatestValue() {
        sensor("20")
        readings("sensor.in")
        show(listOf("sensor.in"))
        val original = chart.builtScene
        holdWorker {
            for (n in 21..70) {
                sensor(n.toString())
                main.idleFor(Duration.ofMillis(10))
            }
            assertEquals("the barrier and one build", 2, pending)
        }
        waitFor("the first reading") { chart.builtScene !== original }
        lastValue(21)
        val first = chart.builtScene
        main.idleFor(Duration.ofMillis(250))
        assertTrue("no second redraw within the second", chart.builtScene === first)
        waitFor("the latest reading") { chart.builtScene !== first }
        lastValue(70)
        assertEquals(1, reads)
    }

    @Test fun hiddenGraphWaitsForVisibilityBeforeSamplingAgain() {
        sensor("20")
        readings("sensor.in")
        show(listOf("sensor.in"))
        val original = chart.builtScene
        holdWorker {
            card.visibility = View.INVISIBLE
            sensor("32")
            main.idleFor(Duration.ofMillis(1200))
            assertEquals("only the barrier", 1, pending)
            card.visibility = View.VISIBLE
            main.idleFor(Duration.ofMillis(50))
            assertEquals("one catch-up", 2, pending)
        }
        waitFor("the visible graph") { chart.builtScene !== original }
        lastValue(32)
    }

    private fun tapName(prefix: String) {
        val name = labels().single { it.text.startsWith(prefix) }
        val box = android.graphics.Rect()
        name.getDrawingRect(box)
        legend.offsetDescendantRectToMyCoords(name, box)
        val t = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(t, t + 10, action, box.exactCenterX(), box.exactCenterY(), 0)
            legend.dispatchTouchEvent(event)
            event.recycle()
        }
        main.idle()
    }

    @Test fun oneContributingStatisticKeepsItsSeparateControls() {
        sensor("20")
        readings("sensor.in")
        readings("sensor.other", meanOnly = true)
        show(listOf("sensor.in", "sensor.other", "sensor.retired"), listOf("min", "max"))
        assertEquals(2, labels().count { it.text.startsWith("Inside") })
        tapName("Inside (min)")
        assertEquals(listOf("sensor.in"), opened)
    }

    @Test fun anExternalSeriesNameTogglesItsVisibility() {
        readings("meter:outdoor")
        show(listOf("meter:outdoor"))
        tapName("meter:outdoor")
        assertTrue(opened.isEmpty())
        assertEquals(setOf("meter:outdoor-mean"), legend.hidden)
    }

    @Test fun onlyTheSensorNameOpensMoreInfoInAMixedGraph() {
        sensor("20")
        readings("sensor.in")
        readings("meter:outdoor")
        show(listOf("sensor.in", "meter:outdoor"))
        tapName("Inside")
        tapName("meter:outdoor")
        assertEquals(listOf("sensor.in"), opened)
        assertEquals(setOf("meter:outdoor"), legend.hidden)
    }
}
