/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.clarity

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Printer
import android.view.Window
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Clarity's frame split (docs/perf.md, "Why a view opens slowly"): only while the test hold shows Clarity's fake and the
 * page opens one of its reference views; each slow frame and the window's sums as GWPERF lines, which
 * tools/perf/opensplit.py reads, and the main thread's time between frames only when profile.sh asks for it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ClarityFramesTest {
    private val test = "http://127.0.0.1:8089/clarity-ref/start"
    private val profile = "$test?${ClarityFrames.MAIN_THREAD_QUERY}"
    private val heavy = "http://127.0.0.1:8089/clarity-ref/heavy"
    private val lines = ArrayList<String>()
    private val start = 1_000_000_000L
    private var now = start
    private var taps = 0
    private var untaps = 0
    private var onFrame: ClarityFrames.Frames? = null
    private val window: Window by lazy { Robolectric.buildActivity(Activity::class.java).setup().get().window }

    private fun frames(enabled: Boolean = true, tap: ClarityFrames.Tap? = null) = ClarityFrames(
        window = { window },
        log = { lines += it },
        worker = { Looper.getMainLooper() },
        tap = tap ?: ClarityFrames.Tap { _, _, f ->
            taps++
            onFrame = f
            Runnable { untaps++; onFrame = null }
        },
        clock = { now },
        enabled = enabled,
    )

    private fun ms(v: Long) = v * 1_000_000

    /** A frame at [atMs] after the clock's start: [layoutMs] of layout and measure, [totalMs] in all. */
    private fun frame(atMs: Long, layoutMs: Long, totalMs: Long, dropped: Int = 0) {
        val ns = LongArray(FrameSplit.PHASES.size)
        ns[FrameSplit.PHASES.indexOf("layout_measure")] = ms(layoutMs)
        ns[FrameSplit.PHASES.indexOf("draw")] = ms(totalMs - layoutMs)
        ns[FrameSplit.TOTAL] = ms(totalMs)
        onFrame!!.frame(start + ms(atMs), ns, dropped)
    }

    private fun json(line: String) = JSONObject(line.removePrefix("GWPERF "))
    private fun summaries() = lines.map(::json).filter { it.getString("t") == "frames" }

    /** Moves the clock and the main looper's together by [ms], running what falls due. */
    private fun advance(ms: Long) {
        now += ms(ms)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    /** The main looper's message log, as Looper itself reads it before each message. */
    private fun mainPrinter(): Printer? =
        Looper::class.java.getDeclaredField("mLogging").apply { isAccessible = true }.get(Looper.getMainLooper()) as Printer?

    /** The page's location reported in a message of the main thread's that goes on for [workMs] after it. */
    private fun locationInAMessage(f: ClarityFrames, url: String, dashboard: String?, workMs: Long = 0) {
        Handler(Looper.getMainLooper()).post {
            f.onLocation(url, dashboard)
            now += ms(workMs)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun onlyAReferenceViewOfTheTestDashboard() {
        val origin = "http://127.0.0.1:8089"
        assertEquals("heavy", ClarityFrames.referenceView("$origin/clarity-ref/heavy", test))
        assertEquals("typical-nocam", ClarityFrames.referenceView("$origin/clarity-ref/typical-nocam?external_auth=1", test))
        assertNull("another port", ClarityFrames.referenceView("http://127.0.0.1:8090/clarity-ref/heavy", test))
        assertNull("another host", ClarityFrames.referenceView("http://192.0.2.10:8089/clarity-ref/heavy", test))
        assertNull("another dashboard", ClarityFrames.referenceView("$origin/lovelace/heavy", test))
        assertNull("the dashboard's root", ClarityFrames.referenceView("$origin/clarity-ref", test))
        assertNull(ClarityFrames.referenceView("$origin/clarity-ref/heavy/more", test))
        assertNull(ClarityFrames.referenceView(null, test))
        assertEquals("heavy", ClarityFrames.referenceView(heavy, profile))
        assertTrue(ClarityFrames.mainThreadAsked(profile))
        assertFalse(ClarityFrames.mainThreadAsked(test))
        assertFalse(ClarityFrames.mainThreadAsked("$test?clarity_main_thread=10"))
    }

    @Test
    fun outsideClarityNothingIsRegistered() {
        val f = frames()
        f.onLocation("http://192.0.2.10:8123/lovelace/0", null)
        f.onLocation(heavy, null)                                        // no test hold: not Clarity's
        frames(enabled = false).onLocation(heavy, profile)               // below Android 8
        advance(1000)
        assertEquals(0, taps)
        assertNull(mainPrinter())
        assertTrue(lines.isEmpty())
    }

    @Test
    fun aGradedViewOpenIsSplitWithoutTheMainThreadsLog() {
        val f = frames()
        locationInAMessage(f, heavy, test)
        assertEquals(1, taps)
        assertNull("graded runs leave Looper's log alone", mainPrinter())
        frame(atMs = 0, layoutMs = 10, totalMs = 16)                    // within budget: summed, no line of its own
        frame(atMs = 100, layoutMs = 120, totalMs = 180, dropped = 2)    // slow: its own line
        advance(300)
        assertTrue("still busy: no summary yet", summaries().isEmpty())
        advance(600)                                                     // 500 ms free since the slow frame ended
        assertEquals(1, untaps)
        val slow = lines.map(::json).filter { it.getString("t") == "frame" }
        assertEquals(1, slow.size)
        assertEquals("heavy", slow[0].getString("view"))
        assertEquals(180.0, slow[0].getDouble("total"), 0.0)
        assertEquals(120.0, slow[0].getDouble("layout_measure"), 0.0)
        assertEquals(1100.0, slow[0].getDouble("at_ms"), 0.0)           // CLOCK_MONOTONIC ms, as logcat's stamps
        val w = summaries().single()
        assertEquals("settled", w.getString("ended"))
        assertEquals(2, w.getInt("frames"))
        assertEquals(1, w.getInt("slow"))
        assertEquals(2, w.getInt("dropped"))
        assertEquals(130.0, w.getJSONObject("sum").getDouble("layout_measure"), 0.0)
        assertEquals(196.0, w.getJSONObject("sum").getDouble("total"), 0.0)
        assertFalse("absent, not zeros", w.has("main"))
        // The same view again (a dialog's query) isn't another open; the next view is.
        f.onLocation("$heavy?more-info-entity-id=light.x", test)
        assertEquals(1, taps)
        f.onLocation("http://127.0.0.1:8089/clarity-ref/light", test)
        assertEquals(2, taps)
        f.onLocation("http://192.0.2.10:8123/lovelace/0", null)         // the test dashboard ends: closed
        assertEquals(2, untaps)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("left", summaries().last().getString("ended"))
    }

    @Test
    fun theMessageThatOpensTheWindowCountsWhenProfileAsks() {
        // Vitro reports the location, then builds the view's first screen in the same message (345 ms on the Shelly).
        // Looper never logs that message's end: the window ends it with the next message, which it puts first.
        val f = frames()
        locationInAMessage(f, heavy, profile, workMs = 345)
        assertNotNull("the main thread's log is on for profile.sh", mainPrinter())
        advance(300)                                                     // 300 ms after the build: not 500 yet
        assertTrue(summaries().isEmpty())
        advance(600)
        val w = summaries().single()
        assertEquals("settled", w.getString("ended"))
        val m = w.getJSONObject("main")
        assertEquals(345.0, m.getDouble("between_ms"), 0.0)
        assertEquals(345.0, m.getDouble("longest_between_ms"), 0.0)
        assertEquals(1, m.getInt("long_between"))
        assertNull("given back once settled", mainPrinter())
    }

    @Test
    fun theLogIsGivenBackWhenTheTestDashboardEndsAndWhenTheActivityGoes() {
        val f = frames()
        locationInAMessage(f, heavy, profile)
        assertNotNull(mainPrinter())
        f.onLocation("http://192.0.2.10:8123/lovelace/0", null)
        assertNull("after a `left` close", mainPrinter())
        locationInAMessage(f, heavy, profile)
        assertNotNull(mainPrinter())
        f.release()
        assertNull("after release()", mainPrinter())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("left", "gone"), summaries().map { it.getString("ended") })
    }

    @Test
    fun aListenerThatCantStartLeavesNothingBehind() {
        val f = frames(tap = { _, _, _ -> throw IllegalStateException("no decor view") })
        locationInAMessage(f, heavy, profile)
        assertNull(mainPrinter())
        assertEquals("error", summaries().single().getString("ended"))
        advance(1000)
        assertEquals("nothing goes on after it", 1, summaries().size)
    }

    @Test
    fun theMainThreadsTimeBetweenFramesIsCounted() {
        var t = 0L
        val m = MainThreadTime { t }
        fun message(target: String, ms: Long) {
            m.println(">>>>> Dispatching to Handler (android.os.Handler) {1} $target: 0")
            t += ms(ms)
            m.println("<<<<< Finished to Handler (android.os.Handler) {1} $target")
        }
        message("android.view.Choreographer\$FrameDisplayEventReceiver@1", 30)
        message("dev.glassworks.engine.vitro.ui.VitroView\$1@2", 80)    // a chunk of cards, between frames
        message("java.util.concurrent.FutureTask@3", 20)
        val totals = m.totals()
        assertEquals(ms(130), totals.busyNs)
        assertEquals(ms(30), totals.inFramesNs)
        assertEquals(ms(80), totals.longestBetweenNs)
        assertEquals(1, totals.longBetween)
        assertEquals(ms(110), m.lastSlowEndNs)
        val w = JSONObject(FrameSplit("heavy", 0).summary(ms(1000), totals, "settled").removePrefix("GWPERF "))
        assertEquals(100.0, w.getJSONObject("main").getDouble("between_ms"), 0.0)
    }

    @Test
    fun aLongOpeningMessageKeepsTheWindowOpenWhileItRuns() {
        var t = 0L
        val m = MainThreadTime { t }
        assertEquals("not long yet", 0L, m.busyUntil(ms(40)))
        assertEquals("running past 50 ms: busy now", ms(600), m.busyUntil(ms(600)))
        assertNull(FrameSplit("heavy", 0).ended(ms(600), m.busyUntil(ms(600))))
        m.openingEnded(ms(700))
        m.openingEnded(ms(800))                                          // once only
        assertEquals(ms(700), m.busyUntil(ms(900)))
        assertEquals(ms(700), m.totals().busyNs)
        assertEquals("settled 500 ms after it ended", "settled", FrameSplit("heavy", 0).ended(ms(1200), m.busyUntil(ms(1200))))
        // A logged message ends an opening one that wasn't yet.
        t = 0
        val n = MainThreadTime { t }
        t = ms(90)
        n.println(">>>>> Dispatching to Handler (android.os.Handler) {1} java.util.concurrent.FutureTask@4: 0")
        assertEquals(ms(90), n.totals().busyNs)
    }

    @Test
    fun aViewThatNeverSettlesIsCapped() {
        val split = FrameSplit("heavy", 0)
        assertNull(split.ended(ms(400), 0))
        assertEquals("settled", split.ended(ms(500), 0))
        assertNull("busy main thread until 900 ms", split.ended(ms(1000), ms(900)))
        assertEquals("cap", split.ended(ms(ClarityFrames.CAP_MS), ms(ClarityFrames.CAP_MS)))
        // At most MAX_FRAME_LINES slow frames a window get a line; all of them count.
        val ns = LongArray(FrameSplit.PHASES.size).also { it[FrameSplit.TOTAL] = ms(60) }
        val logged = (1..ClarityFrames.MAX_FRAME_LINES + 5).count { split.frame(ms(it.toLong()), ns) != null }
        assertEquals(ClarityFrames.MAX_FRAME_LINES, logged)
        assertNull("a frame queued before the window", FrameSplit("light", ms(10)).frame(ms(5), ns))
    }
}
