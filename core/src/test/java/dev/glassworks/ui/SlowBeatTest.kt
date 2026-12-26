/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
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

/** A movement now and then ([SlowBeat]): short, counted, and nothing at all in between. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SlowBeatTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private var redraws = 0
    private var window = View.VISIBLE
    private val view = object : View(activity) {
        override fun invalidate() { redraws++ }
        override fun getWindowVisibility() = window // Robolectric calls every window hidden
    }.also { activity.setContentView(it) }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun redrawsIn(ms: Long): Int { redraws = 0; pass(ms); return redraws }
    private fun animations(scale: Float) = Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)

    init { pass(100) }

    @Test fun itMovesForAMomentAndThenRests() {
        val beat = SlowBeat(view, lastsMs = 1_200, stepMs = 60, everyMs = 20_000).apply { on = true }
        assertEquals("at rest first", 0, redrawsIn(19_900))
        assertEquals("one movement", 20, redrawsIn(1_400))
        assertNull(beat.at)
        assertEquals("nothing in between", 0, redrawsIn(19_500))
        assertEquals(20, redrawsIn(2_000))
    }

    @Test fun withoutARhythmItMovesOnlyWhenAsked() {
        val beat = SlowBeat(view, lastsMs = 2_000, stepMs = 50).apply { on = true }
        assertEquals(0, redrawsIn(600_000))
        assertTrue(beat.play())
        pass(1_000)
        assertEquals(0.5f, beat.at!!, 0.05f)
        pass(1_100)
        assertNull(beat.at)
        assertEquals(0, redrawsIn(600_000))
    }

    @Test fun offItStopsAtOnceAndLeavesNothingWaiting() {
        val beat = SlowBeat(view, lastsMs = 1_200, stepMs = 60, everyMs = 20_000).apply { on = true }
        pass(20_500)
        assertNotNull(beat.at)
        beat.on = false
        assertNull(beat.at)
        assertEquals(0, redrawsIn(600_000))
        assertFalse("nor when asked", beat.play())
    }

    @Test fun aViewTakenOutOfItsWindowMovesNoMore() {
        val beat = SlowBeat(view, lastsMs = 1_200, stepMs = 60, everyMs = 20_000).apply { on = true }
        (view.parent as ViewGroup).removeView(view)
        beat.stop() // as the views do when they are detached
        assertFalse(beat.play())
        assertEquals(0, redrawsIn(600_000))
    }

    @Test fun nothingMovesInAHiddenWindow() {
        val beat = SlowBeat(view, lastsMs = 1_200, stepMs = 60, everyMs = 20_000).apply { on = true }
        window = View.GONE
        beat.sync() // as the views do when their window goes
        assertEquals(0, redrawsIn(600_000))
        assertFalse(beat.play())
        window = View.VISIBLE
        beat.sync()
        assertEquals(20, redrawsIn(21_500))
    }

    @Test fun withAnimationsOffNothingMoves() {
        animations(0f)
        val beat = SlowBeat(view, lastsMs = 1_200, stepMs = 60, everyMs = 20_000).apply { on = true }
        assertEquals(0, redrawsIn(600_000))
        assertFalse(beat.play())
        animations(1f)
        beat.sync()
        assertEquals(20, redrawsIn(21_500))
        animations(0f)
        assertEquals("turned off meanwhile", 0, redrawsIn(600_000))
    }
}
