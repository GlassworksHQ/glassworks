/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.TimerOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.notifications.NotificationsHub
import dev.glassworks.timers.TimerDoneView
import dev.glassworks.ui.Bakery
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Full-screen overlays bake their light on demand. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class PrebakeTest {
    private val root = Mockup.show(FrameLayout(Mockup.activity()))

    @After fun tearDown() = Bakery.forget()

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun <T : View> shown(view: T): T = view.also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }

    @Test fun overlaysHoldZeroLampBytesWhileIdle() {
        val voice = shown(VoiceOverlay(root.context))
        val timers = shown(TimerOverlay(root.context))
        val done = (0 until timers.childCount).map(timers::getChildAt).filterIsInstance<TimerDoneView>().single()
        val notes = shown(NotificationOverlay(root.context, NotificationsHub(), null))
        idle(5_000)
        assertEquals("Assist holds zero lamp bytes at startup", 0, voice.lampBytes)
        assertEquals("TimerDone holds zero lamp bytes at startup", 0, done.lampBytes)
        assertEquals("Critical alerts hold zero lamp bytes at startup", 0, notes.criticalLampBytes)
    }
}
