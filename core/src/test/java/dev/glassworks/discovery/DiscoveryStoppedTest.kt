/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import android.app.Application
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HttpPoster
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** [HaDiscovery] on a screen someone closes while it looks, and what it tells the log there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DiscoveryStoppedTest {
    private val app = RuntimeEnvironment.getApplication()
    private val nsd = shadowOf(app.getSystemService(NsdManager::class.java))
    private val homeAssistant = object : HttpPoster {
        override fun postForm(url: String, body: String) = -1 to ""
        override fun get(url: String, maxBytes: Int) = 200 to """{"name":"Home Assistant"}"""
    }
    private val service = NsdServiceInfo().apply {
        serviceName = "Harbour House"
        serviceType = HaUrls.SERVICE_TYPE
        port = 8123
        @Suppress("DEPRECATION")
        host = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 10))
        setAttribute("location_name", "Harbour House")
    }

    private fun <T> await(what: String, get: () -> T?): T {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) { get()?.let { return it }; assertTrue(what, System.nanoTime() < end); Thread.sleep(5) }
    }

    private fun listener() = await("a browse") { nsd.getDiscoveryListeners(HaUrls.SERVICE_TYPE)?.firstOrNull() }
    private fun resolver() = await("a resolve") { nsd.getResolveListeners(service)?.firstOrNull() }

    /** "Use as an app instead" has just forgotten what was found: a question that was on its way may not bring it back. */
    @Test fun whatItWasAskingAsItStoppedIsNotStored() {
        val asked = java.util.concurrent.CountDownLatch(1)
        val answer = java.util.concurrent.CountDownLatch(1)
        val changed = LinkedBlockingQueue<String>()
        val slow = object : HttpPoster by homeAssistant {
            override fun getOrThrow(url: String, maxBytes: Int): Pair<Int, String> {
                asked.countDown()
                answer.await(10, TimeUnit.SECONDS)
                return homeAssistant.get(url, maxBytes)
            }
        }
        val d = HaDiscovery(app, slow) { url, _ -> changed += url }
        d.setManual("http://192.0.2.10:8123") { _, _ -> }
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        d.stopForGood()
        answer.countDown()
        assertNull(changed.poll(300, TimeUnit.MILLISECONDS))
        org.junit.Assert.assertEquals("", dev.glassworks.KioskPrefs(app).haUrl)
    }

    /** Android's callbacks come on a thread of its own: one that throws there ends the app. */
    private fun lateCallbacks(d: HaDiscovery) {
        d.start()
        val browse = listener()
        browse.onServiceFound(service)
        val resolve = resolver()
        d.stop()
        browse.onServiceFound(service)
        browse.onStartDiscoveryFailed(HaUrls.SERVICE_TYPE, 0)
        resolve.onResolveFailed(service, 3)
        resolve.onServiceResolved(service)
    }

    @Test fun whatAndroidStillSaysAfterItStoppedEndsNothing() {
        val found = LinkedBlockingQueue<HaDiscovery.Found>()
        lateCallbacks(HaDiscovery(app, homeAssistant, found = { found += it }) { _, _ -> })
        assertNull("and nobody hears of it", found.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test fun norOnAWallPanel() {
        lateCallbacks(HaDiscovery(app, homeAssistant) { _, _ -> })
        assertEquals("", KioskPrefs(app).haUrl)
    }

    /** Its minute isn't waited for: every look on a phone makes one of these. */
    @Test fun itsThreadEndsWithIt() {
        val d = HaDiscovery(app, homeAssistant, found = {}) { _, _ -> }
        val exec = HaDiscovery::class.java.getDeclaredField("exec").apply { isAccessible = true }.get(d) as java.util.concurrent.ScheduledThreadPoolExecutor
        d.start()
        listener()
        await("the end of its minute") { exec.queue.singleOrNull() }
        d.stop()
        assertTrue(exec.awaitTermination(10, TimeUnit.SECONDS))
    }

    /** Someone picks a home on a phone that has one already: #4358's choice is a wall panel's. */
    @Test fun theFinderOnlyTellsAndChoosesNothing() {
        dev.glassworks.testing.FakeAndroidKeyStore.install()
        try {
            app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
            val prefs = KioskPrefs(app)
            prefs.setHaUrl("http://192.0.2.20:8123", "manual", "id-mine") // typed: a panel wouldn't look any further
            prefs.auth = dev.glassworks.auth.StoredAuth("http://192.0.2.20:8123", "http://192.0.2.20:8123/glassworks/", "made-up")
            val before = prefs.homes!!.all
            val found = LinkedBlockingQueue<HaDiscovery.Found>()
            val changed = LinkedBlockingQueue<String>()
            val d = HaDiscovery(app, homeAssistant, found = { found += it }) { url, _ -> changed += url }
            service.at(192, 168, 1, 20) // one on this network
            d.start()
            listener().onServiceFound(service)
            resolver().onServiceResolved(service)
            assertEquals(HaDiscovery.Found("Harbour House", "http://192.168.1.20:8123"), found.poll(10, TimeUnit.SECONDS))
            assertNull(d.other)
            assertTrue(changed.isEmpty())
            assertEquals(before, prefs.homes!!.all)
            d.stop()
        } finally {
            app.getSharedPreferences("kiosk", 0).edit().clear().commit()
            app.getSharedPreferences("homes", 0).edit().clear().commit()
            dev.glassworks.testing.FakeAndroidKeyStore.uninstall()
        }
    }

    @Test fun onAPhoneTheLogNamesNoHomeAndNoAddress() {
        val found = LinkedBlockingQueue<HaDiscovery.Found>()
        service.at(192, 168, 1, 20)
        val d = HaDiscovery(app, homeAssistant, found = { found += it }) { _, _ -> }
        d.start()
        listener().onServiceFound(service)
        resolver().onServiceResolved(service)
        assertEquals(HaDiscovery.Found("Harbour House", "http://192.168.1.20:8123"), found.poll(10, TimeUnit.SECONDS))
        d.check(listOf("http://192.168.1.21:8123")) { it, _ -> found += HaDiscovery.Found("", it!!) }
        assertEquals("http://192.168.1.21:8123", found.poll(10, TimeUnit.SECONDS)?.url)
        d.stop()
        val said = ShadowLog.getLogsForTag("Glassworks.Discovery").joinToString("\n") { it.msg }
        assertTrue("it still says what it did: $said", "200" in said)
        assertFalse(said, "Harbour" in said || "192.168" in said)
    }

    @Suppress("DEPRECATION") private fun NsdServiceInfo.at(vararg ip: Int) { host = InetAddress.getByAddress(ip.map { it.toByte() }.toByteArray()) }

    /** Home Assistant announces its address on the internet, when it has one, before the one on this network. */
    @Test fun aFoundHomeNeverLeadsToPlainHttpOnTheInternet() {
        fun found(announced: String): String? {
            val found = LinkedBlockingQueue<HaDiscovery.Found>()
            service.at(192, 168, 1, 20)
            service.setAttribute("base_url", announced)
            val d = HaDiscovery(app, homeAssistant, found = { found += it }) { _, _ -> }
            d.start()
            listener().onServiceFound(service)
            resolver().onServiceResolved(service)
            return found.poll(10, TimeUnit.SECONDS)?.url.also { d.stop(); Thread.sleep(100) }
        }
        assertEquals("http://192.168.1.20:8123", found("http://myhouse.example:8123"))
    }

    @Test fun norToAnAddressThatsPublic() {
        val found = LinkedBlockingQueue<HaDiscovery.Found>()
        val d = HaDiscovery(app, homeAssistant, found = { found += it }) { _, _ -> } // at 192.0.2.10, with nothing else to try
        d.start()
        listener().onServiceFound(service)
        resolver().onServiceResolved(service)
        assertNull(found.poll(500, TimeUnit.MILLISECONDS))
        d.stop()
    }

    @Test fun overHttpsItMay() {
        val found = LinkedBlockingQueue<HaDiscovery.Found>()
        service.setAttribute("base_url", "https://myhouse.example")
        val d = HaDiscovery(app, homeAssistant, found = { found += it }) { _, _ -> }
        d.start()
        listener().onServiceFound(service)
        resolver().onServiceResolved(service)
        assertEquals("https://myhouse.example", found.poll(10, TimeUnit.SECONDS)?.url)
        d.stop()
    }

    @Test fun thePanelLogsProbeResultsWithoutNamesOrAddresses() {
        val stored = LinkedBlockingQueue<String>()
        val d = HaDiscovery(app, homeAssistant) { url, _ -> stored += url }
        d.start()
        listener().onServiceFound(service)
        resolver().onServiceResolved(service)
        assertEquals("http://192.0.2.10:8123", stored.poll(10, TimeUnit.SECONDS))
        d.check(listOf("https://homeassistant.local")) { url, _ -> stored += url!! }
        assertEquals("https://homeassistant.local", stored.poll(10, TimeUnit.SECONDS))
        d.stop()
        val said = ShadowLog.getLogsForTag("Glassworks.Discovery").map { it.msg }
        assertFalse(said.toString(), said.any { "Harbour" in it || "192.0.2." in it || "homeassistant.local" in it || "://" in it })
        for (kind in listOf("mdns HTTP", "manual HTTPS")) {
            assertTrue(said.toString(), said.any { it.matches(Regex("probe $kind -> 200 OK in [0-9]+ ms")) })
        }
    }
}
