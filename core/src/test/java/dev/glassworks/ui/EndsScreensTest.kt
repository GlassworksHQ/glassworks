/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.View
import dev.glassworks.testing.EndsScreens
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

/** What [EndsScreens] is for: what a test put on a screen hears that it's gone, and nothing keeps it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class)
class EndsScreensTest {
    private class Told(context: Context) : View(context) {
        var on = 0
        override fun onAttachedToWindow() { super.onAttachedToWindow(); on++ }
        override fun onDetachedFromWindow() { on--; super.onDetachedFromWindow() }
    }

    private fun screen() = Robolectric.buildActivity(Activity::class.java).setup().get().let { a -> Told(a).also(a::setContentView) }

    @Test fun everyScreenGoesOnce() {
        val screens = EndsScreens()
        val views = List(3) { screen() }
        Robolectric.buildActivity(Activity::class.java).setup().apply { pause().stop().destroy() }
        Robolectric.buildActivity(Activity::class.java).create() // never on the screen
        assertEquals(listOf(1, 1, 1), views.map { it.on })
        repeat(2) {
            screens.end()
            assertEquals(listOf(0, 0, 0), views.map { it.on })
        }
        val next = screen()
        assertEquals(1, next.on)
        screens.after()
        assertEquals("one after that too", 0, next.on)
    }

    @Test fun nothingKeepsIt() {
        val screens = EndsScreens()
        val first = WeakReference(screen())
        screen() // the last one may still be known to Android
        screens.end()
        shadowOf(Looper.getMainLooper()).idle()
        for (i in 0 until 100) {
            if (first.get() == null) return
            System.gc()
            Thread.sleep(20)
        }
        fail("still there: ${first.get()?.context}")
    }
}
