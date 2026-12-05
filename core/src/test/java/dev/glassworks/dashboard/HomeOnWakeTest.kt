/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeOnWakeTest {
    private val base = "http://192.0.2.10:8123"
    private val home = "$base/dashboard-hall"

    @Test fun anotherViewGoesHome() {
        assertEquals(home, HomeOnWake.target("$base/dashboard-hall/lights?external_auth=1", home, base))
    }

    @Test fun anotherPanelGoesHome() {
        assertEquals(home, HomeOnWake.target("$base/history?external_auth=1", home, base))
        assertEquals(home, HomeOnWake.target("$base/config/integrations", home, base))
    }

    @Test fun alreadyHomeStays() {
        assertNull(HomeOnWake.target("$base/dashboard-hall?external_auth=1", home, base))
        assertNull(HomeOnWake.target("$base/dashboard-hall/", home, base))
        assertNull(HomeOnWake.target("$base/dashboard-hall#top", home, base))
    }

    @Test fun signInAndOtherOriginsStay() {
        // The setup screen covers HA's login page, and it has its own way to the dashboard.
        assertNull(HomeOnWake.target("$base/auth/authorize?client_id=x", home, base))
        // A page off Home Assistant (a camera, a test's loopback dashboard): not this feature's to leave.
        assertNull(HomeOnWake.target("http://192.0.2.20/stream", home, base))
        assertNull(HomeOnWake.target("http://127.0.0.1:8089/clarity-ref/start", home, base))
    }

    @Test fun nothingKnownStays() {
        assertNull(HomeOnWake.target(null, home, base))
        // Auto, and Home Assistant not found yet.
        assertNull(HomeOnWake.target("$base/lovelace/0", "", base))
    }

    @Test fun autoGoesToHomeAssistantsRoot() {
        // Auto: the dashboard is HA's root, which the frontend sends on to the default dashboard.
        assertEquals("$base/", HomeOnWake.target("$base/energy?external_auth=1", "$base/", base))
        assertNull(HomeOnWake.target("$base/?external_auth=1", "$base/", base))
    }

    @Test fun whereTheFrontendTookTheDashboardStays() {
        // Home Assistant moves a dashboard with no view to its first view: the page is rarely at the dashboard's own address.
        assertNull(HomeOnWake.target("$base/dashboard-hall/0?external_auth=1", home, base, landed = "$base/dashboard-hall/0?external_auth=1"))
        // Another of its views still goes home.
        assertEquals(home, HomeOnWake.target("$base/dashboard-hall/lights", home, base, landed = "$base/dashboard-hall/0"))
        // Auto: the root lands on the default dashboard.
        assertNull(HomeOnWake.target("$base/lovelace/0", "$base/", base, landed = "$base/lovelace/0?external_auth=1"))
        // A landing on another Home Assistant doesn't count here.
        assertEquals(home, HomeOnWake.target("$base/dashboard-hall/0", home, base, landed = "http://192.0.2.20:8123/dashboard-hall/0"))
    }

    @Test fun landsUnderTheDashboardOnly() {
        assertTrue(HomeOnWake.lands("$base/dashboard-hall", home, base))
        assertTrue(HomeOnWake.lands("$base/dashboard-hall/0?external_auth=1", home, base))
        assertFalse(HomeOnWake.lands("$base/dashboard-hallway/0", home, base))
        assertFalse(HomeOnWake.lands("$base/history", home, base))
        assertFalse(HomeOnWake.lands("http://192.0.2.20/stream", home, base))
        assertFalse(HomeOnWake.lands(null, home, base))
        // Auto: the root goes to whichever dashboard is the default, but never to the sign-in page.
        assertTrue(HomeOnWake.lands("$base/lovelace/0", "$base/", base))
        assertFalse(HomeOnWake.lands("$base/auth/authorize?client_id=x", "$base/", base))
        assertFalse(HomeOnWake.lands("$base/lovelace/0", "", base))
    }

    @Test fun samePageComparesPathAndQuery() {
        assertTrue(HomeOnWake.samePage("$base/a?x=1&y=2", "$base/a/?y=2&x=1&external_auth=1"))
        assertFalse(HomeOnWake.samePage("$base/a", "$base/a?edit=1"))
        assertFalse(HomeOnWake.samePage("$base/a", "$base/b"))
        assertFalse(HomeOnWake.samePage("not a url ^", "not a url ^"))
    }
}
