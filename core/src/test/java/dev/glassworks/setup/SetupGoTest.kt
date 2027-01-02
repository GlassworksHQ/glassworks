/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.FrameLayout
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** "Continue" turns into "Getting it ready" on the same button, over a fifth of a second. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupGoTest {
    private val a: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val go = SetupGo(a).apply { says("Continue", waits = false) }.also { a.setContentView(FrameLayout(a).apply { addView(it, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)) }) }

    /** A frame every 16 ms of the test's clock; else Robolectric plays a whole animation as soon as the looper runs. */
    @Before fun frames() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun reset() {
        Settings.Global.putFloat(a.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        ShadowChoreographer.setPaused(false)
    }

    /** [ms] go by, a frame at a time. */
    private fun later(ms: Long) = repeat((ms / 16).toInt() + 1) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    /** How bright it is near its left end, where no letter is. */
    private fun fill(): Int {
        val b = Bitmap.createBitmap(go.width, go.height, Bitmap.Config.ARGB_8888)
        go.draw(Canvas(b).apply { drawColor(Color.BLACK) })
        return Color.green(b.getPixel(16, go.height / 2))
    }

    /** A step that still needs something: dim as while it waits, but nothing turns, and it's white again right after. */
    @Test fun notYetItIsDimAndHoldsStill() {
        later(32)
        val white = fill()
        go.isEnabled = false
        later(32)
        assertTrue("dim: ${fill()} of $white", fill() < white / 3)
        assertFalse(go.turning)
        go.isEnabled = true
        later(32)
        assertEquals(white, fill())
    }

    @Test fun itsColorChangesOnTheWay() {
        later(50)
        val white = fill()
        assertTrue("$white", white > 225)
        go.says("Getting it ready", waits = true)
        later(1)
        val seen = ArrayList<Int>()
        repeat(12) { seen += fill(); later(1) }
        assertTrue("half way it's neither: $seen", seen.any { it in 60..190 })
        assertTrue("it only ever gets darker: $seen", seen.zipWithNext().all { (x, y) -> y <= x + 1 })
        later(300)
        assertTrue("then it's the quiet one", fill() < 45)
        assertTrue("and its ring turns", go.turning)
        assertEquals("Getting it ready", go.text.toString())
        go.says("Continue", waits = false)
        later(400)
        assertEquals(white, fill())
        assertFalse(go.turning)
    }

    /** The same words again are no news: nothing starts over. */
    @Test fun aRedrawChangesNothing() {
        go.says("Getting it ready", waits = true)
        later(400)
        val now = fill()
        go.says("Getting it ready", waits = true)
        assertEquals(now, fill())
    }
}
