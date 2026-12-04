/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.clarity

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.util.Printer
import android.view.FrameMetrics
import android.view.Window
import dev.glassworks.platform.Platform
import org.json.JSONObject
import java.net.URI

/**
 * Where a Clarity reference view's open goes, frame by frame (docs/perf.md, "Why a view opens slowly"). Clarity's
 * harness says how long a view took to open and how long its main thread blocked after; this says what the app's
 * window spent it on. For any engine: it follows the page's location, so it sees a view open whichever engine draws it.
 *
 * Only while Clarity measures: the test hold shows Clarity's fake Home Assistant (the test dashboard) and the page has
 * just moved to one of its reference views (`/clarity-ref/<view>` on that origin). Then, until the main thread has
 * been free for [SETTLE_MS] (Clarity's own `freeWindowMs`: no main-thread message and no frame over [SLOW_MS]), or
 * [CAP_MS] at most, it logs as `GWPERF` lines, which perfrun.py reads (tools/perf/opensplit.py):
 * - `frame`: each frame of the window over [SLOW_MS], split by [FrameMetrics]' phases (ms), at most [MAX_FRAME_LINES];
 * - `frames`: the window's sums of those phases over every frame, and the main thread's own time between frames
 *   ([MainThreadTime]): the work FrameMetrics doesn't see, such as a card built in a message of its own.
 * The lines name the view, not the page's nonce, which the app doesn't know. With the web engine, Home Assistant's own
 * work runs in GeckoView's content process and draws on its own surface: the window shows only what the app's window
 * does then.
 *
 * Outside a window nothing is registered: no listener, no [Printer], no thread work. The frames arrive on a thread of
 * their own ([HandlerThread], made at the first window), never the main thread. Below Android 8 it does nothing.
 */
class ClarityFrames(
    private val window: () -> Window?,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    /** Where the frames are read and the window is checked; tests give the main looper. */
    private val worker: () -> Looper = { thread.value.looper },
    /** Registers the frame listener on [Window]'s frames, on that handler; returns what removes it. Tests give a fake. */
    private val tap: Tap = Tap { w, h, sink -> FrameMetricsTap.add(w, h, sink) },
    private val clock: () -> Long = System::nanoTime,
    private val enabled: Boolean = Platform.hasFrameMetrics,
) {
    /** One frame's report: the vsync it was meant for (ns), its phases (ns, [FrameSplit.PHASES] order). */
    fun interface Frames {
        fun frame(vsyncNs: Long, ns: LongArray)
    }

    /**
     * Registers [Frames] on a window's frames, called on [Handler]'s thread; returns what removes it. Named interfaces,
     * not function types: lint's Kotlin analysis fails on a function type's unnamed `Long` and then checks nothing here.
     */
    fun interface Tap {
        fun add(window: Window, handler: Handler, frames: Frames): Runnable
    }

    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private var lastView: String? = null

    /**
     * Main thread: the page is at [url] now; [testDashboard] is the test hold's dashboard (Clarity's fake), or null. A
     * move to another reference view of it opens a window (closing the one before); leaving the test dashboard closes it.
     */
    fun onLocation(url: String?, testDashboard: String?) {
        if (!enabled) return
        if (testDashboard == null) {
            lastView = null
            close("left")
            return
        }
        val view = referenceView(url, testDashboard) ?: return
        // The same view again (a dialog's query, a reload of it) isn't another open.
        if (view == lastView) return
        lastView = view
        close("next")
        open(view)
    }

    /** Main thread: the activity goes, and the window that is open closes. The worker stays for the process's next. */
    fun release() {
        lastView = null
        close("gone")
    }

    private fun open(view: String) {
        val w = window() ?: return
        val handler = Handler(worker())
        val s = Session(view, clock(), handler)
        session = s
        Looper.getMainLooper().setMessageLogging(s.mainTime)
        s.untap = tap.add(w, handler) { vsyncNs, ns -> s.frame(vsyncNs, ns) }
        handler.postDelayed(s.check, CHECK_MS)
    }

    private fun close(why: String) {
        val s = session ?: return
        session = null
        Looper.getMainLooper().setMessageLogging(null)
        s.untap?.run()
        val totals = s.mainTime.totals()
        val end = clock()
        s.handler.post { s.finish(end, totals, why) }
    }

    /** One window: its split, read on [handler]'s thread, and the main thread's time, read on the main thread. */
    private inner class Session(view: String, fromNs: Long, val handler: Handler) {
        val split = FrameSplit(view, fromNs)
        val mainTime = MainThreadTime(clock)
        var untap: Runnable? = null
        private var done = false

        fun frame(vsyncNs: Long, ns: LongArray) {
            if (done) return
            split.frame(vsyncNs, ns)?.let(log)
        }

        /** Every [CHECK_MS] on the worker: settled or capped, the main thread closes the window. */
        val check: Runnable = object : Runnable {
            override fun run() {
                if (done) return
                val now = clock()
                val why = split.ended(now, mainTime.busyUntil(now))
                if (why == null) {
                    handler.postDelayed(this, CHECK_MS)
                } else {
                    main.post { if (session === this@Session) close(why) }
                }
            }
        }

        fun finish(endNs: Long, totals: MainThreadTime.Totals, why: String) {
            if (done) return
            done = true
            handler.removeCallbacks(check)
            log(split.summary(endNs, totals, why))
        }
    }

    companion object {
        private const val TAG = "Glassworks.Frames"

        /** A frame or a main-thread message longer than this blocks (RAIL's input budget, Clarity's blocking). */
        const val SLOW_MS = 50L

        /** The main thread free this long ends the window (tiers.json `freeWindowMs`, Clarity's usable). */
        const val SETTLE_MS = 500L

        /** The longest window: a view that never settles still gets its summary. */
        const val CAP_MS = 30_000L
        const val MAX_FRAME_LINES = 60
        private const val CHECK_MS = 100L

        /** Clarity's reference dashboard's path (tools/perf/page/tiers.json `DASHBOARD`). */
        private const val DASHBOARD = "clarity-ref"

        private val thread = lazy { HandlerThread("gw-clarity-frames").apply { start() } }

        /**
         * The reference view [url] shows (`<test origin>/clarity-ref/<view>`), or null for any other page: one on
         * another origin, another dashboard of the fake's, the start view's dashboard root.
         */
        internal fun referenceView(url: String?, testDashboard: String): String? {
            val u = runCatching { URI(url ?: return null) }.getOrNull() ?: return null
            val t = runCatching { URI(testDashboard) }.getOrNull() ?: return null
            if (u.scheme != t.scheme || u.host != t.host || u.port != t.port) return null
            val parts = (u.rawPath ?: return null).trim('/').split('/')
            return parts.getOrNull(1)?.takeIf { parts.size == 2 && parts[0] == DASHBOARD && it.isNotEmpty() }
        }
    }
}

/**
 * One window's frames: the slow ones as lines, and every frame's phases summed. Pure, for tests. [frame] runs on one
 * thread (the worker), and so do [ended] and [summary].
 */
internal class FrameSplit(private val view: String, private val fromNs: Long) {
    private val sums = LongArray(PHASES.size)
    private var frames = 0
    private var slow = 0
    private var lastSlowEndNs = 0L

    /** A frame meant for vsync [vsyncNs], its phases [ns] in [PHASES] order: its line when it's slow (within the cap). */
    fun frame(vsyncNs: Long, ns: LongArray): String? {
        if (vsyncNs < fromNs) return null           // queued before the window
        frames++
        for (i in sums.indices) sums[i] += ns[i]
        val total = ns[TOTAL]
        if (total <= ClarityFrames.SLOW_MS * MS) return null
        slow++
        lastSlowEndNs = maxOf(lastSlowEndNs, vsyncNs + total)
        if (slow > ClarityFrames.MAX_FRAME_LINES) return null
        val o = JSONObject().put("t", "frame").put("view", view).put("at_ms", ms(vsyncNs))
        for (i in PHASES.indices) o.put(PHASES[i], ms(ns[i]))
        return "GWPERF $o"
    }

    /** Why the window ends at [nowNs] ("settled", "cap"), or null while it goes on; [mainBusyNs]: [MainThreadTime.busyUntil]. */
    fun ended(nowNs: Long, mainBusyNs: Long): String? {
        if (nowNs - fromNs >= ClarityFrames.CAP_MS * MS) return "cap"
        val busy = maxOf(fromNs, lastSlowEndNs, mainBusyNs)
        return if (nowNs - busy >= ClarityFrames.SETTLE_MS * MS) "settled" else null
    }

    fun summary(endNs: Long, main: MainThreadTime.Totals, why: String): String {
        val sum = JSONObject()
        for (i in PHASES.indices) sum.put(PHASES[i], ms(sums[i]))
        val m = JSONObject().put("busy_ms", ms(main.busyNs)).put("in_frames_ms", ms(main.inFramesNs))
            .put("between_ms", ms(main.busyNs - main.inFramesNs)).put("longest_between_ms", ms(main.longestBetweenNs))
            .put("long_between", main.longBetween)
        val o = JSONObject().put("t", "frames").put("view", view).put("from_ms", ms(fromNs)).put("to_ms", ms(endNs))
            .put("ms", ms(endNs - fromNs)).put("ended", why).put("frames", frames).put("slow", slow).put("sum", sum)
            .put("main", m)
        return "GWPERF $o"
    }

    companion object {
        /** FrameMetrics' phases as the lines name them, in a frame's order, then its total (perfrun's opensplit.PHASES). */
        val PHASES = arrayOf(
            "unknown_delay", "input_handling", "animation", "layout_measure", "draw", "sync", "command_issue",
            "swap_buffers", "total",
        )
        val TOTAL = PHASES.size - 1
        private const val MS = 1_000_000L

        /** ns (CLOCK_MONOTONIC, as logcat's monotonic stamps) to ms, to 0.1. */
        fun ms(ns: Long): Double = Math.round(ns / 100_000.0) / 10.0
    }
}

/**
 * The main thread's messages while a window is open, timed from Looper's own log of each (`>>>>> Dispatching`,
 * `<<<<< Finished`): their time in all, the frames' own (Choreographer's), and the rest, the main thread's work between
 * frames. Runs on the main thread; [busyUntil] is read from the worker.
 */
internal class MainThreadTime(private val clock: () -> Long) : Printer {
    class Totals(val busyNs: Long, val inFramesNs: Long, val longestBetweenNs: Long, val longBetween: Int)

    /**
     * The message running now started at [startNs]: from the start, the rest of the one that opened the window (a page's
     * location, reported in a message whose work goes on after it: Vitro builds the view's first screen right after).
     */
    @Volatile private var startNs = clock()
    private var inFrame = false
    private var busyNs = 0L
    private var inFramesNs = 0L
    private var longestBetweenNs = 0L
    private var longBetween = 0

    /** When the last message over [ClarityFrames.SLOW_MS] ended. */
    @Volatile var lastSlowEndNs = 0L
        private set

    override fun println(x: String) {
        val now = clock()
        if (x.startsWith(">>>>>")) {
            startNs = now
            inFrame = x.contains(FRAME_MESSAGE)
        } else if (x.startsWith("<<<<<") && startNs >= 0) {
            val d = now - startNs
            startNs = -1
            busyNs += d
            if (inFrame) {
                inFramesNs += d
            } else {
                longestBetweenNs = maxOf(longestBetweenNs, d)
                if (d > ClarityFrames.SLOW_MS * 1_000_000L) longBetween++
            }
            if (d > ClarityFrames.SLOW_MS * 1_000_000L) lastSlowEndNs = now
        }
    }

    fun totals() = Totals(busyNs, inFramesNs, longestBetweenNs, longBetween)

    /**
     * Until when the main thread counts as busy, seen from the worker at [nowNs]: the end of its last message over
     * [ClarityFrames.SLOW_MS], or now while the one running has taken longer than that (a view's first screen built in
     * one long message must not read as a free main thread halfway through it).
     */
    fun busyUntil(nowNs: Long): Long {
        val running = startNs
        return if (running >= 0 && nowNs - running > ClarityFrames.SLOW_MS * 1_000_000L) nowNs else lastSlowEndNs
    }

    companion object {
        /** The message a frame runs in (Choreographer posts its vsync receiver as the message's callback). */
        const val FRAME_MESSAGE = "Choreographer\$FrameDisplayEventReceiver"
    }
}

/** The window's [FrameMetrics] listener (Android 8: [Platform.hasFrameMetrics]); one buffer, on the worker's thread. */
private object FrameMetricsTap {
    private val IDS = intArrayOf(
        FrameMetrics.UNKNOWN_DELAY_DURATION, FrameMetrics.INPUT_HANDLING_DURATION, FrameMetrics.ANIMATION_DURATION,
        FrameMetrics.LAYOUT_MEASURE_DURATION, FrameMetrics.DRAW_DURATION, FrameMetrics.SYNC_DURATION,
        FrameMetrics.COMMAND_ISSUE_DURATION, FrameMetrics.SWAP_BUFFERS_DURATION, FrameMetrics.TOTAL_DURATION,
    )

    fun add(window: Window, handler: Handler, frames: ClarityFrames.Frames): Runnable {
        val ns = LongArray(IDS.size)
        val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            for (i in IDS.indices) ns[i] = m.getMetric(IDS[i])
            frames.frame(m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP), ns)
        }
        window.addOnFrameMetricsAvailableListener(listener, handler)
        return Runnable {
            // A window whose decor view went already has no listener left to remove.
            try {
                window.removeOnFrameMetricsAvailableListener(listener)
            } catch (_: RuntimeException) {
            }
        }
    }
}
