/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import android.content.Context
import android.os.Looper
import dev.glassworks.frame.SleepMode
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.screen.ScreenSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

/** "Which panel is this?" on a panel turned off on purpose, and a browser that begins to watch or control it while the name is up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IdentifyThenWatchedTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private val settings = object : ScreenSettings {
        override var autoBrightness = false
        override var manualBrightness = -1f
        override var screenMode = "presence"
        override val wakeOnApproach = true
        override var idleOffSec = 30
        override val presenceRangeM = 0f
        override val minBrightness = 0.1f
        override var maxBrightness = 1f
        override var screenOffByRequest = false
    }
    private val policy = ScreenPolicy(null, null, admin = Application::class.java, settings = { settings },
        logTag = "Test.Screen", wakeLockTag = "test:wake", sleepMode = SleepMode.BACKLIGHT_OFF)
    private val panel = AppScreen()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** As KioskService puts them together. */
    @Before fun wire() {
        ShadowSettings.setCanDrawOverlays(true)
        policy.start(context)
        val identify = IdentifyOverlay(context, policy, panel::saysWho, panel::inControl)
        panel.show = identify::show
        panel.banner = RemoteBanner(context, touch = true, screen = policy, before = { identify.hide() })::show
    }

    @After fun down() { policy.stop(); ShadowSettings.setCanDrawOverlays(false) }

    /** Dark because someone asked, and lit for the name. */
    private fun nameOnADarkPanel() {
        policy.sleep("home assistant")
        assertFalse(policy.screenOn)
        assertNull(panel.identify("Kitchen panel"))
        idle()
        assertTrue("lit for the name", policy.screenOn)
    }

    @Test fun identifyAndBothBannersLiftADimScreenUntilTheyClose() {
        policy.setManualBrightness(0.05f)
        var window = -1f
        policy.onBrightness = { window = it }
        assertEquals(0.05f, window, 0f)
        assertNull(panel.identify("Kitchen panel"))
        idle()
        assertEquals(0.1f, window, 0f)
        assertNull(panel.controlled("Alex") {})
        idle()
        assertEquals(0.1f, window, 0f)
        assertNull(panel.watched("Alex") {})
        idle()
        assertEquals(0.1f, window, 0f)
        assertNull(panel.controlled(null) {})
        idle()
        assertEquals(0.05f, window, 0f)
    }

    @Test fun watchedItGoesDarkAgain() {
        nameOnADarkPanel()
        assertNull(panel.watched("Alex") {})
        idle()
        assertFalse("watching doesn't keep it on", policy.screenOn)
        assertTrue("still as it was asked", policy.offByRequest)
    }

    @Test fun controlledItStaysOn() {
        nameOnADarkPanel()
        assertNull(panel.controlled("Alex") {})
        idle()
        assertTrue(policy.screenOn)
    }
}
