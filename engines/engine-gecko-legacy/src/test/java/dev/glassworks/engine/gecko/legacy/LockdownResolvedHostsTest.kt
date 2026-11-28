/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko.legacy

import dev.glassworks.auth.FrontendUrls
import dev.glassworks.engine.gecko.PageGuard.Load
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Hosts java.net.URI reads none from (an underscore, an IDN): the app resolves `/history` on them through Android's Uri
 * (FrontendUrls.pathOn), and the lockdown started with the same dashboard loads that URL, on Android 6 and on 14.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class LockdownResolvedHostsTest {
    @Test fun `a path resolved on a host java net URI reads none from loads`() {
        for ((dashboard, path) in listOf(
            "http://home_assistant:8123/lovelace/0" to "/history",
            "http://Home_Assistant:80/" to "/history?x=1#y",
            "https://home_assistant:443/" to "logbook",
            "http://ält.example:8123/lovelace/0" to "/history",
        )) {
            val url = FrontendUrls.resolve(path, dashboard)
            assertNotNull(dashboard, url)
            val fresh = LockdownPolicy().also { it.start(dashboard) }
            assertEquals("$dashboard: $url", fresh.origin, Origin.of(url))
            assertTrue("$dashboard: $url", fresh.allows(Load.PAGE, url!!))
        }
    }
}
