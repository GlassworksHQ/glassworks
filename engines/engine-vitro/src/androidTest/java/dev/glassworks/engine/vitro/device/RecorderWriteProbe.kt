/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.RecorderEdit
import dev.glassworks.engine.vitro.panels.RecorderFilters
import dev.glassworks.engine.vitro.panels.RecorderIntegrations
import dev.glassworks.engine.vitro.panels.RecorderStorage
import dev.glassworks.engine.vitro.panels.RecorderStorageHost
import dev.glassworks.engine.vitro.panels.RecorderTypes
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Opt in on a disposable emulator with tools/vitro-parity/recorder_probe.py. No real HA or user data. */
class RecorderWriteProbe {
    private val ins = InstrumentationRegistry.getInstrumentation()

    @Test fun haMountsWithTheSelectionVitroSaved() {
        val arg = InstrumentationRegistry.getArguments().getString("recorder_write")
        assumeTrue("Pass the fake HA port", !arg.isNullOrBlank())
        val origin = "http://localhost:${arg!!.toInt().also { require(it in 1..65535) }}"
        val observed = URL("$origin/vitro-parity/recorder-probe")
        check(observed.readText() == "[]") { "Start a fresh fake HA for this run" }
        val settings = EngineSettings(secureHosts = listOf("localhost"), zoom = 0f, remoteDebugging = false, dashboard = "$origin/history")
        val engine = GeckoEngine(
            { settings }, GeckoEngine.Extension("resource://android/assets/extension/", "helper@s1kiosk.edm.sh", "glassworks"),
            "RecorderProbe", "Vitro recorder write probe",
        )
        val intent = Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = ins.startActivitySync(intent) as ParityActivity
        val storage = RecorderStorage(Handler(Looper.getMainLooper()), { false }, { engine.started != null }) {
            engine.open(activity, it, Color.TRANSPARENT)
        }
        val live = object : PageHost {
            override fun onPageStart(url: String) {}
            override fun onPageStop(success: Boolean) {}
            override fun onFirstPaint() {}
            override fun onLocationChange(url: String?) {}
            override fun redirect(url: String): String? = null
            override fun onContentGone(killed: Boolean) {}
            override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
            override fun trusts(url: String) = false
            override fun onConnect(port: PagePort) = storage.connect(origin, port)
            override fun onPortMessage(port: PagePort, message: JSONObject) {
                if (message.optString("type") == "recorder") storage.message(port, message)
            }
        }
        var page: Page? = null
        fun save(edit: RecorderEdit) {
            val started = SystemClock.elapsedRealtime()
            val done = CountDownLatch(1)
            var success = false
            ins.runOnMainSync {
                storage.write(origin, edit) { success = it != null; done.countDown() }
            }
            check(done.await(5, TimeUnit.SECONDS) && success) { "Missing write acknowledgement" }
            ins.sendStatus(0, android.os.Bundle().apply {
                putLong("recorder_write_ms", SystemClock.elapsedRealtime() - started)
            })
        }
        fun mount(name: String, expected: String) {
            ins.runOnMainSync {
                storage.disconnect()
                activity.root.removeAllViews()
                page?.close()
                page = engine.open(activity, live, Color.BLACK).also {
                    activity.root.addView(it.view)
                    it.load("$origin/$name") // No URL targets. Only HA's own @storage can supply these.
                }
            }
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while ("\"$expected\"" !in observed.readText()) {
                check(SystemClock.elapsedRealtime() < deadline) { "No matching frontend stream for $expected" }
                SystemClock.sleep(150)
            }
        }
        try {
            val ready = CountDownLatch(1)
            val reader = RecorderStorageHost(origin, { false }) { if (it != null) ready.countDown() }
            ins.runOnMainSync { page = engine.open(activity, reader, Color.TRANSPARENT).also { it.load(reader.url) } }
            check(ready.await(15, TimeUnit.SECONDS))
            ins.runOnMainSync { page?.close(); page = null }
            for ((name, light) in listOf("history" to "light.porch", "logbook" to "light.desk")) {
                val q = HistoryQuery.of("/$name", System.currentTimeMillis())
                save(RecorderEdit.targets(q, mapOf("entity_id" to listOf(light, "sensor.outside"))))
                save(RecorderEdit.filters(q, RecorderFilters(types = listOf("light"))))
                mount(name, name)
                // Select a device class by the key of a filtered row, then deselect it.
                val types = RecorderTypes(JSONArray("""[
                    {"entity_id":"sensor.outside","attributes":{}},
                    {"entity_id":"sensor.spare","attributes":{"device_class":"temperature"}}
                ]"""))
                val key = types.rows("none", emptySet()) { it }.single { it.key.contains('/') }.key
                val selection = types.toggle(emptyList(), key)
                save(RecorderEdit.filters(q, RecorderFilters(types = selection)))
                mount(name, "$name-type")
                save(RecorderEdit.filters(q, RecorderFilters(types = types.toggle(selection, key))))
                mount(name, "$name-cleared")
                // Distinct sets for the integration and its removal so no earlier request can pass.
                save(RecorderEdit.targets(q, mapOf("entity_id" to listOf(light, "sensor.outside", "sensor.spare"))))
                val options = RecorderIntegrations(JSONArray("""[{"domain":"demo"},{"domain":"group","name":"Group"}]"""),
                    null, java.util.Locale.ENGLISH)
                val group = options.rows("Grou").single().key
                val selected = options.toggle(emptyList(), group)
                save(RecorderEdit.filters(q, RecorderFilters(integrations = selected)))
                mount(name, "$name-integration")
                save(RecorderEdit.filters(q, RecorderFilters(integrations = options.toggle(selected, group))))
                mount(name, "$name-all")
            }
        } finally {
            ins.runOnMainSync { storage.close(); page?.close(); activity.finish() }
        }
    }
}
