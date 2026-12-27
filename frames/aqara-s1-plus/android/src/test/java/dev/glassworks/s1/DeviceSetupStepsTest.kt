package dev.glassworks.s1

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.platform.AppBuild
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.setup.ShardsStep
import dev.glassworks.setup.ThisDeviceStep
import dev.glassworks.update.SilentUpdatesStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The device's own setup steps (#422's Silent updates): after the panes' steps, also on the setup channel, and never
 * shown on a panel that was set up before a build that has them (as the radio's step).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeviceSetupStepsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun runtime() = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))

    @Test fun silentUpdatesFollowsThePanesStepsAlsoOnTheSetupChannel() {
        val r = runtime()
        assertEquals("the dashboard is the last thing asked", listOf(ShardsStep.ID, SilentUpdatesStep.ID, "dashboard"), r.deviceSetupSteps(app).map { it.id })
        assertEquals("dashboard", r.setupSteps(app).last().id)
        assertTrue("made once", r.deviceSetupSteps(app).last() === r.deviceSetupSteps(app).last())
    }

    @Test fun aFreshPanelIsAskedDuringSetup() {
        runtime().paneDefinitions(app)
        assertFalse(KioskPrefs(app).silentUpdatesAnswered)
        assertFalse(SetupPrefs(app).dashboardAnswered)
        assertFalse(SetupPrefs(app).extrasAnswered)
    }

    @Test fun aPanelSetUpBeforeNeverSeesIt() {
        KioskPrefs(app).haSeen = true
        runtime().paneDefinitions(app)
        assertTrue(KioskPrefs(app).silentUpdatesAnswered)
        assertTrue(SetupPrefs(app).dashboardAnswered)
        assertTrue("nor the shards", SetupPrefs(app).extrasAnswered)
    }

    @Test fun theCheckRunsOncePerInstall() {
        runtime().paneDefinitions(app) // fresh: not answered
        KioskPrefs(app).haSeen = true // then setup reaches Home Assistant
        runtime().paneDefinitions(app) // a restart mid-setup
        assertFalse(SetupPrefs(app).dashboardAnswered)
        assertFalse("still asked during this first setup", KioskPrefs(app).silentUpdatesAnswered)
    }

    @Test fun thisDeviceComesFirstOnATabletAndNeverOnTheS1OrTheMirror() {
        assertTrue("the S1", runtime().deviceSetupSteps(app).none { it.id == ThisDeviceStep.ID })
        // The Mirror before the tablet: a test's input devices are one list, and the tablet adds a touchscreen (TestFrames).
        val mirror = KioskApp.runtime(TestFrames.mirror(app), build = AppBuild("1.0.0", 10000, debug = false))
        assertTrue("no touch: nobody could tap its buttons", mirror.deviceSetupSteps(app).none { it.id == ThisDeviceStep.ID })
        assertTrue(mirror.deviceSetupSteps(app).none { it.id == "dashboard" })
        assertTrue(mirror.deviceSetupSteps(app).none { it.id == dev.glassworks.setup.ShardsStep.ID })
        assertEquals(null, mirror.setupShards(app))
        val tablet = KioskApp.runtime(TestFrames.tablet(app), build = AppBuild("1.0.0", 10000, debug = false))
        assertEquals(listOf(ShardsStep.ID, ThisDeviceStep.ID, SilentUpdatesStep.ID, "dashboard"), tablet.deviceSetupSteps(app).map { it.id })
    }

    @Test fun aRecognisedMirrorThatReportsTouchStillNeverGetsThisDevice() {
        // The tablet first: its touchscreen stays in the test's one list of input devices, so the Mirror reports touch.
        KioskApp.runtime(TestFrames.tablet(app), build = AppBuild("1.0.0", 10000, debug = false)).deviceSetupSteps(app)
        val mirror = KioskApp.runtime(TestFrames.mirror(app), build = AppBuild("1.0.0", 10000, debug = false))
        assertEquals(dev.glassworks.frame.Input.TOUCH, mirror.frame.input)
        assertTrue(mirror.deviceSetupSteps(app).none { it.id == ThisDeviceStep.ID })
    }

    @Test fun aTabletSetUpBeforeNeverSeesThisDevice() {
        KioskPrefs(app).haSeen = true
        KioskApp.runtime(TestFrames.tablet(app), build = AppBuild("1.0.0", 10000, debug = false)).paneDefinitions(app)
        assertTrue(SetupPrefs(app).thisDeviceAnswered)
    }

    @Test fun aFreshTabletIsAskedDuringSetup() {
        KioskApp.runtime(TestFrames.tablet(app), build = AppBuild("1.0.0", 10000, debug = false)).paneDefinitions(app)
        assertFalse(SetupPrefs(app).thisDeviceAnswered)
    }

    /**
     * Setup's end answers the device's own steps through their answer op ([SilentUpdatesStepTest] checks the op once
     * the answer is known). Before the update manager has read the answer, nothing records it: the step still asks.
     */
    @Test fun theEndOfSetupDoesntAnswerSilentUpdatesBeforeItIsRead() {
        val r = runtime() // no update manager in a test: the answer isn't known
        r.paneDefinitions(app)
        r.settleDeviceSteps(app)
        assertFalse(KioskPrefs(app).silentUpdatesAnswered)
        assertFalse("it still asks once it's read", r.deviceSetupSteps(app).single { it.id == SilentUpdatesStep.ID }.done())
    }

    @Test fun theEndOfSetupAnswersThisDeviceToo() {
        val tablet = KioskApp.runtime(TestFrames.tablet(app), build = AppBuild("1.0.0", 10000, debug = false))
        tablet.paneDefinitions(app)
        assertFalse(SetupPrefs(app).thisDeviceAnswered)
        tablet.settleDeviceSteps(app)
        assertTrue(SetupPrefs(app).thisDeviceAnswered)
        assertTrue(SetupPrefs(app).dashboardAnswered)
    }
}
