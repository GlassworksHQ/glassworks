package dev.glassworks.notifications

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IdleInterruptionTest {
    @Test fun idleYieldsToVisibleContent() {
        val layer = NotificationOverlay(RuntimeEnvironment.getApplication(), NotificationsHub(), null)
        layer.update(NotificationsHub.State(doNotDisturb = true))
        assertFalse(layer.interruptsIdle)
        val note = NotificationStore({ 0L }).post(Notification("Door", "Open"), false).entry
        layer.update(NotificationsHub.State(cards = listOf(note), list = listOf(note)))
        assertTrue(layer.interruptsIdle)
        layer.update(NotificationsHub.State())
        assertFalse(layer.interruptsIdle)
    }
}
