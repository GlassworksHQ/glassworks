package dev.glassworks.s1

import android.app.Application
import android.content.pm.ActivityInfo
import android.view.ViewGroup
import dev.glassworks.KioskPrefs
import dev.glassworks.screen.ScreenRotation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.setup.LoadingOverlay

/**
 * What the direct-boot splash draws. The S1 continues its boot animation's last frame, with the
 * "On Aqara S1 Plus" line under the stack. Any other device (or an S1 rotated away from landscape)
 * has no such frame, so it shows the live stack, as MainActivity's first frame does there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BootSplashLookTest {
    @After fun tearDown() {
        ScreenRotation.writeForBoot(RuntimeEnvironment.getApplication(), ScreenRotation.DEFAULT)
        ShadowBuild.reset()
    }

    private fun build(): BootSplashActivity = Robolectric.buildActivity(BootSplashActivity::class.java).setup().get()

    private fun firstLine(activity: BootSplashActivity = build()): String {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        return (content.getChildAt(0) as LoadingOverlay).apply { previewBoot(0) }.lineText
    }

    @Test fun theS1ContinuesItsBootFrame() {
        ShadowBuild.setHardware(AqaraS1Plus.HARDWARE)
        assertEquals("ON AQARA S1 PLUS", firstLine())
    }

    @Test fun anotherDeviceNeverNamesTheS1() {
        ShadowBuild.setHardware("tangorpro")
        assertEquals("", firstLine())
    }

    @Test fun portraitRotationIsHonoredBeforeUnlockAndUsesLiveStack() {
        val app = RuntimeEnvironment.getApplication()
        ShadowBuild.setHardware(AqaraS1Plus.HARDWARE)
        KioskPrefs(app).screenRotation = ScreenRotation.PORTRAIT
        val activity = build()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
        assertEquals("", firstLine(activity))

        // Resetting clears the device-protected boot mirror back to Default.
        KioskPrefs(app).resetSettings()
        assertEquals(ScreenRotation.DEFAULT, ScreenRotation.readForBoot(app))
    }
}
