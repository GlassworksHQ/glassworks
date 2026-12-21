/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.model.ActionConfig
import org.junit.Assert.assertEquals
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
        for (invalid in listOf("#popup", "//example.test", "https://example.test", "../..//example.test")) {
            assertEquals(null, navigationPath(invalid, page))
        }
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
}
