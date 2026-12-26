/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.improv

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.net.InetAddress
import java.time.Duration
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWifiInfo
import org.robolectric.shadows.ShadowWifiManager

/**
 * The provisioner's way back for a Wi-Fi change after setup (#660): it can tell when it may switch networks
 * ([WifiProvisioner.switchBlock]), reads the network the device is on, and [WifiProvisioner.goBack] forgets only what
 * the change saved, selects the old network again and reports once it is back, or that it isn't. On Android 6, where the
 * app saves the networks itself and selecting one switches the others off, and on Android 10. Illustrative names.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 29], application = Application::class)
class WifiProvisionerGoBackTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val wm = ctx.getSystemService(WifiManager::class.java)
    private val p by lazy { WifiProvisioner(ctx, Handler(Looper.getMainLooper())) }
    private var home = -1
    private var shed = -1

    @Suppress("DEPRECATION")
    private fun save(name: String, open: Boolean = false): Int = wm.addNetwork(WifiConfiguration().apply {
        SSID = "\"$name\""
        allowedKeyManagement.set(if (open) WifiConfiguration.KeyMgmt.NONE else WifiConfiguration.KeyMgmt.WPA_PSK)
        if (!open) preSharedKey = "\"correct horse\""
    }).also { wm.enableNetwork(it, false) }

    /** [name] as a change that saved it left it: not saved before. */
    private fun new(name: String) = WifiProvisioner.Before(name)
    private fun known(name: String, vararg security: String) = WifiProvisioner.Before(name, security.toSet())
    private fun enabled(id: Int) = shadowOf(wm).isNetworkEnabled(id)

    private fun on(name: String?, id: Int) {
        val info = Shadow.newInstanceOf(WifiInfo::class.java)
        val s = Shadow.extract<ShadowWifiInfo>(info)
        s.setSSID(name ?: "<unknown ssid>") // the shadow quotes it, as Android does
        s.setNetworkId(id)
        s.setSupplicantState(if (name == null) SupplicantState.DISCONNECTED else SupplicantState.COMPLETED)
        s.setInetAddress(InetAddress.getByName(if (name == null) "0.0.0.0" else "192.0.2.10"))
        shadowOf(wm).setConnectionInfo(info)
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Before fun setUp() {
        SavedByAnother.refuses = false
        SavedByAnother.suggested.clear()
        SaveGate.shared = null // the sandbox keeps the process-wide gate from one test to the next
        ctx.getSharedPreferences("glassworks_improv_save_gate", Context.MODE_PRIVATE).edit().clear().commit()
        @Suppress("DEPRECATION") wm.setWifiEnabled(true)
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        location(true)
        ShadowSettings.setCanDrawOverlays(true)
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_WIFI) }
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        home = save("Brightside Home")
        shed = save("Garden Shed")
        on("Garden Shed", shed)
    }

    @Suppress("DEPRECATION")
    private fun saved(): List<String> = wm.configuredNetworks.map { it.SSID.removeSurrounding("\"") }

    @Config(sdk = [29])
    @Test fun itMaySwitchOnlyWithTheLegacyCallsAndLocation() {
        assertNull(p.switchBlock())
        ShadowSettings.setCanDrawOverlays(false)
        assertEquals("drawing over other apps is what's missing", WifiProvisioner.SwitchBlock.NO_OVERLAY, p.switchBlock())
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(ctx.getSystemService(LocationManager::class.java)).setLocationEnabled(false)
        assertEquals(WifiProvisioner.SwitchBlock.NO_LOCATION, p.switchBlock())
    }

    @Config(sdk = [30])
    @Test fun fromAndroid11DrawingOverOtherAppsIsNotEnough() {
        assertEquals("a suggestion can't move it off a network that works", WifiProvisioner.SwitchBlock.SUGGESTIONS_ONLY, p.switchBlock())
    }

    private fun location(on: Boolean) {
        shadowOf(ctx.getSystemService(LocationManager::class.java)).setLocationEnabled(on)
        @Suppress("DEPRECATION")
        Settings.Secure.putInt(ctx.contentResolver, Settings.Secure.LOCATION_MODE,
            if (on) Settings.Secure.LOCATION_MODE_HIGH_ACCURACY else Settings.Secure.LOCATION_MODE_OFF)
    }

    @Test fun itReadsTheNetworkItIsOnAndWhatIsSaved() {
        assertEquals(WifiProvisioner.OnNetwork("Garden Shed", shed, "PSK"), p.onNetwork())
        assertFalse("the log line has no name", p.onNetwork().toString().contains("Garden"))
        assertEquals(setOf("PSK"), p.before("Brightside Home")?.kept)
        assertEquals("not saved", emptySet<String>(), p.before("Attic")?.kept)
        assertFalse(p.before("Attic").toString().contains("Attic"))
        location(false)
        assertNull("can't tell isn't no", p.before("Attic"))
        location(true)
        on(null, -1)
        assertNull(p.onNetwork())
    }

    /** A list that leaves out the network the device is on isn't all of it (Android 10 filters it for some apps). */
    @Test fun aFilteredListOfSavedNetworksIsNotANo() {
        on("Brightside Home", 77) // an id the list doesn't have
        assertNull(p.before("Attic"))
    }

    /** The old network may be gone for good, so the new one is only switched off until the panel is settled. */
    @Test fun goingBackSwitchesTheNewNetworkOffAndForgetsItOnlyOnceSettled() {
        var got: WifiProvisioner.Outcome? = null
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", home, "PSK"), new("Garden Shed")) { got = it }
        assertEquals(listOf("Brightside Home", "Garden Shed"), saved().sorted())
        assertFalse(enabled(shed))
        assertEquals(home to true, shadowOf(wm).lastEnabledNetwork.let { it.first to it.second })
        on("Garden Shed", shed) // still on the new one for a moment
        idle(2_000)
        assertNull("not back yet", got)
        on("Brightside Home", home)
        idle(1_000)
        assertTrue(got.toString(), got is WifiProvisioner.Outcome.Connected && (got as WifiProvisioner.Outcome.Connected).ssid == "Brightside Home")
        assertTrue(p.settle(new("Garden Shed"), stays = false))
        assertEquals(listOf("Brightside Home"), saved())
    }

    /** With the old one gone, the device can still go to the new one, and stay. */
    @Test fun theNewNetworkCanBeSelectedAgainAfterAWayBack() {
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", home), new("Garden Shed")) {}
        var got: WifiProvisioner.Outcome? = null
        on(null, -1)
        p.useSaved(WifiProvisioner.OnNetwork("Garden Shed", -1)) { got = it }
        assertEquals(shed, shadowOf(wm).lastEnabledNetwork.first)
        on("Garden Shed", shed)
        idle(1_000)
        assertTrue(got is WifiProvisioner.Outcome.Connected)
        assertTrue(p.settle(new("Garden Shed"), stays = true))
        assertTrue(enabled(shed))
        assertEquals(listOf("Brightside Home", "Garden Shed"), saved().sorted())
    }

    /** Android numbers its saved networks again at a reboot, so a change picked up after one may hold another network's id. */
    @Test fun afterARebootTheOldNetworkIsFoundByName() {
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", shed), new("Garden Shed")) {}
        assertFalse("the new one is off, whatever its id is now", enabled(shed))
        assertEquals(home to true, shadowOf(wm).lastEnabledNetwork.let { it.first to it.second })
    }

    /** Android would go back to it as soon as the old one is slow to come up. */
    @Test fun aNetworkSavedBeforeTheChangeIsSwitchedOffUntilThePanelIsSettled() {
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", home), known("Garden Shed", "PSK")) {}
        assertEquals("stays saved", listOf("Brightside Home", "Garden Shed"), saved().sorted())
        assertFalse(enabled(shed))
        on("Brightside Home", home)
        idle(1_000)
        assertTrue(p.settle(known("Garden Shed", "PSK"), stays = false))
        assertTrue("the person's own again", enabled(shed))
        assertEquals(listOf("Brightside Home", "Garden Shed"), saved().sorted())
    }

    /** Android 8 and 9 without device owner: another app's network can't be switched off, nor on, and that ends the change all the same. */
    @Config(shadows = [OthersNetworks::class])
    @Test fun aNetworkAndroidWontSwitchOnDoesntKeepTheChangeOpen() {
        on("Brightside Home", home)
        assertTrue(p.settle(known("Garden Shed", "PSK"), stays = false))
        assertEquals(listOf("Brightside Home", "Garden Shed"), saved().sorted())
    }

    /** The panel's own setup saved it, not this app: Android refuses the password sent, but selects the network. */
    @Config(sdk = [29], shadows = [SavedByAnother::class])
    @Test fun aNetworkAnotherAppSavedIsJoinedWithThePasswordItHas() {
        SavedByAnother.refuses = true
        on("Brightside Home", home)
        var got: WifiProvisioner.Outcome? = null
        p.connect("Garden Shed", "correct horse") { got = it }
        assertEquals("selected", shed, shadowOf(wm).lastEnabledNetwork.first)
        on("Garden Shed", shed)
        idle(2_000)
        assertEquals("saved", (got as WifiProvisioner.Outcome.Connected).method)
        assertTrue("no suggestion left behind", SavedByAnother.suggested.isEmpty())
        assertEquals(listOf("Brightside Home", "Garden Shed"), saved().sorted())
    }

    @Config(sdk = [29], shadows = [SavedByAnother::class])
    @Test fun itSaysWhyWhenThatPasswordDoesntWork() {
        SavedByAnother.refuses = true
        on("Brightside Home", home)
        var got: WifiProvisioner.Outcome? = null
        p.connect("Garden Shed", "a new password") { got = it }
        on(null, -1) // off the old one, and never up on the new one
        idle(60_000)
        assertEquals(WifiProvisioner.KEPT_PASSWORD, (got as WifiProvisioner.Outcome.Failed).reason)
        assertEquals("on the way back", home, shadowOf(wm).lastEnabledNetwork.first)
        assertEquals("the person's own stays", listOf("Brightside Home", "Garden Shed"), saved().sorted())
    }

    /** Offline nothing is lost by a suggestion, and the new password may be the one that works. */
    @Config(sdk = [29], shadows = [SavedByAnother::class])
    @Test fun offlineTheNewPasswordIsSuggestedInstead() {
        SavedByAnother.refuses = true
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        shadowOf(cm).clearAllNetworks()
        on(null, -1)
        p.connect("Garden Shed", "a new password") {}
        assertEquals(1, SavedByAnother.suggested.size)
    }

    /**
     * The device was back by itself before the way back had anything to do. Android still prefers the network that was
     * selected last, for hours, until that one is switched off: only switching it on again leaves it preferred.
     */
    @Config(shadows = [Switched::class])
    @Test fun aNetworkThatWasSelectedLastIsNoLongerPreferredOnceSettled() {
        Switched.calls.clear()
        on("Brightside Home", home)
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", home), known("Garden Shed", "PSK")) {}
        assertTrue("already back: nothing switched", Switched.calls.isEmpty())
        assertTrue(p.settle(known("Garden Shed", "PSK"), stays = false))
        assertEquals(listOf("off $shed", "on $shed"), Switched.calls.filter { it.endsWith(" $shed") })
        assertTrue("the person's own again", enabled(shed))
    }

    @Test fun oneThatWasSwitchedOffBeforeStaysOff() {
        wm.disableNetwork(shed)
        on("Brightside Home", home)
        assertTrue(p.settle(WifiProvisioner.Before("Garden Shed", setOf("PSK"), off = setOf("Garden Shed")), stays = false))
        assertFalse(enabled(shed))
    }

    @Test fun alreadyOnTheOldNetworkSettlingForgets() {
        on("Brightside Home", home)
        var got: WifiProvisioner.Outcome? = null
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", home), new("Garden Shed")) { got = it }
        assertTrue("at once", got is WifiProvisioner.Outcome.Connected)
        assertTrue(p.settle(new("Garden Shed"), stays = false))
        assertEquals(listOf("Brightside Home"), saved())
    }

    /** Finding 8: the change's own entry goes, the person's of the same name stays. */
    @Test fun ofTwoNetworksWithOneNameOnlyTheNewOneIsForgotten() {
        val own = save("Garden Shed", open = true)
        on("Brightside Home", home)
        assertTrue(p.settle(known("Garden Shed", "OPEN"), stays = false))
        @Suppress("DEPRECATION")
        assertEquals(setOf(home, own), wm.configuredNetworks.map { it.networkId }.toSet())
    }

    /** Finding 8: an old id that belongs to the other entry of that name now isn't taken for it. */
    @Test fun theOldNetworkIsTheOneWithItsSecurity() {
        val open = save("Brightside Home", open = true)
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", open, "PSK"), new("Garden Shed")) {}
        assertEquals(home, shadowOf(wm).lastEnabledNetwork.first)
        on("Brightside Home", open)
        assertEquals("OPEN", p.onNetwork()?.security)
    }

    /** Finding 8: without knowing which, each gets its turn. */
    @Test fun eachNetworkOfThatNameIsTried() {
        val open = save("Brightside Home", open = true)
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", 77), new("Garden Shed")) {}
        val first = shadowOf(wm).lastEnabledNetwork.first
        on(null, -1)
        idle(9_000)
        assertEquals("time to come up", first, shadowOf(wm).lastEnabledNetwork.first)
        idle(2_000)
        assertEquals(setOf(home, open), setOf(first, shadowOf(wm).lastEnabledNetwork.first))
    }

    /** Finding 3: Android went to another network meanwhile. */
    @Test fun theOldNetworkIsSelectedAgainWhenAndroidPickedAnother() {
        val attic = save("Attic")
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", home), new("Garden Shed")) {}
        wm.enableNetwork(attic, true)
        on("Attic", attic)
        idle(11_000)
        assertEquals(home, shadowOf(wm).lastEnabledNetwork.first)
    }

    /** Finding 3: nothing is done while Wi-Fi is off, and all of it once it is on. */
    @Suppress("DEPRECATION")
    @Test fun wifiThatComesUpLateIsStillTakenBack() {
        wm.enableNetwork(shed, true)
        shadowOf(wm).setWifiState(WifiManager.WIFI_STATE_DISABLED)
        assertFalse(p.isWifiOn)
        assertFalse("nothing to settle yet", p.settle(new("Garden Shed"), stays = false))
        var got: WifiProvisioner.Outcome? = null
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", home), new("Garden Shed")) { got = it }
        idle(5_000)
        shadowOf(wm).setWifiState(WifiManager.WIFI_STATE_ENABLED)
        idle(1_000)
        assertFalse(enabled(shed))
        assertEquals(home, shadowOf(wm).lastEnabledNetwork.first)
        on("Brightside Home", home)
        idle(1_000)
        assertTrue(got is WifiProvisioner.Outcome.Connected)
    }

    /** Finding 7: joining a saved network without its password adds and changes nothing. */
    @Test fun aSavedNetworkIsJoinedWithItsSavedPassword() {
        on("Brightside Home", home)
        var got: WifiProvisioner.Outcome? = null
        p.useSaved(WifiProvisioner.OnNetwork("Garden Shed", -1)) { got = it }
        assertEquals(shed to true, shadowOf(wm).lastEnabledNetwork.let { it.first to it.second })
        assertEquals(listOf("Brightside Home", "Garden Shed"), saved().sorted())
        on("Garden Shed", shed)
        idle(1_000)
        assertTrue(got is WifiProvisioner.Outcome.Connected)
        @Suppress("DEPRECATION")
        assertEquals("\"correct horse\"", shadowOf(wm).getWifiConfiguration(shed).preSharedKey)
    }

    @Test fun anOldNetworkThatDoesntComeBackFailsOnce() {
        val got = ArrayList<WifiProvisioner.Outcome>()
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", home), known("Garden Shed", "PSK")) { got += it }
        // The old network never comes back. The shadow connects to what is selected, so it is put back each time.
        fun stay(ms: Long) = repeat((ms / 250).toInt()) { on("Garden Shed", shed); idle(250) }
        stay(29_000)
        assertTrue(got.isEmpty())
        stay(2_000)
        assertEquals(1, got.size)
        assertTrue(got.single() is WifiProvisioner.Outcome.Failed)
        idle(60_000)
        assertEquals(1, got.size)
    }

    @Test fun aNewJoinSupersedesTheWayBack() {
        val got = ArrayList<WifiProvisioner.Outcome>()
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", home), new("Garden Shed")) { got += it }
        p.connect("Attic", "battery staple") {}
        assertEquals("superseded", (got.single() as WifiProvisioner.Outcome.Failed).reason)
        idle(1_000)
        assertEquals(1, got.size)
    }

    /** Android still names the network the device is leaving: a join of that one must not be told it is there already. */
    @Test fun aJoinThatCutsAWayBackShortReallyJoins() {
        p.goBack(WifiProvisioner.OnNetwork("Brightside Home", home), known("Garden Shed", "PSK")) {}
        assertEquals(home, shadowOf(wm).lastEnabledNetwork.first)
        on("Garden Shed", shed)
        val got = ArrayList<WifiProvisioner.Outcome>()
        p.connect("Garden Shed", "correct horse") { got += it }
        assertTrue("not yet: $got", got.isEmpty())
        val id = shadowOf(wm).lastEnabledNetwork.first
        assertTrue("selected again", id != home)
        on("Garden Shed", id)
        idle(2_000)
        assertTrue(got.single() is WifiProvisioner.Outcome.Connected)
    }

    /** Finding 4: nothing saves a change picked up after a restart but this. */
    @Config(sdk = [23])
    @Test fun settlingSavesOnAndroid6() {
        assertTrue(p.settle(new("Garden Shed"), stays = true))
        assertTrue(shadowOf(wm).wasConfigurationSaved())
        assertEquals("both stay", listOf("Brightside Home", "Garden Shed"), saved().sorted())
    }

    /** Finding 4: another network's untested password holds every save until a restart, and that isn't a success. */
    @Config(sdk = [23])
    @Test fun aSaveThatIsHeldIsntReportedAsDone() {
        SaveGate.of(ctx).unconfirmed(99)
        assertFalse(p.settle(new("Garden Shed"), stays = true))
        assertFalse(shadowOf(wm).wasConfigurationSaved())
    }

    /** Finding 6: selecting one network switches the others off on Android 6. */
    @Config(sdk = [23])
    @Test fun settlingSwitchesTheOthersOnAgainOnAndroid6() {
        val attic = save("Attic")
        val cellar = save("Cellar")
        for (id in listOf(home, attic, cellar)) wm.disableNetwork(id)
        assertTrue(p.settle(WifiProvisioner.Before("Garden Shed", off = setOf("Cellar")), stays = true))
        assertTrue("so the panel can fall back to it", enabled(home))
        assertTrue(enabled(attic))
        assertFalse("it was off before", enabled(cellar))
    }

    @Test fun itForgetsASavedNetworkItIsntOn() {
        assertEquals("never the one it is on", listOf("Brightside Home"), p.savedElsewhere())
        assertEquals(WifiProvisioner.Forgot.DONE, p.forget("Brightside Home"))
        assertEquals(listOf("Garden Shed"), saved())
        assertTrue(p.savedElsewhere().isEmpty())
        assertEquals("gone already", WifiProvisioner.Forgot.DONE, p.forget("Brightside Home"))
        if (Compat.mustSaveNetworks) assertTrue("past a restart too", shadowOf(wm).wasConfigurationSaved())
    }

    @Test fun oneNameWithTwoKindsOfSecurityIsListedOnceAndForgottenWhole() {
        save("Attic"); save("Attic", open = true)
        assertEquals(listOf("Attic", "Brightside Home"), p.savedElsewhere().sorted())
        assertEquals(WifiProvisioner.Forgot.DONE, p.forget("Attic"))
        assertEquals(listOf("Brightside Home", "Garden Shed"), saved().sorted())
    }

    @Test fun itNeverForgetsTheNetworkItIsOnNorAnyWhileItCantTell() {
        assertEquals(WifiProvisioner.Forgot.IN_USE, p.forget("Garden Shed"))
        on(null, -1)
        assertTrue(p.savedElsewhere().isEmpty())
        assertEquals("on none now", WifiProvisioner.Forgot.UNKNOWN, p.forget("Brightside Home"))
        on("Garden Shed", 77)
        assertEquals("the list isn't all of it", WifiProvisioner.Forgot.UNKNOWN, p.forget("Brightside Home"))
        on("Garden Shed", shed)
        location(false)
        assertEquals("Android hides which it is on", WifiProvisioner.Forgot.UNKNOWN, p.forget("Brightside Home"))
        location(true)
        assertEquals(listOf("Brightside Home", "Garden Shed"), saved().sorted())
    }

    @Test fun nothingIsForgottenWhileItSelectsANetwork() {
        p.useSaved(WifiProvisioner.OnNetwork("Brightside Home", home)) {}
        assertEquals(WifiProvisioner.Forgot.BUSY, p.forget("Brightside Home"))
        p.cancel()
        assertEquals(2, saved().size)
    }

    @Config(shadows = [KeptByAndroid::class])
    @Test fun aNetworkAnotherAppSavedIsRefused() {
        assertEquals(WifiProvisioner.Forgot.REFUSED, p.forget("Brightside Home"))
        assertEquals(listOf("Brightside Home", "Garden Shed"), saved().sorted())
    }

    @Config(sdk = [23])
    @Test fun aForgetThatCantBeSavedSaysTheNetworkMayBeBack() {
        SaveGate.of(ctx).unconfirmed(99)
        assertEquals(WifiProvisioner.Forgot.UNTIL_RESTART, p.forget("Brightside Home"))
    }
}

/** A network another app saved: Android doesn't let this one forget it. */
@Implements(WifiManager::class)
class KeptByAndroid : ShadowWifiManager() {
    @Implementation
    override fun removeNetwork(netId: Int): Boolean = false
}

/** Networks another app saved: Android lets this one select them, not switch them on or off. */
@Implements(WifiManager::class)
class OthersNetworks : ShadowWifiManager() {
    @Implementation
    override fun enableNetwork(netId: Int, attemptConnect: Boolean): Boolean = attemptConnect && super.enableNetwork(netId, attemptConnect)

    @Implementation
    override fun disableNetwork(netId: Int): Boolean = false
}

/** Android 10's answers for networks another app saved: none is changed, and selecting one works though it says false. */
@Implements(WifiManager::class)
class SavedByAnother : ShadowWifiManager() {
    @Implementation
    override fun addNetwork(config: WifiConfiguration?): Int = if (refuses) -1 else super.addNetwork(config)

    @Implementation
    override fun enableNetwork(netId: Int, attemptConnect: Boolean): Boolean = super.enableNetwork(netId, attemptConnect) && !refuses

    @Implementation
    override fun addNetworkSuggestions(networkSuggestions: List<android.net.wifi.WifiNetworkSuggestion>): Int {
        suggested += networkSuggestions
        return WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS
    }

    companion object {
        var refuses = false
        val suggested = ArrayList<android.net.wifi.WifiNetworkSuggestion>()
    }
}

/** Writes down which networks were switched on and off, in order. */
@Implements(WifiManager::class)
class Switched : ShadowWifiManager() {
    @Implementation
    override fun enableNetwork(netId: Int, attemptConnect: Boolean): Boolean {
        calls += "on $netId"
        return super.enableNetwork(netId, attemptConnect)
    }

    @Implementation
    override fun disableNetwork(netId: Int): Boolean {
        calls += "off $netId"
        return super.disableNetwork(netId)
    }

    companion object { val calls = ArrayList<String>() }
}
