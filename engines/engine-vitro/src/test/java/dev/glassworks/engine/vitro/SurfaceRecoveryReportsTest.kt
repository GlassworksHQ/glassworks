/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.SurfaceRecovery
import dev.glassworks.engine.vitro.ui.SurfaceRecovery.Reports
import dev.glassworks.engine.vitro.ui.SurfaceRecovery.Watch
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.platform.PlatformApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

/**
 * What a frame's report is worth on Android 10, where one that never reached the screen reports as committed too (#5481).
 * SurfaceRecoveryDeviceTest shows on an emulator that the picture comes back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SurfaceRecoveryReportsTest {
    private val reports = Reports()
    private var now = 0L

    private fun frame(ms: Long, round: Int? = null): Reports.Says {
        val f = reports.next(now, round)
        now += ms
        return reports.through(f, now)
    }

    @Test fun framesOnTimeAskForNothing() = repeat(200) { assertFalse(frame(16).wantsAnother) }

    @Test fun aLateFrameAsksForOneMoreAndThatOneForNone() {
        frame(16)
        assertTrue(frame(505).wantsAnother)
        assertFalse(frame(16).wantsAnother)
    }

    /** Each extra frame of such a page is late too. */
    @Test fun aPageWhoseEveryFrameIsSlowDoesNotRedrawItselfForever() {
        var asked = 0
        repeat(500) { if (frame(700).wantsAnother) asked++ }
        assertEquals(Reports.MAX_EXTRA, asked)
        frame(16)
        assertTrue("a stall after a frame on time counts again", frame(505).wantsAnother)
    }

    @Test fun aRoundIsConfirmedByItsSecondFrame() {
        val first = frame(9, round = 1)
        assertFalse("the scratch buffer's report", first.confirmsRound)
        assertTrue(first.wantsAnother)
        val second = frame(9, round = 1)
        assertTrue(second.confirmsRound)
        assertFalse(second.wantsAnother)
        assertFalse("another round starts over", frame(9, round = 2).confirmsRound)
    }

    /** #5481's review: a slow page's late frames used the budget up before the recovery began. */
    @Test fun aRoundHasItsOwnBudget() {
        repeat(10) { frame(700) }
        assertTrue(frame(700, round = 1).wantsAnother)
        assertTrue("its second frame was late too", frame(700, round = 1).wantsAnother)
    }

    /** The frame that lost the surface reports with the next round's first one, after it. */
    @Test fun aLostFramesLateReportConfirmsNothing() {
        frame(9, round = 1)
        val lost = reports.next(now, 1)
        val next = reports.next(now, 2)
        assertFalse(reports.through(next, now + 9).confirmsRound)
        val late = reports.through(lost, now + 900)
        assertFalse(late.confirmsRound || late.wantsAnother)
    }

    @Test fun onlyAndroid10() {
        for (sdk in 23..36) assertEquals("API $sdk", sdk == 29, PlatformApi(sdk).scratchFramesReportAsCommitted)
    }

    // ---- wired to a window

    private var canDraw = true
    private var extra = 0
    private var relayouts = 0
    private var surfaces = 0
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val view = object : View(activity) {
        var own = false
        override fun requestLayout() { if (!own) super.requestLayout() }
    }

    private fun recovery(scratch: Boolean = true) = SurfaceRecovery(
        view, relayout = { relayouts++; true }, clock = { now }, commits = true, newSurface = { surfaces++; true },
        canDraw = { canDraw }, scratchFrames = scratch, anotherFrame = { extra++ },
    ).also {
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        shadowOf(Looper.getMainLooper()).idle()
        view.own = true
        it.attach()
    }

    private fun callbacks(): List<Runnable> =
        ReflectionHelpers.callInstanceMethod<ArrayList<Runnable>?>(view.viewTreeObserver, "captureFrameCommitCallbacks").orEmpty()

    /** A frame that's drawn and reports [ms] later. */
    private fun drawn(ms: Long): Int {
        view.viewTreeObserver.dispatchOnPreDraw()
        ReflectionHelpers.callInstanceMethod<Any?>(ViewTreeObserver::class.java, view.viewTreeObserver, "dispatchOnDraw")
        val reported = callbacks()
        pass(ms)
        reported.forEach { it.run() }
        return reported.size
    }

    private fun lost() {
        view.viewTreeObserver.dispatchOnPreDraw()
        pass(1)
    }

    private fun pass(ms: Long) {
        now += ms
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    }

    private fun loseTheSurface() = repeat(Watch.MISSES) { lost() }

    @Test fun aLateFrameOnAStillPageGetsOneMore() {
        recovery()
        drawn(16)
        assertEquals(0, extra)
        drawn(505)
        assertEquals(1, extra)
        drawn(16)
        assertEquals(1, extra)
    }

    /** How many of the frames of [ms] of a page that never rests were asked for a report. */
    private fun asked(ms: Long): Int = (1..ms / 16).sumOf { drawn(16) }

    @Test fun aHealthyWindowsFramesAreAskedOnlyAfterItCameUp() {
        val r = recovery()
        assertEquals("the page came up", 625, asked(10_000))
        assertEquals("a minute of scrolling and states", 0, asked(60_000))
        r.cameUp()
        assertEquals("the screen came on", 625, asked(10_000))
        assertEquals(0, asked(60_000))
        assertEquals(0, extra)
        r.detach()
        r.cameUp()
        assertEquals("the view is gone", 0, asked(1_000))
    }

    @Test fun aRecoveryLaterOnAsksUntilItIsThrough() {
        recovery()
        asked(12_000)
        loseTheSurface()
        assertEquals(1, relayouts)
        assertEquals("its two frames", 2, asked(10_000))
        assertEquals(0, surfaces)
    }

    @Test fun aWakeStartsTheBudgetOver() {
        val r = recovery()
        repeat(10) { drawn(505) }
        assertEquals(Reports.MAX_EXTRA, extra)
        r.cameUp()
        drawn(505)
        assertEquals(Reports.MAX_EXTRA + 1, extra)
    }

    @Test fun aDashboardAsksOnlyAfterItCameUp() {
        val vitro = VitroView(activity, EntityStore(), 0).apply { useTestSession() }
        activity.setContentView(vitro)
        shadowOf(Looper.getMainLooper()).idle()
        fun asked(): Int {
            vitro.viewTreeObserver.dispatchOnPreDraw()
            return ReflectionHelpers.callInstanceMethod<ArrayList<Runnable>?>(vitro.viewTreeObserver, "captureFrameCommitCallbacks").orEmpty().size
        }
        assertEquals("just attached", 1, asked())
        SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 11_000)
        assertEquals("settled", 0, asked())
        vitro.onScreenStateChanged(View.SCREEN_STATE_OFF)
        assertEquals("the screen went off", 0, asked())
        vitro.onScreenStateChanged(View.SCREEN_STATE_ON)
        assertEquals("the screen came on", 1, asked())
        SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 11_000)
        assertEquals(0, asked())
        vitro.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertEquals("the window shows", 1, asked())
    }

    @Test fun aHiddenOrSleepingWindowIsLeftAlone() {
        recovery()
        canDraw = false
        drawn(505)
        assertEquals(0, extra)
    }

    @Test fun aFrameThatReportsAfterThePageIsGoneDoesNothing() {
        val r = recovery()
        view.viewTreeObserver.dispatchOnPreDraw()
        val out = callbacks()
        r.detach()
        now += 505
        out.forEach { it.run() }
        assertEquals(0, extra)
    }

    /** #5481: each new layout's first frame went into the scratch buffer, and its quick report ended the round. */
    @Test fun quickReportsOfFailedFramesDoNotKeepTheNewSurfaceAway() {
        recovery()
        drawn(16)
        repeat(Watch.MAX_RELAYOUTS) {
            loseTheSurface()
            pass(Watch.COOLDOWN_MS)
            drawn(9)
        }
        assertEquals(Watch.MAX_RELAYOUTS, relayouts)
        loseTheSurface()
        pass(Watch.COOLDOWN_MS)
        assertEquals("a new surface after ${Watch.MAX_RELAYOUTS} relayouts", 1, surfaces)
    }

    @Test fun aSecondFrameEndsTheRound() {
        recovery()
        loseTheSurface()
        assertEquals(1, relayouts)
        drawn(9)
        assertEquals(1, extra)
        drawn(9)
        pass(20 * Watch.COMMIT_TIMEOUT_MS)
        assertEquals("nothing more to do", 1, relayouts)
        assertEquals(0, surfaces)
        assertEquals(1, extra)
    }

    /** The screen goes off, or the page away, before a second frame came. */
    @Test fun aRoundWithoutASecondFrameEndsToo() {
        recovery()
        loseTheSurface()
        drawn(9)
        canDraw = false
        pass(20 * Watch.COMMIT_TIMEOUT_MS)
        assertEquals("a sleeping window isn't laid out again", 1, relayouts)
        assertEquals(0, surfaces)
        canDraw = true
        pass(20 * Watch.COMMIT_TIMEOUT_MS)
        assertEquals("nor does the round go on by itself", 1, relayouts)
        loseTheSurface()
        assertEquals("a loss after that is recovered from", 2, relayouts)
    }

    @Test fun elsewhereAHealthyWindowAsksForNoReport() {
        recovery(scratch = false)
        view.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(0, callbacks().size)
    }
}
