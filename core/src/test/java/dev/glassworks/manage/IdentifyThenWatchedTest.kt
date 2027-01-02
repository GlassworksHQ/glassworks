/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams
import android.view.inspector.WindowInspector
import android.widget.TextView
import dev.glassworks.frame.SleepMode
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.screen.ScreenReason
import dev.glassworks.screen.ScreenSettings
import dev.glassworks.testing.FreshFrames
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSettings

/** "Which panel is this?" on a panel turned off on purpose, and a browser that begins to watch or control it while the name is up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IdentifyThenWatchedTest {
    @get:Rule val frames = FreshFrames()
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

    @After fun down() {
        panel.controlled(null) {}
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        policy.stop()
        ShadowSettings.setCanDrawOverlays(false)
    }

    /** Dark because someone asked, and lit for the name. */
    private fun nameOnADarkPanel() {
        policy.sleep(ScreenReason.HOME_ASSISTANT)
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

    @Test fun urgentAlertReplacingIdentifyReleasesIdentifyFloorOnDimScreen() {
        policy.setManualBrightness(0.05f)
        var window = -1f
        policy.onBrightness = { window = it }
        assertEquals(0.05f, window, 0f)
        assertNull(panel.identify("Kitchen panel"))
        idle()
        assertEquals(0.1f, window, 0f)
        policy.hold(ScreenReason.NOTIFICATION)
        assertEquals(0.1f, window, 0f)
        policy.release(ScreenReason.NOTIFICATION)
        assertEquals("Identify floor must not leak after an alert takes over", 0.05f, window, 0f)
    }

    @Test fun identifyRestoresTheDarkScreenAtTwelveSeconds() {
        ShadowChoreographer.setPaused(true)
        nameOnADarkPanel()
        val window = WindowInspector.getGlobalWindowViews().last()
        var attachedAtBlackout: Boolean? = null
        policy.onBlackout = { if (it) attachedAtBlackout = window.isAttachedToWindow }
        assertEquals(12_000L, PanelScreen.IDENTIFY_MS)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        assertTrue(window.isAttachedToWindow)
        assertTrue(policy.screenOn)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertFalse(policy.screenOn)
        assertEquals(false, attachedAtBlackout)
    }

    @Test fun identifyDoesNotPutANewerAlertBackToSleep() {
        nameOnADarkPanel()
        val window = WindowInspector.getGlobalWindowViews().last()
        policy.hold(ScreenReason.NOTIFICATION)
        val covered = window.isAttachedToWindow
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(13))
        assertTrue("the alert still has the screen", policy.screenOn)
        assertFalse("the name no longer takes the alert's taps", covered)
        policy.release(ScreenReason.NOTIFICATION)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        assertFalse("the idle timeout works again", policy.screenOn)
    }

    @Test fun identifyCannotCoverAnUrgentNotification() {
        policy.hold(ScreenReason.NOTIFICATION)
        assertNotNull(panel.identify("Kitchen panel"))
        policy.release(ScreenReason.NOTIFICATION)
        nameOnADarkPanel()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(13))
        assertFalse(policy.screenOn)
    }

    @Test fun anAlertBeatsAnIdentifyStillInTheQueue() {
        val before = WindowInspector.getGlobalWindowViews()
        assertNull(panel.identify("Kitchen panel"))
        policy.hold(ScreenReason.NOTIFICATION)
        idle()
        assertEquals(before, WindowInspector.getGlobalWindowViews())
        policy.release(ScreenReason.NOTIFICATION)
    }

    @Test fun aNewerWakeSurvivesASecondIdentify() {
        nameOnADarkPanel()
        policy.wake(ScreenReason.HOME_ASSISTANT)
        assertNull(panel.identify("Kitchen panel"))
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(13))
        assertTrue(policy.screenOn)
    }

    private fun banners() = WindowInspector.getGlobalWindowViews().filter {
        it.isAttachedToWindow && (it.layoutParams as? LayoutParams)?.width == LayoutParams.WRAP_CONTENT
    }

    @Test fun aCodeDuringControlLeavesStopInTheTopWindow() {
        var stops = 0
        assertNull(panel.controlled("Alex") { stops++ })
        idle()
        fun stop(): TextView {
            val root = WindowInspector.getGlobalWindowViews().last() as ViewGroup
            val pill = root.getChildAt(0) as ViewGroup
            return pill.getChildAt(pill.childCount - 1) as TextView
        }
        val old = stop()
        val code = CodeOverlay(context, true) {}
        try {
            code.show(PanelCode.Shown("482913", "signin", "Sign in", 0))
            idle()
            assertEquals(1, banners().size)
            old.performClick()
            assertEquals(0, stops)
            stop().performClick()
            assertEquals(1, stops)
            panel.controlled(null) {}
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            assertTrue(banners().isEmpty())
        } finally { code.show(null) }
    }

    @Test fun aQueuedCodeDoesNotRaiseTheBannerOfASessionThatAlreadyEnded() {
        assertNull(panel.controlled("Alex") {})
        idle()
        val original = banners().single()
        val code = CodeOverlay(context, true) {}
        try {
            Handler(Looper.getMainLooper()).post {
                code.show(PanelCode.Shown("482913", "signin", "Sign in", 0))
                // put(null) is next in the queue. The original banner should still be below the code.
                assertTrue(original.isAttachedToWindow)
                val top = WindowInspector.getGlobalWindowViews().last()
                assertEquals(LayoutParams.MATCH_PARENT, top.layoutParams.width)
            }
            panel.controlled(null) {}
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            assertTrue(banners().isEmpty())
        } finally { code.show(null) }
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

    @Test fun tappingIdentifyClosesItEarlyAndRestoresTheDarkScreen() {
        policy.setManualBrightness(0.05f)
        var window = -1f
        policy.onBrightness = { window = it }
        nameOnADarkPanel()
        val shown = WindowInspector.getGlobalWindowViews().last()
        assertTrue(shown.isAttachedToWindow)
        assertEquals(0.1f, window, 0f)
        shown.performClick()
        idle()
        assertFalse("tap closed Identify before 12 s", shown.isAttachedToWindow)
        assertFalse("dark screen went dark again", policy.screenOn)
        assertTrue("still off by request", policy.offByRequest)
        policy.wake(ScreenReason.TOUCH)
        assertEquals("readable floor released", 0.05f, window, 0f)
    }

    @Test fun watchingADarkPanelNeverWakesIt() {
        policy.sleep(ScreenReason.HOME_ASSISTANT)
        assertFalse(policy.screenOn)
        assertNull(panel.watched("Alex") {})
        idle()
        assertEquals(1, banners().size)
        assertFalse("watching leaves a dark screen dark", policy.screenOn)
        assertTrue(policy.offByRequest)
    }

    @Test fun withoutOverlayPermissionIdentifyAndRemoteBannerRefuseWithoutWaking() {
        ShadowSettings.setCanDrawOverlays(false)
        policy.sleep(ScreenReason.HOME_ASSISTANT)
        val before = WindowInspector.getGlobalWindowViews()
        assertNotNull(panel.identify("Kitchen panel"))
        assertNotNull(panel.controlled("Alex") {})
        assertNotNull(panel.watched("Alex") {})
        idle()
        assertEquals(before, WindowInspector.getGlobalWindowViews())
        assertFalse(policy.screenOn)
    }
}
