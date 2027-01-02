/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.s1

import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.GlassworksRuntime
import dev.glassworks.MainActivity
import dev.glassworks.PanelExtensions
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.assist.VoiceUi
import dev.glassworks.auth.HaAuth
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.glassworksRuntime
import dev.glassworks.notifications.NotificationCenter
import dev.glassworks.notifications.NotificationOutputs
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.notifications.NotificationStore
import dev.glassworks.notifications.Sound
import dev.glassworks.pane.PanelEvent
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.setup.ShardsInSetup
import dev.glassworks.setup.ShardsNote
import dev.glassworks.shard.Claim
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.testing.FreshFrames
import dev.glassworks.timers.EdgePillView
import dev.glassworks.timers.TimerChimes
import dev.glassworks.timers.TimerDoneView
import dev.glassworks.timers.TimersPane
import dev.glassworks.ui.Mockup
import dev.glassworks.video.Phase
import dev.glassworks.video.VideoControls
import dev.glassworks.video.VideoHub
import dev.glassworks.video.VideoItem
import dev.glassworks.video.VideoOverlay
import dev.glassworks.video.VideoState
import java.time.Duration
import java.util.concurrent.CompletableFuture
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

/** The real MainActivity with more than one thing that wants the screen: who shows, who gets the touch and who gets Back. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-mdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class WhoHasTheScreenTest {
    private val dash = "http://192.0.2.10:8123/lovelace/0"

    @get:Rule val frames = FreshFrames()

    /** Frames come every 16 ms: otherwise a fade is over the moment the test looks. */
    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun tearDown() {
        TimerBoard.reset()
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
    }

    private inline fun <reified T : View> GeckoPinHarness.layer(): T = rootChildren().filterIsInstance<T>().single()
    private val GeckoPinHarness.panes get() = (app as KioskApp).glassworks.app as S1Panes

    /** A dashboard that counts the taps it gets, right over the page. */
    private class Dashboard(h: GeckoPinHarness) {
        var taps = 0
        init {
            val root = h.rootChildren().first().parent as FrameLayout
            root.addView(View(h.activity).apply {
                setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) taps++; true }
            }, 1, FrameLayout.LayoutParams(-1, -1))
            h.idle()
        }
    }

    /** Signed in, with its dashboard drawn. */
    private fun run(block: (GeckoPinHarness, Dashboard) -> Unit) = GeckoPinHarness(prefs = { it.urlSetting = dash; it.haSeen = true }).use { h ->
        h.signIn("http://192.0.2.10:8123")
        h.advance(1_000) // the engine opens after the first frames
        h.navigation.onLocationChange(h.session, dash, mutableListOf(), false)
        h.send(h.connect(dash), JSONObject().put("type", "ready").put("why", "test"), replies = 0)
        h.advance(2_500)
        block(h, Dashboard(h))
    }

    /** Robolectric's window never shows, so it lays nothing out after the start. */
    private fun GeckoPinHarness.layout() {
        val root = rootChildren().first().parent as View
        Mockup.layout(root, root.width, root.height)
    }

    /** In steps of a frame: animations stand still through one long jump. */
    private fun GeckoPinHarness.pass(ms: Int) = repeat(ms / 16 + 1) { advance(16) }

    /** At ([x], [y]) in the activity's own frame: Robolectric's window has a title bar over it. */
    private fun GeckoPinHarness.tap(x: Float, y: Float) {
        layout()
        val root = IntArray(2).also((rootChildren().first().parent as View)::getLocationInWindow)
        val at = SystemClock.uptimeMillis()
        for ((action, ms) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 20L)) {
            val e = MotionEvent.obtain(at, at + ms, action, x + root[0], y + root[1], 0)
            activity.dispatchTouchEvent(e)
            e.recycle()
        }
        advance(16) // a layout that's due holds a click back until its frame
    }

    /** The finished timers' screen, or what's left of it on its way out. */
    private val TimerOverlay.doneScreen get() = getChildAt(4) as TimerDoneView
    private val TimerOverlay.ringing get() = childCount > 0 && doneScreen.showing

    private fun GeckoPinHarness.ring(vararg names: String): TimerOverlay {
        for (name in names) TimerBoard.finished(name)
        val timers = layer<TimerOverlay>()
        timers.refresh()
        pass(500)
        assertTrue("the finished timer shows", timers.ringing)
        return timers
    }

    private fun GeckoPinHarness.listen(): VoiceOverlay {
        val voice = layer<VoiceOverlay>()
        voice.update(VoiceUi("listening", seq = 1), enabled = true)
        pass(500)
        assertEquals("Assist shows", View.VISIBLE, voice.visibility)
        return voice
    }

    private class Player(private val hub: VideoHub) : VideoControls {
        var closed = 0
        var paused = 0
        /** Each time it was asked to stand aside (true) and to go on. */
        val aside = ArrayList<Boolean>()
        override fun stepAside(on: Boolean) { aside += on }
        override fun pausePicture() { paused++ }
        override fun toggle() { paused++ }
        override fun seekBy(deltaMs: Long) {}
        override fun seekTo(ms: Long) {}
        override fun setSpeed(speed: Float) {}
        override fun retry() {}
        override fun close() { closed++; hub.publish(VideoState(generation = hub.state.generation)) }
        override fun positionMs() = 30_000L
        override fun bufferedMs() = 60_000L
    }

    private val clip = VideoState(
        VideoItem("http://192.0.2.20/clip.mp4", "A clip"), Phase.PLAYING, 1, durationMs = 120_000, seekable = true, videoWidth = 1280, videoHeight = 720,
    )

    private fun GeckoPinHarness.play(state: VideoState = clip): Player {
        val hub = panes.video
        val player = Player(hub).also(hub::attach)
        hub.publish(state)
        pass(500)
        return player
    }

    // ---- 1: a screen on its way out

    @Test fun aTouchWhileTheFinishedTimerFadesStaysWithIt() = run { h, dashboard ->
        h.ring("Pasta")
        h.tap(480f, 100f)
        assertTrue("the first tap dismisses it", TimerBoard.done.isEmpty())
        h.pass(60)
        assertEquals("still fading", View.VISIBLE, h.layer<TimerOverlay>().doneScreen.visibility)
        h.tap(80f, 400f) // elsewhere, so no double tap
        assertEquals(0, dashboard.taps)
        h.pass(500)
        h.tap(80f, 400f)
        assertEquals("gone: the dashboard's again", 1, dashboard.taps)
    }

    @Test fun aTouchWhileAssistFadesStaysWithIt() = run { h, dashboard ->
        val voice = h.listen()
        h.tap(480f, 100f)
        h.pass(60)
        assertEquals("still fading", View.VISIBLE, voice.visibility)
        h.tap(80f, 400f)
        assertEquals(0, dashboard.taps)
        h.pass(500)
        h.tap(80f, 400f)
        assertEquals(1, dashboard.taps)
    }

    @Test fun aDoubleTapThatEndsATimerWithAnimationsOffPressesNothingUnderIt() = run { h, dashboard ->
        Settings.Global.putFloat(h.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            h.ring("Pasta")
            h.tap(480f, 100f)
            assertEquals("gone at once", View.GONE, h.layer<TimerOverlay>().doneScreen.visibility)
            h.pass(80)
            h.tap(482f, 102f)
            assertEquals(0, dashboard.taps)
            h.pass(80)
            h.tap(480f, 100f)
            assertEquals("only the second tap is the timer's", 1, dashboard.taps)
        } finally {
            Settings.Global.putFloat(h.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test fun aDoubleTapOnTheVideosCloseOnlyClosesIt() = run { h, dashboard ->
        val player = h.play()
        val video = h.layer<VideoOverlay>()
        h.layout()
        video.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(video.width, video.height, android.graphics.Bitmap.Config.ARGB_8888)))
        h.tap(908f, 48f)
        assertEquals("Close", 1, player.closed)
        h.pass(80)
        h.tap(908f, 48f)
        assertEquals(0, dashboard.taps)
        h.pass(400)
        h.tap(908f, 48f)
        assertEquals(1, dashboard.taps)
    }

    // ---- 2: a call over a full-screen video

    /** A call as the Intercom shard shows it: urgent, with its own Answer. */
    private class Call(h: GeckoPinHarness, mic: Claim? = null, private val onTap: (Call) -> Unit = {}) {
        var answered = 0
        val closed: Boolean get() = !overlay.isShowing
        private val overlay: Overlay

        init {
            val cards = Class.forName("dev.glassworks.ShardExtensions").getDeclaredField("overlays").apply { isAccessible = true }.get(h.app.glassworks.extensions)
            val host = Class.forName("dev.glassworks.shards.ShardOverlays\$Host").declaredConstructors.single { it.parameterCount == 5 }
                .newInstance(cards, "intercom", "Intercom", mic, { run: () -> Unit -> run() }) as OverlayHost
            val answer = View(h.activity).apply {
                layoutParams = ViewGroup.LayoutParams(-1, -1)
                setOnClickListener { answered++; onTap(this@Call) }
            }
            overlay = host.show(answer, OverlayOptions(urgent = true, ownDismiss = true))
            repeat(32) { h.advance(16) }
        }

        fun end() = overlay.dismiss()
    }

    private fun cards(h: GeckoPinHarness): Any = Class.forName("dev.glassworks.ShardExtensions").getDeclaredField("overlays").apply { isAccessible = true }.get(h.app.glassworks.extensions)!!

    /** A shard's small card of words, which can't wait either. */
    private fun GeckoPinHarness.smallCall(): Overlay {
        val host = Class.forName("dev.glassworks.shards.ShardOverlays\$Host").declaredConstructors.single { it.parameterCount == 5 }
            .newInstance(cards(this), "intercom", "Intercom", null, { run: () -> Unit -> run() }) as OverlayHost
        return host.showText("Front door", "Someone is there.", OverlayOptions(urgent = true))
    }

    /** What setup left to say about a shard, on the open dashboard. */
    private fun GeckoPinHarness.note(): ShardsNote {
        val offer = PanelExtensions.Offer("tides", "Tides", "When the water comes.", listOf("network"), "Harbour Labs")
        val shards = ShardsInSetup({ listOf(offer) }, { _, done -> done("It didn't download.") }, post = { it() })
        shards.pick(offer.id, on = true)
        shards.add {}
        GlassworksRuntime::class.java.getDeclaredField("shardsInSetup").apply { isAccessible = true }.set(app.glassworksRuntime, shards)
        advance(2_500)
        return layer<ShardsNote>().also { assertTrue("the note is there", it.isShowing) }
    }

    /**
     * A card with only a part of the screen: setup's note waits for it, and the dashboard beside it is still the dashboard. A
     * double tap there that outlives the card is two taps on the dashboard, and not one on a screen that went.
     */
    private fun besideASmallCard(h: GeckoPinHarness, dashboard: Dashboard, show: () -> Unit, gone: () -> Unit) {
        val note = h.note()
        show()
        h.advance(2_500)
        assertFalse("the note waits", note.isShowing)
        val before = dashboard.taps
        h.tap(80f, 400f)
        assertEquals("the dashboard is open beside the card", before + 1, dashboard.taps)
        gone()
        h.advance(80)
        h.tap(82f, 402f)
        assertEquals("the second tap is for the dashboard too", before + 2, dashboard.taps)
        h.advance(2_500)
        assertTrue("still to be read", note.isShowing)
    }

    @Test fun aNotificationsCardHidesTheNoteAndLeavesTheDashboardItsTaps() = run { h, dashboard ->
        h.notifications { center ->
            val notes = h.layer<NotificationOverlay>()
            notes.dispatchWindowVisibilityChanged(View.VISIBLE)
            besideASmallCard(h, dashboard, show = {
                center.handle("The laundry is done", "Washer", "{}")
                h.pass(300)
                assertTrue("its card is in front", notes.interruptsIdle)
                assertFalse("and not the whole screen", notes.coversScreen)
            }, gone = { h.panes.notifications.update { it.copy(cards = emptyList()) } })
        }
    }

    @Test fun aSmallUrgentCardHidesTheNoteAndLeavesTheDashboardItsTaps() = run { h, dashboard ->
        var card: Overlay? = null
        besideASmallCard(h, dashboard, show = { card = h.smallCall(); h.pass(300) }, gone = { card!!.dismiss() })
    }

    /** What of the player can be seen: nothing of a transparent or hidden layer. */
    private fun VideoOverlay.seen() = visibility == View.VISIBLE && alpha > 0f

    private fun VideoOverlay.picture() = (0 until childCount).map(::getChildAt).filterIsInstance<SurfaceView>().single()

    @Test fun aCallIsSeenAndAnsweredOverAFullScreenVideoAndTheVideoComesBack() = run { h, dashboard ->
        for (phase in listOf(Phase.PLAYING, Phase.PAUSED)) {
            val player = h.play(clip.copy(phase = phase))
            val video = h.layer<VideoOverlay>()
            assertTrue(video.seen())
            assertEquals(View.VISIBLE, video.picture().visibility)
            val call = Call(h)
            assertFalse("$phase: the player is out of sight", video.seen())
            assertEquals("$phase: and silent", listOf(true), player.aside)
            assertEquals("and so is the surface its picture is on", View.GONE, video.picture().visibility)
            h.tap(480f, 260f)
            assertEquals("$phase: one tap answers", 1, call.answered)
            h.panes.video.publish(clip.copy(phase = phase, stalled = true))
            h.pass(300)
            assertFalse("still, whatever the player says", video.seen())
            call.end()
            h.pass(1_000)
            assertTrue("$phase: the video is back", video.seen())
            assertEquals(View.VISIBLE, video.picture().visibility)
            assertEquals("$phase: it goes on once", listOf(true, false), player.aside)
            assertEquals("as it was: nobody pressed anything", 0, player.paused + player.closed)
            h.panes.video.publish(VideoState(generation = 1))
            h.pass(500)
        }
        assertEquals(0, dashboard.taps)
    }

    @Test fun aVideoThatEndsOrStartsDuringACallWaitsForItsEnd() = run { h, _ ->
        h.play()
        val video = h.layer<VideoOverlay>()
        var call = Call(h)
        h.panes.video.publish(VideoState(generation = 1))
        h.pass(300)
        call.end()
        h.pass(1_000)
        assertFalse("it ended meanwhile", video.seen())
        call = Call(h)
        h.panes.video.publish(clip.copy(generation = 2))
        h.pass(300)
        assertFalse("a new one waits", video.seen())
        call.end()
        h.pass(1_000)
        assertTrue(video.seen())
    }

    // ---- 4: a notification's view over a full-screen video

    /** The notifications pane's own center, on the app's hub. */
    private fun GeckoPinHarness.notifications(block: (NotificationCenter) -> Unit) {
        val hub = panes.notifications
        val center = NotificationCenter(
            NotificationStore({ 0L }),
            object : NotificationOutputs {
                override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) =
                    hub.update { it.copy(cards = cards, page = page, list = list) }
                override fun wake(overNight: Boolean) {}
                override fun play(sound: Sound, critical: Boolean) {}
            },
            report = {}, doNotDisturb = { false }, haBase = { "http://192.0.2.10:8123" }, now = { 0L },
            schedule = { _, _ -> CompletableFuture<Unit>() },
        )
        hub.attach(center)
        try { block(center) } finally { hub.detach(center) }
    }

    @Suppress("DEPRECATION")
    @Test fun aDoorbellsViewIsSeenAndUsedOverAFullScreenVideoAndTheVideoComesBack() = run { h, dashboard ->
        h.notifications { center ->
            h.layer<NotificationOverlay>().dispatchWindowVisibilityChanged(View.VISIBLE) // as on a panel whose screen is on
            val player = h.play()
            val video = h.layer<VideoOverlay>()
            for (size in listOf("full", "half")) {
                val before = dashboard.taps
                center.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0","timeout":30,"size":"$size"}""")
                h.pass(1_000)
                assertFalse("$size: the player is out of sight", video.seen())
                assertEquals(View.GONE, video.picture().visibility)
                h.tap(720f, 100f)
                assertEquals("$size: the view takes the touch", before + 1, dashboard.taps)
                h.activity.onBackPressed()
                h.pass(1_000)
                assertEquals("$size: Back closed the view, not the hidden video", 0, player.closed)
                assertTrue("$size: the video is back", video.seen())
                assertEquals(0, player.paused)
            }
            player.aside.clear()
            val call = Call(h)
            center.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0"}""")
            h.pass(500)
            call.end()
            h.pass(1_000)
            assertFalse("the call is over, the view still shows", video.seen())
            h.activity.onBackPressed()
            h.pass(1_000)
            assertTrue(video.seen())
            assertEquals("one after the other is one wait", listOf(true, false), player.aside)
        }
    }

    // ---- 5: Back

    @Suppress("DEPRECATION")
    private fun GeckoPinHarness.back(): List<String> = eventsDuring { activity.onBackPressed() }

    @Test fun backDismissesARingingTimerAndNeverTheHiddenPage() = run { h, _ ->
        h.navigation.onCanGoBack(h.session, true)
        TimerBoard.finished("Pasta")
        h.layer<TimerOverlay>().refresh()
        h.pass(50)
        assertEquals("meant for the page, just as it came up", emptyList<String>(), h.back())
        assertEquals("the timer rings on", 1, TimerBoard.done.size)
        h.pass(500)
        assertEquals(emptyList<String>(), h.back())
        assertTrue("dismissed", TimerBoard.done.isEmpty())
        assertEquals("pressed twice, while it fades", emptyList<String>(), h.back())
        h.pass(500)
        assertEquals("then it's the page's", listOf("s1.goBack"), h.back())
    }

    @Test fun backClosesAssistFirstThenTheTimerUnderIt() = run { h, _ ->
        h.navigation.onCanGoBack(h.session, true)
        val timers = h.ring("Pasta")
        val voice = h.listen()
        var cancelled = 0
        voice.onCancel = { cancelled++ }
        assertEquals(emptyList<String>(), h.back())
        h.pass(500)
        assertEquals("Assist is gone and stopped", View.GONE to 1, voice.visibility to cancelled)
        assertTrue("the timer under it still rings", timers.ringing)
        h.back()
        assertTrue(TimerBoard.done.isEmpty())

        h.pass(500)
        voice.update(VoiceUi("listening", seq = 2), enabled = true)
        voice.update(VoiceUi("question", reply = "Which room?", seq = 3), enabled = true)
        h.pass(500)
        voice.onAnswer = { throw AssertionError("Back is no answer") }
        assertEquals(emptyList<String>(), h.back())
        h.pass(500)
        assertEquals("a question too", View.GONE, voice.visibility)
    }

    @Test fun backUnderACriticalAlertReachesNothing() = run { h, _ ->
        h.navigation.onCanGoBack(h.session, true)
        h.notifications { center ->
            val voice = h.listen()
            center.handle("The leak sensor turned on.", "Water under the sink", """{"priority":"critical"}""")
            h.pass(1_000)
            assertEquals(emptyList<String>(), h.back())
            h.pass(500)
            assertEquals("the alert still waits for its button", 1, h.panes.notifications.state.list.size)
            assertEquals("and Assist under it goes on", View.VISIBLE, voice.visibility)
        }
    }

    @Test fun aRunningTimerLeavesBackToThePage() = run { h, _ ->
        h.navigation.onCanGoBack(h.session, true)
        TimerBoard.update(listOf(TimerBoard.Entry("p", "Pasta", 600, 480, true)))
        h.layer<TimerOverlay>().refresh()
        h.pass(500)
        assertEquals(listOf("s1.goBack"), h.back())
        assertEquals(1, TimerBoard.timers.size)
    }

    // ---- a call, or a notification's view, over a finished timer

    private object Mic : Claim {
        override val isHeld = true
        override fun take() = true
        override fun release() {}
    }

    /** The timers' pane as the device runs it, told of calls by the shards, with chimes that only count. */
    private class Timers(h: GeckoPinHarness) {
        var played = 0
        var cut = 0
        val overlay = h.rootChildren().filterIsInstance<TimerOverlay>().single()
        val pane = TimersPane(
            TimerChimes({ _, _ -> CompletableFuture<Unit>() }, { heard -> played++; heard(); 0L }, { cut++ }),
            ui = { it() }, wakeScreen = {}, screenChanged = { overlay.refresh() }, screenUsed = {}, screenOn = { true },
        ).apply { start() }

        init {
            Class.forName("dev.glassworks.ShardExtensions").getDeclaredField("tellCall").apply { isAccessible = true }
                .set(h.app.glassworks.extensions, { on: Boolean -> pane.onEvent(PanelEvent.CallShowing(on)) })
        }

        fun finish(name: String, id: String) {
            pane.onEvent(PanelEvent.TimerFinished(name, id, totalSeconds = 600))
            pane.onEvent(PanelEvent.TimersChanged(emptyList()))
        }

        fun names() = views(overlay).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
        fun pills() = views(overlay).filterIsInstance<EdgePillView>().filter { it.isShown }.map { it.timer!!.label to it.timer!!.secondsLeft(SystemClock.elapsedRealtime()) }
        private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    }

    @Test fun aCallComesBeforeARingingTimerAndTheTimerRingsAgainAfterIt() = run { h, dashboard ->
        val timers = Timers(h)
        timers.finish("Pasta", "p")
        h.pass(500)
        assertTrue(timers.overlay.ringing)
        val call = Call(h, Mic)
        assertEquals("gone at once, not faded", View.GONE, timers.overlay.doneScreen.visibility)
        assertEquals("its chimes too", 1 to 1, timers.played to timers.cut)
        assertEquals("a small sign of it, where the timers are", listOf("Pasta" to 0), timers.pills())
        h.tap(480f, 260f)
        assertEquals("one tap answers", 1, call.answered)
        h.advance(5_000) // the clock can't go far here: without Home Assistant the setup screen comes up
        assertFalse(timers.overlay.ringing)
        val before = TimerBoard.done.single().at
        assertFalse("its minute waits", TimerBoard.expire(before + 90_000))
        call.end()
        h.pass(600)
        assertTrue("back", timers.overlay.ringing)
        assertEquals("and it rings again", 2, timers.played)
        assertTrue(timers.pills().isEmpty())
        val back = TimerBoard.done.single().at
        assertTrue("a new one", back >= before + 5_000)
        h.advance(5_000)
        assertTrue(timers.overlay.ringing)
        assertTrue("it ends like any other", TimerBoard.expire(back + TimerBoard.DONE_HOLD_MS))
        timers.overlay.refresh()
        h.pass(2_000)
        assertEquals("and never comes again", 2, timers.played)
        assertEquals(View.GONE, timers.overlay.doneScreen.visibility)
        assertEquals(0, dashboard.taps)
    }

    @Test fun timersThatEndDuringACallAreAllNamedAfterIt() = run { h, _ ->
        val timers = Timers(h)
        val call = Call(h, Mic)
        timers.finish("Pasta", "p")
        timers.finish("Eggs", "e")
        h.pass(300)
        assertFalse(timers.overlay.ringing)
        assertEquals(0, timers.played)
        assertEquals(setOf("Pasta" to 0, "Eggs" to 0), timers.pills().toSet())
        call.end()
        h.pass(600)
        assertEquals(1, timers.played)
        assertTrue(timers.names().toString(), "Pasta and Eggs" in timers.names())
    }

    @Test fun aSecondTapOnDeclineDoesNotStopTheTimerThatWaited() = run { h, _ ->
        val timers = Timers(h)
        timers.finish("Pasta", "p")
        h.pass(500)
        val call = Call(h, Mic) { it.end() }
        h.tap(480f, 260f)
        assertTrue(call.closed)
        h.advance(80)
        h.tap(482f, 262f)
        h.pass(500)
        assertTrue("it rings on", timers.overlay.ringing)
        h.tap(480f, 260f)
        assertTrue("a tap meant for it stops it", TimerBoard.done.isEmpty())
    }

    @Test fun backDeclinesTheCallAndThenStopsTheTimer() = run { h, _ ->
        h.navigation.onCanGoBack(h.session, true)
        val timers = Timers(h)
        timers.finish("Pasta", "p")
        h.pass(500)
        val call = Call(h, Mic)
        assertEquals(emptyList<String>(), h.back())
        assertTrue("the call is on top", call.closed)
        assertEquals(1, TimerBoard.done.size)
        h.pass(80)
        h.back()
        assertEquals("pressed twice: the timer has only just come back", 1, TimerBoard.done.size)
        h.pass(500)
        assertTrue(timers.overlay.ringing)
        h.back()
        assertTrue(TimerBoard.done.isEmpty())
    }

    @Test fun aTimerThatHomeAssistantStopsDuringACallStaysGone() = run { h, _ ->
        val timers = Timers(h)
        timers.finish("Pasta", "p")
        val call = Call(h, Mic)
        timers.pane.onEvent(PanelEvent.TimersChanged(emptyList(), cancelledId = "p"))
        h.pass(100)
        assertTrue(timers.pills().isEmpty())
        call.end()
        h.pass(1_000)
        assertFalse(timers.overlay.ringing)
        assertEquals(1, timers.played)
    }

    /** A half view's picture of the dashboard and its bar lie over the panel's calls. A call is seen and answered whole all the same. */
    @Test fun aCallOverAHalfScreenView() = run { h, dashboard ->
        h.notifications { center ->
            val notes = h.layer<NotificationOverlay>()
            notes.dispatchWindowVisibilityChanged(View.VISIBLE)
            TimerBoard.update(listOf(TimerBoard.Entry("t", "Tea", 300, 130, true)))
            val timers = h.layer<TimerOverlay>()
            timers.refresh()
            fun middle(): Float { repeat(40) { h.layout(); h.advance(16) }; val dock = timers.getChildAt(1); return dock.x + dock.width / 2f }
            center.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0","size":"half"}""")
            h.pass(1_000)
            val w = notes.width
            assertEquals("the timers are beside the view", w / 4f, middle(), 2f)
            val call = Call(h, Mic)
            h.tap(w * 0.3f, 260f)
            assertEquals("on the picture's side too", 1, call.answered)
            assertEquals("and the view wasn't closed by it", 1, h.panes.notifications.state.list.size)
            assertEquals("the timers sit as in any call", w / 2f, middle(), 2f)
            h.back()
            assertTrue("Back is the call's", call.closed)
            h.pass(80)
            h.tap(w * 0.3f, 260f)
            h.pass(1_000)
            assertEquals("the view is back", w / 4f, middle(), 2f)
            val taps = dashboard.taps
            h.tap(w * 0.75f, 200f)
            assertEquals("and takes its own touches", taps + 1, dashboard.taps)
            h.back()
            h.pass(500)
            assertTrue("then Back is the view's", h.panes.notifications.state.list.isEmpty())
        }
    }

    /** So does the open list. */
    @Test fun aCallClosesTheListOfNotifications() = run { h, _ ->
        h.notifications { center ->
            val notes = h.layer<NotificationOverlay>()
            center.handle("The laundry is done", "Washer", "{}")
            h.pass(300)
            notes.openList()
            h.pass(500)
            assertTrue(notes.listOpen)
            val call = Call(h, Mic)
            assertFalse(notes.listOpen)
            h.tap(480f, 260f)
            assertEquals(1, call.answered)
        }
    }

    /** The settings opened over that list have the keys, and the list under them doesn't. */
    @Test fun aMenuOverTheListOfNotificationsHasTheKeys() = run { h, _ ->
        h.notifications { center ->
            val notes = h.layer<NotificationOverlay>()
            center.handle("The laundry is done", "Washer", "{}")
            h.pass(300)
            notes.openList()
            h.pass(500)
            MainActivity::class.java.getDeclaredMethod("showSettings").apply { isAccessible = true }.invoke(h.activity)
            h.pass(500)
            h.layout()
            assertTrue("the list is still there", notes.listOpen && notes.hidesBehind)
            h.activity.currentFocus?.clearFocus()
            notes.requestFocus()
            SystemClock.uptimeMillis().let { at -> for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) h.activity.dispatchKeyEvent(KeyEvent(at, at, a, KeyEvent.KEYCODE_DPAD_DOWN, 0)) }
            val menu = h.rootChildren().filterIsInstance<dev.glassworks.settings.KioskSettingsOverlay>().single()
            assertTrue("the focus is on ${h.activity.currentFocus}", menu.hasFocus())
            assertTrue("the list isn't read under it", notes !in h.read() && menu in h.read())
        }
    }

    /** Everything at once: a video, a timer over it, the doorbell's view over that, and a call. Each comes back in its turn. */
    @Test fun aCallOverAViewOverATimerOverAVideo() = run { h, dashboard ->
        h.notifications { center ->
            h.layer<NotificationOverlay>().dispatchWindowVisibilityChanged(View.VISIBLE)
            val player = h.play()
            val video = h.layer<VideoOverlay>()
            val timers = Timers(h)
            timers.finish("Pasta", "p")
            h.pass(500)
            assertTrue("a timer doesn't stop the film", timers.overlay.ringing && player.aside.isEmpty())
            center.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0"}""")
            h.pass(1_000)
            val call = Call(h, Mic)
            assertEquals(listOf(true), player.aside)
            assertEquals("the chimes end with the call", 1 to 1, timers.played to timers.cut)
            h.tap(480f, 260f)
            assertEquals(1, call.answered)
            call.end()
            h.pass(1_000)
            assertEquals("heard again, behind the view", 2, timers.played)
            assertFalse("the view has the screen", timers.overlay.ringing || video.seen())
            assertEquals("and the film still waits", listOf(true), player.aside)
            h.tap(720f, 200f)
            assertEquals("the view takes the touch", 1, dashboard.taps)
            h.back()
            h.pass(1_000)
            assertTrue("then the timer, over the film as before", timers.overlay.ringing && video.seen())
            assertEquals("which goes on once", listOf(true, false), player.aside)
            assertEquals("not a third time", 2, timers.played)
            h.back()
            h.pass(500)
            assertEquals("Back stops the timer, not the film", 0 to 0, TimerBoard.done.size to player.closed)
        }
    }

    @Test fun aNotificationsViewComesBeforeAFinishedTimerWhichKeepsItsSound() = run { h, dashboard ->
        h.notifications { center ->
            h.layer<NotificationOverlay>().dispatchWindowVisibilityChanged(View.VISIBLE)
            val timers = Timers(h)
            for (size in listOf("full", "half")) {
                val rung = timers.played
                val taps = dashboard.taps
                timers.finish("Pasta", "p-$size")
                h.pass(500)
                center.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0","size":"$size"}""")
                h.pass(1_000)
                assertEquals("$size: the view is in front", View.GONE, timers.overlay.doneScreen.visibility)
                assertEquals("$size: the chimes go on", 0, timers.cut)
                h.tap(720f, 200f)
                assertEquals("$size: the view takes the touch", taps + 1, dashboard.taps)
                assertFalse("$size: its minute waits", TimerBoard.expire(TimerBoard.done.single().at + 90_000))
                h.back()
                h.pass(600)
                assertTrue("$size: back", timers.overlay.ringing)
                assertEquals("$size: it was heard, so it doesn't ring again", rung + 1, timers.played)
                TimerBoard.onDismissed = null // only the screen is of interest here
                h.back()
                h.pass(500)
                assertTrue(TimerBoard.done.isEmpty())
            }
        }
    }

    private fun GeckoPinHarness.read(): List<View> = ArrayList<View>().also { (rootChildren().first().parent as FrameLayout).addChildrenForAccessibility(it) }

    /** TalkBack finds Assist and nothing under it, and a keyboard's Enter is Assist's, not the dashboard's. */
    @Test fun underAssistNothingIsReadOrPressedWithoutATouch() = run { h, _ ->
        val page = h.rootChildren().first()
        assertTrue(page in h.read())
        val voice = h.listen()
        assertEquals(listOf<View>(voice), h.read().filter { it === page || it === voice || it is TimerOverlay || it is NotificationOverlay })
        val at = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) assertTrue(h.activity.dispatchKeyEvent(KeyEvent(at, at, action, KeyEvent.KEYCODE_ENTER, 0)))
        assertFalse("Enter cancelled it", voice.coversScreen)
        h.pass(500)
        assertTrue("the dashboard is back", page in h.read())
        // Esc closes it, and neither its release nor a key while it fades is the dashboard's.
        val heard = ArrayList<Int>()
        page.setOnKeyListener { _, code, _ -> heard += code; true }
        page.requestFocus()
        fun key(action: Int, code: Int) { val now = SystemClock.uptimeMillis(); h.activity.dispatchKeyEvent(KeyEvent(now, now, action, code, 0)) }
        voice.update(VoiceUi("listening", seq = 2), enabled = true)
        h.pass(500)
        assertTrue(voice.coversScreen)
        key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)
        assertFalse(voice.coversScreen)
        key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE)
        key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
        h.pass(500)
        key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
        assertEquals(emptyList<Int>(), heard)
        key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf(KeyEvent.KEYCODE_ENTER), heard)
    }

    /** Home Assistant refuses the account now: its screen is up, and [tried] counts "Try again". */
    private fun GeckoPinHarness.refuse(tried: () -> Unit): TextView {
        HaAuth::class.java.getDeclaredField("accessDenied").apply { isAccessible = true }.set(HaAuth, "User is not active")
        (MainActivity::class.java.getDeclaredField("deniedListener").apply { isAccessible = true }.get(activity) as (String?) -> Unit)("User is not active")
        pass(1_500)
        layout()
        pass(100)
        val loading = layer<LoadingOverlay>()
        loading.onRefusedRetry = tried
        fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
        return views(loading).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == HaAuth.deniedRetry() }
    }

    /** What lies over "Not allowed" has the keys: Enter is for that, and not for "Try again" under it, which has the focus again after. */
    @Test fun whatLiesOverARefusedAccountHasTheKeysAndGivesThemBack() = run { h, _ ->
        var tries = 0
        try {
            val retry = h.refuse { tries++ }
            fun enter() {
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) SystemClock.uptimeMillis().let { h.activity.dispatchKeyEvent(KeyEvent(it, it, action, KeyEvent.KEYCODE_ENTER, 0)) }
                h.pass(50)
            }
            fun isBack(after: String) {
                h.pass(1_000)
                h.layout()
                h.pass(50)
                assertTrue("after $after the focus is on ${h.activity.currentFocus}", retry.isFocused)
                val before = tries
                enter()
                assertEquals("after $after Enter is its again", before + 1, tries)
            }
            isBack("the refusal")

            val voice = h.listen()
            assertFalse("only Assist is read", h.layer<LoadingOverlay>() in h.read())
            enter()
            assertFalse("Enter cancelled Assist", voice.coversScreen)
            assertEquals(1, tries)
            isBack("Assist")

            val call = Call(h)
            h.layout()
            assertFalse("only the call is read", h.layer<LoadingOverlay>() in h.read())
            repeat(2) { enter() } // the first one moves the focus there
            assertEquals(1, call.answered)
            assertEquals(2, tries)
            call.end()
            isBack("a call")

            h.notifications { center ->
                val notes = h.layer<NotificationOverlay>()
                notes.dispatchWindowVisibilityChanged(View.VISIBLE)
                center.handle("Water in the cellar", "Alarm", """{"priority":"critical"}""")
                h.pass(500)
                h.layout()
                assertTrue("the alert has the screen", notes.hidesBehind)
                repeat(2) { enter() }
                h.pass(500)
                assertFalse("Enter dismissed it", notes.hidesBehind)
                assertEquals(3, tries)
                isBack("an alert")
            }
        } finally {
            HaAuth::class.java.getDeclaredField("accessDenied").apply { isAccessible = true }.set(HaAuth, null)
        }
    }
}
