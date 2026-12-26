/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import dev.glassworks.KioskPrefs
import dev.glassworks.settings.PinLock.Check
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The settings PIN itself: what it stores, how it limits wrong tries, and who may set it. Made-up PINs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class)
class PinLockTest {
    private val app = RuntimeEnvironment.getApplication()
    private val store: SharedPreferences = app.getSharedPreferences("kiosk", Context.MODE_PRIVATE)
    private var uptime = 1_000_000L
    private val log = ArrayList<String>()
    private var wayBack = true

    /** The app's lock, as each start of the app makes it. */
    private var home: String? = "http://homeassistant.local:8123"
    private fun lock() = PinLock(store, { wayBack }, { home }, { log += it }, { uptime })

    @Test fun offUntilSetThenOnlyTheRightPinPasses() {
        val l = lock()
        assertFalse(l.isSet)
        assertNull(l.id)
        assertEquals("nothing to ask", Check.Ok, l.check(""))
        assertNull(l.set("2580"))
        assertTrue(l.isSet)
        assertEquals(Check.Wrong(4), l.check("2581"))
        assertEquals(Check.Wrong(3), l.check("25800"))
        assertEquals(Check.Ok, l.check("2580"))
        val first = l.id
        assertNull(l.set("13579246"))
        assertNotEquals("another PIN", first, l.id)
        assertEquals("the old one no longer passes", Check.Wrong(4), l.check("2580"))
        assertEquals(Check.Ok, l.check("13579246"))
        assertNull(l.clear())
        assertFalse(l.isSet)
        assertEquals(Check.Ok, l.check("1"))
    }

    @Test fun aPinIsFourToEightPlainDigits() {
        val l = lock()
        for (bad in listOf("", "123", "123456789", "12a4", "12 4", "-1234", "١٢٣٤")) assertEquals(bad, "Use 4 to 8 digits.", l.set(bad))
        assertFalse(l.isSet)
        assertNull(l.set("0000"))
        assertNull(l.set("00000000"))
    }

    @Test fun onlyASaltedSlowHashIsStored() {
        val l = lock()
        l.set("86427531")
        val one = store.getString(PinLock.PIN, null)!!
        assertFalse(store.all.toString().contains("86427531"))
        assertTrue("slow on purpose: $one", one.substringBefore(':').toInt() >= 10_000)
        l.set("86427531")
        assertNotEquals("its own salt each time", one, store.getString(PinLock.PIN, null))
    }

    @Test fun wrongTriesWaitLongerAndLonger() {
        val l = lock()
        l.set("2580")
        repeat(4) { assertEquals(Check.Wrong(4 - it), l.check("1111")) }
        for (s in listOf(30L, 60L, 300L, 900L, 900L)) {
            assertEquals(Check.Wait(s * 1000), l.check("1111"))
            uptime += s * 1000 - 1
            assertEquals("not even the right one", Check.Wait(1), l.check("2580"))
            uptime += 1
            assertEquals(0L, l.waitMs())
        }
        assertEquals("a try during a wait isn't counted, and the right PIN clears them", Check.Ok, l.check("2580"))
        assertEquals(Check.Wrong(4), l.check("1111"))
    }

    @Test fun theWaitOutlivesTheAppAndTheDevice() {
        lock().run { set("2580"); repeat(6) { check("1111"); if (it == 4) uptime += 30_000 } }
        assertEquals("the app started again", 60_000L, lock().waitMs())
        uptime += 20_000
        assertEquals(40_000L, lock().waitMs())
        uptime = 5_000 // the device started again: its clock did too, and how long it was off isn't known
        val l = lock()
        assertEquals("never shorter for it", 55_000L, l.waitMs())
        assertEquals(Check.Wait(55_000), l.check("2580"))
        uptime = 60_000
        assertEquals(0L, l.waitMs())
        assertEquals("one more wrong one waits longer still", Check.Wait(300_000), l.check("1111"))
    }

    @Test fun fewerThanFiveWrongTriesAreRememberedToo() {
        lock().run { set("2580"); repeat(4) { check("1111") } }
        uptime = 1
        assertEquals(Check.Wait(30_000), lock().check("1111"))
    }

    @Test fun settingOrClearingItForgetsTheWrongTries() {
        val l = lock()
        l.set("2580")
        repeat(5) { l.check("1111") }
        assertNull(l.set("1470", "Alex"))
        assertEquals(Check.Ok, l.check("1470"))
        repeat(5) { l.check("1111") }
        assertNull(l.clear("Alex"))
        assertNull(l.set("2580"))
        assertEquals(Check.Ok, l.check("2580"))
    }

    @Test fun noPinWithoutAWayBack() {
        wayBack = false
        val l = lock()
        assertNotNull(l.set("2580"))
        assertFalse(l.isSet)
        wayBack = true
        l.set("2580")
        wayBack = false
        assertNull("one that's set can still change", l.set("1470"))
        assertNull("and go", l.clear())
    }

    @Test fun aDamagedOneStaysLockedUntilCleared() {
        store.edit().putString(PinLock.PIN, "nonsense").commit()
        val l = lock()
        assertTrue(l.isSet)
        assertEquals(Check.Wrong(4), l.check(""))
        assertNull(l.clear("Alex"))
        assertEquals(Check.Ok, l.check(""))
    }

    @Test fun theLogSaysWhoNeverThePin() {
        val l = lock()
        l.set("2580")
        l.set("1470", "Alex")
        repeat(5) { l.check("9632") }
        l.clear("Alex")
        l.clear("Alex") // nothing to turn off
        assertEquals("The settings PIN was set by someone at the panel", log[0])
        assertEquals("The settings PIN was changed by Alex", log[1])
        assertEquals("Wrong settings PIN, 5 in a row: the next try waits 30 s", log[6])
        assertEquals("The settings PIN was turned off by Alex", log[7])
        assertEquals(8, log.size)
        assertFalse(log.any { l -> listOf("2580", "1470", "9632").any { it in l } })
    }

    @Test fun aFactoryResetClearsIt() {
        val prefs = KioskPrefs(app)
        lock().run { set("2580"); repeat(5) { check("1111") } }
        assertTrue(prefs.resetSettings())
        val l = lock()
        assertFalse(l.isSet)
        assertEquals(0L, l.waitMs())
    }

    /** A panel Home Assistant hasn't added takes setup from a computer: with a PIN, only once it's allowed again. */
    @Test fun setupOverTheNetworkIsNoWayAroundIt() {
        val prefs = KioskPrefs(app)
        assertFalse(prefs.haSeen)
        assertTrue(prefs.lanPairingOpen)
        assertFalse("without a PIN, setup changes everything", prefs.lanSetupLimited)
        lock().set("2580")
        assertFalse(prefs.lanPairingOpen)
        prefs.armLanSetup()
        assertTrue("allowed from Home Assistant or a setup page: Wi-Fi only", prefs.lanPairingOpen && prefs.lanSetupArmed && prefs.lanSetupLimited)
        prefs.armLanSetupFully()
        assertTrue(prefs.lanPairingOpen)
        assertFalse("allowed from the menu: everything", prefs.lanSetupLimited)
        prefs.closeLanSetup()
        assertTrue(!prefs.lanPairingOpen && prefs.lanSetupLimited)
        lock().clear()
        assertTrue(prefs.lanPairingOpen && !prefs.lanSetupLimited)
    }

    /** A panel without its own clock starts years ago after a power cut: a window from before is over, not years long. */
    @Test fun aClockThatWentBackOpensNoOldWindow() {
        val prefs = KioskPrefs(app)
        lock().set("2580")
        val later = System.currentTimeMillis() + 365L * 24 * 3600 * 1000
        store.edit().putLong("lan_setup_until", later).putLong("lan_setup_settings_until", later).commit()
        assertTrue(!prefs.lanPairingOpen && !prefs.lanSetupArmed && prefs.lanSetupLimited)
        assertEquals(0L, prefs.lanSetupUntil)
    }

    /** Its administrators get past the PIN, so another Home Assistant's must not. */
    @Test fun itRemembersTheHomeAssistantItWasSetWith() {
        val l = lock()
        assertTrue("no PIN, nothing to get past", l.trustsHome())
        l.set("2580")
        assertTrue(l.trustsHome())
        for (other in listOf("http://192.0.2.66:8123", "https://homeassistant.local:8123", null)) { home = other; assertFalse("$other", lock().trustsHome()) }
        home = "http://homeassistant.local:8123"
        assertTrue("back at its old address", lock().trustsHome())
        home = "http://192.0.2.10:8123"
        l.trustHome()
        assertTrue("changed by someone past the PIN", lock().trustsHome())
        home = "http://192.0.2.11:8123"
        l.set("1470")
        assertTrue("and with a new PIN", lock().trustsHome())
        home = "http://192.0.2.12:8123"
        l.clear()
        assertTrue(lock().trustsHome())
    }

    @Test fun locksWifiSetupOnlyWithPinAndTouch() {
        val l = lock()
        assertFalse(l.locksWifiSetup(dev.glassworks.frame.Input.TOUCH))
        assertFalse(l.locksWifiSetup(dev.glassworks.frame.Input.NONE))
        l.set("2580")
        assertTrue(l.locksWifiSetup(dev.glassworks.frame.Input.TOUCH))
        assertFalse("touchless panels have no keypad to unlock Wi-Fi setup", l.locksWifiSetup(dev.glassworks.frame.Input.NONE))
        l.clear()
        assertFalse(l.locksWifiSetup(dev.glassworks.frame.Input.TOUCH))
    }
}
