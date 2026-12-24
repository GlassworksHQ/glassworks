package dev.glassworks.timers

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerBoard
import dev.glassworks.TimerBoard.Entry
import dev.glassworks.TimerOverlay
import dev.glassworks.edge.EdgeClaim
import dev.glassworks.edge.EdgeLights
import dev.glassworks.edge.Rank
import dev.glassworks.edge.Side
import dev.glassworks.edge.Stretch
import dev.glassworks.ui.Bakery
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/**
 * The timers on the shared edge layer (the edge-light rules): their light moves into [EdgeLights], under the pills, and
 * claims the docked edge for a countdown and the whole perimeter for the last 10 s and Done, which is what the audio
 * halo yields to. The dock's place goes there too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TimerEdgeLightsTest {

    @Before fun setUp() {
        // An earlier test's bake (an orb, on a real thread every test shares) can finish during this one and lay out
        // that test's views, which holds this one's posts back a frame per step: wait for those bakes, drop them.
        Bakery.forget()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 0f)
    }

    @After fun tearDown() {
        TimerBoard.reset()
        ShadowChoreographer.setPaused(false)
        KioskPrefs(RuntimeEnvironment.getApplication()).assistLook = KioskPrefs.ASSIST_GLOW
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

    private fun light(lights: EdgeLights) = lights.getChildAt(0) as TimerEdgeGlow

    @Test fun theLightMovesUnderThePillsAndClaimsWhatItLights() {
        val (t, lights) = scene()
        assertEquals("the light left the timers' own layer", 5, t.childCount)
        assertSame(lights, light(lights).parent)
        assertNull(lights.claimOf("timers"))

        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        assertEquals("the default dock: the top edge", EdgeClaim(Rank.TIMER, Stretch(Side.TOP)), lights.claimOf("timers"))
        assertNotNull("the dock's place reaches the halo", lights.dockBounds)
        assertTrue("at the top", lights.dockBounds!!.top < 360f)

        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 7, true)))
        t.refresh(); idle()
        assertEquals(EdgeClaim(Rank.TIMER_HOT, Stretch.PERIMETER), lights.claimOf("timers"))

        TimerBoard.finished("Pasta")
        TimerBoard.update(emptyList())
        t.refresh(); idle()
        assertEquals(EdgeClaim(Rank.TIMER_DONE, Stretch.PERIMETER), lights.claimOf("timers"))
        assertTrue(lights.timerDone)
        assertNull("no dock while Done shows", lights.dockBounds)

        TimerBoard.dismissFinished()
        t.refresh(); idle()
        assertNull(lights.claimOf("timers"))
        assertFalse(lights.timerDone)
    }

    @Test fun sparkYieldsTheTimersLightThroughTheEdgeLayer() {
        val (t, lights) = scene()
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        lights.spark(true)
        assertTrue(light(lights).yielded)
        lights.spark(false)
        assertFalse(light(lights).yielded)
    }

    @Test fun theOrbLookClaimsNoEdge() {
        KioskPrefs(RuntimeEnvironment.getApplication()).assistLook = KioskPrefs.ASSIST_ORB
        val (t, lights) = scene()
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 480, true)))
        t.refresh(); idle()
        assertNull(lights.claimOf("timers"))

        // Done still reaches the halo, which keeps off it, though nothing lights the edge.
        TimerBoard.finished("Pasta")
        TimerBoard.update(emptyList())
        t.refresh(); idle()
        assertNull(lights.claimOf("timers"))
        assertTrue(lights.timerDone)
        TimerBoard.dismissFinished()
        t.refresh(); idle()
        assertFalse(lights.timerDone)
    }

    @Test fun withoutAnEdgeLayerTheLightStaysInTheTimersLayer() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val t = TimerOverlay(a)
        assertEquals(6, t.childCount)
        assertTrue(t.getChildAt(5) is TimerEdgeGlow)
    }
}
