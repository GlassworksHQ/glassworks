/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.TimerBoard
import dev.glassworks.TimerBoard.Entry
import dev.glassworks.TimerOverlay
import dev.glassworks.edge.EdgeLights
import dev.glassworks.ui.LightInPlace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Timers publish their dock bounds and Timer Done state to [EdgeLights] so the audio halo keeps clear of the pills
 * and closes its sheet when a timer finishes, without claiming any edge light of their own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TimerEdgeLightsTest {
    @get:Rule val light = LightInPlace()

    @Before fun setUp() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 0f)
    }

    @After fun tearDown() {
        TimerBoard.reset()
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
    }

    private fun idle(ms: Long = 600) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun scene(): Pair<TimerOverlay, EdgeLights> {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        a.getSharedPreferences("timers", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        val root = FrameLayout(a)
        val lights = EdgeLights(a)
        val t = TimerOverlay(a)
        t.edgeLights = lights
        root.addView(lights, FrameLayout.LayoutParams(-1, -1))
        root.addView(t, t.layoutParams())
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        root.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1440, 720)
        idle()
        return t to lights
    }

    @Test fun timersPublishDockBoundsAndDoneWithoutClaimingEdgeLights() {
        val (t, lights) = scene()
        assertEquals("timers add no edge light view", 0, lights.childCount)
        assertNull(lights.claimOf("timers"))

        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        assertNull("running timer claims no edge light", lights.claimOf("timers"))
        assertNotNull("dock bounds reach the audio halo", lights.dockBounds)
        assertTrue("default dock sits at the top", lights.dockBounds!!.top < 360f)

        // Last 10 seconds: still no edge light claim.
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 7, true)))
        t.refresh(); idle()
        assertNull("last 10 seconds claims no edge light", lights.claimOf("timers"))

        // Finished: Timer Done notifies EdgeLights so the audio halo closes its sheet, and dock bounds clear.
        TimerBoard.finished("Pasta")
        TimerBoard.update(emptyList())
        t.refresh(); idle()
        assertNull("Timer Done uses the shared stage, not an edge light claim", lights.claimOf("timers"))
        assertTrue(lights.timerDone)
        assertNull("no dock while Done shows", lights.dockBounds)

        TimerBoard.dismissFinished()
        t.refresh(); idle()
        assertFalse(lights.timerDone)
    }
}
