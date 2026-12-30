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

internal interface MirrorWindow {
    fun result(): JSONObject
    fun close()
}

internal class MirrorFrameTotals(private val durationMs: Double) {
    private var previousMs: Double? = null
    private var frames = 0
    private var commands = 0L
    private var missed = 0
    private var uncertain = false

    fun frame(timeMs: Double, commandNs: Long, dropped: Int) {
        // Android attaches a gap to the next delivered frame, possibly just after the timed window.
        val previous = previousMs
        previousMs = timeMs
        if (timeMs < 0) return
        if (dropped > 0 && (previous == null || previous < durationMs)) {
            // No timestamps within a gap that straddles either boundary. Never claim complete coverage.
            if (previous == null || previous < 0 || timeMs >= durationMs) uncertain = true else missed += dropped
        }
        if (timeMs >= durationMs) return
        frames++
        if (commandNs >= 0) commands += commandNs else missed++
    }

    fun result(): JSONObject = JSONObject().put("window_frames", frames).put("window_fps", frames * 1000 / durationMs)
        .put("command_ms_s", commands / 1000.0 / durationMs).put("missed", if (uncertain) JSONObject.NULL else missed)
}

/** Loaded only behind the API 26 guard. No FrameMetrics types on the ordinary Clarity path. */
internal class MirrorFrameMetrics private constructor(private val window: Window, durationMs: Double) : MirrorWindow {
    private val start = System.nanoTime()
    private val totals = MirrorFrameTotals(durationMs)
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
        val time = (metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) - start) / 1e6
        totals.frame(time, metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION), dropped)
    }

    override fun result(): JSONObject = totals.result().put("start_ns", start)

    override fun close() {
        runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
    }

    companion object {
        fun open(view: View, durationMs: Double): MirrorWindow? {
            var ctx = view.context
            while (ctx is ContextWrapper && ctx !is Activity) ctx = ctx.baseContext
            val window = (ctx as? Activity)?.window ?: return null
            val sample = MirrorFrameMetrics(window, durationMs)
            return runCatching {
                window.addOnFrameMetricsAvailableListener(sample.listener, Handler(Looper.getMainLooper()))
                sample
            }.getOrNull()
        }
    }
}
