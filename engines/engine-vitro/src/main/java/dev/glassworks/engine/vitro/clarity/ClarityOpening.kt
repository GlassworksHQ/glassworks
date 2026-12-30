/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.clarity

import android.opengl.EGL14
import android.view.ViewTreeObserver
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

/** Per opening, independent of the grade. The script can still report if the main thread stops completely. */
internal class ClarityOpening(
    private val nav: Double,
    private val now: () -> Double,
    private val streams: (Double) -> Pair<Int, Int>,
    private val emit: (JSONObject) -> Unit,
) : ViewTreeObserver.OnDrawListener {
    private val waits = IntArray(5)
    private var longest = 0.0
    private var best = 0.0
    private var lastProbe: Double? = null
    private var lastDraw: Double? = null
    private var sampled: Double? = null
    private var counts: Pair<Int, Int>? = null

    /** An actual draw traversal, not the Choreographer ticks the harness requests even on a still page. */
    @Synchronized override fun onDraw() {
        val at = now()
        lastDraw = at
        sample(at)
    }

    private fun sample(at: Double, force: Boolean = false) {
        if (force || at - (sampled ?: Double.NEGATIVE_INFINITY) >= 1000) {
            counts = streams(at)
            sampled = at
        }
    }

    /** Main thread. Use the streak start from freeStep so a missed probe cannot extend the previous streak. */
    @Synchronized fun probe(posted: Double, ran: Double, start: Double?, free: Boolean = false) {
        val wait = ran - posted
        val bucket = when {
            wait <= 8 -> 0
            wait <= 16 -> 1
            wait <= 50 -> 2
            wait <= 100 -> 3
            else -> 4
        }
        waits[bucket]++
        longest = maxOf(longest, wait)
        if (start != null) best = maxOf(best, ran - start)
        lastProbe = ran
        sample(ran, free)
    }

    /** Copy under the same lock as the callbacks. All timestamps are ms from navigation. */
    @Synchronized fun snapshot(): JSONObject = JSONObject()
        .put("t", "vitro-wait")
        .put("elapsed_ms", (now() - nav).roundToLong())
        .put("waits", JSONArray(waits.toList()))
        .put("max_wait_ms", ClarityStats.round1(longest))
        .put("best_streak_ms", ClarityStats.round1(best))
        .put("last_probe_ms", lastProbe?.let { (it - nav).roundToLong() })
        .put("last_draw_ms", lastDraw?.let { (it - nav).roundToLong() })
        .put("sample_ms", sampled?.let { (it - nav).roundToLong() })
        .put("open", counts?.first)
        .put("live", counts?.second)

    /** Query the existing display on the script thread. Never initialize EGL or touch a rendering context. */
    private val extensions by lazy {
        runCatching {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS)?.split(' ')?.takeIf { names -> names.any { it.startsWith("EGL_") } }
        }.getOrNull()
    }

    fun report() {
        val sample = snapshot()
        extensions?.let {
            sample.put("buffer_age", "EGL_EXT_buffer_age" in it)
            sample.put("swap_damage", "EGL_EXT_swap_buffers_with_damage" in it || "EGL_KHR_swap_buffers_with_damage" in it)
        }
        emit(sample)
    }

    /** Script thread. A report never resets the deadline or queues work on the main thread. */
    fun await(done: CountDownLatch, timeoutMs: Long, intervalMs: Long = 5000): Boolean {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val interval = TimeUnit.MILLISECONDS.toNanos(intervalMs)
        while (true) {
            val left = end - System.nanoTime()
            if (left <= 0) return done.count == 0L
            if (done.await(minOf(left, interval), TimeUnit.NANOSECONDS)) return true
            if (left <= interval) return false
            report()
        }
    }
}
