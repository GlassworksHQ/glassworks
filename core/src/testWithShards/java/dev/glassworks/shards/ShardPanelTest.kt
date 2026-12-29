/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import dev.glassworks.PanelExtensions
import dev.glassworks.pane.PanelSignals
import dev.glassworks.shard.KeyPress
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.PanelLight
import dev.glassworks.shard.PlaybackState
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.VoiceState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The panel's own UI for its shards (#2489): events only for what one listens to, controls only as far as a touch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardPanelTest {
    private class Screen(override var hasPresence: Boolean = true) : ShardPanel.Screen {
        override var on = true
        override var near = false
        override var roomLight: PanelLight? = null
        val listeners = ArrayList<() -> Unit>()
        var offByRequest = false
        val wakes = HashSet<String>()
        var woken = 0
        override fun addListener(l: () -> Unit) { listeners += l }
        override fun removeListener(l: () -> Unit) { listeners -= l }
        override fun wakeFor(reason: String): Boolean {
            if (offByRequest) return false
            on = true
            woken++
            wakes += reason
            return true
        }
        override fun endWake(reason: String) { wakes -= reason }
        fun change() = listeners.toList().forEach { it() }
    }

    private class Page(override var url: String? = "http://192.0.2.10:8123/lovelace/0") : PanelExtensions.Page {
        val shown = ArrayList<String>()
        var voices = 0
        override fun show(url: String): Boolean { shown += url; return true }
        override fun startVoice(): Boolean { voices++; return true }
    }

    private val screen = Screen()
    private val page = Page()
    private var voice = "idle"
    private var micHeld = false
    private var urgentOther = false
    private var urgentAny = false
    private var fullScreen = false
    private var cardAt: (Float, Float) -> Boolean = { _, _ -> false }
    private var areas = 0
    private var now = 0L
    private val panel = ShardPanel(
        screen, voiceState = { voice },
        ownHomeAssistant = { it != null && it.startsWith("http://192.0.2.10:8123/") && "/auth/" !in it },
        dashboards = { listOf("dashboard-hall") },
        microphoneHeld = { micHeld },
        urgentFromAnother = { urgentOther },
        urgentShowing = { urgentAny },
        fullScreenShowing = { fullScreen },
        cardAt = { x, y -> cardAt(x, y) },
        clock = { now },
    ).apply {
        page = this@ShardPanelTest.page
        covered = { false }
    }

    /** Runs what's posted, a task at a time, and fails instead of spinning when the tasks never end. */
    private fun idle() {
        val looper = shadowOf(Looper.getMainLooper())
        repeat(MAX_TASKS) {
            if (looper.isIdle) return
            looper.runOneTask()
        }
        throw AssertionError("still busy after $MAX_TASKS tasks: something posts itself again")
    }

    private fun shard(id: String = "a"): Pair<ShardPanel.Controls, MutableList<ShardEvent>> {
        val heard = ArrayList<ShardEvent>()
        return panel.Controls(id) { heard += it }.also { it.running() } to heard
    }

    @Test fun `room light reads the screen on demand without subscribing or waking it`() {
        val (controls, heard) = shard()
        assertNull(controls.roomLight)
        screen.roomLight = PanelLight(null, null)
        assertNull(checkNotNull(controls.roomLight).lux)
        screen.roomLight = PanelLight(0f, 42L)
        val reading = checkNotNull(controls.roomLight)
        assertEquals(0f, reading.lux)
        assertEquals(42L, reading.ageMillis)
        controls.close()
        assertNull(controls.roomLight)
        assertTrue(screen.listeners.isEmpty())
        assertTrue(heard.isEmpty())
        assertEquals(0, screen.woken)
    }

    /** Holds the top right corner for over a second, as the activity passes it on. */
    private fun hold(dashboard: Boolean = true, during: () -> Unit = {}) {
        val at = SystemClock.uptimeMillis()
        fun send(action: Int) = MotionEvent.obtain(at, SystemClock.uptimeMillis(), action, 1270f, 10f, 0).let {
            panel.touched(it, { areas++; TouchGestures.Area(1280, 800, 1f) }, dashboard)
            it.recycle()
        }
        send(MotionEvent.ACTION_DOWN)
        during()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
        send(MotionEvent.ACTION_UP)
    }

    @After fun quiet() = PanelSignals.listen(null, emptySet())

    @Test fun `nothing is attached until a shard listens, and all of it goes when the last one stops`() {
        val (a, _) = shard()
        assertTrue(screen.listeners.isEmpty())
        assertFalse(PanelSignals.wants(PanelSignals.Kind.KEYS))
        a.listen(setOf(PanelEventKind.SCREEN, PanelEventKind.KEYS, PanelEventKind.NOW_PLAYING))
        assertEquals(1, screen.listeners.size)
        assertTrue(PanelSignals.wants(PanelSignals.Kind.KEYS))
        assertTrue(PanelSignals.wants(PanelSignals.Kind.NOW_PLAYING))
        a.close()
        assertTrue(screen.listeners.isEmpty())
        assertFalse(PanelSignals.wants(PanelSignals.Kind.KEYS))
        assertFalse(PanelSignals.wants(PanelSignals.Kind.NOW_PLAYING))
    }

    @Test fun `a shard hears the current value of what it listens for, then each change, and only those kinds`() {
        val (a, heard) = shard()
        voice = "listening"
        a.listen(setOf(PanelEventKind.SCREEN, PanelEventKind.VOICE, PanelEventKind.VIEW))
        idle()
        assertEquals(listOf("ScreenChanged(true)", "VoiceChanged(LISTENING)", "ViewChanged(/lovelace/0)"), heard.map { "$it" })
        heard.clear()
        screen.on = false
        screen.near = true
        screen.change()
        voice = "thinking"
        panel.voiceChanged(voice)
        idle()
        panel.locationChanged("http://192.0.2.10:8123/dashboard-hall/porch?edit=1#x")
        assertEquals(
            "no presence: it didn't ask; the view has no query or fragment",
            listOf("ScreenChanged(false)", "VoiceChanged(THINKING)", "ViewChanged(/dashboard-hall/porch)"), heard.map { "$it" },
        )
    }

    @Test fun `what a shard listens for during its start reaches it once it runs, read then`() {
        val heard = ArrayList<ShardEvent>()
        val a = panel.Controls("a") { heard += it }
        a.listen(setOf(PanelEventKind.SCREEN, PanelEventKind.VOICE))
        idle()
        assertTrue("not before it runs: it would be dropped", heard.isEmpty())
        screen.on = false
        voice = "speaking"
        a.running()
        assertEquals("the values when it runs, not when it asked", listOf("ScreenChanged(false)", "VoiceChanged(SPEAKING)"), heard.map { "$it" })
    }

    @Test fun `a kind dropped before its value goes out never arrives`() {
        val (a, heard) = shard()
        a.listen(setOf(PanelEventKind.SCREEN))
        a.listen(emptySet())
        idle()
        assertTrue(heard.isEmpty())
    }

    @Test fun `quick voice changes arrive in order, none skipped`() {
        val (a, heard) = shard()
        a.listen(setOf(PanelEventKind.VOICE))
        idle()
        heard.clear()
        for (state in listOf("listening", "thinking", "speaking", "idle")) {
            voice = state
            panel.voiceChanged(state)
        }
        idle()
        assertEquals(
            listOf("VoiceChanged(LISTENING)", "VoiceChanged(THINKING)", "VoiceChanged(SPEAKING)", "VoiceChanged(IDLE)"),
            heard.map { "$it" },
        )
    }

    @Test fun `presence comes only from a frame with a sensor of its own`() {
        val bare = ShardPanel(Screen(hasPresence = false), { "idle" }, { true }, { emptyList() })
        val heard = ArrayList<ShardEvent>()
        bare.Controls("a") { heard += it }.also { it.running() }.listen(setOf(PanelEventKind.PRESENCE))
        idle()
        assertTrue(heard.isEmpty())
    }

    @Test fun `Home Assistant's own pages and other sites are no view, and coming back says the view again`() {
        val (a, heard) = shard()
        a.listen(setOf(PanelEventKind.VIEW))
        idle()
        heard.clear()
        panel.locationChanged("http://192.0.2.10:8123/config/integrations")
        panel.locationChanged("http://192.0.2.10:8123/auth/authorize?client_id=x")
        panel.locationChanged("https://example.com/lovelace/0")
        assertTrue(heard.isEmpty())
        panel.locationChanged("http://192.0.2.10:8123/lovelace/0")
        assertEquals(listOf("ViewChanged(/lovelace/0)"), heard.map { "$it" })
    }

    @Test fun `keys and players reach only listeners, merged and mapped to the SDK's words`() {
        val (a, heard) = shard()
        PanelSignals.key("button_1", "press")
        a.listen(setOf(PanelEventKind.KEYS, PanelEventKind.NOW_PLAYING))
        idle()
        heard.clear()
        PanelSignals.key("button_1", "long_press")
        PanelSignals.key("base_button_2", "double")
        PanelSignals.key("base_button_2", "unknown")
        val speaker = PanelSignals.Player { PanelSignals.Playing(PanelSignals.Playing.State.PAUSED) }
        var music = PanelSignals.Playing(PanelSignals.Playing.State.IDLE)
        val musicPlayer = PanelSignals.Player { music }
        PanelSignals.addPlayer("speaker", speaker)
        PanelSignals.addPlayer("music", musicPlayer)
        idle()
        music = PanelSignals.Playing(PanelSignals.Playing.State.PLAYING, "Song", "Band", "Record")
        PanelSignals.playerChanged()
        PanelSignals.playerChanged()
        idle()
        PanelSignals.removePlayer("speaker", speaker)
        PanelSignals.removePlayer("music", musicPlayer)
        idle()
        assertEquals(
            listOf(
                "KeyPressed(button_1, LONG)", "KeyPressed(base_button_2, DOUBLE)",
                "NowPlaying(PAUSED, null, null, null)", "NowPlaying(PLAYING, Song, Band, Record)",
                "NowPlaying(IDLE, null, null, null)",
            ),
            heard.map { "$it" },
        )
    }

    @Test fun `wake is refused while Home Assistant keeps the screen off, and the shard's stop ends its wake`() {
        val (a, _) = shard()
        screen.offByRequest = true
        assertFalse(a.wakeScreen())
        screen.offByRequest = false
        assertTrue(a.wakeScreen())
        assertEquals(setOf("shard:a"), screen.wakes)
        a.close()
        assertTrue(screen.wakes.isEmpty())
    }

    @Test fun `every control waits while something is in front, and for another shard's urgent card`() {
        val (a, _) = shard()
        panel.covered = { true }
        assertFalse(a.wakeScreen())
        assertFalse(a.showView("/lovelace/0"))
        assertFalse(a.startVoiceTurn())
        panel.covered = { false }
        urgentOther = true
        assertFalse(a.showView("/lovelace/0"))
        urgentOther = false
        assertTrue(a.showView("/lovelace/0"))
        panel.page = null
        assertFalse("no activity", a.showView("/lovelace/0"))
    }

    @Test fun `every view asked for goes to the page, the one it says it shows too`() {
        val (a, _) = shard()
        val views = listOf("/lovelace/0", "/dashboard-hall/porch", "/lovelace/0")
        views.forEach { assertTrue(it, a.showView(it)) }
        assertEquals("the page may still be on its way to the second", views.map { "http://192.0.2.10:8123$it" }, page.shown)
    }

    @Test fun `only dashboard views are shown, on the panel's own Home Assistant`() {
        val (a, _) = shard()
        assertTrue(a.showView("/dashboard-hall/porch"))
        for (bad in listOf(
            "/config", "/developer-tools/state", "/hassio", "/profile", "/auth/authorize", "/api/states", "/local/x.html",
            "/media/local", "/lovelace/../config", "/lovelace/a%2Fb", "/lovelace/0?edit=1", "/lovelace/0#x", "lovelace/0",
            "//example.com/lovelace", "/unknown-dashboard", "/lovelace/0/extra",
        )) assertFalse(bad, a.showView(bad))
        page.url = "https://example.com/elsewhere"
        assertFalse("not on Home Assistant now", a.showView("/lovelace/0"))
        assertEquals(listOf("http://192.0.2.10:8123/dashboard-hall/porch"), page.shown)
    }

    @Test fun `a panel asleep on its own, its window without focus, is woken as a touch would, while another window on a lit screen refuses`() {
        val (a, _) = shard()
        var focus = false
        panel.covered = { dev.glassworks.PanelCover.covered(screenOn = screen.on, windowFocus = focus, panelLayer = false) }
        // An idle timeout: the display went dark, and Android took the window's focus with it.
        screen.on = false
        assertTrue("nothing is in front of a dark dashboard", a.wakeScreen())
        assertTrue(screen.on)
        // Lit, and still without focus: another app or a system dialog is in front.
        assertFalse(a.wakeScreen())
        focus = true
        assertTrue(a.wakeScreen())
    }

    @Test fun `a control that times out waiting for the main thread never acts later`() {
        val (a, _) = shard()
        // Nothing runs the main looper while the call waits: it gives up and says no.
        var result: Boolean? = null
        val caller = Thread {
            result = a.wakeScreen()
            a.showView("/lovelace/0")
            a.startVoiceTurn()
        }
        caller.start()
        caller.join(30_000)
        assertFalse(caller.isAlive)
        assertEquals(false, result)
        // The main thread comes back: what was given up on stays given up.
        idle()
        assertEquals(0, screen.woken)
        assertTrue(page.shown.isEmpty())
        assertEquals(0, page.voices)
    }

    @Test fun `a voice turn needs the screen on and the microphone free`() {
        val (a, _) = shard()
        screen.on = false
        assertFalse(a.startVoiceTurn())
        screen.on = true
        micHeld = true
        assertFalse(a.startVoiceTurn())
        micHeld = false
        assertTrue(a.startVoiceTurn())
        assertEquals(1, page.voices)
    }

    @Test fun `each control has its own limit a minute, per shard`() {
        val (a, _) = shard("a")
        val (b, _) = shard("b")
        repeat(ShardPanel.MAX_VIEWS) { assertTrue(a.showView("/lovelace/0")) }
        assertFalse(a.showView("/lovelace/0"))
        assertTrue("another shard has its own", b.showView("/lovelace/0"))
        assertTrue("another control has its own", a.wakeScreen())
        repeat(ShardPanel.MAX_VOICE_TURNS) { assertTrue(a.startVoiceTurn()) }
        assertFalse(a.startVoiceTurn())
        now += 60_000
        assertTrue(a.showView("/lovelace/0"))
    }

    @Test fun `gestures reach only a shard that listens for them, and touches cost nothing while none does`() {
        val (a, heard) = shard("a")
        val (b, other) = shard("b")
        b.listen(setOf(PanelEventKind.KEYS))
        hold()
        assertEquals("nothing looked at the touch", 0, areas)
        a.listen(setOf(PanelEventKind.GESTURES))
        idle()
        hold()
        assertEquals(listOf("GestureMade(CornerHold(TOP_RIGHT))"), heard.map { "$it" })
        assertTrue(other.isEmpty())
        a.close()
        areas = 0
        hold()
        assertEquals(1, heard.size)
        assertEquals(0, areas)
    }

    @Test fun `a touch that wakes the panel, or with something in front, is no gesture`() {
        val (a, heard) = shard()
        a.listen(setOf(PanelEventKind.GESTURES))
        hold(dashboard = false)
        screen.on = false
        hold(during = { screen.on = true })
        panel.covered = { true }
        hold()
        panel.covered = { false }
        urgentAny = true
        hold()
        urgentAny = false
        fullScreen = true
        hold()
        fullScreen = false
        hold(during = { panel.covered = { true } })
        panel.covered = { false }
        assertEquals("not even one that comes up during it", emptyList<ShardEvent>(), heard)
        hold()
        assertEquals(1, heard.size)
    }

    @Test fun `a gesture ends when an urgent card or a full screen comes up during it, or the dashboard is another`() {
        val (a, heard) = shard()
        a.listen(setOf(PanelEventKind.GESTURES))
        // It's gone again before the hold is over, and no touch came meanwhile.
        hold(during = { urgentAny = true; panel.cameInFront(); urgentAny = false })
        hold(during = { panel.page = Page() })
        assertEquals(emptyList<ShardEvent>(), heard)
        hold()
        assertEquals(1, heard.size)
    }

    @Test fun `a touch on a shard's card is the card's, with any of its fingers`() {
        val (a, heard) = shard()
        a.listen(setOf(PanelEventKind.GESTURES))
        fun twoHeld() {
            val at = SystemClock.uptimeMillis()
            val ids = Array(2) { n -> MotionEvent.PointerProperties().apply { id = n } }
            val places = Array(2) { n -> MotionEvent.PointerCoords().apply { x = 400f + 200 * n; y = 400f; pressure = 1f; size = 1f } }
            fun send(action: Int, fingers: Int) = MotionEvent.obtain(at, SystemClock.uptimeMillis(), action, fingers, ids, places, 0, 0, 1f, 1f, 0, 0, 0, 0).let {
                panel.touched(it, { TouchGestures.Area(1280, 800, 1f) }, dashboard = true)
                it.recycle()
            }
            send(MotionEvent.ACTION_DOWN, 1)
            send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
            send(MotionEvent.ACTION_CANCEL, 2)
        }
        cardAt = { x, _ -> x > 1200 }
        hold()
        cardAt = { x, _ -> x in 500f..700f }
        twoHeld()
        assertEquals("the second finger is on it", emptyList<ShardEvent>(), heard)
        hold()
        cardAt = { _, _ -> false }
        twoHeld()
        assertEquals(listOf("GestureMade(CornerHold(TOP_RIGHT))", "GestureMade(FingerHold(2))"), heard.map { "$it" })
    }

    @Test fun `a control that answers a gesture has no limit, one for each gesture`() {
        val (a, _) = shard()
        a.listen(setOf(PanelEventKind.GESTURES))
        repeat(ShardPanel.MAX_VIEWS) { assertTrue(a.showView("/lovelace/0")) }
        assertFalse(a.showView("/lovelace/0"))
        repeat(20) {
            hold()
            assertTrue(a.showView("/lovelace/0"))
            assertFalse("only the first one answers it", a.showView("/lovelace/0"))
        }
        hold()
        now += ShardPanel.ANSWER_MS + 1
        assertFalse("too late to be an answer", a.showView("/lovelace/0"))
        hold()
        panel.covered = { true }
        assertFalse("a gesture gets past nothing else", a.showView("/lovelace/0"))
        panel.covered = { false }
        assertFalse(a.showView("/config"))
        assertTrue("a refusal didn't use it up", a.showView("/lovelace/0"))
    }

    @Test fun `a shard that stops listening at a gesture still answers it`() {
        val (a, heard) = shard()
        a.listen(setOf(PanelEventKind.GESTURES))
        repeat(ShardPanel.MAX_VIEWS) { assertTrue(a.showView("/lovelace/0")) }
        hold()
        assertEquals(1, heard.size)
        a.listen(emptySet())
        assertTrue(a.showView("/lovelace/0"))
        assertFalse("once", a.showView("/lovelace/0"))
    }

    @Test fun `answers to gestures leave the shard's own limit alone`() {
        val (a, _) = shard()
        a.listen(setOf(PanelEventKind.GESTURES))
        repeat(10) { hold(); assertTrue(a.showView("/lovelace/0")) }
        repeat(ShardPanel.MAX_VIEWS) { assertTrue(a.showView("/lovelace/0")) }
        assertFalse(a.showView("/lovelace/0"))
    }

    @Test fun `a stopped shard hears nothing more and its controls refuse`() {
        val (a, heard) = shard()
        a.listen(setOf(PanelEventKind.SCREEN))
        idle()
        a.close()
        heard.clear()
        screen.on = false
        screen.change()
        a.listen(setOf(PanelEventKind.SCREEN))
        idle()
        assertTrue(heard.isEmpty())
        assertFalse(a.wakeScreen())
    }

    @Test fun `the SDK's words for the voice and the keys`() {
        assertEquals(VoiceState.IDLE, ShardPanel.voiceOf("error: no pipeline"))
        assertEquals(VoiceState.IDLE, ShardPanel.voiceOf("off"))
        assertEquals(VoiceState.SPEAKING, ShardPanel.voiceOf("speaking"))
        assertEquals(KeyPress.SINGLE, ShardPanel.pressOf("single"))
        assertEquals(KeyPress.RELEASE, ShardPanel.pressOf("release"))
        assertEquals(KeyPress.TRIPLE, ShardPanel.pressOf("triple"))
        assertEquals(null, ShardPanel.pressOf("unknown"))
        assertEquals(PlaybackState.IDLE, ShardPanel.playingNow(emptyList()).state)
    }

    private companion object {
        const val MAX_TASKS = 1_000
    }
}
