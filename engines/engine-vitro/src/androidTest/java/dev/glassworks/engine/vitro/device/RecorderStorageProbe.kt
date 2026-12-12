/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.panels.RecorderStorageHost
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Time the production helper's first and subsequent reads in fresh hidden sessions (#1736).
 * Pass two forwarded fake HA ports with `-e recorder_probe portA,portB` on a disposable emulator.
 * With `-e recorder_pss true` pause at each phase so the host can sample process memory.
 * Only timings and phase names leave the test. See docs/research/vitro-recorder-storage.md.
 */
class RecorderStorageProbe {
    @Test fun readAlternatingOrigins() {
        val args = InstrumentationRegistry.getArguments()
        val ports = args.getString("recorder_probe")
        assumeTrue("Pass two fake HA ports to opt in", !ports.isNullOrEmpty())
        val origins = ports!!.split(',').map { port ->
            require(port.toInt() in 1..65535)
            "http://localhost:${port.toInt()}"
        }
        require(origins.size == 2 && origins.distinct().size == 2)
        val ins = InstrumentationRegistry.getInstrumentation()
        val sampleMemory = args.getString("recorder_pss") == "true"
        fun sample(phase: String) {
            if (!sampleMemory) return
            ins.sendStatus(0, Bundle().apply { putString("recorder_phase", phase) })
            SystemClock.sleep(2_000)
        }
        val settings = EngineSettings(secureHosts = listOf("localhost"), zoom = 0f, remoteDebugging = false, dashboard = origins.first() + "/history")
        val engine = GeckoEngine(
            { settings }, GeckoEngine.Extension("resource://android/assets/extension/", "helper@s1kiosk.edm.sh", "glassworks"),
            "RecorderProbe", "Vitro recorder read probe",
        )
        val intent = Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = ins.startActivitySync(intent)
        try {
            repeat(10) { index ->
                val origin = origins[index % origins.size]
                val ready = CountDownLatch(1)
                var success = false
                val host = RecorderStorageHost(origin, { false }) {
                    success = it != null
                    ready.countDown()
                }
                var page: Page? = null
                sample("before")
                val start = SystemClock.elapsedRealtimeNanos()
                try {
                    ins.runOnMainSync {
                        page = engine.open(activity, host, Color.TRANSPARENT)
                        page!!.load(host.url)
                    }
                    check(ready.await(10, TimeUnit.SECONDS) && success) { "Read failed at session $index" }
                    val elapsed = SystemClock.elapsedRealtimeNanos() - start
                    ins.sendStatus(0, Bundle().apply {
                        putInt("session", index)
                        putDouble("read_ms", elapsed / 1_000_000.0)
                    })
                    sample("open")
                } finally {
                    ins.runOnMainSync { page?.close() }
                }
                sample("closed")
            }
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
    }
}
