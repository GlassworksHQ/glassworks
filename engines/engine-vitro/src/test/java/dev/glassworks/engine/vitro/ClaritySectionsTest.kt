/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.clarity.ClarityHttp
import dev.glassworks.engine.vitro.clarity.VitroClarity
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The real Clarity worker and frame probes, with only its reference server replaced. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-mdpi")
class ClaritySectionsTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private fun section(name: String, size: Int) = JSONObject().put("type", "grid").put("cards", JSONArray().apply {
        repeat(size) { put(JSONObject().put("type", "markdown").put("content", "$name $it")) }
    })

    @Test
    fun theHeadSpansSectionsAndClarityReportsTheWholeViewAsUsable() {
        val heavy = JSONObject().put("path", "heavy").put("type", "sections")
            .put("sections", JSONArray().put(section("first", 4)).put(section("second", 3)))
            .put("sidebar", JSONObject().put("sections", JSONArray().put(section("side", 2))))
            .put("header", JSONObject().put("card", JSONObject().put("type", "markdown").put("content", "Header")))
        val report = open(heavy, head = 10)
        assertEquals(10, report.getInt("cards"))
        assertEquals(10, report.getInt("cards_rendered"))
        val usable = report.getJSONObject("usable")
        assertEquals(10, usable.getInt("head_cards"))
        assertTrue(usable.getInt("first_screen_cards") > 0)
        assertTrue(usable.getDouble("interactive_ms") >= usable.getDouble("rendered_tick_ms"))
    }

    @Test
    fun deferredCardsKeepTheirSlotsAcrossSections() {
        val first = section("first", 24)
        // This card goes straight into the overlay, even though its neighbors wait for a later frame.
        first.getJSONArray("cards").getJSONObject(22)
            .put("card_mod", JSONObject().put("style", "ha-card { position: fixed; bottom: 0px; left: 0px; }"))
        val heavy = JSONObject().put("path", "heavy").put("type", "sections")
            .put("sections", JSONArray().put(first).put(section("second", 24)))
        val report = open(heavy, head = 48, sliced = true)
        assertEquals(48, report.getInt("cards"))
        assertEquals(48, report.getInt("cards_rendered"))
    }

    @Test
    fun theFirstScreenCanBeUsableBeforeTheRemainingCardsAreBuilt() {
        val grid = section("staggered", 120)
        val cards = grid.getJSONArray("cards")
        repeat(cards.length()) { i ->
            cards.getJSONObject(i).put("grid_options", JSONObject().put("columns", 6).put("rows", if (i == 13) 1 else 2))
        }
        val heavy = JSONObject().put("path", "heavy").put("type", "sections").put("sections", JSONArray().put(grid))
        val report = open(heavy, head = 10, sliced = true, holdChunks = true)
        assertEquals(120, report.getInt("cards"))
        assertTrue(report.getInt("cards_rendered") in 10 until 120)
    }

    @Test
    fun anErrorCardReplacesTheFailedHeadCardInTheSecondSection() {
        val heavy = JSONObject().put("path", "heavy").put("type", "sections")
            .put("sections", JSONArray().put(section("first", 2)).put(section("second", 1)))
        fun secondGrid(v: View): HaGridLayout? {
            if (v is HaGridLayout && v.cullsChildren && v.childCount == 1) return v
            if (v !is ViewGroup) return null
            return (0 until v.childCount).firstNotNullOfOrNull { secondGrid(v.getChildAt(it)) }
        }
        val report = open(heavy, head = 3) { view ->
            val grid = checkNotNull(secondGrid(view))
            val original = grid.getChildAt(0)
            // Throw outside the card's own onLayout guard. The grid posts its swap after the build ends.
            original.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> error("layout failure") }
            ShadowLooper.idleMainLooper(32, TimeUnit.MILLISECONDS)
            assertNull(original.parent)
            assertTrue(grid.getChildAt(0) is ErrorCardView)
        }
        assertEquals(3, report.getInt("cards_rendered"))
    }

    private fun open(
        heavy: JSONObject,
        head: Int,
        sliced: Boolean = false,
        holdChunks: Boolean = false,
        beforeStart: (VitroView) -> Unit = {},
    ): JSONObject {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val view = VitroView(activity, store, 0xFF000000.toInt())
        view.useTestSession(accessToken = { FakeHaServer.TOKEN })
        val chunks = ArrayDeque<Runnable>()
        if (sliced) {
            var time = 0L
            view.scheduler.sliceClock = { time += 5; time }
            view.scheduler.postSlice = { task, _ ->
                chunks += task
                val cancel = { chunks.remove(task); Unit }
                cancel
            }
        }
        activity.setContentView(view)
        val config = """{"VIEWS":["start","heavy"],"HEAD_CARDS":$head,"PROTOCOL":1,"CLARITY":1,"PHASES":{"freeWindowMs":16}}"""
        val http = ClarityHttp { url, _ -> if (url.endsWith("/config.json")) 200 to config else 204 to null }
        val lines = LinkedBlockingQueue<String>()
        val harness = VitroClarity("http://homeassistant.local", view, store, "heavy", transport = http, log = { lines += it })
        ShadowChoreographer.setPaused(true)
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            view.attachClarity(harness)
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(heavy))), null)
            if (sliced) assertTrue(view.buildInProgress)
            beforeStart(view)
            harness.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (harness.workerAlive && System.nanoTime() < deadline) {
                if (!holdChunks) chunks.removeFirstOrNull()?.run()
                ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
                val line = lines.poll(2, TimeUnit.MILLISECONDS) ?: continue
                if (!line.startsWith("GWPERF {")) continue
                val message = JSONObject(line.removePrefix("GWPERF "))
                when (message.getString("t")) {
                    "refdash" -> return message
                    "error" -> throw AssertionError(message.getString("message"))
                }
            }
            throw AssertionError("Sections never reached usable. Clarity logged $lines")
        } finally {
            harness.stop()
            ShadowChoreographer.setPaused(false)
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        }
    }
}
