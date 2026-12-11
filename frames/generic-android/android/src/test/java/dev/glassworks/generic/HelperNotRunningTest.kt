/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.os.Looper
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #1890 (Galaxy Tab S6): Gecko had the helper extension installed and active in `extensions.json`, but its startup
 * file had lost it, so it never started. `ensureBuiltIn` answered with the stopped extension (an empty baseUrl), the
 * page had no `window.externalApp`, and Home Assistant showed "Unable to connect" on every launch. The app now
 * installs the helper again, which starts it, and loads again a page that began before it was up. RFC 5737 addresses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = GenericApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowStorageController::class,
    ],
)
class HelperNotRunningTest {
    private val dashboard = "http://192.0.2.10:8123/lovelace/0"
    private val extension = "resource://android/assets/extension/"

    private fun harness(notRunning: Boolean) =
        GeckoPinHarness(prefs = { it.urlSetting = dashboard }, shadows = { GeckoShadows.helperNotRunning = notRunning })

    @Test
    fun `a running helper is not installed again`() = harness(notRunning = false).use { h ->
        assertFalse(h.events.any { it.startsWith("extension.install") })
        assertTrue("messageDelegate glassworks" in h.events)
    }

    @Test
    fun `a helper that isn't running is installed again, and the page that began without it loads again`() =
        harness(notRunning = true).use { h ->
            assertTrue("extension.install $extension" in h.events)
            // No messages until the helper runs: the delegate belongs on the started extension, not the stopped one.
            assertFalse("messageDelegate glassworks" in h.events)

            h.progress.onPageStart(h.session, dashboard)
            val after = h.eventsDuring { GeckoShadows.install.complete(GeckoShadows.extension("moz-extension://helper/")) }

            assertEquals(listOf("messageDelegate glassworks", "s1.load $dashboard"), after)
        }

    @Test
    fun `after a recovered launch, a crashed content process's new session loads its page once`() =
        harness(notRunning = true).use { h ->
            h.progress.onPageStart(h.session, dashboard)
            h.eventsDuring { GeckoShadows.install.complete(GeckoShadows.extension("moz-extension://helper/")) }

            val after = h.eventsDuring {
                h.content.onCrash(h.session)
                // The restart and its dashboard load run first; the new session's page begins before the helper's
                // (already done) result reaches it.
                shadowOf(Looper.getMainLooper()).runOneTask()
                h.progress.onPageStart(h.session, dashboard)
            }

            assertEquals(listOf("s2.load $dashboard"), after.filter { ".load " in it })
        }

    @Test
    fun `a helper that starts before any page began loads nothing again`() = harness(notRunning = true).use { h ->
        val after = h.eventsDuring { GeckoShadows.install.complete(GeckoShadows.extension("moz-extension://helper/")) }
        assertEquals(listOf("messageDelegate glassworks"), after)
    }
}
