/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.view.KeyEvent
import android.view.View
import dev.glassworks.ui.Uplight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The lamp behind the PIN's keys (Uplight, #4449). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class PinLampTest {
    private val bakeOn = Uplight.bakeOn
    @Before fun lightInPlace() { Uplight.bakeOn = { it.run() } }
    @After fun lightAsItWas() { Uplight.bakeOn = bakeOn }

    /** Each digit lifts it by the same, and the longest PIN leaves it well short of the top: no more than the dots say. */
    @Test fun theLampSaysNoMoreThanTheDots() {
        val steps = (0 until PinLock.LENGTH.last).map { pinLevel(it + 1) - pinLevel(it) }
        assertTrue("$steps", steps[0] > 0f)
        steps.forEach { assertEquals("$steps", steps[0], it, 0.0001f) }
        assertTrue(pinLevel(PinLock.LENGTH.last) < 0.7f)
    }

    /** Typing sets the lamp itself: out, a step higher with each digit, a step lower for one deleted, and out again when the pad closes. */
    @Test fun everyDigitTypedMovesTheLamp() {
        val app = RuntimeEnvironment.getApplication()
        val pad = PinPad(app)
        val lock = PinLock(app.getSharedPreferences("pin-lamp", 0)).apply { set("2580") }
        pad.ask(lock, null, home = true, opened = {}, canceled = {})
        pad.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        pad.layout(0, 0, 960, 480)
        fun settle() = ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        settle()
        assertFalse("out with nothing typed", pad.light.on.single())
        for (n in 1..3) {
            pad.key(KeyEvent.KEYCODE_1)
            settle()
            assertTrue(pad.light.on.single())
            assertEquals("after $n", pinLevel(n), pad.light.levelNow, 0.001f)
        }
        pad.key(KeyEvent.KEYCODE_DEL)
        settle()
        assertEquals(pinLevel(2), pad.light.levelNow, 0.001f)
        pad.close()
        assertFalse(pad.light.on.single())
    }
}
