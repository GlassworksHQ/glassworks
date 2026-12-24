/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.panels.RecorderStorageHost
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One cold process per invocation. Only for the fake dashboard in docs/research/vitro-recorder-storage.md. */
class RecorderPanelOpenProbe {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private var dashboard = CountDownLatch(1)
    private var painted = CountDownLatch(1)
    private var decision = CountDownLatch(1)
    private val frontendReady = CountDownLatch(1)
    private var reads = 0
    private var replies = 0
    private var route = ""
    private var started = 0L

    private fun decided(result: String) {
        if (decision.count == 0L || started == 0L) return
        route = result
        val elapsed = SystemClock.elapsedRealtime() - started
        ins.sendStatus(0, Bundle().apply {
            putString("recorder_route", result)
            putLong("decision_ms", elapsed)
            putInt("reads", reads)
            putInt("live_replies", replies)
        })
        decision.countDown()
    }

    private val host = object : PageHost {
        override fun onPageStart(url: String) {}
        override fun onPageStop(success: Boolean) {}
        override fun onFirstPaint() { painted.countDown() }
        override fun onLocationChange(url: String?) {}
        override fun redirect(url: String): String? = null
        override fun onContentGone(killed: Boolean) {}
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
        override fun trusts(url: String) = false
        override fun onConnect(port: PagePort) {}
        override fun onPortMessage(port: PagePort, message: JSONObject) {
            if (message.optString("type") != "ready") return
            when (message.optString("why")) {
                "page", "removed" -> frontendReady.countDown()
                "panel" -> decided("native")
                "vitro", "view" -> dashboard.countDown()
            }
        }
    }

    @Test fun firstVisitAndAfterFrontend() {
        val arg = InstrumentationRegistry.getArguments().getString("recorder_visit")
        assumeTrue("Pass the forwarded fake HA port to opt in", !arg.isNullOrBlank())
        val port = arg!!.toInt()
        require(port in 1..65535)
        val origin = "http://localhost:$port"
        val home = "$origin/vitro-harness/probe"
        val settings = EngineSettings(secureHosts = listOf("localhost"), zoom = 0f, remoteDebugging = false, dashboard = home)
        val gecko = GeckoEngine(
            { settings }, GeckoEngine.Extension("resource://android/assets/extension/", "helper@s1kiosk.edm.sh", "glassworks"),
            "RecorderProbe", "Vitro recorder panel probe",
        )
        val measured = object : Engine by gecko {
            override fun open(activity: Activity, host: PageHost, background: Int): Page {
                if (host is RecorderStorageHost) reads++
                val observed = if (host is RecorderStorageHost) host else object : PageHost by host {
                    override fun onPortMessage(port: PagePort, message: JSONObject) {
                        if (message.optString("type") == "recorder" && message.has("json")) replies++
                        host.onPortMessage(port, message)
                    }
                }
                val page = gecko.open(activity, observed, background)
                return object : Page by page {
                    override fun load(url: String) {
                        if (url == "$origin/history" || url == "$origin/logbook") decided("frontend")
                        page.load(url)
                    }
                }
            }
        }
        val engine = VitroEngine(measured, { settings }, tokenProvider = { _, done -> done(HaToken.Ok("device-parity")) },
            testDashboard = { null })
        val intent = Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = ins.startActivitySync(intent) as ParityActivity
        val warm = InstrumentationRegistry.getArguments().getString("recorder_warm") == "true"
        var blank: Page? = null
        lateinit var page: Page
        try {
            ins.runOnMainSync {
                // Simulate a runtime already used by an island, without loading the HA origin.
                if (warm) blank = gecko.open(activity, host, Color.TRANSPARENT).also { it.load("about:blank") }
                page = engine.open(activity, host, Color.BLACK)
                activity.root.addView(page.view)
            }
            for (path in listOf("history", "logbook")) {
                dashboard = CountDownLatch(1)
                ins.runOnMainSync { page.load(home) }
                check(dashboard.await(30, TimeUnit.SECONDS)) { "Dashboard never ready" }
                SystemClock.sleep(4_000)
                decision = CountDownLatch(1)
                painted = CountDownLatch(1)
                ins.runOnMainSync {
                    started = SystemClock.elapsedRealtime()
                    page.load("$origin/$path")
                }
                check(decision.await(15, TimeUnit.SECONDS)) { "No panel route" }
                if (path == "history") {
                    // A device target always visits HA. A cold handoff is itself such a visit.
                    if (route == "native") ins.runOnMainSync { page.load("$origin/history?device_id=d1") }
                    check(painted.await(45, TimeUnit.SECONDS)) { "HA never painted" }
                    // First contentful paint can still be the splash screen. Measure an actual visit separately.
                    if (InstrumentationRegistry.getArguments().getString("recorder_early") != "true") {
                        check(frontendReady.await(60, TimeUnit.SECONDS)) { "HA never reported ready" }
                    }
                }
            }
        } finally {
            ins.runOnMainSync { activity.root.removeAllViews(); page.close(); blank?.close(); activity.finish() }
        }
    }
}
