/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.notifications.NotificationsHub
import dev.glassworks.notifications.NotificationsPrefs
import dev.glassworks.timers.TimerDoneView
import dev.glassworks.ui.Bakery
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Only the critical alert's orb prebakes at startup (while Notifications are on). Assist and finished timers use the
 * shared [dev.glassworks.ui.OverlayStage] lamp, which bakes on demand and holds zero bytes while idle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class PrebakeTest {
    private val app = RuntimeEnvironment.getApplication()
    private val kiosk = KioskPrefs(app)
    private val file: SharedPreferences = app.getSharedPreferences("pane", Context.MODE_PRIVATE)
    private val root = Mockup.show(FrameLayout(Mockup.activity()))

    @After fun tearDown() = Bakery.forget()

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun <T : View> shown(view: T): T = view.also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }

    private fun baked(v: View): Boolean = v.javaClass.getDeclaredField("baked").apply { isAccessible = true }.getBoolean(v)

    private fun set(key: String, on: Boolean) = file.edit().putBoolean(key, on).apply().also { idle(1) }

    @Test fun assistAndTimersHoldZeroLampBytesWhileIdle() {
        val voice = shown(VoiceOverlay(root.context))
        val timers = shown(TimerOverlay(root.context))
        val done = (0 until timers.childCount).map(timers::getChildAt).filterIsInstance<TimerDoneView>().single()
        idle(5_000)
        assertEquals("Assist holds zero lamp bytes at startup", 0, voice.lampBytes)
        assertEquals("TimerDone holds zero lamp bytes at startup", 0, done.lampBytes)
    }

    @Test fun aThemeChangeAfterTurningOffNotificationsLeavesTheOrbForAnAlert() {
        kiosk.overlayTheme = "aurora/dark"
        val notes = shown(NotificationOverlay(root.context, NotificationsHub(), null)).apply { prepareWith(file) }
        idle(5_000)
        val orb = notes.criticalOrb
        assertTrue(baked(orb))
        set(NotificationsPrefs.KEY_ENABLED, false)
        orb.theme(light = true)
        assertFalse(baked(orb))
        orb.start()
        assertTrue(baked(orb))
    }

    @Test fun theCriticalAlertsOrbOnlyWhileNotificationsAreOn() {
        fun notes(on: Boolean?): NotificationOverlay {
            root.removeAllViews()
            file.edit().clear().apply { if (on != null) putBoolean(NotificationsPrefs.KEY_ENABLED, on) }.apply()
            return shown(NotificationOverlay(root.context, NotificationsHub(), null)).apply { prepareWith(file) }.also { idle(5_000) }
        }
        assertTrue("on by default", baked(notes(null).criticalOrb))
        val off = notes(false)
        assertFalse(baked(off.criticalOrb))
        set(NotificationsPrefs.KEY_ENABLED, true)
        assertTrue("turned on", baked(off.criticalOrb))
        val alert = notes(false)
        alert.criticalOrb.start()
        assertTrue("an alert bakes at once, as before", baked(alert.criticalOrb))
        assertEquals(1, root.childCount)
    }
}
