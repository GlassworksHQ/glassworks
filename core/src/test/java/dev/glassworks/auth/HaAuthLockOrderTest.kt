/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardCompatibility
import dev.glassworks.dashboard.DashboardPlanner
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.pocket.HomesMove
import dev.glassworks.testing.AuthThread
import dev.glassworks.web.finishPageWrites
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Real-thread lock-order tests between [HaAuth.homeLock], [DashboardCompatibility], [Dashboards] listeners,
 * and worker-thread main-looper posts (#4829).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HaAuthLockOrderTest {
    private lateinit var context: Context
    private lateinit var prefs: KioskPrefs
    private lateinit var realHttp: HttpPoster
    private var realDashboards: ((String, String) -> List<Dashboard>?)? = null
    private lateinit var realPostMain: (() -> Unit) -> Unit
    private lateinit var realNetwork: (Context) -> HomeNetwork
    private var realPlanner: DashboardPlanner? = null

    private val homeLockField = HaAuth::class.java.getDeclaredField("homeLock").apply { isAccessible = true }
    private val checksField = DashboardCompatibility::class.java.getDeclaredField("checks").apply { isAccessible = true }
    private val httpField = HaAuth::class.java.getDeclaredField("http").apply { isAccessible = true }
    private val dashboardsFetchedField = HaAuth::class.java.getDeclaredField("dashboardsFetchedFor").apply { isAccessible = true }

    private fun homeLock(): Any = homeLockField.get(HaAuth)!!
    private fun checksMonitor(): Any = checksField.get(DashboardCompatibility)!!

    @Before fun setUp() {
        AuthThread.renew()
        context = RuntimeEnvironment.getApplication()
        realHttp = httpField.get(HaAuth) as HttpPoster
        realDashboards = HaAuth.dashboardClient
        realPostMain = HaAuth.postMain
        realNetwork = HomeNetwork.read
        realPlanner = DashboardCompatibility.planner
        HomeNetwork.read = { HomeNetwork(any = true, local = true, look = "test-net", which = 1L) }
        prefs = KioskPrefs(context)
        HaAuth.init(context)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
        @Suppress("UNCHECKED_CAST")
        (dashboardsFetchedField.get(HaAuth) as java.util.concurrent.atomic.AtomicReference<StoredAuth?>).set(null)
        DashboardCompatibility.clear()
        Dashboards.clear()
    }

    @After fun tearDown() {
        DashboardCompatibility.clear()
        val drained = CountDownLatch(1)
        HaAuth.accessToken(force = false) { drained.countDown() }
        drained.await(5, TimeUnit.SECONDS)
        httpField.set(HaAuth, realHttp)
        HaAuth.dashboardClient = realDashboards
        HaAuth.postMain = realPostMain
        HomeNetwork.read = realNetwork
        DashboardCompatibility.planner = realPlanner
        Dashboards.clear()
        dev.glassworks.web.HaPageData.space = ""
        context.getSharedPreferences("kiosk", 0).edit().remove("pocket").commit()
        finishPageWrites()
    }

    @Test fun compatibilityChecksAndHomeSwitchOrSignOutNeverDeadlockInEitherOrder() {
        val base = "https://192.0.2.10:8123"
        prefs.setHaUrl(base, "manual")
        prefs.auth = StoredAuth(base, PanelSignIn.clientId(base), "rt-1")
        assertTrue(HomesMove.toPocket(prefs))
        val homes = prefs.homes!!
        val home1 = homes.current!!.id
        val home2 = homes.add("https://192.0.2.11:8123", "manual", signIn = StoredAuth("https://192.0.2.11:8123", "https://192.0.2.11:8123/glassworks/", "rt-2"))!!.id
        DashboardCompatibility.planner = DashboardPlanner { _, _, _, _, _ -> 0 }
        httpField.set(HaAuth, object : HttpPoster {
            override fun postForm(url: String, body: String) = 200 to """{"access_token":"tok","expires_in":1800}"""
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })

        // Order 1: DashboardCompatibility.results() calls HaAuth.checkDashboards() -> homeLock while another thread holds checks monitor
        // and calls HaAuth.openHome() (which clears DashboardCompatibility only AFTER releasing homeLock).
        val holdingChecks = CountDownLatch(1)
        val openHomeBlocked = CountDownLatch(1)
        val openHomeDone = CountDownLatch(1)
        val homeLockFreeDuringClear = CountDownLatch(1)
        val openHomeReachedMonitor = java.util.concurrent.atomic.AtomicBoolean(false)
        val homeLockFreeOk = java.util.concurrent.atomic.AtomicBoolean(false)

        val holder = Thread {
            synchronized(checksMonitor()) {
                holdingChecks.countDown()
                if (openHomeBlocked.await(5, TimeUnit.SECONDS)) {
                    // While checksMonitor is held and openHome is blocked on checksMonitor in DashboardCompatibility.clear(),
                    // homeLock MUST NOT be held.
                    val probe = Thread { synchronized(homeLock()) { homeLockFreeDuringClear.countDown() } }.apply { isDaemon = true; start() }
                    homeLockFreeOk.set(homeLockFreeDuringClear.await(2, TimeUnit.SECONDS))
                    probe.join(2_000)
                }
            }
        }.apply { isDaemon = true; start() }

        val switcher = Thread {
            if (holdingChecks.await(5, TimeUnit.SECONDS)) {
                val t = Thread { HaAuth.openHome(home2); openHomeDone.countDown() }.apply { isDaemon = true; start() }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (t.state != Thread.State.BLOCKED && openHomeDone.count > 0 && System.nanoTime() < deadline) Thread.sleep(5)
                openHomeReachedMonitor.set(t.state == Thread.State.BLOCKED && openHomeDone.count > 0)
                openHomeBlocked.countDown()
                t.join(5_000)
            }
        }.apply { isDaemon = true; start() }

        assertTrue("openHome must complete once checksMonitor is released", openHomeDone.await(5, TimeUnit.SECONDS))
        holder.join(2_000); switcher.join(2_000)
        assertTrue("openHome must actually block on CompatibilityChecks monitor before probe runs", openHomeReachedMonitor.get())
        assertTrue("openHome must release homeLock before acquiring CompatibilityChecks monitor", homeLockFreeOk.get())

        // Order 2: Thread A holds homeLock while Thread B runs DashboardCompatibility.results(dashboards).
        // Because results() releases checksMonitor before calling request -> HaAuth.checkDashboards -> homeLock,
        // a third thread calling DashboardCompatibility.clear() completes immediately while Thread B waits on homeLock.
        HaAuth.openHome(home1)
        val holdingHome = CountDownLatch(1)
        val resultsBlocked = CountDownLatch(1)
        val clearFinished = CountDownLatch(1)
        val resultsFinished = CountDownLatch(1)
        val resultsReachedHomeLock = java.util.concurrent.atomic.AtomicBoolean(false)
        val clearFinishedOk = java.util.concurrent.atomic.AtomicBoolean(false)
        val dashboards = listOf(Dashboard("work-room", "Room"))

        val homeHolder = Thread {
            synchronized(homeLock()) {
                holdingHome.countDown()
                clearFinishedOk.set(clearFinished.await(3, TimeUnit.SECONDS))
            }
        }.apply { isDaemon = true; start() }

        val resultsThread = Thread {
            if (holdingHome.await(5, TimeUnit.SECONDS)) {
                DashboardCompatibility.results(dashboards)
                resultsFinished.countDown()
            }
        }.apply { isDaemon = true; start() }

        val clearer = Thread {
            if (holdingHome.await(5, TimeUnit.SECONDS)) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (resultsThread.state != Thread.State.BLOCKED && resultsFinished.count > 0 && System.nanoTime() < deadline) Thread.sleep(5)
                resultsReachedHomeLock.set(resultsThread.state == Thread.State.BLOCKED && resultsFinished.count > 0)
                resultsBlocked.countDown()
                DashboardCompatibility.clear()
                clearFinished.countDown()
            }
        }.apply { isDaemon = true; start() }

        assertTrue("results() must finish once homeLock is released", resultsFinished.await(5, TimeUnit.SECONDS))
        homeHolder.join(2_000); resultsThread.join(2_000); clearer.join(2_000)
        assertTrue("results() must actually block on homeLock before clear() runs", resultsReachedHomeLock.get())
        assertTrue("DashboardCompatibility.clear() must not block while results() waits on homeLock", clearFinishedOk.get())
    }

    @Test fun workerNeverPostsOrCallsDashboardListenersWhileHoldingHomeLock() {
        val base = "https://192.0.2.10:8123"
        prefs.setHaUrl(base, "manual")
        prefs.auth = StoredAuth(base, PanelSignIn.clientId(base), "rt-1")
        assertTrue(HomesMove.toPocket(prefs))
        val homes = prefs.homes!!
        val home2 = homes.add("https://192.0.2.11:8123", "manual", signIn = StoredAuth("https://192.0.2.11:8123", "https://192.0.2.11:8123/glassworks/", "rt-2"))!!.id

        val lockViolation = AtomicReference<String?>(null)
        HaAuth.postMain = { block ->
            if (Thread.holdsLock(homeLock())) lockViolation.compareAndSet(null, "postMain called while holding homeLock on ${Thread.currentThread().name}")
            realPostMain(block)
        }
        val dashboardNotified = CountDownLatch(1)
        val dashListener: (List<Dashboard>) -> Unit = {
            if (Thread.holdsLock(homeLock())) lockViolation.compareAndSet(null, "Dashboards listener called while holding homeLock on ${Thread.currentThread().name}")
            dashboardNotified.countDown()
        }
        Dashboards.addListener(dashListener)
        try {
            httpField.set(HaAuth, object : HttpPoster {
                override fun postForm(url: String, body: String) = 200 to """{"access_token":"tok","expires_in":1800}"""
                override fun get(url: String, maxBytes: Int) = -1 to ""
            })
            HaAuth.dashboardClient = { _, _ -> listOf(Dashboard("wall", "Wall")) }

            // 1. fetchDashboards on Pocket (previously ran Dashboards.report inside synchronized(homeLock)).
            HaAuth.ensureDashboards()
            assertTrue("Dashboards listener ran", dashboardNotified.await(5, TimeUnit.SECONDS))

            // 2. openHome and signOut on Pocket (previously posted refused/auth listeners inside synchronized(homeLock)).
            HaAuth.openHome(home2)
            val signedOut = CountDownLatch(1)
            HaAuth.signOut("test") { signedOut.countDown() }
            assertTrue(signedOut.await(5, TimeUnit.SECONDS))

            assertEquals("no listener or main-thread post may run under homeLock", null, lockViolation.get())
        } finally {
            Dashboards.removeListener(dashListener)
        }
    }

    @Test fun staleDashboardListIsNotDeliveredAfterHomeChangeClearsLatest() {
        val delivered = java.util.concurrent.CopyOnWriteArrayList<List<Dashboard>>()
        val listener: (List<Dashboard>) -> Unit = { delivered += it }
        Dashboards.addListener(listener)
        try {
            val stale = listOf(Dashboard("old-home", "Old Home"))
            val fresh = listOf(Dashboard("new-home", "New Home"))
            // Home change clears Dashboards.latest between homeLock release and deferred delivery: stale list is dropped.
            Dashboards.setLatest(stale)
            Dashboards.clear()
            Dashboards.notifyIfCurrent(stale)
            assertTrue("cleared Dashboards.latest must suppress deferred stale notification", delivered.isEmpty())

            // Another list installed meanwhile (even with equal contents or a new list): stale instance is dropped.
            Dashboards.setLatest(fresh)
            Dashboards.notifyIfCurrent(stale)
            assertTrue("replaced Dashboards.latest must suppress stale instance", delivered.isEmpty())

            // Current instance delivers normally.
            Dashboards.notifyIfCurrent(fresh)
            assertEquals(listOf(fresh), delivered.toList())
        } finally {
            Dashboards.removeListener(listener)
        }
    }
}
