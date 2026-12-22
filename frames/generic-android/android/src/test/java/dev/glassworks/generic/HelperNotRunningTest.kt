package dev.glassworks.generic

import android.os.Looper
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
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
 * installs the helper again, which starts it, and loads again a page that began before it was up.
 *
 * The same page came up for a moment after an app update: Gecko replaced the old helper with the new one while the
 * first page loaded, and `ensureBuiltIn` doesn't say so. RFC 5737 addresses.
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

    /** The first start after an app update that brings a newer helper, or a new install's. */
    private fun outdated() = GeckoPinHarness(prefs = { it.urlSetting = dashboard }, shadows = { GeckoShadows.helperOutdated = true })
    private fun reloads(h: GeckoPinHarness) = h.logs("Glassworks").count { "loading the page again" in it }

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
    fun `a page that began while Gecko upgraded the helper loads again, once`() = outdated().use { h ->
        h.progress.onPageStart(h.session, dashboard)
        assertEquals(listOf("messageDelegate glassworks", "s1.load $dashboard"), h.eventsDuring { GeckoShadows.helperInstalled() })
        assertFalse("not installed again: it runs", h.events.any { it.startsWith("extension.install") })

        h.progress.onPageStart(h.session, dashboard)
        h.progress.onPageStop(h.session, true)
        assertEquals("once", emptyList<String>(), h.eventsDuring { h.advance(1_000) }.filter { ".load " in it })
        assertEquals(1, reloads(h))
    }

    @Test
    fun `an upgrade before any page began loads nothing again`() = outdated().use { h ->
        assertEquals(listOf("messageDelegate glassworks"), h.eventsDuring { GeckoShadows.helperInstalled() })
        h.progress.onPageStart(h.session, dashboard)
        assertEquals(emptyList<String>(), h.eventsDuring { h.advance(1_000) }.filter { ".load " in it })
    }

    @Test
    fun `a helper already at this version loads nothing again, whatever else Gecko installs`() = harness(notRunning = false).use { h ->
        val after = h.eventsDuring {
            h.progress.onPageStart(h.session, dashboard)
            GeckoShadows.otherInstalled()
        }
        assertEquals(emptyList<String>(), after.filter { ".load " in it })
        assertEquals(0, reloads(h))
    }

    @Test
    fun `the connecting screen stays through the second load, and only that one can fail`() = outdated().use { h ->
        h.progress.onPageStart(h.session, dashboard)
        val connecting = h.loadingTexts()
        h.eventsDuring { GeckoShadows.helperInstalled() }
        // Gecko ends the first load as failed: the second took its place.
        h.progress.onPageStop(h.session, false)
        h.idle()
        assertTrue(h.loading.isShowing)
        assertEquals("still connecting, not unreachable", connecting, h.loadingTexts())
        assertEquals("no retry on top", emptyList<String>(), h.eventsDuring { h.advance(20_000) }.filter { ".load " in it })

        h.progress.onPageStart(h.session, dashboard)
        h.progress.onPageStop(h.session, false)
        assertFalse("a real failure is said", connecting == h.loadingTexts())
    }

    @Test
    fun `every page open at the upgrade loads again, the newest address asked for`() = outdated().use { h ->
        val first = h.session
        h.progress.onPageStart(first, dashboard)
        val host = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PageHost::class.java)) { _, m, _ ->
            if (m.returnType == Boolean::class.javaPrimitiveType) true else null
        } as PageHost
        val page = h.app.glassworks.engine.open(h.activity, host, 0)
        val second = h.session
        page.load("http://192.0.2.10:8123/energy")
        second.progressDelegate!!.onPageStart(second, "http://192.0.2.10:8123/energy")
        page.load("http://192.0.2.10:8123/todo")
        assertEquals(listOf("s1.load $dashboard", "s2.load http://192.0.2.10:8123/todo"),
            h.eventsDuring { GeckoShadows.helperInstalled() }.filter { ".load " in it })

        // One opened since has the helper from its first page.
        h.app.glassworks.engine.open(h.activity, host, 0).load(dashboard)
        val third = h.session
        assertEquals(emptyList<String>(), h.eventsDuring { third.progressDelegate!!.onPageStart(third, dashboard) }.filter { ".load " in it })
        page.close()
    }

    @Test
    fun `a helper that starts before any page began loads nothing again`() = harness(notRunning = true).use { h ->
        val after = h.eventsDuring { GeckoShadows.install.complete(GeckoShadows.extension("moz-extension://helper/")) }
        assertEquals(listOf("messageDelegate glassworks"), after)
    }
}
