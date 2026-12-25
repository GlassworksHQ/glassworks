/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import android.content.Context
import android.content.ContextWrapper
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Looper
import dev.glassworks.auth.HttpPoster
import dev.glassworks.esphome.android.EspHomeMdns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLog
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * NsdManager's constructor waits for its channel to Android's NsdService (211-228 ms of the S1's cold start, on the
 * main thread, in KioskService.onCreate). Neither of its users asks Android for it on the thread that makes them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NsdOffMainTest {
    /** Records the thread of every NSD_SERVICE lookup, and answers none (the users cope with no mDNS). */
    private class Recording(base: Context) : ContextWrapper(base) {
        val threads: MutableList<String> = Collections.synchronizedList(ArrayList())
        val asked = CountDownLatch(1)
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? {
            if (name != Context.NSD_SERVICE) return super.getSystemService(name)
            threads += Thread.currentThread().name
            asked.countDown()
            return null
        }
    }

    private val noHttp = object : HttpPoster {
        override fun postForm(url: String, body: String) = -1 to ""
        override fun get(url: String, maxBytes: Int) = -1 to ""
    }

    @Test
    fun homeAssistantDiscoveryGetsNsdManagerOnItsOwnThread() {
        val ctx = Recording(RuntimeEnvironment.getApplication())
        assertEquals(Looper.getMainLooper().thread, Thread.currentThread())
        val d = HaDiscovery(ctx, noHttp) { _, _ -> }
        assertEquals("making it asks for nothing", emptyList<String>(), ctx.threads.toList())
        d.start()
        assertTrue("the browse asks for it", ctx.asked.await(5, TimeUnit.SECONDS))
        d.stop()
        assertEquals(listOf("ha-discovery"), ctx.threads.toList())
    }

    /** Android's mDNS client and Home Assistant's own connection don't know that it was stopped. The app went down with it. */
    @Test
    fun whatAnswersAfterItWasStoppedIsDropped() {
        val d = HaDiscovery(Recording(RuntimeEnvironment.getApplication()), noHttp) { _, _ -> }
        d.start()
        d.stop()
        d.onApiHello("Home Assistant 2026.12.0", java.net.InetAddress.getByName("192.0.2.10"))
        d.findAgain()
        d.stop()
    }

    /** Android's mDNS client that finds one service, and answers about it only when told to: after the search was stopped. */
    @Implements(NsdManager::class)
    class LateNsd {
        @Implementation protected fun discoverServices(type: String, protocol: Int, listener: NsdManager.DiscoveryListener) {
            listener.onServiceFound(NsdServiceInfo().apply { serviceName = "Maple Street"; serviceType = type })
        }
        @Implementation protected fun resolveService(info: NsdServiceInfo, listener: NsdManager.ResolveListener) { resolving += info to listener }
        @Implementation protected fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener) = Unit
        companion object { val resolving = LinkedBlockingQueue<Pair<NsdServiceInfo, NsdManager.ResolveListener>>() }
    }

    @Test
    @Config(shadows = [LateNsd::class])
    fun anAddressThatComesAfterItWasStoppedIsDropped() {
        LateNsd.resolving.clear()
        val nsd = Shadow.newInstanceOf(NsdManager::class.java)
        val ctx = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = if (name == Context.NSD_SERVICE) nsd else super.getSystemService(name)
        }
        ShadowLog.clear()
        val d = HaDiscovery(ctx, noHttp, found = {}) { _, _ -> }
        d.start()
        val (info, listener) = LateNsd.resolving.poll(5, TimeUnit.SECONDS)!!
        d.stop()
        listener.onServiceResolved(info) // on Android's own thread: what this throws ends the app
        listener.onResolveFailed(info, 0)
        assertFalse("a phone's log names no home", ShadowLog.getLogs().any { "Maple" in it.msg })
    }

    @Test
    fun theEspHomeAdvertiserAsksForNothingUntilItStarts() {
        val ctx = Recording(RuntimeEnvironment.getApplication())
        val mdns = EspHomeMdns(ctx, board = "test")
        mdns.stop() // not advertising: nothing to ask for
        assertEquals(emptyList<String>(), ctx.threads.toList())
    }
}
