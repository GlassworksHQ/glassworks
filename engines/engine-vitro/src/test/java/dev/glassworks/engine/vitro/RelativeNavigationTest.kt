/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.model.ActionConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RelativeNavigationTest {
    @Test fun resolvesDirectoriesWithoutTreatingTheQueryOrFragmentAsPathSegments() {
        val page = "https://homeassistant.local/lovelace/room/"
        assertEquals("/lovelace/room/", navigationPath(".", page))
        assertEquals("/lovelace/?at=12:00#../lamp", navigationPath("..?at=12:00#../lamp", page))
        assertEquals("/lovelace/room/%D7%90%2Fb", navigationPath("א%2Fb", page))
        // A browser keeps ../..//example.test on HA, but its resulting // path can be read as a host.
        // Refuse it here, just as FrontendUrls.pathOn does.
        for (invalid in listOf("//example.test", "https://example.test", "../..//example.test")) {
            assertEquals(null, navigationPath(invalid, page))
        }
    }

    @Test fun aFragmentReplacesOnlyTheHash() {
        val page = "https://homeassistant.local/dashboard-wall/living?old=1#old"
        assertEquals("/dashboard-wall/living?old=1#popup", navigationPath("#popup", page))
        assertEquals("/path%2Fpart?q=%26#pop%20up", navigationPath("#pop up", "https://homeassistant.local/path%2Fpart?q=%26#before"))
        assertEquals("/lovelace/0#popup", navigationPath("#popup", "/lovelace/0#before"))
    }

    @Test fun onlyAFragmentOnTheExactDocumentCanSkipALoad() {
        val page = "https://homeassistant.local/lovelace/0?q=1"
        assertTrue(sameDocumentFragment("$page#old", "$page#new"))
        assertFalse(sameDocumentFragment("$page#old", page))
        assertFalse(sameDocumentFragment(page, "https://homeassistant.local/lovelace/0?q=2#new"))
        assertFalse(sameDocumentFragment(page, "https://homeassistant.local/lovelace/1?q=1#new"))
        assertFalse(sameDocumentFragment(page, "https://example.test/lovelace/0?q=1#new"))
    }

    @Test fun aFragmentIgnoresOnlyThePanelsExactExternalAuthFlagOnEitherSide() {
        val page = "https://homeassistant.local/lovelace/0"
        for ((bare, flagged) in listOf(
            "" to "?external_auth=1",
            "?" to "?external_auth=1",
            "?a=1&b=2" to "?external_auth=1&a=1&b=2",
            "?a=1&b=2" to "?a=1&external_auth=1&b=2",
            "?a=1&b=2" to "?a=1&b=2&external_auth=1",
        )) {
            assertTrue(flagged, sameDocumentFragment("$page$bare#old", "$page$flagged#popup"))
            assertTrue(flagged, sameDocumentFragment("$page$flagged#old", "$page$bare#popup"))
        }
        for (query in listOf("external_auth=0", "external_auth=10", "xexternal_auth=1", "v=external_auth=1",
            "external_auth=1&at=2", "external_auth%3D1", "external_auth", "external_auth=1&at=")) {
            assertFalse(query, sameDocumentFragment(page, "$page?$query#popup"))
        }
        assertFalse(sameDocumentFragment("$page?a=1&b=2", "$page?b=2&external_auth=1&a=1#popup"))
        assertFalse(sameDocumentFragment("$page?a=1", "$page?a=1&external_auth=1"))
    }

    @Test fun aHashTapReachesNavigationWithoutAMissingPathToast() {
        val paths = mutableListOf<String>()
        var toasts = 0
        val ctx = testContext(RuntimeEnvironment.getApplication(), session = testSession(
            pageUrl = { "https://homeassistant.local/dashboard-wall/living?old=1#old" },
            navigate = { paths += it }, showToast = { toasts++ },
        ))
        ctx.performAction(ActionConfig("navigate", navigationPath = "#popup"), null)
        assertEquals(0, toasts)
        assertEquals(listOf("/dashboard-wall/living?old=1#popup"), paths)
    }

    @Test fun urlActionsResolveSiblingsAndQueriesAgainstTheCurrentPage() {
        val paths = mutableListOf<String>()
        val ctx = testContext(RuntimeEnvironment.getApplication(), session = testSession(
            pageUrl = { "https://homeassistant.local/dashboard-wall/living?old=1" }, navigate = { paths += it },
        ))
        for (path in listOf("kitchen", "?new=1", "#detail", "../config", "https://example.com/other")) {
            ctx.performAction(ActionConfig("url", urlPath = path), null)
        }
        assertEquals(listOf("/dashboard-wall/kitchen", "/dashboard-wall/living?new=1", "/dashboard-wall/living?old=1#detail", "/config", "https://example.com/other"), paths)
    }

    @Test fun navigateUsesTheViewOnScreenAtTapTimeForBothHistoryOperations() {
        val paths = mutableListOf<String>()
        var page = "https://homeassistant.local/dashboard-wall/living?old=1#old"
        val ctx = testContext(RuntimeEnvironment.getApplication(), session = testSession(
            pageUrl = { page }, navigate = { paths += "push $it" }, navigateReplace = { paths += "replace $it" },
        ))
        fun tap(path: String, replace: Boolean = false) =
            ctx.performAction(ActionConfig("navigate", navigationPath = path, replace = replace), null)

        tap("kitchen")
        tap("./rooms/../living room?at=1#lamp", replace = true)
        tap("?at=2")
        tap("../../history")
        tap("/config")
        page = "https://homeassistant.local/lovelace/0"
        tap("kitchen")
        tap("%2e%2e/todo")
        assertEquals(listOf(
            "push /dashboard-wall/kitchen", "replace /dashboard-wall/living%20room?at=1#lamp",
            "push /dashboard-wall/living?at=2", "push /history", "push /config", "push /lovelace/kitchen", "push /todo",
        ), paths)
    }

    /** The one rule every reader of native-options.json checks a `navigation_path` against. */
    private val claimed by lazy {
        val rules = requireNotNull(javaClass.getResource("/dev/glassworks/engine/vitro/compat/native-options.json")).readText()
        Regex(JSONObject(rules).getJSONObject("defs").getJSONObject("navigationPath").getString("pattern"))
    }

    @Test fun everyRelativePathVitroClaimsResolvesFromEveryView() {
        val pages = listOf("/lovelace/room", "/lovelace/room/", "/lovelace", "/", "/a/b/c?q=//x#/y").map { "https://homeassistant.local$it" } + listOf(null)
        val parts = listOf("..", ".", "%2e%2e", "%2E.", "", "kitchen", "living room", "a:b", "%2F", "..%2f", "%5c", "é")
        var tried = 0
        val lost = ArrayList<String>()
        fun check(path: String) {
            if (path.startsWith("/") || !claimed.containsMatchIn(path)) return
            tried++
            for (page in pages) if (navigationPath(path, page) == null) lost += "$path from $page"
        }
        for (a in parts) {
            for (b in listOf(null) + parts) for (c in listOf(null) + parts) for (d in listOf(null) + parts) for (end in listOf("", "?a=//b", "?", " ")) {
                check(listOfNotNull(a, b, c, d).joinToString("/") + end)
            }
        }
        assertTrue("$tried", tried > 5_000)
        assertEquals(emptyList<String>(), lost.take(5))
    }

    @Test fun aRelativePathWithAnEmptySegmentIsLeftToTheFrontend() {
        for (path in listOf("../..//example.test", "%2e%2e//x", "%2E%2e/..//x", "kitchen//lamp", "kitchen//", "..//x?a=1", "..\\\\x", "../..\\/x")) {
            assertFalse(path, claimed.containsMatchIn(path))
        }
        for (path in listOf("../../x", "kitchen/", "?next=//x", "kitchen?next=http://x/y", "/dash//view", "/dash/view#//x")) {
            assertTrue(path, claimed.containsMatchIn(path))
        }
    }
}
