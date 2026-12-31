package dev.glassworks.screen

import android.app.Application
import android.os.PowerManager
import dev.glassworks.platform.AppBuild
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowPowerManager
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.frame.AqaraS1Plus

/** Log filters and `dumpsys power` readers know the screen's logcat and wake-lock tags: both stay as they were. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScreenTagsTest {
    @Test fun theS1KeepsItsScreenTags() {
        val context = RuntimeEnvironment.getApplication()
        ShadowLog.clear()
        ShadowPowerManager.reset()
        val screen = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false)).screen
        screen.start(context)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        screen.wake(ScreenReason.shard("test"))
        assertEquals("glassworks:wake", shadowOf(ShadowPowerManager.getLatestWakeLock()).tag)
        assertTrue(ShadowLog.getLogsForTag("Glassworks.Screen").any { it.msg == "wake (test)" })
        screen.stop()
    }
}
