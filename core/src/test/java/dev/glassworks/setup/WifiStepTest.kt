/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.glassworks.frame.Input
import dev.glassworks.improv.ImprovState
import dev.glassworks.setup.WifiStep.Action
import dev.glassworks.setup.WifiStep.Phase

class WifiStepTest {

    private val on = ImprovFacts(running = true, advertising = true, state = ImprovState.AUTHORIZATION_REQUIRED)

    @Test
    fun offOffersToStart() {
        val l = WifiStep.improv(ImprovFacts())
        assertEquals(Phase.OFF, l.phase)
        assertEquals("Bluetooth setup is off", l.title)
        assertEquals("Turn it on so Home Assistant can send your Wi-Fi over Bluetooth.", l.detail)
        assertEquals(listOf(Action.START), l.actions)
        assertEquals(false, l.expired)
    }

    @Test
    fun expiredOffersToRestart() {
        val l = WifiStep.improv(ImprovFacts(expired = true))
        assertEquals(Phase.OFF, l.phase)
        assertEquals("Bluetooth setup · timed out", l.label)
        assertEquals("Bluetooth setup stopped waiting", l.title)
        assertEquals("Turn it back on to send your Wi-Fi from Home Assistant.", l.detail)
        assertEquals(listOf(Action.START), l.actions)
        assertEquals(true, l.expired)
    }

    @Test
    fun startFailureShowsTheReason() {
        val l = WifiStep.improv(ImprovFacts(startError = "bluetoothLeAdvertiser is null (no LE peripheral mode)"))
        assertEquals(Phase.UNAVAILABLE, l.phase)
        assertEquals(WifiStep.Tone.ROSE, l.tone)
        assertTrue(l.detail, l.detail.startsWith("BluetoothLeAdvertiser is null (no LE peripheral mode)."))
        assertEquals(listOf(Action.RETRY), l.actions)
    }

    @Test
    fun bluetoothThatIsOffSaysWhatToDoFirst() {
        val l = WifiStep.improv(ImprovFacts(startError = "Bluetooth is off and could not be turned on", bluetoothOff = true))
        assertEquals(Phase.UNAVAILABLE, l.phase)
        assertEquals("Bluetooth is off. Turn it on, then try again. You can also choose another way to connect.", l.detail)
        assertEquals(listOf(Action.RETRY), l.actions)
    }

    @Test
    fun startingWhileBluetoothComesUp() {
        // The pending start (Bluetooth turning on): a session, no advertisement yet.
        val l = WifiStep.improv(on.copy(advertising = false))
        assertEquals(Phase.STARTING, l.phase)
        assertEquals(listOf(Action.NOT_NOW), l.actions)
    }

    @Test
    fun readySaysToAddItInHomeAssistantThenAllow() {
        val l = WifiStep.improv(on)
        assertEquals(Phase.READY, l.phase)
        assertEquals("Bluetooth setup is ready", l.title)
        assertEquals("In Home Assistant, open Settings → Devices & services, click Add under Discovered (Improv via BLE), then tap Allow on this panel.", l.detail)
        assertEquals(listOf(Action.ALLOW, Action.NOT_NOW), l.actions)
    }

    @Test
    fun connectedClientAsksForPermission() {
        val l = WifiStep.improv(on.copy(clients = 1))
        assertEquals(Phase.ASKING, l.phase)
        assertEquals("Get Wi-Fi from your phone?", l.title) // any BLE central: HA, a proxy, improv-wifi.com
        assertEquals(listOf(Action.ALLOW, Action.NOT_NOW), l.actions)
    }

    @Test
    fun authorizedCountsDown() {
        val l = WifiStep.improv(on.copy(state = ImprovState.AUTHORIZED, authLeftMs = 119_001))
        assertEquals(Phase.AUTHORIZED, l.phase)
        assertTrue(l.label, l.label.endsWith("allowed for 2:00"))
        assertEquals(listOf(Action.STOP), l.actions)
        val approve = WifiStep.improv(on.copy(state = ImprovState.AUTHORIZED, needsApproval = true))
        assertTrue(approve.detail.endsWith("Android then asks once more if that's OK."))
    }

    /** #611: without touch, open by itself, it says where to send the Wi-Fi from, with the countdown, and offers no button. */
    @Test
    fun withoutTouchItSaysWhatToDoOnAPhone() {
        val l = WifiStep.improv(on.copy(state = ImprovState.AUTHORIZED, authLeftMs = 299_001), Input.NONE)
        assertEquals(Phase.AUTHORIZED, l.phase)
        assertEquals("Bluetooth setup · open for 5:00", l.label)
        assertEquals("Send your Wi-Fi from a phone", l.title)
        assertEquals("Open Home Assistant on your phone: Settings, Devices & services. This panel is waiting there.", l.detail)
        assertTrue(l.actions.isEmpty())
        val failed = WifiStep.improv(on.copy(state = ImprovState.AUTHORIZED, ssid = "Home", failure = "wrong password"), Input.NONE)
        assertEquals(Phase.FAILED, failed.phase)
        assertEquals("Home didn't work", failed.title)
        assertTrue(failed.actions.isEmpty())
        assertEquals("a touchscreen keeps Allow's line", WifiStep.improv(on.copy(state = ImprovState.AUTHORIZED, authLeftMs = 1)),
            WifiStep.improv(on.copy(state = ImprovState.AUTHORIZED, authLeftMs = 1), Input.TOUCH))
    }

    @Test
    fun connectingAndConnected() {
        val c = WifiStep.improv(on.copy(state = ImprovState.PROVISIONING, ssid = "Home"))
        assertEquals(Phase.CONNECTING, c.phase)
        assertEquals("Joining Home", c.title)
        assertTrue(c.actions.isEmpty())
        assertEquals("Turning Wi-Fi on…", WifiStep.improv(on.copy(state = ImprovState.PROVISIONING, progress = "Turning Wi-Fi on…")).detail)
        val ok = WifiStep.improv(on.copy(state = ImprovState.PROVISIONED, ssid = "Home"))
        assertEquals(Phase.CONNECTED, ok.phase)
        assertEquals("Connected to Home", ok.title)
        assertEquals(WifiStep.Tone.GREEN, ok.tone)
    }

    @Test
    fun failedConnectShowsTheReasonAndStaysAllowed() {
        val l = WifiStep.improv(on.copy(state = ImprovState.AUTHORIZED, ssid = "Home", failure = "wrong password (authentication failed)"))
        assertEquals(Phase.FAILED, l.phase)
        assertEquals("Home didn't work", l.title)
        assertEquals("That password didn't work. Check it and try again. Capital letters count.", l.detail)
        assertEquals(WifiStep.Tone.ROSE, l.tone)
    }

    @Test
    fun clock() {
        assertEquals("0:00", WifiStep.clock(-5))
        assertEquals("0:01", WifiStep.clock(1))
        assertEquals("1:05", WifiStep.clock(65_000))
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
            assertEquals("follows app language, no mixed-script digits", "1:05", WifiStep.clock(65_000))
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }

    @Test
    fun aRadioThatDidntComeBackIsNotThePasswordsFault() {
        val radio = WifiStep.improv(ImprovFacts(running = true, advertising = true, state = ImprovState.AUTHORIZED,
            ssid = "Example-WiFi", failure = dev.glassworks.improv.WifiProvisioner.RADIO_DIDNT_COME_BACK))
        assertTrue(radio.detail, "didn't turn back on" in radio.detail && "password" !in radio.detail)
        val wrong = WifiStep.improv(ImprovFacts(running = true, advertising = true, state = ImprovState.AUTHORIZED,
            ssid = "Example-WiFi", failure = "Wrong password"))
        assertTrue(wrong.detail, "Check the password" in wrong.detail)
    }

    @Test
    fun anUnusablePasswordSaysWhatToDoOnce() {
        val line = WifiStep.improv(ImprovFacts(running = true, advertising = true, state = ImprovState.AUTHORIZED,
            ssid = "Example-WiFi", failure = dev.glassworks.improv.WifiProvisioner.UNUSABLE_PASSWORD))
        assertEquals(line.detail, 1, Regex("try again").findAll(line.detail).count())
        assertTrue(line.detail, "Check the password" !in line.detail)
    }

    @Test
    fun theFailureTextAddsPasswordAdviceOnlyWhenTheReasonHasNone() {
        val unusable = WifiStep.failureText(dev.glassworks.improv.WifiProvisioner.UNUSABLE_PASSWORD)
        assertEquals(unusable, 1, Regex("try again").findAll(unusable).count())
        assertTrue(unusable, "send it again" !in unusable)
        assertTrue(WifiStep.failureText(dev.glassworks.improv.WifiProvisioner.RADIO_DIDNT_COME_BACK).let { "password" !in it })
        assertEquals("Wrong password. Check the password and send it again.", WifiStep.failureText("wrong password"))
    }

    /**
     * The Improv overlay (ImprovController) and the setup step say a failed join through [WifiStep.failureText], so the
     * doubled "send it again" (#418 verifier) can't come back in one of them: no other source writes the advice itself,
     * nor asks the catalog for it (onboarding/en.json holds the words).
     */
    @Test
    fun onlyTheFailureTextWritesThePasswordAdvice() {
        val code = dev.glassworks.testing.RepoFiles.code(atLeast = 200)
        assertEquals(emptyList<String>(), code.filter { "Check the password and send it again" in it.readText() }.map { it.name })
        val askers = code.filter { "onboarding.improv.check_password" in it.readText() }.map { it.name }
        assertEquals(listOf("WifiWords.kt"), askers)
        val overlay = code.single { it.name == "ImprovController.kt" }.readText()
        assertTrue("the Improv overlay uses it", "WifiStep.failureText(fail, " in overlay)
    }
}
