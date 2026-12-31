/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import dev.glassworks.auth.StoredAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardCompatibilityTest {
    private val first = DashboardSession(StoredAuth("http://homeassistant.local:8123", "panel", "example"), 1)
    private var session: DashboardSession? = first
    private val dashboards = listOf(Dashboard("work-room", "Room"), Dashboard("other-room", "Room"))
    private val requests = mutableListOf<List<String>>()
    private lateinit var active: () -> Boolean
    private lateinit var answer: (String, DashboardCheck) -> Unit
    private var now = 0L
    private fun one(kind: DashboardOutline.Kind) = DashboardOutline(listOf(DashboardOutline.Group(listOf(DashboardOutline.Item(kind)))), 1)
    private val g = one(DashboardOutline.Kind.GRAPH)
    private val d = one(DashboardOutline.Kind.DIAL)
    private val m = one(DashboardOutline.Kind.MEDIA)
    private val p = one(DashboardOutline.Kind.PICTURE)
    private val checks = CompatibilityChecks({ session }, { now }) { _, paths, current, publish ->
        requests += paths
        active = current
        answer = publish
    }

    @Test fun pollingSharesOneRequestAndReturnsPartialAnswersWithPickerLabels() {
        repeat(3) { assertTrue(checks.results(dashboards).isEmpty()) }
        answer("other-room", DashboardCheck(2, null))
        assertEquals(mapOf("Room (other-room)" to DashboardCheck(2, null)), checks.results(dashboards))
        answer("work-room", DashboardCheck(0, g))
        assertEquals(mapOf("Room" to DashboardCheck(0, g), "Room (other-room)" to DashboardCheck(2, null)), checks.results(dashboards))
        assertEquals(mapOf("Room" to DashboardCheck(2, null), "Room (work-room)" to DashboardCheck(0, g)), checks.results(dashboards.reversed()))
        assertEquals(setOf("", "work-room", "other-room"), requests.single().toSet())
    }

    @Test fun visibleDashboardsLeadTheBoundedWindowAndLateResultsStayInTheirBatch() {
        val many = (30 downTo 1).map { Dashboard("dash-$it", "Room $it") }
        checks.results(many)
        assertEquals("the one that opens by itself first", listOf("") + many.take(16).map { it.urlPath }, requests.single())
        val late = answer
        answer("dash-30", DashboardCheck(null, g))
        assertEquals(g, checks.results(many)["Room 30"]?.outline)
        checks.results(many, firstDashboard = 24)
        assertEquals("still unanswered, so asked again", listOf("", "dash-7"), requests.last().take(2))
        answer("", DashboardCheck(null, g))
        assertTrue("dash-1" in requests.last())
        assertFalse("dash-30" in requests.last())
        late("dash-30", DashboardCheck(2, m))
        answer("dash-1", DashboardCheck(-1, d))
        assertEquals(mapOf("Default" to DashboardCheck(null, g), "Room 1" to DashboardCheck(-1, d)), checks.results(many))
        assertEquals(2, requests.size)
        checks.results(many, firstDashboard = 0)
        assertEquals("the default is known by now", "dash-30", requests.last().first())
    }

    @Test fun reopeningAfterAnIdleMinuteChecksAgain() {
        checks.results(dashboards)
        answer("other-room", DashboardCheck(2, null))
        now = 61_000_000_000L
        assertTrue(checks.results(dashboards).isEmpty())
        assertEquals(2, requests.size)
    }

    @Test fun aReplacedSignInOrOriginCannotReuseAnAnswerOrPublishLate() {
        checks.results(dashboards)
        val late = answer
        answer("work-room", DashboardCheck(1, d))
        session = first.copy(epoch = 2)
        assertFalse(active())
        assertTrue(checks.results(dashboards).isEmpty())
        late("work-room", DashboardCheck(-1, p))
        assertTrue(checks.results(dashboards).isEmpty())
        answer("work-room", DashboardCheck(0, g))
        session = first.copy(auth = first.auth.copy(haBase = "http://192.0.2.2:8123"), epoch = 2)
        assertFalse(active())
        assertTrue(checks.results(dashboards).isEmpty())
        session = null
        assertFalse(active())
        assertTrue(checks.results(dashboards).isEmpty())
        assertEquals(3, requests.size)
    }

    @Test fun ambiguousPathsAreNotCheckedAndTheListIsBounded() {
        assertTrue(checks.results(dashboards + dashboards).isEmpty())
        assertEquals("the one that opens by itself is known without a list", listOf(listOf("")), requests)
        checks.results((1..100).map { Dashboard("dashboard-$it", "Room $it") })
        assertEquals(17, requests.last().size)
        checks.results(listOf(Dashboard("lovelace", "Overview")))
        assertTrue("an Overview of their own", "lovelace" in requests.last())
    }

    @Test fun resultsAndClearNeverDeadlockWithAHomeLockInEitherOrder() {
        val fakeHomeLock = Any()
        val list = listOf(Dashboard("work-room", "Room"))

        // Order 1: results() calls request() -> fakeHomeLock while another thread holds fakeHomeLock and calls clear().
        val inRequest = java.util.concurrent.CountDownLatch(1)
        val clearEntering = java.util.concurrent.CountDownLatch(1)
        val checks1 = CompatibilityChecks({ first }) { _, _, _, _ ->
            inRequest.countDown()
            assertTrue(clearEntering.await(5, java.util.concurrent.TimeUnit.SECONDS))
            synchronized(fakeHomeLock) {}
        }
        val t1Done = java.util.concurrent.CountDownLatch(1)
        val t2Done = java.util.concurrent.CountDownLatch(1)
        val t1 = Thread { checks1.results(list); t1Done.countDown() }.apply { isDaemon = true; start() }
        val t2 = Thread {
            assertTrue(inRequest.await(5, java.util.concurrent.TimeUnit.SECONDS))
            synchronized(fakeHomeLock) {
                clearEntering.countDown()
                checks1.clear()
            }
            t2Done.countDown()
        }.apply { isDaemon = true; start() }
        assertTrue("results() -> homeLock must not deadlock with homeLock -> clear()", t1Done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue("homeLock -> clear() must finish", t2Done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        t1.join(2_000); t2.join(2_000)

        // Order 2: clear() runs after releasing fakeHomeLock while another thread runs results() -> request() -> fakeHomeLock.
        val holdingHome = java.util.concurrent.CountDownLatch(1)
        val requestWaiting = java.util.concurrent.CountDownLatch(1)
        val checks2 = CompatibilityChecks({ first }) { _, _, _, _ ->
            requestWaiting.countDown()
            synchronized(fakeHomeLock) {}
        }
        val t3Done = java.util.concurrent.CountDownLatch(1)
        val t4Done = java.util.concurrent.CountDownLatch(1)
        val t3 = Thread {
            synchronized(fakeHomeLock) {
                holdingHome.countDown()
                assertTrue(requestWaiting.await(5, java.util.concurrent.TimeUnit.SECONDS))
            }
            checks2.clear()
            t3Done.countDown()
        }.apply { isDaemon = true; start() }
        val t4 = Thread {
            assertTrue(holdingHome.await(5, java.util.concurrent.TimeUnit.SECONDS))
            checks2.results(list)
            t4Done.countDown()
        }.apply { isDaemon = true; start() }
        assertTrue("releasing homeLock before clear() must not deadlock with results()", t3Done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue("results() must finish once homeLock is released", t4Done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        t3.join(2_000); t4.join(2_000)
    }
}
