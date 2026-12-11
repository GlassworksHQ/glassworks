package dev.glassworks.generic

import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #1890's cause: Gecko writes its add-on database at once but its list of add-ons to start ~1.5 s after the helper's
 * install, and setup's restart (Home Assistant found on a new install) killed the process in between. Gecko then
 * never started the helper again. The app's restart now waits for that save (Engine.beforeRestart). RFC 5737.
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
class RestartWaitsForGeckoTest {
    private val dashboard = "http://192.0.2.10:8123/lovelace/0"

    private fun harness(notRunning: Boolean = false) =
        GeckoPinHarness(prefs = { it.urlSetting = dashboard }, shadows = { GeckoShadows.helperNotRunning = notRunning })

    /** Asks the engine to get ready for a restart; the answer is whether it said go. */
    private fun GeckoPinHarness.beforeRestart(): () -> Boolean {
        var done = false
        app.glassworks.engine.beforeRestart { done = true }
        idle()
        return { done }
    }

    /** Gecko finishes (re)installing the helper now (#1890's repair; a new install works the same way). */
    private fun GeckoPinHarness.helperInstalled() {
        GeckoShadows.install.complete(GeckoShadows.extension("moz-extension://helper/"))
        idle()
    }

    @Test
    fun `a restart just after the helper's install waits for Gecko to save it`() = harness(notRunning = true).use { h ->
        h.helperInstalled()
        val done = h.beforeRestart()
        assertFalse(done())
        h.advance(2_000)
        assertFalse("Gecko saves 1.5 s after the install, then writes", done())
        h.advance(600)
        assertTrue(done())
    }

    @Test
    fun `a restart during the helper's install waits for the install, then for the save`() = harness(notRunning = true).use { h ->
        val done = h.beforeRestart()
        h.advance(1_000)
        h.helperInstalled()
        h.advance(2_000)
        assertFalse(done())
        h.advance(600)
        assertTrue(done())
    }

    @Test
    fun `a helper that answers late still has the restart go 5 s after it was asked`() = harness(notRunning = true).use { h ->
        val done = h.beforeRestart()
        h.advance(4_000)
        h.helperInstalled()
        h.advance(900)
        assertFalse(done())
        h.advance(200)
        assertTrue("not 2.5 s after the late answer", done())
    }

    @Test
    fun `a restart long after the helper's install goes at once`() = harness().use { h ->
        h.advance(3_000)
        assertTrue(h.beforeRestart()())
    }

    @Test
    fun `a helper that never answers holds a restart at most 5 s`() = harness(notRunning = true).use { h ->
        // The helper is being installed again (#1890) and Gecko never answers.
        val done = h.beforeRestart()
        h.advance(4_900)
        assertFalse(done())
        h.advance(200)
        assertTrue(done())
    }
}
