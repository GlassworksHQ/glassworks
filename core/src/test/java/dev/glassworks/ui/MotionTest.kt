/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.provisioning.ImprovOverlay
import dev.glassworks.setup.SetupSpinner
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * With animations off, the core's looping views hold still. Android 6 and 7 run an INFINITE ValueAnimator a whole
 * cycle per frame at animator scale 0, forever, so the main thread never went idle and the conformance test couldn't
 * launch MainActivity on CI's API 23 emulator (core-emulators.yml). Each looping view is checked here: the rising light,
 * the "Waiting for Home Assistant" ring and the busy Improv tile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MotionTest {
    private val app = RuntimeEnvironment.getApplication()

    private fun scale(s: Float) = Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, s)

    @After fun reset() { scale(1f) }

    /** [make] builds the view on a shown activity, as its content, with the main looper run after. */
    private fun <V : View> shown(make: (Activity) -> V): V {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return make(activity).also { activity.setContentView(it); shadowOf(Looper.getMainLooper()).idle() }
    }

    private fun risingStack(): StackView = shown { StackView(it) }.also { it.rising = true }

    /**
     * The ring, added to a box that is already on screen: it attaches at once and looks at the scale then. Robolectric
     * plays an INFINITE animator only twice, so running the looper after would play it to its end.
     */
    private fun liveRing(): SetupSpinner {
        val box = shown { FrameLayout(it) }
        return SetupSpinner(box.context).also { box.addView(it) }
    }

    @get:org.junit.Rule val frames = dev.glassworks.testing.FreshFrames()

    @Test fun animatorsFollowTheSystemsScale() {
        scale(0f)
        assertFalse(Motion.animatorsOn(app))
        scale(0.5f)
        assertTrue(Motion.animatorsOn(app))
    }

    @Test fun theRisingLightHoldsStillWithAnimationsOff() {
        scale(0f)
        val stack = risingStack()
        assertTrue(stack.rising)
        assertFalse("no loop at animator scale 0", stack.looping)
    }

    @Test fun theRisingLightLoopsWithAnimationsOn() {
        scale(1f)
        val stack = risingStack()
        assertTrue(stack.looping)
        stack.rising = false
        assertFalse(stack.looping)
    }

    @Test fun theWaitingRingHoldsStillWithAnimationsOff() {
        scale(0f)
        assertFalse("no loop at animator scale 0", liveRing().looping)
    }

    @Test fun theWaitingRingTurnsWithAnimationsOn() {
        scale(1f)
        val ring = liveRing()
        assertTrue(ring.looping)
        (ring.parent as FrameLayout).removeView(ring)
        assertFalse("stops when it leaves the screen", ring.looping)
    }

    @Test fun theWaitingRingHoldsStillWhileTheDashboardLoads() {
        scale(1f)
        val ring = liveRing()
        ring.still = true
        assertFalse(ring.looping)
        ring.still = false
        assertTrue(ring.looping)
        ring.done = true
        assertFalse("a green dot turns no more", ring.looping)
    }

    @Test fun theBusyImprovScreenStopsSchedulingFramesWithOrWithoutMotion() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val overlay = ImprovOverlay(activity).apply { fallbackActivity = { activity } }
        fun pass() = repeat(32) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)) }
        for (duration in listOf(0f, 1f)) {
            scale(duration)
            overlay.show(ImprovOverlay.Model("Wi-Fi", "Connecting", "Please wait", busy = true))
            pass()
            var draws = 0
            val observer = activity.window.decorView.viewTreeObserver
            val listener = android.view.ViewTreeObserver.OnPreDrawListener { draws++; true }
            observer.addOnPreDrawListener(listener)
            try {
                pass()
                org.junit.Assert.assertEquals("busy at scale $duration", 0, draws)
                fun mark(v: View): PlateStack? = when (v) {
                    is PlateStack -> v
                    is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { mark(v.getChildAt(it)) }
                    else -> null
                }
                val stack = checkNotNull(mark(activity.window.decorView))
                assertTrue(stack.climbing == 0f)
                overlay.flash()
                pass()
                assertTrue("Identify still gives a visible signal", stack.plates.all { it.look.flash > 0f })
                pass()
                assertTrue(stack.plates.all { it.look.flash == 0f })
                draws = 0
                pass()
                org.junit.Assert.assertEquals("one emphasis only", 0, draws)
            } finally {
                observer.removeOnPreDrawListener(listener)
                overlay.hide()
                pass()
            }
        }
    }

    /** Android 8's battery saver ends every animation, and the setting still says that they're on. */
    @Test fun aBatterySaverTurnsThemOffToo() {
        val scale = android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
        assertTrue(Motion.animatorsOn(app))
        scale.invoke(null, 0f)
        try { assertFalse(Motion.animatorsOn(app)) } finally { scale.invoke(null, 1f) }
    }
}
