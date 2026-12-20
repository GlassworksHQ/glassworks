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
    private lateinit var answer: (String, Int) -> Unit
    private var now = 0L
    private val checks = CompatibilityChecks({ session }, { now }) { _, paths, current, publish ->
        requests += paths
        active = current
        answer = publish
    }

    @Test fun pollingSharesOneRequestAndReturnsPartialAnswersWithPickerLabels() {
        repeat(3) { assertTrue(checks.results(dashboards).isEmpty()) }
        answer("other-room", 2)
        assertEquals(mapOf("Room (other-room)" to 2), checks.results(dashboards))
        answer("work-room", 0)
        assertEquals(mapOf("Room" to 0, "Room (other-room)" to 2), checks.results(dashboards))
        assertEquals(mapOf("Room" to 2, "Room (work-room)" to 0), checks.results(dashboards.reversed()))
        assertEquals(setOf("work-room", "other-room"), requests.single().toSet())
    }

    @Test fun reopeningAfterAnIdleMinuteChecksAgain() {
        checks.results(dashboards)
        answer("other-room", 2)
        now = 61_000_000_000L
        assertTrue(checks.results(dashboards).isEmpty())
        assertEquals(2, requests.size)
    }

    @Test fun aReplacedSignInOrOriginCannotReuseAnAnswerOrPublishLate() {
        checks.results(dashboards)
        val late = answer
        answer("work-room", 1)
        session = first.copy(epoch = 2)
        assertFalse(active())
        assertTrue(checks.results(dashboards).isEmpty())
        late("work-room", -1)
        assertTrue(checks.results(dashboards).isEmpty())
        answer("work-room", 0)
        session = first.copy(auth = first.auth.copy(haBase = "http://192.0.2.2:8123"), epoch = 2)
        assertFalse(active())
        assertTrue(checks.results(dashboards).isEmpty())
        session = null
        assertFalse(active())
        assertTrue(checks.results(dashboards).isEmpty())
        assertEquals(3, requests.size)
    }

    @Test fun noSpeculativeChecksForDefaultAmbiguousPathsOrAnUnboundedList() {
        assertTrue(checks.results(dashboards + dashboards + Dashboard("lovelace", "Default")).isEmpty())
        assertTrue(requests.isEmpty())
        checks.results((1..100).map { Dashboard("dashboard-$it", "Room $it") })
        assertEquals(16, requests.single().size)
    }
}
