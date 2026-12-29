/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import dev.glassworks.PanelExtensions
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.pane.PanelSignals
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.shard.KeyPress
import dev.glassworks.shard.PanelControls
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.PanelLight
import dev.glassworks.shard.PlaybackState
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.TouchGesture
import dev.glassworks.shard.VoiceState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Read the value and its age together on the sensor's thread, even for changes too small to notify listeners. */
internal val ScreenPolicy.roomLight: PanelLight?
    get() {
        if (!hasLight) return null
        val age = luxAgeMillis
        return PanelLight(if (age == null) null else lux, age)
    }

/**
 * The panel's own UI for its shards (#2489): the events each one [PanelControls.listen]s for, and the controls they ask
 * of it. One for the panel's process.
 *
 * Nothing runs for a kind no shard listens to: the screen's listener is added only while one listens for the screen or
 * presence, the keys and players say nothing unless one listens for them ([PanelSignals]), and the voice, the page and
 * the touches ([touched]) check a flag first. Every event is delivered on the main thread, in order.
 *
 * A control moves only the panel's own screen, never Home Assistant's state. Each one is refused while something the
 * person or Home Assistant put in front matters more ([covered], another shard's urgent card). What the panel did
 * counts against the shard's limit a minute, unless it answers a person's gesture ([ANSWER_MS]), and the log names the
 * shard behind each one.
 */
class ShardPanel(
    private val screen: Screen,
    /** What the voice assistant does now, in [dev.glassworks.Glassworks.voiceState]'s words. */
    private val voiceState: () -> String,
    /** Whether [url] is on the panel's own Home Assistant. */
    private val ownHomeAssistant: (url: String?) -> Boolean,
    /** The url_paths of the dashboards Home Assistant lists. */
    private val dashboards: () -> Collection<String>,
    /** Whether any shard holds the microphone now. */
    private val microphoneHeld: () -> Boolean = { false },
    /** Whether a shard other than this id shows an urgent card ([ShardOverlays.urgentShowing]). Main thread. */
    private val urgentFromAnother: (String) -> Boolean = { false },
    /** Whether any shard shows an urgent card: no touch is a gesture then. Main thread. */
    private val urgentShowing: () -> Boolean = { false },
    /** Whether a shard's full screen hides the dashboard ([FullScreens.showing]): a touch is that screen's then. Main thread. */
    private val fullScreenShowing: () -> Boolean = { false },
    /** Whether any shard's card is at this place in the window ([ShardOverlays.cardAt]): a touch there is the card's. Main thread. */
    private val cardAt: (Float, Float) -> Boolean = { _, _ -> false },
    private val main: Handler = Handler(Looper.getMainLooper()),
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    /** The screen, as [dev.glassworks.screen.ScreenPolicy] keeps it. Main thread. */
    interface Screen {
        val on: Boolean
        val near: Boolean
        val roomLight: PanelLight? get() = null

        /** Whether the frame has a presence sensor of its own. */
        val hasPresence: Boolean

        fun addListener(l: () -> Unit)
        fun removeListener(l: () -> Unit)

        /** [dev.glassworks.screen.ScreenPolicy.wakeFor]. */
        fun wakeFor(reason: String): Boolean

        /** [dev.glassworks.screen.ScreenPolicy.endWake]. */
        fun endWake(reason: String)
    }

    /** The dashboard while the activity shows it. A gesture under way ends with it: it was made on that one. Main thread. */
    var page: PanelExtensions.Page? = null
        set(value) {
            if (value !== field) gestures?.reset()
            field = value
        }

    /** Whether something of the panel's is over the dashboard (setup, the settings menu, a pane's card). Main thread. */
    var covered: () -> Boolean = { true }

    /** A control, with its limit a minute. */
    enum class Control(val limit: Int) { WAKE_SCREEN(MAX_WAKES), SHOW_VIEW(MAX_VIEWS), VOICE_TURN(MAX_VOICE_TURNS) }

    /** Why a control was refused, for the log. */
    private enum class Refusal { STOPPED, IN_FRONT, OVER_LIMIT, CANNOT_NOW }

    private class Listening(val kinds: Set<PanelEventKind>, val deliver: (ShardEvent) -> Unit)

    // Main thread, like everything that reads it below.
    private val listening = LinkedHashMap<String, Listening>()
    @Volatile private var wanted: Set<PanelEventKind> = emptySet()
    private var screenAttached = false
    private var lastOn: Boolean? = null
    private var lastNear: Boolean? = null
    private var lastVoice: VoiceState? = null
    private var lastView: String? = null
    private var lastPlaying: ShardEvent.NowPlaying? = null
    private val playersDue = AtomicBoolean(false)
    private val admissions = HashMap<String, ArrayDeque<Long>>()
    private val lastRefusal = HashMap<String, Refusal>()
    /** When each shard last heard of a gesture, until a control answers it ([ANSWER_MS]). */
    private val gestureHeard = HashMap<String, Long>()
    /** Made only while a shard listens for gestures. */
    private var gestures: TouchGestures? = null

    private val screenListener: () -> Unit = { screenChanged() }

    private val signals = object : PanelSignals.Listener {
        override fun key(key: String, type: String) {
            val press = pressOf(type) ?: return
            main.post { send(PanelEventKind.KEYS, ShardEvent.KeyPressed(key, press)) }
        }

        override fun playersChanged() {
            // Track changes come in bursts (each source, the halo): one read of them all after the burst.
            // readPlayers, not this listener's own playersChanged: that would post itself again, forever.
            if (playersDue.compareAndSet(false, true)) main.post { playersDue.set(false); readPlayers() }
        }
    }

    /** What the voice assistant does changed ([PanelExtensions.voiceChanged]). Any thread. */
    fun voiceChanged(state: String) {
        if (PanelEventKind.VOICE !in wanted) return
        // The state that changed, not the latest when the post runs: quick changes arrive in order, none skipped.
        val now = voiceOf(state)
        main.post { voiceNow(now) }
    }

    /** The page went to [url] ([PanelExtensions.Layer.locationChanged]). Main thread. */
    fun locationChanged(url: String?) {
        if (PanelEventKind.VIEW !in wanted) return
        val path = viewOf(url)
        if (path == null) { lastView = null; return }
        if (path == lastView) return
        lastView = path
        send(PanelEventKind.VIEW, ShardEvent.ViewChanged(path))
    }

    /**
     * The activity's next touch, which the page gets too. [dashboard]: it's the dashboard's, not one that ends the
     * screensaver or is on something over it. A touch on a dark screen is no gesture either: it wakes the panel. So
     * call this before the screen hears of the touch. Main thread.
     */
    internal fun touched(ev: MotionEvent, area: () -> TouchGestures.Area, dashboard: Boolean) {
        val g = gestures ?: return
        val first = ev.actionMasked == MotionEvent.ACTION_DOWN
        // Another finger that lands on a card, or something that came in front: the touch isn't only the dashboard's any more.
        if (!first && inFront() || ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN && onCard(ev)) return g.notOurs()
        g.touch(ev, if (first) area() else NO_AREA, watch = first && dashboard && screen.on && !inFront() && !onCard(ev))
    }

    /** An urgent card or a shard's full screen came up: a gesture under way isn't one any more, not even once that's gone. Main thread. */
    fun cameInFront() { gestures?.reset() }

    /** Whether the finger that just landed is on a shard's card. */
    private fun onCard(ev: MotionEvent) = cardAt(ev.getX(ev.actionIndex), ev.getY(ev.actionIndex))

    /** Something is over the dashboard that a touch is for: what's [covered], a shard's urgent card or its full screen. */
    private fun inFront() = covered() || urgentShowing() || fullScreenShowing()

    private fun gestureMade(gesture: TouchGesture) {
        // The settings menu or a call may have come up since the touch began.
        if (!screen.on || inFront()) return
        val now = clock()
        listening.filterValues { PanelEventKind.GESTURES in it.kinds }.keys.forEach { gestureHeard[it] = now }
        send(PanelEventKind.GESTURES, ShardEvent.GestureMade(gesture))
    }

    /** The controls for the shard [id], whose events go to [deliver] (main thread). [close] them when it stops. */
    inner class Controls(private val id: String, private val deliver: (ShardEvent) -> Unit) : PanelControls {
        @Volatile private var closed = false
        /** Whether the shard runs: until then, the current values it asked for wait ([running]). Main thread. */
        private var running = false
        /** The kinds whose current value the shard hasn't heard yet. Main thread. */
        private val pending = HashSet<PanelEventKind>()

        /**
         * The shard's start returned and it runs: it hears the current value of what it listened for during its
         * start. Before this, a value sent would be dropped, as a stopped shard's events are. Main thread.
         */
        fun running() {
            if (closed || running) return
            running = true
            snapshot()
        }

        /** The current value of each kind in [pending] the shard still listens for, read now. Main thread. */
        private fun snapshot() {
            val kinds = listening[id]?.kinds.orEmpty()
            val due = pending.filter { it in kinds }.toSet()
            pending.clear()
            if (!running || closed || due.isEmpty()) return
            snapshotOf(due).forEach(deliver)
        }
        private val reason = SHARD_REASON + id

        override val roomLight: PanelLight?
            get() {
                var reading: PanelLight? = null
                onMain { if (!closed) reading = screen.roomLight }
                return reading
            }

        override fun listen(kinds: Set<PanelEventKind>) {
            val copy = kinds.toSet()
            onMain {
                if (closed) return@onMain
                pending += setListening(id, copy, deliver)
                // After this call returns, on the main thread: what changes meanwhile is newer, and goes out after.
                if (running) main.post { snapshot() }
            }
        }

        override fun wakeScreen(): Boolean = control(Control.WAKE_SCREEN) { screen.wakeFor(reason) }

        override fun letScreenSleep() {
            onMain { screen.endWake(reason) }
        }

        override fun showView(path: String): Boolean = control(Control.SHOW_VIEW) {
            val p = page ?: return@control false
            val now = p.url
            if (!ViewPaths.allowed(path, dashboards()) || !ownHomeAssistant(now)) return@control false
            val origin = now?.let { dev.glassworks.auth.FrontendUrls.originOf(it) } ?: return@control false
            val url = origin.trimEnd('/') + path
            // Also when the page says it's there: it may be on its way elsewhere. Only the page knows, and it adds no
            // step for Back when it's there already (content.js).
            p.show(url)
        }

        override fun startVoiceTurn(): Boolean = control(Control.VOICE_TURN) {
            // As a tap on the microphone: only on a screen that's on, where the person sees Assist listen. A turn
            // lights the screen, so one on a screen that's off would get past whoever turned it off.
            if (!screen.on || microphoneHeld()) return@control false
            page?.startVoice() == true
        }

        /** The shard stopped: no more events, and its wake ends. Any thread. */
        fun close() {
            closed = true
            onMain {
                setListening(id, emptySet(), deliver)
                gestureHeard.remove(id)
                screen.endWake(reason)
            }
        }

        /** [act] on the main thread, unless the shard's stopped, something's in front, or it's over its limit. */
        private fun control(control: Control, act: () -> Boolean): Boolean {
            var done = false
            onMain {
                val key = id + "/" + control
                // The person asked for this one with a gesture, once for each: it needs no limit.
                val answers = gestureHeard[id]?.let { clock() - it <= ANSWER_MS } == true
                val refusal = when {
                    closed -> Refusal.STOPPED
                    covered() || urgentFromAnother(id) -> Refusal.IN_FRONT
                    !answers && !underLimit(key, control.limit) -> Refusal.OVER_LIMIT
                    else -> null
                }
                done = refusal == null && act()
                // Only what the panel did counts against the limit: a refusal moved nothing.
                if (done && answers) gestureHeard.remove(id)
                else if (done) admissions.getOrPut(key) { ArrayDeque() }.addLast(clock())
                val outcome = refusal ?: if (done) null else Refusal.CANNOT_NOW
                // The log names the shard behind each control, and each refusal once until it changes or one succeeds.
                if (outcome == null) {
                    lastRefusal.remove(key)
                    EspHomeLog.i("Shard $id: $control")
                } else if (lastRefusal.put(key, outcome) != outcome) {
                    EspHomeLog.i("Shard $id: $control refused, $outcome")
                }
            }
            return done
        }
    }

    /** Sets what [id] listens for; returns the kinds it added, whose current value it should hear. */
    private fun setListening(id: String, kinds: Set<PanelEventKind>, deliver: (ShardEvent) -> Unit): Set<PanelEventKind> {
        val before = listening[id]?.kinds.orEmpty()
        if (kinds.isEmpty()) listening.remove(id) else listening[id] = Listening(kinds, deliver)
        rewire()
        return kinds - before
    }

    /** The current value of each of [kinds] that has one, read now. Main thread. */
    private fun snapshotOf(kinds: Set<PanelEventKind>): List<ShardEvent> = buildList {
        if (PanelEventKind.SCREEN in kinds) add(ShardEvent.ScreenChanged(screen.on))
        if (PanelEventKind.PRESENCE in kinds && screen.hasPresence) add(ShardEvent.PresenceChanged(screen.near))
        if (PanelEventKind.VOICE in kinds) add(ShardEvent.VoiceChanged(voiceOf(voiceState())))
        if (PanelEventKind.VIEW in kinds) viewOf(page?.url)?.let { add(ShardEvent.ViewChanged(it)) }
        if (PanelEventKind.NOW_PLAYING in kinds) add(playingNow())
    }

    /** Attaches what some shard listens for now, and only that. */
    private fun rewire() {
        val all = listening.values.flatMapTo(HashSet()) { it.kinds }
        val gone = wanted - all
        wanted = all
        val needScreen = PanelEventKind.SCREEN in all || (PanelEventKind.PRESENCE in all && screen.hasPresence)
        if (needScreen && !screenAttached) {
            screenAttached = true
            lastOn = screen.on
            lastNear = screen.near
            screen.addListener(screenListener)
        } else if (!needScreen && screenAttached) {
            screenAttached = false
            screen.removeListener(screenListener)
        }
        val signalKinds = buildSet {
            if (PanelEventKind.KEYS in all) add(PanelSignals.Kind.KEYS)
            if (PanelEventKind.NOW_PLAYING in all) add(PanelSignals.Kind.NOW_PLAYING)
        }
        PanelSignals.listen(if (signalKinds.isEmpty()) null else signals, signalKinds)
        if (PanelEventKind.GESTURES !in all) {
            gestures?.reset()
            gestures = null
        } else if (gestures == null) {
            gestures = TouchGestures(main, ::gestureMade)
        }
        if (PanelEventKind.VOICE in gone) lastVoice = null
        if (PanelEventKind.VIEW in gone) lastView = null
        if (PanelEventKind.NOW_PLAYING in gone) lastPlaying = null
        if (PanelEventKind.VOICE in all && lastVoice == null) lastVoice = voiceOf(voiceState())
        if (PanelEventKind.VIEW in all && lastView == null) lastView = viewOf(page?.url)
        if (PanelEventKind.NOW_PLAYING in all && lastPlaying == null) lastPlaying = playingNow()
    }

    private fun screenChanged() {
        val on = screen.on
        if (on != lastOn) {
            lastOn = on
            send(PanelEventKind.SCREEN, ShardEvent.ScreenChanged(on))
        }
        if (!screen.hasPresence) return
        val near = screen.near
        if (near != lastNear) {
            lastNear = near
            send(PanelEventKind.PRESENCE, ShardEvent.PresenceChanged(near))
        }
    }

    private fun voiceNow(state: VoiceState) {
        if (PanelEventKind.VOICE !in wanted) return
        if (state == lastVoice) return
        lastVoice = state
        send(PanelEventKind.VOICE, ShardEvent.VoiceChanged(state))
    }

    private fun readPlayers() {
        if (PanelEventKind.NOW_PLAYING !in wanted) return
        val now = playingNow()
        if (now.same(lastPlaying)) return
        lastPlaying = now
        send(PanelEventKind.NOW_PLAYING, now)
    }

    private fun viewOf(url: String?): String? = if (ownHomeAssistant(url)) ViewPaths.of(url, dashboards()) else null

    private fun send(kind: PanelEventKind, event: ShardEvent) {
        listening.values.filter { kind in it.kinds }.forEach { it.deliver(event) }
    }

    /** Whether [key] did fewer than [limit] things in the last minute. */
    private fun underLimit(key: String, limit: Int): Boolean {
        val times = admissions[key] ?: return true
        val now = clock()
        while (times.isNotEmpty() && now - times.first() >= MINUTE) times.removeFirst()
        return times.size < limit
    }

    /**
     * [block] on the main thread: now when called there, else posted and waited for, up to [MAIN_WAIT_MS]. A block the
     * wait gave up on before it began never runs: a control that returned false never wakes or navigates later.
     */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == main.looper) return block()
        val done = CountDownLatch(1)
        val begun = AtomicBoolean(false)
        val abandoned = AtomicBoolean(false)
        main.post {
            if (abandoned.get() || !begun.compareAndSet(false, true)) return@post
            try { block() } finally { done.countDown() }
        }
        if (done.await(MAIN_WAIT_MS, TimeUnit.MILLISECONDS)) return
        abandoned.set(true)
        if (begun.compareAndSet(false, true)) {
            EspHomeLog.w("shard panel: the main thread took over $MAIN_WAIT_MS ms; given up")
        } else {
            // It began: wait for its end, so its outcome is the one returned.
            done.await()
        }
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val MAIN_WAIT_MS = 2_000L
        const val MAX_WAKES = 6
        const val MAX_VIEWS = 6
        const val MAX_VOICE_TURNS = 2

        /** How soon after a gesture a shard's control answers it, and so doesn't count toward its limit. */
        const val ANSWER_MS = 2_000L

        /** For the touches after the first: the recognizer keeps the first one's. */
        private val NO_AREA = TouchGestures.Area(0, 0, 1f)

        /** The screen policy's reason for a shard's wake, before its id: its log names the shard. */
        const val SHARD_REASON = "shard:"

        /** The voice assistant's state, from [dev.glassworks.Glassworks.voiceState]'s words: anything else is idle. */
        fun voiceOf(state: String): VoiceState = when (state) {
            "listening" -> VoiceState.LISTENING
            "thinking" -> VoiceState.THINKING
            "speaking" -> VoiceState.SPEAKING
            else -> VoiceState.IDLE
        }

        /** A key's Home Assistant event type as a [KeyPress]; null for one that says nothing (the base's "unknown"). */
        fun pressOf(type: String): KeyPress? = when (type) {
            "press", "single" -> KeyPress.SINGLE
            "double" -> KeyPress.DOUBLE
            "triple" -> KeyPress.TRIPLE
            "long", "long_press" -> KeyPress.LONG
            "release" -> KeyPress.RELEASE
            else -> null
        }

        /**
         * What the panel's own players play, as one: the first one playing, else the first one paused, else nothing.
         * They come in the order they were added ([PanelSignals.players]).
         */
        fun playingNow(players: List<PanelSignals.Playing>): ShardEvent.NowPlaying {
            val pick = players.firstOrNull { it.state == PanelSignals.Playing.State.PLAYING }
                ?: players.firstOrNull { it.state == PanelSignals.Playing.State.PAUSED }
                ?: return ShardEvent.NowPlaying(PlaybackState.IDLE, null, null, null)
            val state = if (pick.state == PanelSignals.Playing.State.PLAYING) PlaybackState.PLAYING else PlaybackState.PAUSED
            return ShardEvent.NowPlaying(state, pick.title, pick.artist, pick.album)
        }

        private fun ShardEvent.NowPlaying.same(o: ShardEvent.NowPlaying?) =
            o != null && state == o.state && title == o.title && artist == o.artist && album == o.album
    }

    @Suppress("TooGenericExceptionCaught") // a player is another pane's code: one that throws plays nothing
    private fun playingNow(): ShardEvent.NowPlaying = playingNow(PanelSignals.players.mapNotNull { (name, p) ->
        try { p.now() } catch (e: Exception) { EspHomeLog.w("player $name failed", e); null }
    })
}
