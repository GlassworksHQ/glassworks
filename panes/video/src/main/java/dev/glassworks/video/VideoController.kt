/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

/** What the controller asks of the panel. Called on the main thread. */
interface VideoOutputs {
    /** A new item starts: turn the screen on. */
    fun wake()
    /** Keep the screen on while a picture plays (true), or let it go (false). */
    fun holdScreen(on: Boolean)
    /** Hold the speaker while it plays, so music goes quiet ([dev.glassworks.pane.PanelEvent.SpeakerClaimed]). */
    fun claimSpeaker(on: Boolean)
    /** The phase changed: Home Assistant's sensor follows. */
    fun phaseChanged()
}

/**
 * Plays one [VideoItem] at a time on [engine] and keeps [hub]'s state (the overlay draws it). Everything runs on the
 * main thread: [main] runs a block there, so [play], [stop] and [cast] can come from any thread.
 *
 * - A new item replaces the one playing.
 * - The end of an item closes the player; so does Close, which is a stop the sender hears (the sensor goes idle).
 * - An error stays up for [ERROR_CLOSE_MS], then closes by itself on every frame (maintainer, 2026-12-05).
 * - The speaker is held while it plays, and the screen too while a picture plays.
 * - An item a cast source sent has its [VideoSession]: it hears every change, where playback is once a second while it
 *   plays, and that the item went, whatever closed or replaced it. The sender's controls reach the player through
 *   [cast], and only while its own item plays. Its volume is the stream's ([VideoEngine.setStreamGain]), never the
 *   panel's.
 */
class VideoController(
    private val engine: VideoEngine,
    private val hub: VideoHub,
    private val outputs: VideoOutputs,
    private val main: (() -> Unit) -> Unit,
    /** Runs the block on the main thread after the delay; the call it returns cancels it. */
    private val schedule: (delayMs: Long, () -> Unit) -> () -> Unit,
) : VideoControls {
    // Generations keep counting across a pane restart, so the overlay never mistakes a new item for the last one.
    private var state = VideoState(generation = hub.state.generation)
    private var readyOnce = false
    /** The screen went off while it loaded: pause it once it turns out to have a picture, never if it's sound alone. */
    private var pauseIfPicture = false
    /** Something over the picture has the screen ([stepAside]). */
    private var aside = hub.aside
    /** Paused for that alone, so it goes on after. It keeps the speaker, or the music would start meanwhile. */
    private var held = false
    private var claimed = false
    private var holding = false
    private var waitingForPicture = false
    /** Only until the first picture or audio-only confirmation, even if the texture is later lost. */
    private var starting = false
    private var deadlineId = 0
    private var cancelStart: (() -> Unit)? = null
    private var cancelErrorClose: (() -> Unit)? = null
    private var cancelReport: (() -> Unit)? = null
    private var closed = false
    private var session: VideoSession? = null

    private val listener = object : VideoEngine.Listener {
        override fun changed(s: VideoEngine.Snapshot) = onEngine(s)
        override fun failed(message: String, detail: String) = onFailed(message, detail)
        override fun failed(problem: VideoProblem, detail: String) = onFailed(problem.english, detail, problem)
    }

    init { main { if (!closed) engine.listener = listener } }

    /** Plays [item] now, in place of whatever plays. Any thread. Home Assistant's: no sender to tell. */
    fun play(item: VideoItem) = main { start(item, null, 1f, 1f) }

    /** Stops what plays, as Close does. Any thread. */
    fun stop() = main { if (!closed) closeNow() }

    /** The pane stops: stop, and take no more. Any thread. */
    fun shutdown() = main {
        if (state.phase.shown) closeNow()
        closed = true
        // A new controller (the pane started again) may own the engine already.
        if (engine.listener === listener) engine.listener = null
    }

    /**
     * Voice, an announcement or a sound holds the speaker or let it go: the picture's sound ducks meanwhile. [held] is read
     * when the posted update runs, so updates that land out of order still leave the latest answer.
     */
    fun othersClaim(held: () -> Boolean) = main { engine.setDucked(held()) }

    val phase: Phase get() = hub.state.phase

    /** What cast sources (FCast, DLNA) drive the player with. Each call runs on the main thread, and only for the current session. */
    val cast: VideoCast = object : VideoCast {
        override fun play(item: VideoItem, session: VideoSession, volume: Float, speed: Float) = main { start(item, session, volume, speed) }
        override fun pause(session: VideoSession) = whileOwn(session) {
            letGo()
            if (state.phase == Phase.PLAYING || state.phase == Phase.LOADING) engine.pause()
        }
        override fun resume(session: VideoSession) = whileOwn(session) {
            if (state.phase != Phase.PAUSED) return@whileOwn
            if (aside && state.hasVideo) { held = true; claims() } else engine.play()
        }
        override fun seekTo(session: VideoSession, ms: Long) = whileOwn(session) {
            if (!state.seekable) return@whileOwn
            val end = if (state.durationMs > 0) state.durationMs else Long.MAX_VALUE
            engine.seekTo(ms.coerceIn(0, end))
            report() // the sender's bar jumps now, not at the next tick
        }
        override fun setSpeed(session: VideoSession, speed: Float) = whileOwn(session) { speed(speed) }
        override fun setVolume(session: VideoSession, volume: Float) = whileOwn(session) {
            val v = if (volume.isFinite()) volume.coerceIn(0f, 1f) else return@whileOwn
            if (!waitingForPicture) engine.setStreamGain(v) // before the sender hears it
            set(state.copy(volume = v))
        }
        override fun stop(session: VideoSession) = whileOwn(session) { closeNow() }
    }

    // --- VideoControls, main thread

    override fun toggle() {
        pauseIfPicture = false // someone pressed Play or Pause: their choice stands, not the screen's earlier one
        letGo()
        when (state.phase) {
            Phase.PLAYING, Phase.LOADING -> engine.pause()
            Phase.PAUSED -> engine.play()
            else -> {}
        }
    }

    override fun pausePicture() {
        letGo() // the screen went off: it stays paused
        when {
            // Still loading: whether it has a picture is a guess until the stream says, so pause once it does.
            state.phase == Phase.LOADING -> pauseIfPicture = true
            state.phase == Phase.PLAYING && state.hasVideo -> engine.pause()
        }
    }

    override fun stepAside(on: Boolean) {
        if (on == aside) return
        aside = on
        when {
            // One that still loads pauses once it turns out to have a picture ([onEngine]).
            on -> if (state.phase == Phase.PLAYING && state.hasVideo) hold()
            held -> {
                held = false
                if (state.live) engine.toLive()
                engine.play()
            }
        }
    }

    private fun hold() {
        held = true
        engine.pause()
    }

    /** It no longer goes on by itself. */
    private fun letGo() {
        if (!held) return
        held = false
        claims()
    }

    override fun seekBy(deltaMs: Long) {
        if (!state.seekable) return
        val end = if (state.durationMs > 0) state.durationMs else Long.MAX_VALUE
        engine.seekTo((engine.positionMs() + deltaMs).coerceIn(0, end))
        report()
    }

    override fun seekTo(ms: Long) {
        if (!state.seekable) return
        engine.seekTo(ms.coerceAtLeast(0))
        report()
    }

    override fun setSpeed(speed: Float) {
        if (state.live || speed !in SPEEDS) return
        engine.setSpeed(speed)
        set(state.copy(speed = speed))
    }

    override fun retry() {
        val item = state.item ?: return
        if (state.phase != Phase.ERROR) return
        // The same sender's item again: its session carries on.
        start(item, session, state.volume, 1f)
    }

    override fun close() { if (state.phase.shown) closeNow() }

    override fun positionMs(): Long = if (state.phase.shown) engine.positionMs() else 0
    override fun bufferedMs(): Long = if (state.phase.shown) engine.bufferedMs() else 0

    // --- main thread

    private fun start(item: VideoItem, by: VideoSession?, volume: Float, speed: Float) {
        if (closed) { by?.onClosed(); return }
        cancelError()
        cancelDeadline()
        readyOnce = false
        pauseIfPicture = false
        held = false
        // The item it replaces goes: its sender hears it stopped (a new item from the same sender carries on).
        val before = session
        session = by
        if (before != null && before !== by) before.onClosed()
        val v = if (volume.isFinite()) volume.coerceIn(0f, 1f) else 1f
        val generation = state.generation + 1
        waitingForPicture = !item.controls
        starting = waitingForPicture
        if (starting) armDeadline()
        set(VideoState(
            item = item, phase = Phase.LOADING, generation = generation, hasVideo = !item.looksLikeAudio, volume = v,
        ))
        outputs.wake()
        engine.load(item.url, item.startMs, item.headers, item.mimeType, if (waitingForPicture) 0f else v)
        if (speed != 1f) speed(speed)
    }

    /** Runs [block] on the main thread while [s]'s item plays. */
    private fun whileOwn(s: VideoSession, block: () -> Unit) = main { if (!closed && session === s && state.phase.shown) block() }

    /** A sender's speed, within the dock's. */
    private fun speed(speed: Float) {
        if (state.live || !speed.isFinite()) return
        val v = speed.coerceIn(SPEEDS.first(), SPEEDS.last())
        engine.setSpeed(v)
        set(state.copy(speed = v))
    }

    private fun onEngine(s: VideoEngine.Snapshot) {
        val item = state.item ?: return
        if (state.phase == Phase.ERROR) return
        if (s.ended) { closeNow(); return }
        if (s.ready) {
            readyOnce = true
            if (pauseIfPicture) {
                pauseIfPicture = false
                if (s.hasVideo == true && s.playWhenReady) { engine.pause(); return }
            }
            if (aside && s.hasVideo == true && s.playWhenReady) { hold(); return }
        }
        // A filename is only a guess. Release sound when the tracks confirm audio alone or this
        // play has an actual picture. Losing the output later mutes again without a new deadline.
        val hasVideo = s.hasVideo ?: state.hasVideo
        val audioOnly = !hasVideo && (s.hasVideo == false && s.ready || !waitingForPicture)
        val wait = !item.controls && !audioOnly && s.pictureGeneration != state.generation
        if (starting) {
            starting = wait
            if (!starting || !s.playWhenReady) cancelDeadline()
            else if (cancelStart == null) armDeadline()
        }
        val gainChanged = wait != waitingForPicture
        waitingForPicture = wait
        val phase = when {
            !s.playWhenReady -> Phase.PAUSED // also while loading: Pause during the spinner holds, and Play resumes
            !readyOnce || wait -> Phase.LOADING
            else -> Phase.PLAYING
        }
        set(state.copy(
            phase = phase,
            durationMs = if (s.live) -1 else s.durationMs,
            live = s.live,
            seekable = s.seekable && !s.live,
            hasVideo = hasVideo,
            stalled = s.playWhenReady && s.buffering && readyOnce,
            videoWidth = if (s.width > 0) s.width else state.videoWidth,
            videoHeight = if (s.height > 0) s.height else state.videoHeight,
        ))
        if (gainChanged) engine.setStreamGain(if (wait) 0f else state.volume)
    }

    private fun onFailed(message: String, detail: String, problem: VideoProblem? = null) {
        if (state.item == null) return
        cancelDeadline()
        held = false
        engine.stop()
        set(state.copy(phase = Phase.ERROR, stalled = false, error = message, errorDetail = detail, problem = problem))
        val gen = state.generation
        cancelError()
        cancelErrorClose = schedule(ERROR_CLOSE_MS) { if (state.phase == Phase.ERROR && state.generation == gen) closeNow() }
    }

    private fun closeNow() {
        cancelError()
        cancelDeadline()
        held = false
        engine.stop()
        readyOnce = false
        val gone = session
        session = null
        set(VideoState(generation = state.generation))
        stopReports()
        gone?.onClosed()
    }

    private fun armDeadline() {
        // A resume gets a fresh deadline within the same play. Ignore any older callback already queued.
        val id = ++deadlineId
        cancelStart = schedule(FIRST_PICTURE_MS) {
            if (id == deadlineId && cancelStart != null) {
                onFailed(VideoProblem.STOPPED.english, "FIRST_FRAME_TIMEOUT", VideoProblem.STOPPED)
            }
        }
    }

    private fun cancelDeadline() {
        cancelStart?.invoke()
        cancelStart = null
    }

    private fun cancelError() {
        cancelErrorClose?.invoke()
        cancelErrorClose = null
    }

    private fun set(s: VideoState) {
        if (s == state) return // the player reports often (loading changes); nothing to redraw or tell
        val before = state
        state = s
        claims()
        hub.publish(s)
        if (before.phase != s.phase) outputs.phaseChanged()
        report()
    }

    /** The speaker and the screen are this player's while it plays, and while it waits to go on. */
    private fun claims() {
        val playing = state.phase == Phase.PLAYING || held
        if (playing != claimed) { claimed = playing; outputs.claimSpeaker(playing) }
        val hold = playing && state.hasVideo
        if (hold != holding) { holding = hold; outputs.holdScreen(hold) }
    }

    /**
     * Tells the session where playback is, and keeps telling it once a second while it plays: the tick reports on its
     * own, since [set] says nothing when only the position moved.
     */
    private fun report() {
        val to = session ?: return stopReports()
        to.onState(state, positionMs())
        if (state.phase == Phase.PLAYING) {
            if (cancelReport == null) cancelReport = schedule(REPORT_MS) { cancelReport = null; if (!closed) report() }
        } else stopReports()
    }

    private fun stopReports() {
        cancelReport?.invoke()
        cancelReport = null
    }

    companion object {
        const val FIRST_PICTURE_MS = 15_000L
        const val ERROR_CLOSE_MS = 8_000L
        const val SKIP_MS = 10_000L
        /** How often a sender hears where playback is while it plays. */
        const val REPORT_MS = 1_000L
        /** The speeds the dock offers: 1 is Normal. */
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
    }
}
