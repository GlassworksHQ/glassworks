package dev.glassworks.engine.gecko

import android.os.SystemClock
import android.view.MotionEvent
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.s1.KioskApp
import dev.glassworks.engine.Page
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
        GeckoShadows.ShadowStorageController::class, GeckoShadows.ShadowPreferences::class,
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

    /** `ready` leaves the page's frame 150 ms to reach the glass, counted by the app. */
    private fun GeckoPinHarness.readySoon(settleMs: Long = 150) =
        send(connect(dash), JSONObject().put("type", "ready").put("why", "frontend/loaded").put("settleMs", settleMs), replies = 0)

    @Test
    fun `the connecting screen stays when the page starts over, fails or goes right after its ready`() {
        val ends = mapOf<String, (GeckoPinHarness) -> Unit>(
            "reloads" to { it.progress.onPageStart(it.session, dash) },
            "fails" to { it.progress.onPageStop(it.session, false) },
            "loses its process" to { it.content.onCrash(it.session) },
        )
        for ((what, end) in ends) harness().use { h ->
            h.progress.onPageStart(h.session, dash)
            h.readySoon()
            h.advance(100)
            assertTrue("$what: its frame isn't there yet", h.loading.isShowing)
            end(h)
            h.advance(3_000)
            assertTrue(what, h.loading.isShowing)
        }
    }

    @Test
    fun `the connecting screen goes once the page's frame is there, within a second whatever the page asks`() = harness().use { h ->
        h.progress.onPageStart(h.session, dash)
        h.readySoon()
        h.advance(149)
        assertFalse(h.logs("Glassworks").any { it.startsWith("Connecting screen hidden") })
        h.advance(1)
        assertTrue(h.logs("Glassworks").any { it.startsWith("Connecting screen hidden: ready, frontend/loaded") })
        h.newLoad()
        h.readySoon(settleMs = 600_000)
        h.advance(1_000)
        assertEquals(2, h.logs("Glassworks").count { it.startsWith("Connecting screen hidden: ready") })
    }

    /** The content process went: the connecting screen is back over a new session's page. */
    private fun GeckoPinHarness.newLoad() {
        content.onCrash(session)
        idle()
        progress.onPageStart(session, dash)
        assertTrue(loading.isShowing)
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

    /** The activity's page, saying itself that something is loading while [saysSo] does (Vitro's "Opening Energy", #3454). */
    private fun GeckoPinHarness.pageSaysLoading(saysSo: () -> Boolean) {
        val field = MainActivity::class.java.getDeclaredField("page").apply { isAccessible = true }
        val own = field.get(activity) as Page
        field.set(activity, object : Page by own { override val showsLoading get() = saysSo() })
    }

    @Test
    fun `a page that says itself it's loading gets no bar, until it no longer says so`() = harness().use { h ->
        h.shown()
        var says = true
        h.pageSaysLoading { says }
        h.progress.onPageStart(h.session, other)
        h.advance(delay * 10)
        assertFalse("one sign of loading", h.loadingBar.isShowing)
        // Its own sign has gone (cancelled, or a page that says nothing) and the page is still loading.
        says = false
        h.advance(delay)
        assertTrue(h.loadingBar.isShowing)
        // The bar is up as another such page starts: it gives way, and comes back the same.
        says = true
        h.progress.onPageStart(h.session, dash)
        h.advance(delay * 10)
        assertFalse(h.loadingBar.isShowing)
        says = false
        h.advance(delay)
        assertTrue(h.loadingBar.isShowing)
        h.ready(dash)
        h.advance(1_000)
        assertFalse(h.loadingBar.isShowing)
        h.advance(delay * 10)
        assertFalse("nothing left waiting", h.loadingBar.isShowing)
    }

    @Test
    fun `a bar already up gives way as soon as the page says it itself, before another page starts`() = harness().use { h ->
        h.shown()
        var says = false
        h.pageSaysLoading { says }
        h.progress.onPageStart(h.session, other)
        h.advance(delay)
        assertTrue(h.loadingBar.isShowing)
        // Vitro's "Opening Energy" comes up at the tap: its page starts only once the browser gets to it.
        says = true
        h.advance(delay)
        assertFalse("one sign of loading", h.loadingBar.isShowing)
        h.advance(delay * 10)
        assertFalse(h.loadingBar.isShowing)
        says = false
        h.advance(delay)
        assertTrue("still loading", h.loadingBar.isShowing)
        h.ready(other)
        h.advance(delay * 10)
        assertFalse("nothing left waiting", h.loadingBar.isShowing)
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

    /** Its page is a new session, empty until something answers there, which may be never. */
    @Test
    fun `a new address brings the connecting screen, not an empty page`() = harness().use { h ->
        h.shown()
        h.navigation.onLocationChange(h.session, "$dash?external_auth=1", mutableListOf(), false)
        val next = "http://192.0.2.30:8123/lovelace/0"
        h.newIntent(android.content.Intent().putExtra("url", next))
        h.progress.onPageStart(h.session, next)
        assertTrue(h.loading.isShowing)
        assertFalse("no picture of the old page over it", h.pageHold.isShowing)
        h.advance(delay * 4)
        assertTrue("nobody answers", h.loading.isShowing)
        assertFalse(h.loadingBar.isShowing)
    }

    @Test
    fun `the bar takes no touch and sits on the top edge under every other layer`() = harness().use { h ->
        val bar = h.loadingBar
        val kids = h.rootChildren()
        assertEquals("over the page and the connecting screen", kids.indexOfFirst { it is dev.glassworks.setup.LoadingOverlay } + 1, kids.indexOf(bar))
        assertEquals("the held picture right over the page", 1, kids.indexOf(h.pageHold))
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

    // ---- the sweep follows the window (review: an activity that goes leaves no animator running)

    @Test
    fun `the sweep stops when the bar leaves its window and starts again when it comes back up`() = harness().use { h ->
        h.shown()
        h.progress.onPageStart(h.session, other)
        h.advance(delay)
        val bar = h.loadingBar
        assertTrue(bar.isShowing)
        assertTrue(bar.sweeping)
        val root = bar.parent as android.view.ViewGroup
        val at = root.indexOfChild(bar)
        val lp = bar.layoutParams
        root.removeView(bar)
        assertFalse("detached: no sweep", bar.sweeping)
        root.addView(bar, at, lp)
        assertTrue("back while still up: sweeping again", bar.sweeping)
        h.ready(other)
        h.advance(1_000)
        assertFalse(bar.sweeping)
        root.removeView(bar)
        root.addView(bar, at, lp)
        assertFalse("back while hidden: no sweep", bar.sweeping)
    }

    @Test
    fun `a recreated activity leaves the old bar's sweep stopped`() = harness().use { h ->
        h.shown()
        h.progress.onPageStart(h.session, other)
        h.advance(delay)
        val old = h.loadingBar
        assertTrue(old.sweeping)
        h.controller.recreate()
        h.idle()
        assertFalse("the old activity's bar has no animator running", old.sweeping)
    }

    // ---- the fallback and the sign-in page (review)

    @Test
    fun `the fallback on Home Assistant's sign-in page doesn't make it a page to keep`() = harness().use { h ->
        val authUrl = "$base/auth/authorize?client_id=x"
        h.progress.onPageStart(h.session, authUrl)
        h.navigation.onLocationChange(h.session, authUrl, mutableListOf(), false)
        h.progress.onPageStop(h.session, true)
        h.advance(MainActivity.READY_FALLBACK_MS)
        assertFalse("the fallback showed the sign-in page", h.loading.isShowing)
        h.progress.onPageStart(h.session, dash)
        assertTrue("the dashboard after it gets the connecting screen", h.loading.isShowing)
        h.advance(delay * 4)
        assertFalse(h.loadingBar.isShowing)
        assertFalse(h.pageHold.isShowing)
    }

    @Test
    fun `the fallback on a dashboard makes it a page to keep`() = harness().use { h ->
        h.progress.onPageStart(h.session, dash)
        h.navigation.onLocationChange(h.session, dash, mutableListOf(), false)
        h.progress.onPageStop(h.session, true)
        h.advance(MainActivity.READY_FALLBACK_MS)
        assertFalse(h.loading.isShowing)
        h.progress.onPageStart(h.session, other)
        h.advance(delay)
        assertFalse(h.loading.isShowing)
        assertTrue(h.loadingBar.isShowing)
    }

    // ---- a browser's page change holds a picture of the old page (review)

    @Test
    fun `a browser's page change holds a picture of the old page until the new one is ready`() = harness().use { h ->
        h.shown()
        assertEquals(0, GeckoShadows.captures)
        h.progress.onPageStart(h.session, other)
        h.idle()
        assertEquals("one picture, at the page change", 1, GeckoShadows.captures)
        val picture = GeckoShadows.captured.single()
        assertTrue("the old page held on screen", h.pageHold.isShowing)
        assertFalse(h.loading.isShowing)
        // The new document paints its launch screen under the picture; the bar comes as before.
        h.content.onFirstContentfulPaint(h.session)
        h.advance(delay)
        assertTrue(h.pageHold.isShowing)
        assertTrue(h.loadingBar.isShowing)
        // A redirect of the same change takes no second picture (it would be of the new document).
        h.progress.onPageStart(h.session, "$other?external_auth=1")
        h.idle()
        assertEquals(1, GeckoShadows.captures)
        h.progress.onPageStop(h.session, true)
        h.advance(1_000)
        assertTrue("the document loaded, the frontend isn't drawn yet", h.pageHold.isShowing)
        h.ready(other)
        h.advance(1_000)
        assertFalse("ready: the picture fades into the new page", h.pageHold.isShowing)
        assertFalse(h.loadingBar.isShowing)
        assertTrue("the picture's memory goes with it", picture.isRecycled)
        assertTrue(h.logs("Glassworks").any { it.startsWith("Page held on screen") })
    }

    @Test
    fun `no picture of the page means the connecting screen for that change, never a blank page`() = harness().use { h ->
        h.shown()
        GeckoShadows.capture = "fail"
        h.progress.onPageStart(h.session, other)
        h.idle()
        assertFalse(h.pageHold.isShowing)
        assertTrue(h.loading.isShowing)
        assertEquals(listOf("Glassworks", "Connecting to Home Assistant · 192.0.2.10"), h.loadingTexts())
        h.advance(delay * 4)
        assertFalse(h.loadingBar.isShowing)
        assertTrue(h.logs("Glassworks").any { it.startsWith("No picture of the page: connecting screen") })
    }

    @Test
    fun `a picture that takes too long means the connecting screen, and comes to nothing when it's late`() = harness().use { h ->
        h.shown()
        GeckoShadows.capture = "never"
        h.progress.onPageStart(h.session, other)
        h.advance(MainActivity.HOLD_CAPTURE_MS - 1)
        assertFalse("the old page is still in the browser's view meanwhile", h.loading.isShowing)
        h.advance(1)
        assertTrue(h.loading.isShowing)
        assertFalse(h.pageHold.isShowing)
        assertTrue(h.logs("Glassworks").any { it.startsWith("No picture of the page within 100 ms") })
        // The page is ready: the screen goes as on any first load, and the next change holds a picture again.
        h.ready(other)
        h.advance(1_000)
        assertFalse(h.loading.isShowing)
        GeckoShadows.capture = "picture"
        h.progress.onPageStart(h.session, dash)
        h.idle()
        assertTrue(h.pageHold.isShowing)
        assertFalse(h.loading.isShowing)
    }

    @Test
    fun `a failed page change drops the picture for the unreachable screen`() = harness().use { h ->
        h.shown()
        h.progress.onPageStart(h.session, other)
        h.idle()
        val picture = GeckoShadows.captured.single()
        assertTrue(h.pageHold.isShowing)
        h.progress.onPageStop(h.session, false)
        assertFalse(h.pageHold.isShowing)
        assertTrue(picture.isRecycled)
        assertTrue(h.loading.state is dev.glassworks.setup.LoadingOverlay.State.Unreachable)
    }

    @Test
    fun `the held picture goes with the 15 s fallback too`() = harness().use { h ->
        h.shown()
        h.progress.onPageStart(h.session, other)
        h.progress.onPageStop(h.session, true)
        h.idle()
        assertTrue(h.pageHold.isShowing)
        h.advance(MainActivity.READY_FALLBACK_MS + 1_000)
        assertFalse(h.pageHold.isShowing)
        assertFalse(h.loading.isShowing)
    }

    @Test
    fun `the first load takes no picture`() = harness().use { h ->
        h.progress.onPageStart(h.session, dash)
        h.idle()
        assertEquals(0, GeckoShadows.captures)
        assertFalse(h.pageHold.isShowing)
        assertTrue(h.loading.isShowing)
    }

    // ---- second review: a fresh picture each change, and the page's own frame

    /**
     * Robolectric runs a view's animation frames as soon as the looper idles, so a fade is over before the next line.
     * Paused, frames (and the messages a pending layout pass holds back) run only as the clock moves: a 16 ms step runs
     * the page's ready and leaves its 150 ms fade under way when the test acts.
     */
    private fun pausedFrames() = org.robolectric.shadows.ShadowChoreographer.setPaused(true)

    @org.junit.After fun framesRunAgain() = org.robolectric.shadows.ShadowChoreographer.setPaused(false)

    private fun GeckoPinHarness.heldBitmap() = (pageHold.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap

    @Test
    fun `a page change while the last picture fades out holds a fresh picture, never the older one`() = harness().use { h ->
        h.shown()
        pausedFrames()
        h.progress.onPageStart(h.session, other)
        h.idle()
        val first = GeckoShadows.captured.single()
        assertEquals(first, h.heldBitmap())
        // The new page is ready: its picture starts to fade out.
        h.ready(other)
        h.advance(16)
        assertTrue("its fade has begun, the picture still up", h.pageHold.isShowing)
        // Another change now (an intent's open or reload): a new picture, of the page that was just ready.
        h.progress.onPageStart(h.session, dash)
        h.advance(16)
        assertEquals("a fresh picture", 2, GeckoShadows.captures)
        val second = GeckoShadows.captured[1]
        assertEquals(second, h.heldBitmap())
        assertTrue("the older picture is gone", first.isRecycled)
        assertFalse(second.isRecycled)
        assertTrue(h.pageHold.isShowing)
        assertEquals(1f, h.pageHold.alpha)
        h.advance(1_000)
        assertTrue("held until this change's page is ready", h.pageHold.isShowing)
        framesRunAgain() // this fade runs to its end
        h.ready(dash)
        h.advance(1_000)
        assertFalse(h.pageHold.isShowing)
        assertTrue(second.isRecycled)
    }

    @Test
    fun `a page change while the last picture fades out gets the connecting screen if no fresh picture comes`() = harness().use { h ->
        h.shown()
        pausedFrames()
        h.progress.onPageStart(h.session, other)
        h.idle()
        val first = GeckoShadows.captured.single()
        h.ready(other)
        h.advance(16)
        assertTrue("its fade has begun, the picture still up", h.pageHold.isShowing)
        GeckoShadows.capture = "fail"
        h.progress.onPageStart(h.session, dash)
        h.advance(16)
        assertTrue("the older picture is never shown again", first.isRecycled)
        assertFalse(h.pageHold.isShowing)
        assertTrue(h.loading.isShowing)
    }

    @Test
    fun `the held picture sits where the page does, in a notification's half-screen view`() = harness().use { h ->
        val host = MainActivity::class.java.getDeclaredField("overlayHost").apply { isAccessible = true }.get(h.activity) as dev.glassworks.OverlayHost
        val pageView = h.rootChildren().first()
        val area = android.graphics.Rect(240, 90, 1200, 630)
        host.placePage(area)
        fun frame(v: android.view.View) = (v.layoutParams as android.widget.FrameLayout.LayoutParams).let { listOf(it.leftMargin, it.topMargin, it.width, it.height) }
        assertEquals(listOf(240, 90, 960, 540), frame(pageView))
        assertEquals("the same frame as the page", frame(pageView), frame(h.pageHold))
        h.shown()
        h.progress.onPageStart(h.session, other)
        h.idle()
        assertTrue(h.pageHold.isShowing)
        assertEquals(frame(pageView), frame(h.pageHold))
        // Full screen again with the page.
        host.placePage(null)
        assertEquals(listOf(0, 0, -1, -1), frame(h.pageHold))
        assertEquals(frame(pageView), frame(h.pageHold))
    }
}
