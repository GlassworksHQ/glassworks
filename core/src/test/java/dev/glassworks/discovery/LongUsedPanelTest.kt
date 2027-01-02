/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import android.app.Application
import android.content.Context
import android.os.SystemClock
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.StoredAuth
import dev.glassworks.testing.FakeAndroidKeyStore
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/**
 * The first starts of this version on a panel somebody has used for months: its settings are the ones an older version wrote,
 * without what is remembered since. Nothing is cleared and nothing asked for that, whatever Home Assistant does meanwhile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LongUsedPanelTest {
    private val app = RuntimeEnvironment.getApplication()
    private val sp get() = app.getSharedPreferences("kiosk", Context.MODE_PRIVATE)
    private val key = ByteArray(32) { (it + 9).toByte() }
    private val up = Collections.synchronizedSet(HashSet<String>())
    private val http = object : HttpPoster {
        override fun postForm(url: String, body: String) = -1 to ""
        override fun get(url: String, maxBytes: Int): Pair<Int, String> =
            if (url.removeSuffix("/manifest.json") in up) 200 to """{"name":"Home Assistant"}""" else -1 to ""
    }

    @Before fun setUp() = FakeAndroidKeyStore.install()
    @After fun tearDown() { runCatching { KioskPrefs(app).auth = null }; FakeAndroidKeyStore.uninstall() }

    /** What an older version left. [id]: one from the last weeks knew Home Assistant's id. [typed]: the address was typed. */
    private fun longUsed(id: String?, typed: Boolean, signedIn: Boolean) {
        sp.edit().clear().commit()
        val p = KioskPrefs(app)
        if (typed) sp.edit().putString(KioskPrefs.KEY_URL, "$HOME/wall/0").commit()
        else sp.edit().putString("ha_url", HOME).putString("ha_url_source", "mdns").putString("ha_url_id", id).commit()
        p.noiseKeyStore.save(key)
        sp.edit().putBoolean("api_encryption", true).putBoolean(KioskPrefs.KEY_HA_SEEN, true).commit()
        p.auth = if (signedIn) StoredAuth(HOME, "http://192.0.2.41:8099/", "made-up") else null
    }

    private fun assertUntouched(why: String) {
        val p = KioskPrefs(app)
        assertTrue(why, p.haSeen && p.apiEncryption)
        assertArrayEquals(why, key, p.effectiveApiKey())
        assertFalse(why, p.placeEnded)
        assertNull("$why: nothing is asked", p.leftHomeToAsk())
    }

    private fun eachKind(run: (why: String, moved: HaService) -> Unit) {
        for (id in listOf("id-home", null)) for (typed in listOf(false, true)) for (signedIn in listOf(false, true)) {
            longUsed(id, typed, signedIn)
            run("id $id, typed $typed, signed in $signedIn", HaService("id-home", "Brightside", listOf(MOVED)))
        }
    }

    private fun start(vararg heard: HaService) = HaDiscovery(app, http, againMs = 0) { _, _ -> }.run { heard.forEach(::onService); stop() }

    @Test fun itsHomeIsThere() = eachKind { why, _ ->
        up.clear(); up += HOME
        repeat(2) { start(HaService("id-home", "Brightside", listOf(HOME))) }
        assertUntouched(why)
    }

    @Test fun itsHomeIsDownAtTheFirstStart() = eachKind { why, _ ->
        up.clear()
        repeat(2) { start() }
        start(HaService("id-home", "Brightside", listOf(HOME))) // announced, and doesn't answer yet
        assertUntouched(why)
        up += HOME
        start(HaService("id-home", "Brightside", listOf(HOME)))
        assertUntouched("$why, back")
    }

    @Test fun itsHomeHasANewAddressAtTheFirstStart() = eachKind { why, moved ->
        up.clear(); up += MOVED
        start(moved)
        assertUntouched(why)
        // Home Assistant comes back to the panel with its key, from where the panel found it
        HomeMoves(KioskPrefs(app)).heldBy(InetAddress.getByName("192.0.2.12"))
        ShadowSystemClock.advanceBy(KioskPrefs.PROOF_MS, TimeUnit.MILLISECONDS)
        assertUntouched("$why, later")
        assertNull(why, KioskPrefs(app).leftHome)
    }

    /** Both at once: down at the first start, and at a new address when it comes back. */
    @Test fun itsHomeIsDownAndComesBackAtANewAddress() = eachKind { why, moved ->
        up.clear()
        start()
        up += MOVED
        start(moved)
        HomeMoves(KioskPrefs(app)).heldBy(InetAddress.getByName("192.0.2.12"))
        ShadowSystemClock.advanceBy(KioskPrefs.PROOF_MS, TimeUnit.MILLISECONDS)
        assertUntouched(why)
    }

    /** Nobody with the key comes from there: then it may be another home, and somebody is asked. Nothing ends by itself. */
    @Test fun withoutAnyProofItAsksAfterAWhile() {
        longUsed(id = null, typed = false, signedIn = false)
        up += MOVED
        start(HaService("id-other", "Lakeview", listOf(MOVED)))
        HomeMoves(KioskPrefs(app)).heldBy(InetAddress.getByName("192.0.2.10"))
        assertUntouched("the one with the key is somewhere else")
        assertNull(KioskPrefs(app).leftHomeToAsk(SystemClock.elapsedRealtime() + KioskPrefs.PROOF_MS - 1))
        ShadowSystemClock.advanceBy(KioskPrefs.PROOF_MS, TimeUnit.MILLISECONDS)
        assertNotNull(KioskPrefs(app).leftHomeToAsk())
        assertArrayEquals(key, KioskPrefs(app).effectiveApiKey())
    }

    /** Without a key nothing would end, so there's nothing to ask either. */
    @Test fun aPanelWithoutAKeyIsNeverAsked() {
        longUsed(id = null, typed = false, signedIn = false)
        sp.edit().remove("api_key").putBoolean("api_encryption", false).commit()
        up += MOVED
        start(HaService("id-home", "Brightside", listOf(MOVED)))
        ShadowSystemClock.advanceBy(KioskPrefs.PROOF_MS, TimeUnit.MILLISECONDS)
        assertNull(KioskPrefs(app).leftHomeToAsk())
        assertEquals(MOVED, KioskPrefs(app).haUrl)
        assertTrue(KioskPrefs(app).haSeen)
    }

    private companion object {
        const val HOME = "http://192.0.2.10:8123"
        const val MOVED = "http://192.0.2.12:8123"
    }
}
