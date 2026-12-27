/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.animation.ValueAnimator
import android.app.Application
import android.os.Looper
import android.view.animation.AnimationUtils
import dev.glassworks.testing.FreshFrames
import java.time.Duration
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** What [FreshFrames] is for, one test after the other: the first leaves its late time behind, as any long test does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class FreshFramesTest {
    /** The times that an animation of 300 ms gets. */
    private fun times(): Set<Long> {
        val seen = mutableSetOf<Long>()
        ValueAnimator.ofFloat(0f, 1f).apply { duration = 300; addUpdateListener { seen += it.currentPlayTime }; start() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        return seen
    }

    @Test fun aTestThatRunsForLong() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        AnimationUtils.currentAnimationTimeMillis()
    }

    @Test fun bTheNextOneGetsNoTimeUntilThatIsForgotten() {
        val before = times()
        FreshFrames().before()
        val after = times()
        assertTrue("stands still: $before", before.size < 4)
        assertTrue("moves: $after", after.size > 15)
    }
}
