/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.os.Debug
import android.util.Log
import android.view.View
import android.view.View.MeasureSpec
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Locale

/**
 * Measures main-thread CPU time (ms) for sidebar dashboard highlight switches and dock collapse/expand toggles
 * (#4868, #4784 PR A) on an emulator. Opt in with `-e sidebar_cost true`.
 */
class SidebarToggleCostProbe {
    private val ins = InstrumentationRegistry.getInstrumentation()

    @Test
    fun measureSidebarSwitchAndToggle() {
        assumeTrue("-e sidebar_cost true", InstrumentationRegistry.getArguments().getString("sidebar_cost") == "true")
        val activity = ins.startActivitySync(
            Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ParityActivity
        try {
            val store = EntityStore()
            for (i in 0 until 200) {
                store.putLocal(EntityState("sensor.s$i", "$i", mapOf("friendly_name" to "Sensor $i")))
            }
            store.putLocal(EntityState("update.ha_core", "on", mapOf("supported_features" to 1)))
            val panels = (0 until 14).map { i ->
                SidebarPanel(
                    path = "dash-$i",
                    title = "Dashboard $i",
                    icon = "mdi:view-dashboard",
                    dashboard = true,
                    admin = false,
                    show = true,
                    defaultVisible = true,
                    configured = true,
                )
            }
            var current = "dash-0"
            lateinit var owner: VitroView
            ins.runOnMainSync {
                owner = VitroView(activity, store, 0xFF111111.toInt()).apply {
                    darkMode = true
                    drawnDashboard = { current }
                    sidebar.panels = { panels }
                    session = VitroSession(
                        haBase = "http://192.0.2.10:8123",
                        store = store,
                        accessToken = { null },
                        haConfig = { JSONObject() },
                        haUser = { JSONObject("""{"id":"sam","name":"Sam","is_admin":true}""") },
                        pageUrl = { "http://192.0.2.10:8123/$current/0" },
                        callService = { _, _, _, _ -> },
                        navigate = {},
                        openMoreInfo = {},
                        fetchHistory = { _, _, _ -> },
                        subscribeTemplate = { _, _ -> {} },
                        subscribeWs = { msg, cb, _ ->
                            if (msg.optString("key") == "sidebar") cb(JSONObject().put("value", JSONObject.NULL))
                            val stop: () -> Unit = {}
                            stop
                        },
                        subscribeWsFresh = { _, cb, _ ->
                            cb(JSONObject("""{"type":"current","notifications":{"n1":{}}}"""), true)
                            val stop: () -> Unit = {}
                            stop
                        },
                        pageStorage = { JSONObject().put("dockedSidebar", "\"docked\"") },
                    )
                    applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
                }
                val dash = LovelaceParser.parseDashboard(
                    JSONObject().put("views", JSONArray().put(JSONObject().put("title", "Home").put("cards", JSONArray()))),
                )
                owner.setDashboard(dash, null)
                activity.root.addView(owner, 1280, 800)
                owner.measure(MeasureSpec.makeMeasureSpec(1280, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
                owner.layout(0, 0, 1280, 800)
            }
            ins.waitForIdleSync()

            fun measureLayoutCpuMs(action: () -> Unit): Double {
                var elapsed = 0.0
                ins.runOnMainSync {
                    val t0 = Debug.threadCpuTimeNanos()
                    action()
                    owner.measure(MeasureSpec.makeMeasureSpec(1280, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
                    owner.layout(0, 0, 1280, 800)
                    elapsed = (Debug.threadCpuTimeNanos() - t0) / 1e6
                }
                return elapsed
            }

            // Warm up
            repeat(3) { i ->
                current = "dash-${(i + 1) % panels.size}"
                measureLayoutCpuMs { owner.refreshHeader() }
            }

            // 1. Dashboard switches (through VitroView.refreshHeader / selection path)
            val switchTimes = ArrayList<Double>()
            val selectionMethod = owner.javaClass.declaredMethods.firstOrNull {
                it.name.startsWith("refreshHeader") &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Boolean::class.javaPrimitiveType
            }?.apply { isAccessible = true }
            for (i in 0 until 20) {
                current = "dash-${i % panels.size}"
                switchTimes += measureLayoutCpuMs {
                    if (selectionMethod != null) {
                        selectionMethod.invoke(owner, true)
                    } else {
                        owner.refreshHeader()
                    }
                }
            }

            // 2. Dock collapse + settle + expand + settle cycles
            val collapseStart = ArrayList<Double>()
            val collapseSettle = ArrayList<Double>()
            val expandStart = ArrayList<Double>()
            val expandSettle = ArrayList<Double>()
            for (i in 0 until 10) {
                collapseStart += measureLayoutCpuMs { owner.sidebar.toggle() }
                collapseSettle += measureLayoutCpuMs { owner.sidebar.motion.animator?.end() }
                expandStart += measureLayoutCpuMs { owner.sidebar.toggle() }
                expandSettle += measureLayoutCpuMs { owner.sidebar.motion.animator?.end() }
            }

            fun stats(name: String, xs: List<Double>): String {
                val s = xs.sorted()
                return String.format(Locale.ROOT, "%s: median=%.2f p95=%.2f max=%.2f ms (n=%d)",
                    name, s[s.size / 2], s[(s.size * 95) / 100], s.last(), s.size)
            }
            Log.i("SidebarToggleCost", stats("switch", switchTimes))
            Log.i("SidebarToggleCost", stats("collapse_start", collapseStart))
            Log.i("SidebarToggleCost", stats("collapse_settle", collapseSettle))
            Log.i("SidebarToggleCost", stats("expand_start", expandStart))
            Log.i("SidebarToggleCost", stats("expand_settle", expandSettle))
        } finally {
            ins.runOnMainSync {
                activity.root.removeAllViews()
                activity.finish()
            }
        }
    }
}
