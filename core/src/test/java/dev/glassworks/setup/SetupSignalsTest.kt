/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import dev.glassworks.auth.PanelApproval
import dev.glassworks.auth.SignInServer.Phone
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.ui.Uplight
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** What the sign-in code on the panel's screen has at its end, so that the screen follows the phone that scanned it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SetupSignalsTest {
    private val bakeOn = Uplight.bakeOn
    @Before fun lightInPlace() { Uplight.bakeOn = { it.run() } }
    @After fun lightAsItWas() { Uplight.bakeOn = bakeOn }

    @Test fun theOfferWaitsForTheStepsAndEndsWithTheScreen() {
        val marker = Any()
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val screen = SetupOverlay(activity, GenericAndroid(activity))
        activity.setContentView(screen)
        screen.onApprovalStep = { SetupSignals.screen(marker, it) }
        val start = SetupOverlay.Model(SetupFlow.SIGNIN, setOf(SetupFlow.WIFI),
            WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Harbour"),
            "http://homeassistant.local:8123", "mdns", "192.0.2.10", false, homeChosen = true, signinCode = SetupSignals.code)
        try {
            screen.render(start.copy(preview = true))
            assertEquals(null, SetupSignals.invitation)
            screen.render(start)
            val qr = requireNotNull(SetupSignals.invitation)
            screen.render(start.copy(phone = SetupSignals.PhoneSignIn(Phone.OPENED, android.os.SystemClock.elapsedRealtime())))
            screen.render(start.copy(step = SetupFlow.HA, signedIn = true, done = start.done + SetupFlow.SIGNIN))
            screen.greet("Casey", null)
            assertTrue(!qr.atSteps && SetupSignals.invitation === qr)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(SetupOverlay.HELLO_MS))
            assertTrue(qr.atSteps && SetupSignals.invitation === qr)
            qr.show(PanelApproval.Notice.Different("Garden light"))
            activity.setContentView(View(activity))
            assertEquals(null, SetupSignals.invitation)
            assertEquals(null, SetupSignals.differentEntry(marker))
        } finally {
            SetupSignals.screen(marker, ApprovalStep.END)
            controller.pause().stop().destroy()
        }
    }

    /** Another Home Assistant, or the same one somewhere else: two answers, and Add it once there is one. */
    @Test fun addItAsksWhoseThePanelIsFirst() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val screen = SetupOverlay(activity, GenericAndroid(activity))
        activity.setContentView(screen)
        val answers = ArrayList<Boolean>()
        screen.onLeftHome = { answers += it }
        val m = SetupOverlay.Model(SetupFlow.HA, setOf(SetupFlow.WIFI, SetupFlow.SIGNIN),
            WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Harbour"),
            "http://192.0.2.66:8123", "mdns", "192.0.2.41", true, homeChosen = true, leftHome = dev.glassworks.discovery.LeftHome("http://192.0.2.10:8123", "Brightside"))
        fun shown(text: String) = arrayListOf<View>().apply { screen.findViewsWithText(this, text, View.FIND_VIEWS_WITH_TEXT) }.filter { it.isShown }
        try {
            screen.render(m)
            assertTrue("both addresses", shown("Brightside (192.0.2.10) added this panel. Now it uses 192.0.2.66. If that's another Home Assistant, Brightside won't be able to use this panel anymore.").isNotEmpty())
            assertTrue(shown("Settings").isEmpty())
            assertTrue("the big button ends nothing", shown("It's the same one").single() is SetupGo)
            assertFalse(shown("It's another one").single() is SetupGo)
            assertTrue(shown("It's the same one").single().performClick())
            assertTrue(shown("It's another one").single().performClick())
            assertEquals(listOf(false, true), answers)
            screen.render(m.copy(leftHome = null))
            assertTrue(shown("Add it in Home Assistant").isNotEmpty())
            assertTrue(shown("It's another one").isEmpty())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun backAndContinueKeepTheRemovalWarningButCloseTheInvitation() = backAndContinue(late = false)
    @Test fun continueShowsTheRemovalWarningThatArrivedAfterBack() = backAndContinue(late = true)
    @Test fun addingTheRightPanelAfterBackShowsNoWarning() = backAndContinue(late = true, different = false)

    private fun backAndContinue(late: Boolean, different: Boolean = true) {
        val marker = Any()
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val screen = SetupOverlay(activity, GenericAndroid(activity))
        activity.setContentView(screen)
        screen.onApprovalStep = { SetupSignals.screen(marker, it) }
        val steps = SetupOverlay.Model(SetupFlow.HA, setOf(SetupFlow.WIFI, SetupFlow.SIGNIN),
            WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Harbour"),
            "http://homeassistant.local:8123", "mdns", "192.0.2.10", true, homeChosen = true)
        fun refresh() = screen.render(steps.copy(differentEntry = SetupSignals.differentEntry(marker)))
        fun shown(text: String) = arrayListOf<View>().apply {
            screen.findViewsWithText(this, text, View.FIND_VIEWS_WITH_TEXT)
        }.filter { it.isShown }
        try {
            SetupSignals.screen(marker, ApprovalStep.CODE)
            refresh()
            val qr = requireNotNull(SetupSignals.invitation)
            assertTrue(qr.atSteps)
            fun result() = qr.show(if (different) PanelApproval.Notice.Different("Garden light") else null)
            qr.show(PanelApproval.Notice.Working)
            if (!late) result()
            refresh()
            assertEquals(!late && different, shown("Garden light").isNotEmpty())
            assertTrue(screen.back())
            assertEquals(null, SetupSignals.invitation)
            refresh()
            if (late) result()
            refresh()
            assertTrue(shown("Continue").single().performClick())
            refresh()
            assertEquals(different, shown("Garden light").isNotEmpty())
            assertEquals(null, SetupSignals.invitation)
            screen.finish {}
            assertEquals(null, SetupSignals.differentEntry(marker))
        } finally {
            SetupSignals.screen(marker, ApprovalStep.END)
            controller.pause().stop().destroy()
        }
    }

    @Test fun aResultAfterBackCannotFollowSomeoneToAnotherCodeHomeOrSetup() {
        val marker = Any()
        val other = Any()
        val away = PanelApproval.Notice.Different("Garden light")
        for (leave in listOf<() -> Unit>(
            { SetupSignals.screen(marker, ApprovalStep.CODE) },
            { SetupSignals.screen(other, ApprovalStep.CODE) },
            { SetupSignals.otherHome() },
            { SetupSignals.screen(marker, ApprovalStep.END) },
        )) {
            try {
                SetupSignals.screen(marker, ApprovalStep.CODE)
                val qr = requireNotNull(SetupSignals.invitation)
                SetupSignals.screen(marker, ApprovalStep.STEPS)
                qr.show(PanelApproval.Notice.Working)
                SetupSignals.screen(marker, ApprovalStep.AWAY)
                leave()
                qr.show(away)
                assertEquals(null, SetupSignals.differentEntry(marker))
                assertEquals(null, SetupSignals.differentEntry(other))
                assertEquals(null, SetupSignals.invitation?.notice)
            } finally {
                SetupSignals.screen(marker, ApprovalStep.END)
                SetupSignals.screen(other, ApprovalStep.END)
            }
        }
    }

    @Test fun aNewAddOrHomeClearsTheWarningAndLateResultsCannotBringItBack() {
        val marker = Any()
        fun code(): PanelApproval.Window {
            SetupSignals.screen(marker, ApprovalStep.CODE)
            SetupSignals.screen(marker, ApprovalStep.STEPS)
            return requireNotNull(SetupSignals.invitation)
        }
        try {
            val first = code()
            first.show(PanelApproval.Notice.Different("Garden light"))
            SetupSignals.screen(marker, ApprovalStep.AWAY)
            val next = code()
            assertEquals("Garden light", SetupSignals.differentEntry(marker))
            next.show(PanelApproval.Notice.Working)
            assertEquals(null, SetupSignals.differentEntry(marker))
            first.show(PanelApproval.Notice.Different("Old result"))
            assertEquals(null, SetupSignals.differentEntry(marker))
            next.show(PanelApproval.Notice.Different("Porch light"))
            assertEquals("Porch light", SetupSignals.differentEntry(marker))
            SetupSignals.otherHome()
            assertEquals(null, SetupSignals.invitation)
            next.show(PanelApproval.Notice.Different("Late result"))
            assertEquals(null, SetupSignals.differentEntry(marker))
        } finally {
            SetupSignals.screen(marker, ApprovalStep.END)
        }
    }

    @Test fun onlyTheScreenThatShowedTheCodeCanReachTheInvitation() {
        val first = Any()
        val next = Any()
        try {
            SetupSignals.screen(first, ApprovalStep.CODE)
            val qr = requireNotNull(SetupSignals.invitation)
            SetupSignals.screen(first, ApprovalStep.STEPS)
            assertTrue(qr.atSteps && SetupSignals.invitation === qr)
            qr.show(PanelApproval.Notice.Different("Garden light"))
            SetupSignals.screen(first, ApprovalStep.AWAY)
            SetupSignals.screen(next, ApprovalStep.STEPS)
            assertEquals(null, SetupSignals.invitation)
            assertEquals(null, SetupSignals.differentEntry(next))
            SetupSignals.screen(next, ApprovalStep.CODE)
            SetupSignals.screen(first, ApprovalStep.END)
            assertTrue(requireNotNull(SetupSignals.invitation) !== qr)
            assertEquals(null, SetupSignals.differentEntry(next))
        } finally {
            SetupSignals.screen(first, ApprovalStep.END)
            SetupSignals.screen(next, ApprovalStep.END)
        }
    }

    @Before @After fun nobody() = SetupSignals.onPhone(null)

    @Test fun aNewEndComesOnlyWithANewCode() {
        val first = SetupSignals.code
        assertTrue(first, first.matches(Regex("[a-z2-9]{6}")))
        SetupSignals.changed()
        SetupSignals.tick()
        SetupSignals.onPhone(Phone.OPENED)
        SetupSignals.onPhone(Phone.OPENED)
        assertEquals("whoever is at it is followed to the end", first, SetupSignals.code)
        val seen = mutableSetOf(first)
        for (over in listOf(Phone.FAILED, Phone.RAN_OUT)) { SetupSignals.onPhone(over); assertTrue("$over", seen.add(SetupSignals.code)) }
        SetupSignals.onPhone(Phone.OPENED)
        SetupSignals.otherHome()
        assertTrue("another home", seen.add(SetupSignals.code))
        assertEquals("that phone was at the one before", null, SetupSignals.phone)
    }

    @Test fun aPhoneThatNeverComesBackRunsOut() {
        SetupSignals.onPhone(Phone.OPENED)
        val code = SetupSignals.code
        ShadowSystemClock.advanceBy(Duration.ofMillis(SetupTimes.PHONE_MS - 1))
        SetupSignals.tick()
        assertEquals(code, SetupSignals.code)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        SetupSignals.tick()
        assertEquals(Phone.RAN_OUT, SetupSignals.phone?.did)
        assertNotEquals(code, SetupSignals.code)
    }

    /** Read from across the room: its end makes the code no finer. */
    @Test fun theCodeKeepsItsSize() {
        fun squares(text: String) = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)).width
        for (ip in listOf("192.0.2.10", "198.51.100.23", "203.0.113.200", "255.255.255.255"))
            assertEquals(ip, squares("http://$ip:8099/signin"), squares("http://$ip:8099/signin?${SetupSignals.code}"))
    }
}
