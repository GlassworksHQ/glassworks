package dev.glassworks.engine.gecko

import android.os.SystemClock
import android.view.MotionEvent
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.s1.KioskApp
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A page change over a page on screen keeps it, as a browser does: a slim bar runs along the top edge if the new page
 * takes a moment, and the full connecting screen is only for when there is nothing to keep (the first load, sign-in,
 * a failed load). Driven on the real [MainActivity]; the engine only reports page start, stop and ready, so every
 * engine gets the same.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowStorageController::class,
    ],
)
class LoadingBarTest {
    private val base = "http://192.0.2.10:8123"
    private val dash = "$base/lovelace/0"
    private val other = "$base/dashboard-kitchen/0"
    private val delay = MainActivity.LOADING_BAR_DELAY_MS

    private fun harness(prefs: (KioskPrefs) -> Unit = { it.urlSetting = dash }) = GeckoPinHarness(prefs = prefs)

    private fun GeckoPinHarness.ready(url: String = dash, why: String = "frontend/loaded") =
        send(connect(url), JSONObject().put("type", "ready").put("why", why), replies = 0)

    /** The first page loaded and said it's drawn: the connecting screen is gone, the page on screen. */
    private fun GeckoPinHarness.shown() {
        progress.onPageStart(session, dash)
        progress.onPageStop(session, true)
        ready()
        advance(1_000)
        assertFalse("the first page is on screen", loading.isShowing)
        assertFalse(loadingBar.isShowing)
    }

    @Test
    fun `the first load after start shows the connecting screen, not the bar`() = harness().use { h ->
        assertTrue(h.loading.isShowing)
        h.progress.onPageStart(h.session, dash)
        assertEquals(listOf("Glassworks", "Connecting to Home Assistant · 192.0.2.10"), h.loadingTexts())
        h.advance(delay * 4)
        assertTrue(h.loading.isShowing)
        assertFalse("no bar over the connecting screen", h.loadingBar.isShowing)
    }

    @Test
    fun `a later page change keeps the page and shows the bar after the delay, until the page is ready`() = harness().use { h ->
        h.shown()
        h.progress.onPageStart(h.session, other)
        h.advance(delay - 1)
        assertFalse("the page stays on screen", h.loading.isShowing)
        assertFalse("nothing yet: it may be ready at once", h.loadingBar.isShowing)
        h.advance(1)
        assertTrue(h.loadingBar.isShowing)
        assertFalse(h.loading.isShowing)
        // A second start (a redirect) neither restarts the bar nor brings the screen.
        h.progress.onPageStart(h.session, "$other?external_auth=1")
        h.advance(delay * 2)
        assertTrue(h.loadingBar.isShowing)
        assertFalse(h.loading.isShowing)
        // The document loaded; Home Assistant's frontend says it's drawn later: the bar stays until then.
        h.progress.onPageStop(h.session, true)
        h.advance(1_000)
        assertTrue(h.loadingBar.isShowing)
        h.ready(other)
        h.advance(1_000)
        assertFalse(h.loadingBar.isShowing)
        assertFalse(h.loading.isShowing)
        assertTrue(h.logs("Glassworks").any { it.startsWith("Loading bar shown") })
        assertTrue(h.logs("Glassworks").any { it.startsWith("Loading bar hidden: ready, frontend/loaded") })
    }

    @Test
    fun `a page change ready at once shows nothing at all`() = harness().use { h ->
        // Vitro's switch to another view of the dashboard on screen: page start, then ready in the same breath.
        h.shown()
        h.progress.onPageStart(h.session, "$base/lovelace/1")
        h.progress.onPageStop(h.session, true)
        h.ready("$base/lovelace/1", why = "view")
        h.advance(delay * 4)
        assertFalse(h.loadingBar.isShowing)
        assertFalse(h.loading.isShowing)
        assertFalse(h.logs("Glassworks").any { it.startsWith("Loading bar shown") })
    }

    @Test
    fun `a page that never says it's drawn loses the bar with the fallback`() = harness().use { h ->
        h.shown()
        h.progress.onPageStart(h.session, other)
        h.progress.onPageStop(h.session, true)
        h.advance(delay)
        assertTrue(h.loadingBar.isShowing)
        h.advance(MainActivity.READY_FALLBACK_MS)
        assertFalse(h.loadingBar.isShowing)
        assertFalse(h.loading.isShowing)
    }

    @Test
    fun `a failed page change shows Home Assistant unreachable, and its retry the connecting screen`() = harness().use { h ->
        h.shown()
        h.progress.onPageStart(h.session, other)
        h.advance(delay)
        assertTrue(h.loadingBar.isShowing)
        h.progress.onPageStop(h.session, false)
        val stopped = SystemClock.uptimeMillis()
        assertFalse("the bar gives way to the screen", h.loadingBar.isShowing)
        assertTrue(h.loading.isShowing)
        assertTrue(h.loading.state is dev.glassworks.setup.LoadingOverlay.State.Unreachable)
        // Shown at once (the screen was down), so its countdown has run the second loadingTexts waits.
        assertEquals(listOf("Glassworks", "Can't reach Home Assistant · Trying again in 9 s · 192.0.2.10"), h.loadingTexts())
        // The retry loads the dashboard; its start keeps the full screen (nothing on it to keep).
        val left = 10_000 - (SystemClock.uptimeMillis() - stopped)
        assertEquals(listOf("s1.load $dash"), h.eventsDuring { h.advance(left) })
        h.progress.onPageStart(h.session, dash)
        h.advance(delay * 4)
        assertTrue(h.loading.isShowing)
        assertFalse(h.loadingBar.isShowing)
        assertEquals(listOf("Glassworks", "Connecting to Home Assistant · 192.0.2.10"), h.loadingTexts())
    }

    @Test
    fun `a failed page change before the bar shows goes straight to unreachable`() = harness().use { h ->
        h.shown()
        h.progress.onPageStart(h.session, other)
        h.progress.onPageStop(h.session, false)
        h.advance(delay * 4)
        assertFalse(h.loadingBar.isShowing)
        assertTrue(h.loading.isShowing)
        assertTrue(h.loading.state is dev.glassworks.setup.LoadingOverlay.State.Unreachable)
    }

    @Test
    fun `Home Assistant's sign-in page is no page to keep`() = harness().use { h ->
        // Signed out, the dashboard lands on the sign-in page, which says it's drawn; the dashboard after it is a new
        // start for the panel, shown with the connecting screen as before.
        val authUrl = "$base/auth/authorize?client_id=x"
        h.progress.onPageStart(h.session, authUrl)
        h.progress.onPageStop(h.session, true)
        h.ready(authUrl, why = "page")
        h.advance(1_000)
        assertFalse(h.loading.isShowing)
        h.progress.onPageStart(h.session, dash)
        assertTrue(h.loading.isShowing)
        h.advance(delay * 4)
        assertFalse(h.loadingBar.isShowing)
    }

    @Test
    fun `a sign-in shows the next page with the connecting screen`() = harness().use { h ->
        h.shown()
        h.signIn(base)
        // What a stored sign-in tells every screen (HaAuth.signInStored), without its dashboard fetch.
        dev.glassworks.auth.HaAuth::class.java.getDeclaredMethod("notifyChanged").apply { isAccessible = true }.invoke(dev.glassworks.auth.HaAuth)
        h.idle()
        h.progress.onPageStart(h.session, "$dash?external_auth=1")
        assertTrue(h.loading.isShowing)
        h.advance(delay * 4)
        assertFalse(h.loadingBar.isShowing)
    }

    @Test
    fun `a crashed content process brings the connecting screen back for its new session`() = harness().use { h ->
        h.shown()
        h.content.onCrash(h.session)
        h.idle()
        h.progress.onPageStart(h.session, dash)
        assertTrue(h.loading.isShowing)
        h.advance(delay * 4)
        assertFalse(h.loadingBar.isShowing)
    }

    @Test
    fun `the bar takes no touch and sits on the top edge under every other layer`() = harness().use { h ->
        val bar = h.loadingBar
        val kids = h.rootChildren()
        assertEquals("over the page and the connecting screen", kids.indexOfFirst { it is dev.glassworks.setup.LoadingOverlay } + 1, kids.indexOf(bar))
        assertEquals(android.view.Gravity.TOP, (bar.layoutParams as android.widget.FrameLayout.LayoutParams).gravity)
        assertEquals(-1, bar.layoutParams.width)
        assertEquals((3 * h.activity.resources.displayMetrics.density).toInt(), bar.layoutParams.height)
        assertEquals(0f, bar.elevation)
        h.shown()
        h.progress.onPageStart(h.session, other)
        h.advance(delay)
        assertTrue(bar.isShowing)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 100f, 1f, 0)
        assertFalse("a touch on the bar goes to the page", bar.dispatchTouchEvent(down))
        down.recycle()
    }
}
