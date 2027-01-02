package dev.glassworks.settings

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.PanelExtensions
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.assist.VoiceUi
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.glassworksRuntime
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.S1Panes
import dev.glassworks.setup.SetupOverlay
import dev.glassworks.setup.ShardsInSetup
import dev.glassworks.setup.ShardsNote
import dev.glassworks.testing.FreshFrames
import dev.glassworks.video.Phase
import dev.glassworks.video.VideoItem
import dev.glassworks.video.VideoState
import java.time.Duration
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

/**
 * The hint that teaches the settings gesture on the S1 (a touchscreen): once setup has finished, it shows over the
 * drawn dashboard until Got it or five taps in the corner, and the corner still counts taps while it is up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class CornerHintTest {
    @get:Rule val frames = FreshFrames()

    @After fun tearDown() {
        TimerBoard.reset()
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
    }

    private fun GeckoPinHarness.hint(): CornerHint? = rootChildren().filterIsInstance<CornerHint>().singleOrNull()
    private fun GeckoPinHarness.menu(): KioskSettingsOverlay? = rootChildren().filterIsInstance<KioskSettingsOverlay>().singleOrNull()

    /** The dashboard, drawn: the page says so as content.js does. */
    private fun GeckoPinHarness.dashboardDrawn() {
        val port = connect(DASH)
        send(port, JSONObject().put("type", "ready").put("why", "test"), replies = 0)
        advance(2_500)
    }

    private fun harness(armed: Boolean) = GeckoPinHarness(prefs = {
        it.urlSetting = DASH
        it.haSeen = true
        it.checkCornerHint(setUpBefore = false) // the install's first start, before setup: a fresh panel
        if (armed) it.armCornerHint()
    })

    private fun GeckoPinHarness.state() = "setup ${rootChildren().filterIsInstance<SetupOverlay>().any { it.isShowing }}, loading ${loading.isShowing}, menu ${menu()?.isShowing == true}"

    private fun tap(v: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0).also { v.dispatchTouchEvent(it); it.recycle() }
        MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, x, y, 0).also { v.dispatchTouchEvent(it); it.recycle() }
    }

    @Test fun showsOverTheDrawnDashboardUntilGotIt() = harness(armed = true).use { h ->
        h.signIn(HA)
        h.dashboardDrawn()
        val hint = h.hint()
        assertTrue("the hint shows over the dashboard (${h.state()})", hint?.isShowing == true)
        val texts = texts(hint!!)
        assertTrue(texts.toString(), CornerHint.TITLE in texts && CornerHint.DETAIL in texts)

        val gotIt = views(hint).filterIsInstance<TextView>().single { it.text == "Got it" }
        assertTrue("room for a finger: ${gotIt.height}", gotIt.height >= 48 * gotIt.resources.displayMetrics.density - 1)
        gotIt.performClick()
        h.advance(2_500)
        assertFalse("Got it hides it", hint.isShowing)
        assertFalse("for good", KioskPrefs(h.app).cornerHintArmed)
    }

    @Test fun theGestureStillWorksThroughItAndEndsIt() = harness(armed = true).use { h ->
        h.signIn(HA)
        h.dashboardDrawn()
        assertTrue("shown (${h.state()})", h.hint()?.isShowing == true)
        val d = h.activity.resources.displayMetrics.density
        repeat(SettingsMenu.CORNER_TAPS - 1) { tap(h.activity.window.decorView, 20 * d, 20 * d); assertEquals("a dot for each", it + 1, h.hint()!!.filled) }
        h.advance(SettingsMenu.CORNER_WINDOW_MS + 100)
        assertEquals("too slow: from the start again", 0, h.hint()!!.filled)
        assertEquals("not built before the gesture", null, h.menu())
        repeat(SettingsMenu.CORNER_TAPS) { tap(h.activity.window.decorView, 20 * d, 20 * d) }
        h.idle()
        assertTrue("five taps in the corner open the menu", h.menu()?.isShowing == true)
        assertFalse("and the hint goes", h.hint()!!.isShowing)
        assertFalse(KioskPrefs(h.app).cornerHintArmed)
    }

    /**
     * It lies over the panes' layers, so it would hide a finished timer's name or the screensaver's clock. One screen to a
     * test: half a minute without Home Assistant brings up the setup screen.
     */
    private fun waitsFor(what: String, screen: (GeckoPinHarness) -> Pair<() -> Unit, () -> Unit>) = harness(armed = true).use { h ->
        h.signIn(HA)
        h.dashboardDrawn()
        // Assist draws for as long as it listens: a frame every 16 ms, as on a panel, not every one.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val hint = h.hint()!!
        val (up, gone) = screen(h)
        assertTrue("before $what", hint.isShowing)
        up()
        h.advance(100)
        assertFalse("$what has the screen to itself", hint.isShowing)
        h.advance(5_000)
        assertFalse("$what: for as long as it takes", hint.isShowing)
        gone()
        h.advance(2_500)
        assertTrue("after $what", hint.isShowing)
        assertTrue("$what didn't use it up", KioskPrefs(h.app).cornerHintArmed)
    }

    @Test fun itWaitsForAFinishedTimer() = waitsFor("a finished timer") { h ->
        val timers = h.rootChildren().filterIsInstance<TimerOverlay>().single();
        { TimerBoard.finished("Pasta"); timers.refresh() } to { TimerBoard.dismissFinished(); timers.refresh() }
    }

    @Test fun itWaitsForAssist() = waitsFor("Assist") { h ->
        val voice = h.rootChildren().filterIsInstance<VoiceOverlay>().single();
        { voice.update(VoiceUi("listening", seq = 1), true) } to { voice.update(VoiceUi("idle", seq = 2), true) }
    }

    @Test fun itWaitsForAVideo() = waitsFor("a video") { h ->
        val video = ((h.app as KioskApp).glassworks.app as S1Panes).video
        val clip = VideoState(VideoItem("http://192.0.2.20/clip.mp4", "A clip"), Phase.PLAYING, 1, durationMs = 120_000);
        { video.publish(clip) } to { video.publish(VideoState(generation = 1)) }
    }

    @Test fun itWaitsForTheScreensaver() = waitsFor("the screensaver") { h ->
        val page = MainActivity::class.java.declaredFields.single { PanelExtensions.Page::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(h.activity) as PanelExtensions.Page
        val layer = MainActivity::class.java.getDeclaredField("extensionLayer").apply { isAccessible = true }
        var photos = false
        val own = layer.get(h.activity) as PanelExtensions.Layer
        layer.set(h.activity, object : PanelExtensions.Layer by own { override val screensaverShowing get() = photos });
        { photos = true; page.setCovered(true) } to { photos = false; page.setCovered(false) }
    }

    /** What Vitro says of its More Info, its code keypad, a menu or the drawer. */
    @Test fun itAndTheNoteWaitForADialog() = waitForDialogs { h, open ->
        val host = MainActivity::class.java.declaredFields.single { PageHost::class.java.isAssignableFrom(it.type) }.apply { isAccessible = true }.get(h.activity) as PageHost
        host.onDialog(open)
    }

    /** What content.js says of a dialog on Home Assistant's own page. */
    @Test fun itAndTheNoteWaitForADialogOfThePage() = waitForDialogs { h, open -> h.says(open) }

    @Test fun aPageThatGoesTakesItsDialogAlong() = waitForDialogs { h, open -> if (open) h.says(true) else h.progress.onPageStart(h.session, DASH) }

    private fun GeckoPinHarness.says(open: Boolean) = send(connect(DASH), JSONObject().put("type", "dialog").put("open", open), replies = 0)

    /** At once, both ways, as for a call. */
    private fun waitForDialogs(dialog: (GeckoPinHarness, Boolean) -> Unit) {
        for (note in listOf(false, true)) harness(armed = !note).use { h ->
            h.signIn(HA)
            h.dashboardDrawn()
            if (note) h.shardsNote()
            h.advance(2_500)
            fun up() = if (note) h.noteUp() else h.hint()?.isShowing == true
            assertTrue("note $note: on the open dashboard (${h.state()})", up())
            dialog(h, true)
            h.advance(50)
            assertFalse("note $note: not over the dialog", up())
            h.advance(5_000)
            assertFalse("note $note: for as long as it's open", up())
            dialog(h, false)
            h.advance(50)
            assertTrue("note $note: back at once", up())
        }
    }

    private fun GeckoPinHarness.noteUp() = rootChildren().filterIsInstance<ShardsNote>().singleOrNull()?.isShowing == true

    private fun GeckoPinHarness.shardsNote() {
        val offer = PanelExtensions.Offer("tides", "Tides", "When the water comes.", listOf("network"), "Harbour Labs")
        val shards = ShardsInSetup({ listOf(offer) }, { _, done -> done("It didn't download.") }, post = { it() })
        shards.pick(offer.id, on = true)
        shards.add {}
        GlassworksRuntime::class.java.getDeclaredField("shardsInSetup").apply { isAccessible = true }.set(app.glassworksRuntime, shards)
    }

    /** What became of a shard picked in setup sits in the same corner: it waits for the same screens. */
    @Test fun theNoteAboutAShardWaitsForAFinishedTimer() = harness(armed = false).use { h ->
        h.signIn(HA)
        h.dashboardDrawn()
        h.shardsNote()
        fun note() = h.noteUp()
        h.advance(2_500)
        assertTrue("on the open dashboard (${h.state()})", note())
        val timers = h.rootChildren().filterIsInstance<TimerOverlay>().single()
        TimerBoard.finished("Pasta")
        timers.refresh()
        h.advance(100)
        assertFalse("the timer has the screen to itself", note())
        h.advance(5_000)
        assertFalse(note())
        TimerBoard.dismissFinished()
        timers.refresh()
        h.advance(2_500)
        assertTrue("still to be read", note())
    }

    /** A card in the corner leaves the dashboard as it is, and the hint with it. */
    @Test fun aRunningTimerLeavesItUp() = harness(armed = true).use { h ->
        h.signIn(HA)
        h.dashboardDrawn()
        TimerBoard.update(listOf(TimerBoard.Entry("p", "Pasta", 600, 480, true)))
        h.rootChildren().filterIsInstance<TimerOverlay>().single().refresh()
        h.advance(2_500)
        assertTrue(h.hint()!!.isShowing)
    }

    @Test fun nothingWhenSetupHasNotArmedIt() = harness(armed = false).use { h ->
        h.signIn(HA)
        h.dashboardDrawn()
        assertEquals("never added to the window", null, h.hint())
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun texts(v: View) = views(v).filterIsInstance<TextView>().map { it.text.toString() }.toList()

    private companion object {
        const val HA = "http://192.0.2.10:8123"
        const val DASH = "http://192.0.2.10:8123/lovelace/0"
    }
}
