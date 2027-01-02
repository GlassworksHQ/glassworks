/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Application
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "mdpi")
class SecondTapTest {
    private var covered = false
    private var next: Any? = null
    private val second = SecondTap(RuntimeEnvironment.getApplication()) { if (covered) "timer" else next }

    /** A tap at [at] ms. [closes]: it closes the screen that is up. */
    private fun tap(at: Long, x: Float = 100f, closes: Boolean = false, end: Int = MotionEvent.ACTION_UP): Boolean {
        val down = MotionEvent.obtain(at, at, MotionEvent.ACTION_DOWN, x, 100f, 0)
        val up = MotionEvent.obtain(at, at + 20, end, x, 100f, 0)
        val taken = second.takes(down)
        if (closes) covered = false
        assertEquals("a gesture stays whole", taken, second.takes(up))
        down.recycle()
        up.recycle()
        return taken
    }

    @Test fun takesTheSecondTapOnAScreenThatWentAndNoOther() {
        covered = true
        assertEquals(listOf(false, true, false), listOf(tap(1_000, closes = true), tap(1_100), tap(1_200)))
        covered = true
        assertEquals("too late for a double tap", listOf(false, false), listOf(tap(2_000, closes = true), tap(2_400)))
        covered = true
        assertEquals("somewhere else", listOf(false, false), listOf(tap(3_000, closes = true), tap(3_100, x = 400f)))
        covered = true
        assertEquals("the screen stayed", listOf(false, false), listOf(tap(4_000), tap(4_100)))
        covered = true
        assertEquals("no tap", listOf(false, false), listOf(tap(5_000, closes = true, end = MotionEvent.ACTION_CANCEL), tap(5_100)))
        covered = true
        next = "a timer that waited for the call"
        assertEquals("another screen came up in its place", listOf(false, true, false), listOf(tap(5_500, closes = true), tap(5_600), tap(5_700)))
        next = null
        assertEquals("nothing was over the dashboard", listOf(false, false), listOf(tap(7_000), tap(7_100)))
    }
}
