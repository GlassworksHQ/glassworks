/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.os.Debug
import android.util.Log
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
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

/**
 * Measures main-thread CPU time (ms) for resizing a 12-section / 48-card sections view between 3 columns (1224 dp)
 * and 2 columns (1024 dp, matching a Shelly Wall Display XL dock toggle) on an emulator (#4784 PR B).
 * Opt in with `-e sections_reflow_cost true`.
 */
class SectionsReflowCostProbe {
    private val ins = InstrumentationRegistry.getInstrumentation()

    @Test
    fun measureSectionsColumnReflow() {
        assumeTrue("-e sections_reflow_cost true", InstrumentationRegistry.getArguments().getString("sections_reflow_cost") == "true")
        val activity = ins.startActivitySync(
            Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ParityActivity
        try {
            val store = EntityStore()
            val sections = JSONArray()
            for (s in 0 until 12) {
                val cards = JSONArray()
                for (c in 0 until 4) {
                    val id = "light.r${s}_c$c"
                    store.putLocal(EntityState(id, if (c % 2 == 0) "on" else "off", mapOf("friendly_name" to "Lamp $s-$c", "brightness" to 180)))
                    cards.put(JSONObject().put("type", "tile").put("entity", id).put("grid_options", JSONObject().put("columns", 6)))
                }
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
            lateinit var owner: VitroView
            val dp = activity.resources.displayMetrics.density
            val widePx = (1224f * dp).toInt()
            val narrowPx = (1024f * dp).toInt()
            val heightPx = (800f * dp).toInt()

            ins.runOnMainSync {
                owner = VitroView(activity, store, 0xFF111111.toInt()).apply {
                    darkMode = true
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
                        fetchHistory = { _, _, _ -> },
                        subscribeTemplate = { _, _ -> {} },
                        subscribeWs = { _, _, _ -> {} },
                        subscribeWsFresh = { _, _, _ -> {} },
                        pageStorage = { JSONObject() },
                    )
                    applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
                }
                owner.setDashboard(dash, null)
                activity.root.addView(owner, widePx, heightPx)
                owner.measure(MeasureSpec.makeMeasureSpec(widePx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY))
                owner.layout(0, 0, widePx, heightPx)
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

            fun measureTransition(targetW: Int, expectedCols: Int): Pair<Double, Boolean> {
                var elapsedMs = 0.0
                var rebuilt = false
                val gate = java.util.concurrent.CountDownLatch(1)
                ins.runOnMainSync {
                    val beforeFrame = findSectionsFrame()
                    val t0 = Debug.threadCpuTimeNanos()
                    owner.layoutParams = owner.layoutParams.apply { width = targetW; height = heightPx }
                    owner.measure(MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY))
                    owner.layout(0, 0, targetW, heightPx)
                    // Runs on the main looper immediately after the OnLayoutChangeListener's posted reflow/rebuild.
                    owner.post {
                        owner.measure(MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY))
                        owner.layout(0, 0, targetW, heightPx)
                        elapsedMs = (Debug.threadCpuTimeNanos() - t0) / 1e6
                        val afterFrame = findSectionsFrame()
                        rebuilt = afterFrame !== beforeFrame
                        assertEquals("columnCount at $targetW", expectedCols, afterFrame.columnCount)
                        gate.countDown()
                    }
                }
                assertTrue("transition timed out", gate.await(15, java.util.concurrent.TimeUnit.SECONDS))
                ins.waitForIdleSync()
                return elapsedMs to rebuilt
            }

            // Warm up
            repeat(2) {
                measureTransition(narrowPx, 2)
                measureTransition(widePx, 3)
            }

            val shrink = ArrayList<Double>()
            val grow = ArrayList<Double>()
            var shrinkRebuilds = 0
            var growRebuilds = 0
            repeat(10) {
                measureTransition(narrowPx, 2).let { (ms, rebuilt) -> shrink += ms; if (rebuilt) shrinkRebuilds++ }
                measureTransition(widePx, 3).let { (ms, rebuilt) -> grow += ms; if (rebuilt) growRebuilds++ }
            }

            fun stats(name: String, xs: List<Double>, rebuilds: Int): String {
                val s = xs.sorted()
                return String.format(Locale.ROOT, "%s: median=%.2f p95=%.2f max=%.2f ms (n=%d, rebuilds=%d)",
                    name, s[s.size / 2], s[(s.size * 95) / 100], s.last(), s.size, rebuilds)
            }
            Log.i("SectionsReflowCost", stats("shrink_3to2", shrink, shrinkRebuilds))
            Log.i("SectionsReflowCost", stats("grow_2to3", grow, growRebuilds))
        } finally {
            ins.runOnMainSync {
                activity.root.removeAllViews()
                activity.finish()
            }
        }
    }
}
