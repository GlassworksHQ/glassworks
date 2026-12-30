/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.clarity

import android.app.Activity
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.View
import android.view.Window
import org.json.JSONObject

/** Only instantiated on API 26+. Use the same monotonic interval as the camera, even when taps run long. */
internal class MirrorWindow private constructor(private val window: Window, private val durationMs: Double) {
    private val start = System.nanoTime()
    private var frames = 0
    private var commands = 0L
    private var missed = 0
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        val time = (metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) - start) / 1e6
        if (time >= 0 && time < durationMs) {
            frames++
            val ns = metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION)
            if (ns >= 0) commands += ns else missed++
            missed += dropped
        }
    }

    fun result(): JSONObject = JSONObject().put("window_frames", frames).put("window_fps", frames * 1000 / durationMs)
        .put("command_ms_s", commands / 1000.0 / durationMs).put("missed", missed).put("start_ns", start)

    fun close() {
        runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
    }

    companion object {
        fun open(view: View, durationMs: Double): MirrorWindow? {
            var ctx = view.context
            while (ctx is ContextWrapper && ctx !is Activity) ctx = ctx.baseContext
            val window = (ctx as? Activity)?.window ?: return null
            val sample = MirrorWindow(window, durationMs)
            return runCatching {
                window.addOnFrameMetricsAvailableListener(sample.listener, Handler(Looper.getMainLooper()))
                sample
            }.getOrNull()
        }
    }
}
