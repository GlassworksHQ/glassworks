/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Debug
import android.util.Log
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Measures main-thread CPU time (ms) — both longest single frame and total until the whole view is complete
 * (including `draw` and any `SlicedBuild` chunks) — when toggling the docked sidebar on a multi-screen
 * 18-section view (history graphs, markdown, entities, and tiles) at 1280×800 (2 ↔ 3 columns, Shelly Wall Display XL).
 *
 * Run with `--no-window-animation -e sections_reflow_cost true` so expansion commits the final inset before
 * the first draw. Pass `-e sections_expect_reflow true` to assert 0 rebuilds.
 */
class SectionsReflowCostProbe {
    private val ins = InstrumentationRegistry.getInstrumentation()

    @Test
    fun measureSectionsColumnReflow() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("-e sections_reflow_cost true", args.getString("sections_reflow_cost") == "true")
        val expectReflow = args.getString("sections_expect_reflow") == "true"

        val activity = ins.startActivitySync(
            Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ParityActivity
        var frameBmp: Bitmap? = null
        try {
            val store = EntityStore()
            val history = HashMap<String, List<HistoryPoint>>()
            val nowSec = 1764000000.0
            val sections = JSONArray()
            for (s in 0 until 18) {
                val tId = "sensor.room_${s}_temp"
                val hId = "sensor.room_${s}_hum"
                val lId = "light.room_${s}_main"
                val swId = "switch.room_${s}_fan"
                val dId = "binary_sensor.room_${s}_door"
                store.putLocal(EntityState(tId, "${20 + (s % 5)}.4", mapOf("friendly_name" to "Room $s Temp", "unit_of_measurement" to "°C")))
                store.putLocal(EntityState(hId, "${45 + (s % 15)}", mapOf("friendly_name" to "Room $s Humidity", "unit_of_measurement" to "%")))
                store.putLocal(EntityState(lId, if (s % 2 == 0) "on" else "off", mapOf("friendly_name" to "Room $s Light", "brightness" to 190)))
                store.putLocal(EntityState(swId, if (s % 3 == 0) "on" else "off", mapOf("friendly_name" to "Room $s Fan")))
                store.putLocal(EntityState(dId, "off", mapOf("friendly_name" to "Room $s Door", "device_class" to "door")))
                history[tId] = (0 until 24).map { i -> HistoryPoint(nowSec - (24 - i) * 3600.0, 19.5 + (i % 6) * 0.4) }
                history[hId] = (0 until 24).map { i -> HistoryPoint(nowSec - (24 - i) * 3600.0, 42.0 + (i % 8) * 1.5) }

                val cards = JSONArray()
                when (s % 3) {
                    0 -> cards.put(
                        JSONObject()
                            .put("type", "history-graph")
                            .put("title", "Room $s Trends")
                            .put("hours_to_show", 24)
                            .put("entities", JSONArray().put(tId).put(hId)),
                    )
                    1 -> cards.put(
                        JSONObject()
                            .put("type", "markdown")
                            .put("title", "Room $s Summary")
                            .put("content", "## Status\n- **Temp:** 21.4 °C\n- *Humidity:* 48%\n- Mode: `auto`"),
                    )
                    else -> cards.put(
                        JSONObject()
                            .put("type", "entities")
                            .put("title", "Room $s Devices")
                            .put("entities", JSONArray().put(lId).put(swId).put(tId).put(dId)),
                    )
                }
                cards.put(JSONObject().put("type", "tile").put("entity", lId).put("grid_options", JSONObject().put("columns", 6)))
                cards.put(JSONObject().put("type", "tile").put("entity", swId).put("grid_options", JSONObject().put("columns", 6)))
                sections.put(JSONObject().put("type", "grid").put("title", "Room $s").put("cards", cards))
            }
            val dash = LovelaceParser.parseDashboard(
                JSONObject().put(
                    "views",
                    JSONArray().put(
                        JSONObject()
                            .put("title", "Home")
                            .put("type", "sections")
                            .put("max_columns", 4)
                            .put("sections", sections),
                    ),
                ),
            )
            val panels = listOf(
                SidebarPanel("lovelace", "Overview", "mdi:view-dashboard", dashboard = true, admin = false, show = true, defaultVisible = true, configured = true),
                SidebarPanel("energy", "Energy", "mdi:lightning-bolt", dashboard = false, admin = false, show = true, defaultVisible = true, configured = true),
            )
            val dp = activity.resources.displayMetrics.density
            val winW = (1280f * dp).toInt()
            val winH = (800f * dp).toInt()
            val bmp = Bitmap.createBitmap(winW, winH, Bitmap.Config.ARGB_8888).also { frameBmp = it }
            val canvas = Canvas(bmp)
            lateinit var owner: VitroView

            ins.runOnMainSync {
                owner = VitroView(activity, store, 0xFF111111.toInt()).apply {
                    darkMode = true
                    sidebar.panels = { panels }
                    session = VitroSession(
                        haBase = "http://192.0.2.10:8123",
                        store = store,
                        accessToken = { null },
                        haConfig = { JSONObject() },
                        haUser = { JSONObject("""{"id":"sam","name":"Sam","is_admin":true}""") },
                        pageUrl = { "http://192.0.2.10:8123/lovelace/0" },
                        callService = { _, _, _, _ -> },
                        navigate = {},
                        openMoreInfo = {},
                        fetchHistory = { ids, _, done ->
                            done(ids.associateWith { history[it].orEmpty() })
                        },
                        subscribeTemplate = { _, _ -> {} },
                        subscribeWs = { msg, cb, _ ->
                            if (msg.optString("key") == "sidebar") cb(JSONObject().put("value", JSONObject.NULL))
                            val stop: () -> Unit = {}
                            stop
                        },
                        subscribeWsFresh = { _, _, _ -> {} },
                        pageStorage = { JSONObject().put("dockedSidebar", "\"docked\"") },
                    )
                    applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":false}"""))
                }
                owner.setDashboard(dash, null)
                activity.root.addView(owner, winW, winH)
                owner.measure(MeasureSpec.makeMeasureSpec(winW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(winH, MeasureSpec.EXACTLY))
                owner.layout(0, 0, winW, winH)
                owner.draw(canvas)
            }
            // Wait for initial sliced build to finish before timing transitions.
            val initUntil = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < initUntil) {
                var building = true
                ins.runOnMainSync { building = owner.scheduler.building != null }
                if (!building) break
                Thread.sleep(50)
            }
            ins.waitForIdleSync()

            fun findSectionsFrame(): SectionsViewLayout {
                fun walk(v: View): SectionsViewLayout? {
                    if (v is SectionsViewLayout) return v
                    if (v is ViewGroup) {
                        for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
                    }
                    return null
                }
                return requireNotNull(walk(owner)) { "SectionsViewLayout not found" }
            }

            data class Sample(val maxFrameMs: Double, val totalMs: Double, val rebuilt: Boolean, val slices: Int)

            fun measureDockToggle(expectedCols: Int): Sample {
                var maxFrameMs = 0.0
                var totalMs = 0.0
                var rebuilt = false
                var slices = 0
                var assertionError: AssertionError? = null
                var runtimeError: RuntimeException? = null
                val gate = CountDownLatch(1)
                fun failAndDone(e: AssertionError) {
                    assertionError = e
                    owner.scheduler.onChunk = null
                    gate.countDown()
                }
                fun failAndDone(e: RuntimeException) {
                    runtimeError = e
                    owner.scheduler.onChunk = null
                    gate.countDown()
                }
                ins.runOnMainSync {
                    val beforeFrame = findSectionsFrame()
                    val cpuStart = Debug.threadCpuTimeNanos()
                    owner.sidebar.toggle()
                    owner.measure(MeasureSpec.makeMeasureSpec(winW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(winH, MeasureSpec.EXACTLY))
                    owner.layout(0, 0, winW, winH)
                    // Runs on the main looper right after the OnLayoutChangeListener's posted reflow/rebuild.
                    owner.post {
                        try {
                            owner.measure(MeasureSpec.makeMeasureSpec(winW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(winH, MeasureSpec.EXACTLY))
                            owner.layout(0, 0, winW, winH)
                            owner.draw(canvas)
                            var prevCpu = Debug.threadCpuTimeNanos()
                            val frame0 = (prevCpu - cpuStart) / 1e6
                            maxFrameMs = frame0
                            totalMs = frame0
                            val finishCheck = {
                                try {
                                    val nowCpu = Debug.threadCpuTimeNanos()
                                    totalMs = (nowCpu - cpuStart) / 1e6
                                    val afterFrame = findSectionsFrame()
                                    rebuilt = afterFrame !== beforeFrame
                                    assertEquals("columnCount after dock toggle", expectedCols, afterFrame.columnCount)
                                    owner.scheduler.onChunk = null
                                    gate.countDown()
                                } catch (e: AssertionError) {
                                    failAndDone(e)
                                } catch (e: RuntimeException) {
                                    failAndDone(e)
                                }
                            }
                            if (owner.scheduler.building == null) {
                                finishCheck()
                            } else {
                                owner.scheduler.onChunk = {
                                    try {
                                        owner.measure(MeasureSpec.makeMeasureSpec(winW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(winH, MeasureSpec.EXACTLY))
                                        owner.layout(0, 0, winW, winH)
                                        owner.draw(canvas)
                                        val nowCpu = Debug.threadCpuTimeNanos()
                                        val sliceMs = (nowCpu - prevCpu) / 1e6
                                        prevCpu = nowCpu
                                        if (sliceMs > maxFrameMs) maxFrameMs = sliceMs
                                        slices++
                                        if (owner.scheduler.building?.steps?.isEmpty() != false) {
                                            owner.post { finishCheck() }
                                        }
                                    } catch (e: AssertionError) {
                                        failAndDone(e)
                                    } catch (e: RuntimeException) {
                                        failAndDone(e)
                                    }
                                }
                            }
                        } catch (e: AssertionError) {
                            failAndDone(e)
                        } catch (e: RuntimeException) {
                            failAndDone(e)
                        }
                    }
                }
                assertTrue("dock transition timed out", gate.await(20, TimeUnit.SECONDS))
                assertionError?.let { throw it }
                runtimeError?.let { throw it }
                ins.waitForIdleSync()
                return Sample(maxFrameMs, totalMs, rebuilt, slices)
            }

            // Warm up (starts docked 2 cols -> collapse 3 cols -> expand 2 cols)
            repeat(2) {
                measureDockToggle(3)
                measureDockToggle(2)
            }

            val grow = ArrayList<Sample>()
            val shrink = ArrayList<Sample>()
            repeat(10) {
                grow += measureDockToggle(3)
                shrink += measureDockToggle(2)
            }

            fun report(name: String, xs: List<Sample>) {
                val maxFrames = xs.map { it.maxFrameMs }.sorted()
                val totals = xs.map { it.totalMs }.sorted()
                val slices = xs.map { it.slices }.sorted()
                val rebuilds = xs.count { it.rebuilt }
                Log.i(
                    "SectionsReflowCost",
                    String.format(
                        Locale.ROOT,
                        "%s: maxFrame median=%.2f max=%.2f ms | total median=%.2f max=%.2f ms (n=%d, rebuilds=%d, slices=%d..%d)",
                        name,
                        maxFrames[maxFrames.size / 2],
                        maxFrames.last(),
                        totals[totals.size / 2],
                        totals.last(),
                        xs.size,
                        rebuilds,
                        slices.first(),
                        slices.last(),
                    ),
                )
                if (expectReflow) {
                    assertEquals("$name must reflow in place with 0 rebuilds", 0, rebuilds)
                }
            }
            report("grow_2to3", grow)
            report("shrink_3to2", shrink)
        } finally {
            ins.runOnMainSync {
                activity.root.removeAllViews()
                activity.finish()
            }
            frameBmp?.recycle()
        }
    }
}
