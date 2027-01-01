package dev.glassworks.s1

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import dev.glassworks.BootReceiver
import dev.glassworks.KioskPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import sh.edm.s1kiosk.MainActivity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = KioskApp::class)
class BootPanelLaunchTest {
    private val app = RuntimeEnvironment.getApplication()
    private val panel = ComponentName(app, MainActivity::class.java)
    private val splash = ComponentName(app, BootSplashActivity::class.java)

    // This module runs without the merged manifest. BootSplashTest.manifestMatches pins both HOME filters.
    private fun enableHome(component: ComponentName, rank: Int) {
        shadowOf(app.packageManager).apply {
            addActivityIfNotPresent(component)
            addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
                priority = rank
            })
        }
    }

    private fun boot(): Intent {
        KioskPrefs(app).urlSetting = "http://homeassistant.local:8123/"
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        return shadowOf(app).nextStartedActivity
    }

    @Test fun enabledSplashDoesNotTakeThePanelsHomeStart() {
        enableHome(panel, 0)
        enableHome(splash, BootSplash.PRIORITY)
        val start = boot()
        assertNull(start.component)
        assertTrue(start.hasCategory(Intent.CATEGORY_HOME))
        assertEquals(app.packageName, start.`package`)
        assertEquals(panel.className, app.packageManager.resolveActivity(start, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name)
    }

    @Test fun splashAloneIsNotThePanel() {
        enableHome(splash, BootSplash.PRIORITY)
        assertEquals(panel, boot().component)
    }
}
