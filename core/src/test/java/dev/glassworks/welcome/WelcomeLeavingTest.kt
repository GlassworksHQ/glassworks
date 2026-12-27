/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

/** Playback give-up racing with "Get started" ([WelcomeScene.leave]): never hangs, completes once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class WelcomeLeavingTest {

    @Before fun pauseFrames() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun resumeFrames() {
        ShadowChoreographer.setPaused(false)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
    }

    private fun after(ms: Long) = repeat((ms / 16).toInt().coerceAtLeast(1)) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    private fun mount(): Pair<WelcomeScene, WelcomeGlass> {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val scene = WelcomeScene(activity)
        val glass = WelcomeGlass(activity)
        scene.enterGlassForTest(glass)
        activity.setContentView(scene, ViewGroup.LayoutParams(960, 480))
        after(16)
        assertTrue("scene laid out and attached", scene.width > 0 && scene.isShown)
        return scene to glass
    }

    @Test fun leaveStopsPlaybackWatchingAndCompletesOnce() {
        val (scene, glass) = mount()
        var nexts = 0
        var lastArriving = -1f
        var completions = 0
        scene.leave(null, next = { nexts++ }, arriving = { lastArriving = it }, done = { completions++ })

        // Once leaving has begun, slow playback frames do not trigger give-up or post onTooSlow.
        repeat(20) { assertTrue(glass.watchForTest(WelcomeLevel.BARE, 80f)) }
        after(16)
        assertEquals(0, completions)

        // The stuck watchdog still completes leaving cleanly and exactly once.
        after(3_000)
        assertEquals(1, completions)
        assertEquals(1, nexts)
        assertEquals(1f, lastArriving, 0f)
        assertEquals(View.GONE, scene.visibility)
    }

    @Test fun giveUpPostedBeforeLeaveFinishesInLeavingExactlyOnce() {
        val (scene, glass) = mount()
        // Preview/untilGone has no stuck watchdog at all: the posted give-up must still finish leaving immediately.
        scene.untilGone = 10f
        var nexts = 0
        var lastArriving = -1f
        var completions = 0

        // Trigger GiveUp on the glass thread while still in Stage.GLASS; onTooSlow is queued on the paused main looper.
        repeat(8) { assertTrue(glass.watchForTest(WelcomeLevel.BARE, 80f)) }
        assertFalse(glass.watchForTest(WelcomeLevel.BARE, 80f))

        // Before the posted onTooSlow runs, the user taps "Get started" and enters Stage.LEAVING.
        scene.leave(null, next = { nexts++ }, arriving = { lastArriving = it }, done = { completions++ })
        assertEquals(0, completions)

        // Now the queued onTooSlow runs while stage == Stage.LEAVING: finish() runs at once and exactly once.
        after(16)
        assertEquals(1, completions)
        assertEquals(1, nexts)
        assertEquals(1f, lastArriving, 0f)
        assertEquals(View.GONE, scene.visibility)

        after(5_000)
        assertEquals(1, completions)
    }

    @Test fun giveUpArrivingBeforeLeaveCompletesOnceThroughCrossfade() {
        val (scene, glass) = mount()
        var nexts = 0
        var lastArriving = -1f
        var completions = 0

        // GiveUp fires and runs in Stage.GLASS, starting the crossfade to the plain finished picture.
        repeat(8) { assertTrue(glass.watchForTest(WelcomeLevel.BARE, 80f)) }
        assertFalse(glass.watchForTest(WelcomeLevel.BARE, 80f))
        after(16)
        assertFalse(scene.drawsAll)

        // User taps "Get started" immediately during the crossfade.
        scene.leave(null, next = { nexts++ }, arriving = { lastArriving = it }, done = { completions++ })
        after(1_500)
        assertEquals(1, completions)
        assertEquals(1, nexts)
        assertEquals(1f, lastArriving, 0f)
        assertEquals(View.GONE, scene.visibility)
    }

    @Test fun staleGlassGiveUpIsIgnoredDuringLeaving() {
        val (scene, oldGlass) = mount()
        val staleCallback = requireNotNull(oldGlass.onTooSlow)
        val newGlass = WelcomeGlass(scene.context)
        scene.enterGlassForTest(newGlass)

        var completions = 0
        scene.leave(null, done = { completions++ })

        // A callback from the replaced glass must be ignored by the identity check.
        staleCallback.invoke()
        assertEquals(0, completions)

        // Current glass's give-up still finishes leaving once.
        requireNotNull(newGlass.onTooSlow).invoke()
        assertEquals(1, completions)
        staleCallback.invoke()
        assertEquals(1, completions)
    }
}
