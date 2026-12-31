/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A path the app is asked to open (`--es open /history`, a card's `navigate`) goes on Home Assistant's origin before any
 * engine gets it: the legacy engine's lockdown refused the bare path on the lululemon Mirror. Addresses are RFC 5737.
 */
@RunWith(RobolectricTestRunner::class) // android.net.Uri, for the hosts java.net.URI reads none from
@Config(sdk = [23, 34]) // Android 6's Uri reads some authorities differently (`\\` ends one only from API 24)
class FrontendUrlsResolveTest {
    private val dash = "http://192.0.2.10:8123/lovelace/0?external_auth=1"

    @Test fun `a path goes on the dashboard's origin, its query and fragment kept`() {
        assertEquals("http://192.0.2.10:8123/history", FrontendUrls.resolve("/history", dash))
        assertEquals("http://192.0.2.10:8123/logbook", FrontendUrls.resolve("logbook", dash))
        assertEquals("http://192.0.2.10:8123/config/dashboard", FrontendUrls.resolve("  /config/dashboard  ", dash))
        assertEquals(
            "http://192.0.2.10:8123/history?entity_id=light.kitchen&start_date=2026-11-28T00%3A00%3A00Z#top",
            FrontendUrls.resolve("/history?entity_id=light.kitchen&start_date=2026-11-28T00%3A00%3A00Z#top", dash),
        )
        assertEquals("http://192.0.2.10:8123/?edit=1", FrontendUrls.resolve("?edit=1", dash))
        assertEquals("http://192.0.2.10:8123/#x", FrontendUrls.resolve("#x", dash))
    }

    @Test fun `the origin is written as the panel writes Home Assistant's address, default ports dropped`() {
        assertEquals("http://homeassistant.local/history", FrontendUrls.resolve("/history", "http://homeassistant.local:80/"))
        assertEquals("https://ha.example.com/history", FrontendUrls.resolve("/history", "https://ha.example.com:443/lovelace/0"))
        assertEquals("http://homeassistant.local/history", FrontendUrls.resolve("/history", "HTTP://HomeAssistant.Local/"))
        assertEquals("https://ha.example.com:8443/history", FrontendUrls.resolve("/history", "https://ha.example.com:8443"))
        assertEquals("http://[2001:db8::10]:8123/history", FrontendUrls.resolve("/history", "http://[2001:db8::10]:8123/"))
    }

    @Test fun `a path in the dashboard's address is no prefix, Home Assistant serves its frontend at the root`() {
        assertEquals("http://192.0.2.10:8123/history", FrontendUrls.resolve("/history", "http://192.0.2.10:8123/wall-panel/kitchen"))
    }

    @Test fun `a URL with a scheme stays as it is`() {
        for (u in listOf("http://192.0.2.10:8123/map", "https://192.0.2.30/x?y#z", "about:blank", "http://192.0.2.10:80/history")) {
            assertEquals(u, FrontendUrls.resolve(u, dash))
        }
    }

    @Test fun `nothing opens for a blank value, a scheme-relative URL, or a path with nowhere to go`() {
        assertNull(FrontendUrls.resolve("  ", dash))
        assertNull(FrontendUrls.resolve(null, dash))
        assertNull("a scheme-relative URL names a host", FrontendUrls.resolve("//192.0.2.30/history", dash))
        assertNull("no Home Assistant yet", FrontendUrls.resolve("/history", null))
        assertNull("no Home Assistant yet", FrontendUrls.resolve("/history", ""))
        assertNull("not an http(s) base", FrontendUrls.resolve("/history", "about:blank"))
        assertNull("a control character", FrontendUrls.resolve("/history\n/x", dash))
    }

    @Test fun `pathOn keeps another scheme a path on Home Assistant`() {
        assertEquals("http://192.0.2.10:8123/javascript:alert(1)", FrontendUrls.pathOn(dash, "javascript:alert(1)"))
        assertEquals("http://192.0.2.10:8123/history", FrontendUrls.pathOn("http://192.0.2.10:8123", "/history"))
        assertNull(FrontendUrls.pathOn(null, "/history"))
    }

    /**
     * What a browser-style resolver would read as another host: each resolves to nothing, or to HA's origin and then `/`,
     * so nothing in the ref ends the authority. A later switch to `URI.resolve` or `Uri.withAppendedPath` fails here
     * (`//evil.example` and, for WHATWG, `\\evil.example` become a host there).
     */
    @Test fun `no hostile path leaves Home Assistant's origin`() {
        val origin = "http://192.0.2.10:8123"
        var resolved = 0
        for (ref in HOSTILE) {
            val url = FrontendUrls.resolve(ref, dash) ?: continue
            resolved++
            assertTrue("${escape(ref)} -> ${escape(url)}", url.startsWith("$origin/"))
        }
        // Not vacuous: most of the table resolves, on HA's origin.
        assertTrue("$resolved of ${HOSTILE.size} resolved", resolved >= HOSTILE.size - HOSTILE_NOTHING.size)
        for (ref in HOSTILE_NOTHING) assertNull(escape(ref), FrontendUrls.resolve(ref, dash))
    }

    @Test fun `a ref with a scheme stays as it is, for the engine to refuse`() {
        for (ref in SCHEMED) assertEquals(ref, FrontendUrls.resolve(ref, dash))
    }

    /** Hosts java.net.URI reads none from, which the lockdown and the engines' start accept ([KioskPrefs.engineStart]). */
    @Test fun `a path goes on a host java net URI reads none from`() {
        assertNull("URI reads no host", OAuth.origin("http://home_assistant:8123/lovelace/0"))
        assertEquals("http://home_assistant:8123/history", FrontendUrls.resolve("/history", "http://home_assistant:8123/lovelace/0"))
        assertEquals("http://home_assistant/history?x=1#y", FrontendUrls.resolve("/history?x=1#y", "http://Home_Assistant:80/"))
        assertEquals("https://home_assistant/history", FrontendUrls.resolve("history", "https://home_assistant:443"))
        // A non-ASCII host in punycode, as Gecko writes it and the legacy lockdown compares it.
        assertEquals("http://xn--lt-uia.example:8123/history", FrontendUrls.resolve("/history", "http://ält.example:8123/lovelace/0"))
        assertEquals("http://xn--lt-uia.example/history", FrontendUrls.resolve("/history", "http://ÄLT.example:80/"))
        // Nothing that could end the authority or name another host comes through the fallback.
        assertNull(FrontendUrls.resolve("/history", "http://user@home_assistant:8123/"))
        assertNull(FrontendUrls.resolve("/history", "ftp://home_assistant/"))
        assertNull(FrontendUrls.resolve("/history", "http://home_assistant%2Fevil:8123/"))
        assertNull(FrontendUrls.resolve("/history", "http://home_assistant:99999/"))
        assertNull(FrontendUrls.resolve("/history", "http://home_assistant:8x/"))
    }

    /**
     * Uri's getAuthority() decodes: `ha_x%3A99` read as `ha_x:99`, port 99, another origin than the one the dashboard
     * names (a browser refuses that host). The escape is refused, so is one that would only rename the host.
     */
    @Test fun `a percent escape in the address opens nothing, it never changes the port or host`() {
        for (base in listOf("http://ha_x%3A99/", "http://ha_x%3a99:8123/", "http://ha_x%2Eevil.example/", "http://ha_x%40evil.example/")) {
            assertNull(base, FrontendUrls.resolve("/history", base))
        }
    }

    /** API 24 ends the authority at a `\` (as WHATWG does), API 23 doesn't: either way, never evil.example's. */
    @Test fun `a backslash in the address keeps the path off another host`() {
        val url = FrontendUrls.resolve("/history", "http://ha_x:8123\\@evil.example/")
        assertTrue("$url", url == null || url == "http://ha_x:8123/history")
    }

    /**
     * Fullwidth `／＠＼？＃` map to their ASCII forms under IDNA, which end the authority: refused, so is a deviation
     * character (ß), which Android's IDNA 2003 and Gecko's UTS 46 write as different hosts.
     */
    @Test fun `a host IDNA would read as another, or write differently than Gecko, opens nothing`() {
        for (base in listOf("http://evil.example\uFF0Fh_a/", "http://h_a\uFF20evil.example/", "http://h_a\uFF3Cevil.example/",
            "http://h_a\uFF1Fx/", "http://h_a\uFF03x/", "http://fa\u00df_x.example/")) {
            val url = FrontendUrls.resolve("/history", base)
            assertTrue("${escape(base)} -> ${url?.let(::escape)}", url == null || (!url.contains("evil") && url.endsWith("/history")))
        }
        assertNull(FrontendUrls.resolve("/history", "http://evil.example\uFF0Fh_a/"))
        assertNull(FrontendUrls.resolve("/history", "http://fa\u00df_x.example/"))
    }

    /** Home's "already on the dashboard" check (MainActivity.goHome): no reload when the page is the dashboard. */
    @Test fun `onDashboard reads a page of the dashboard the panel is set to`() {
        val d = "http://192.0.2.10:8123/dashboard-wall/0"
        assertTrue(FrontendUrls.onDashboard("$d?external_auth=1", d))
        assertTrue(FrontendUrls.onDashboard("http://192.0.2.10:8123/dashboard-wall/0/", d))
        assertFalse(FrontendUrls.onDashboard("http://192.0.2.10:8123/dashboard-wall/1", d))
        assertFalse(FrontendUrls.onDashboard("http://192.0.2.10:8123/history", d))
        assertFalse(FrontendUrls.onDashboard("http://192.0.2.30:8123/dashboard-wall/0", d))
        // Set without a view: any of its views, as Vitro reports the one on screen.
        val noView = "http://192.0.2.10:8123/dashboard-wall"
        assertTrue(FrontendUrls.onDashboard("http://192.0.2.10:8123/dashboard-wall/0", noView))
        assertTrue(FrontendUrls.onDashboard("http://192.0.2.10:8123/dashboard-wall/kitchen?external_auth=1", noView))
        assertFalse(FrontendUrls.onDashboard("http://192.0.2.10:8123/dashboard-other/0", noView))
        // HA's root: its Home panel or Overview, what HA's frontend shows for it.
        val root = "http://192.0.2.10:8123/"
        assertTrue(FrontendUrls.onDashboard("http://192.0.2.10:8123/home?external_auth=1", root))
        assertTrue(FrontendUrls.onDashboard("http://192.0.2.10:8123/lovelace/0", root))
        assertTrue(FrontendUrls.onDashboard("http://192.0.2.10:8123", root))
        assertFalse(FrontendUrls.onDashboard("http://192.0.2.10:8123/history", root))
        // The user's default dashboard is another one: that's the panel's, and Overview isn't (#5594).
        assertTrue(FrontendUrls.onDashboard("http://192.0.2.10:8123/dashboard-wall/kitchen", root, "http://192.0.2.10:8123/dashboard-wall/0"))
        assertFalse(FrontendUrls.onDashboard("http://192.0.2.10:8123/lovelace/0", root, "http://192.0.2.10:8123/dashboard-wall/0"))
        assertTrue(FrontendUrls.onDashboard("http://192.0.2.10:8123/lovelace/1", root, "http://192.0.2.10:8123/lovelace/0"))
        assertTrue(FrontendUrls.onDashboard("http://192.0.2.10:8123/home", root, "https://example.com/dashboard-wall/0"))
        // Default ports, and hosts java.net.URI reads none from.
        assertTrue(FrontendUrls.onDashboard("http://192.0.2.10/dashboard-wall/0", "http://192.0.2.10:80/dashboard-wall/0"))
        assertTrue(FrontendUrls.onDashboard("http://home_assistant:8123/dashboard-wall/0?external_auth=1", "http://Home_Assistant:8123/dashboard-wall/0"))
        assertTrue(FrontendUrls.onDashboard("http://xn--lt-uia.example:8123/dashboard-wall/0", "http://ält.example:8123/dashboard-wall/0"))
        assertFalse(FrontendUrls.onDashboard("about:blank", d))
    }

    @Test fun `the starting view is where the engine says it is, by its own name if that is all it says`() {
        val base = "http://192.0.2.10:8123"
        val opened = "$base/dashboard-wall/living"
        assertEquals("the engine doesn't know", opened, FrontendUrls.startView(null, opened))
        assertEquals("the same dashboard, whose first view it doesn't name", opened, FrontendUrls.startView("$base/dashboard-wall?external_auth=1", opened))
        assertEquals("its first view got another name", "$base/dashboard-wall/lounge", FrontendUrls.startView("$base/dashboard-wall/lounge", opened))
        assertEquals("another dashboard", "$base/dashboard-other", FrontendUrls.startView("$base/dashboard-other", opened))
        assertEquals("nothing opened yet", "$base/dashboard-wall", FrontendUrls.startView("$base/dashboard-wall", null))
        assertNull(FrontendUrls.startView(null, null))
    }

    @Test fun `idle returns from sibling views but leaves the starting view and sign-in alone`() {
        val base = "http://192.0.2.10:8123"
        val wall = "$base/dashboard-wall"
        assertTrue(FrontendUrls.shouldReturnOnIdle("$wall/kitchen", wall))
        assertTrue(FrontendUrls.shouldReturnOnIdle("$wall/0", "$wall/kitchen"))
        assertTrue(FrontendUrls.shouldReturnOnIdle("$base/lovelace/lights", "$base/"))
        assertFalse(FrontendUrls.shouldReturnOnIdle("$wall/kitchen/?external_auth=1", "$wall/kitchen"))
        assertFalse(FrontendUrls.shouldReturnOnIdle("$wall/k%C3%BCche", "$wall/küche"))
        assertTrue(FrontendUrls.shouldReturnOnIdle("$wall/kitchen%2Flights", "$wall/kitchen/lights"))
        assertFalse(FrontendUrls.shouldReturnOnIdle("$wall/0", wall))
        assertFalse(FrontendUrls.shouldReturnOnIdle("$base/home", "$base/"))
        assertFalse(FrontendUrls.shouldReturnOnIdle("$base/lovelace/0", "$base/"))
        assertFalse(FrontendUrls.shouldReturnOnIdle("$base/lovelace/0", "$base/", "$base/lovelace"))
        assertFalse(FrontendUrls.shouldReturnOnIdle("$wall/0", "$base/", wall))
        assertTrue(FrontendUrls.shouldReturnOnIdle("$wall/1", "$base/", wall))
        assertFalse(FrontendUrls.shouldReturnOnIdle("$base/auth/authorize", wall))
        assertFalse(FrontendUrls.shouldReturnOnIdle("https://example.com/login", wall))
        assertFalse(FrontendUrls.shouldReturnOnIdle(null, wall))
    }

    companion object {
        /** Refs a browser-style resolver could read as another host. */
        val HOSTILE = listOf(
            "/\\evil.example", "\\\\evil.example", "\\/evil.example", "/\\/evil.example", "@evil.example",
            "/@evil.example", ":@evil.example", "%2F%2Fevil.example", "/%2F%2Fevil.example", "%5C%5Cevil.example",
            "\uFF0F\uFF0Fevil.example", "/\uFF0Fevil.example", "\u200B//evil.example", "\uFEFF//evil.example",
            "\u2060//evil.example", "/\u0005/evil.example", "?//evil.example", "#//evil.example", "/.//evil.example",
            "./evil.example", "../../evil.example", "/:evil.example@x", "/history@evil.example",
            "\t//evil.example", "\u3000//evil.example", "/\t/evil.example", "\u0000http://evil.example",
        )

        /** Hostile refs that open nothing: a `//` once trimmed, or a control character. */
        val HOSTILE_NOTHING = listOf(
            "//evil.example/x", "\t//evil.example", "\u3000//evil.example", "/\t/evil.example", "\u0000http://evil.example",
            "/\u0005/evil.example",
        )

        /** Refs with a scheme: [FrontendUrls.resolve] leaves them to the engine, and the legacy lockdown refuses them. */
        val SCHEMED = listOf(
            "JAVASCRIPT:alert(1)", "javascript:alert(1)", "HTTP://evil.example/", "http://ha@evil.example/",
            "http://192.0.2.10:8123@evil.example/", "data:text/html,<p>x</p>", "intent://x#Intent;scheme=http;end",
            "file:///sdcard/x.html", "http:evil.example", "http:\\\\evil.example",
        )

        fun escape(s: String): String = s.map { c -> if (c.code < 0x20 || c.code > 0x7e) "\\u%04X".format(c.code) else "$c" }.joinToString("")
    }
}
