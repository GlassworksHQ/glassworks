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
 * main thread: [main] runs a block there, so [play] and [stop] can come from the action's thread.
 *
 * - A new item replaces the one playing.
 * - The end of an item closes the player; so does Close, which is a stop the sender hears (the sensor goes idle).
 * - An error stays up for [ERROR_CLOSE_MS], then closes by itself on every frame (maintainer, 2026-12-05).
 * - The speaker is held while it plays, and the screen too while a picture plays.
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
    private var claimed = false
    private var holding = false
    private var cancelErrorClose: (() -> Unit)? = null
    private var closed = false

    private val listener = object : VideoEngine.Listener {
        override fun changed(s: VideoEngine.Snapshot) = onEngine(s)
        override fun failed(message: String, detail: String) = onFailed(message, detail)
    }

    init { main { if (!closed) engine.listener = listener } }

    /** Plays [item] now, in place of whatever plays. Any thread. */
    fun play(item: VideoItem) = main {
        if (closed) return@main
        cancelError()
        readyOnce = false
        pauseIfPicture = false
        set(VideoState(item = item, phase = Phase.LOADING, generation = state.generation + 1, hasVideo = !item.looksLikeAudio))
        outputs.wake()
        engine.load(item.url, item.startMs, item.headers)
    }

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

    // --- VideoControls, main thread

    override fun toggle() {
        pauseIfPicture = false // someone pressed Play or Pause: their choice stands, not the screen's earlier one
        when (state.phase) {
            Phase.PLAYING, Phase.LOADING -> engine.pause()
            Phase.PAUSED -> engine.play()
            else -> {}
        }
    }

    override fun pausePicture() {
        when {
            // Still loading: whether it has a picture is a guess until the stream says, so pause once it does.
            state.phase == Phase.LOADING -> pauseIfPicture = true
            state.phase == Phase.PLAYING && state.hasVideo -> engine.pause()
        }
    }

    override fun seekBy(deltaMs: Long) {
        if (!state.seekable) return
        val end = if (state.durationMs > 0) state.durationMs else Long.MAX_VALUE
        engine.seekTo((engine.positionMs() + deltaMs).coerceIn(0, end))
    }

    override fun seekTo(ms: Long) { if (state.seekable) engine.seekTo(ms.coerceAtLeast(0)) }

    override fun setSpeed(speed: Float) {
        if (state.live || speed !in SPEEDS) return
        engine.setSpeed(speed)
        set(state.copy(speed = speed))
    }

    override fun retry() {
        val item = state.item ?: return
        if (state.phase != Phase.ERROR) return
        play(item)
    }

    override fun close() { if (state.phase.shown) closeNow() }

    override fun positionMs(): Long = if (state.phase.shown) engine.positionMs() else 0
    override fun bufferedMs(): Long = if (state.phase.shown) engine.bufferedMs() else 0

    // --- main thread

    private fun onEngine(s: VideoEngine.Snapshot) {
        if (state.item == null || state.phase == Phase.ERROR) return
        if (s.ended) { closeNow(); return }
        if (s.ready) {
            readyOnce = true
            if (pauseIfPicture) {
                pauseIfPicture = false
                if (s.hasVideo == true && s.playWhenReady) { engine.pause(); return }
            }
        }
        val phase = when {
            !s.playWhenReady -> Phase.PAUSED // also while loading: Pause during the spinner holds, and Play resumes
            !readyOnce -> Phase.LOADING
            else -> Phase.PLAYING
        }
        set(state.copy(
            phase = phase,
            durationMs = if (s.live) -1 else s.durationMs,
            live = s.live,
            seekable = s.seekable && !s.live,
            hasVideo = s.hasVideo ?: state.hasVideo,
            stalled = s.playWhenReady && s.buffering && readyOnce,
            videoWidth = if (s.width > 0) s.width else state.videoWidth,
            videoHeight = if (s.height > 0) s.height else state.videoHeight,
        ))
    }

    private fun onFailed(message: String, detail: String) {
        if (state.item == null) return
        engine.stop()
        set(state.copy(phase = Phase.ERROR, stalled = false, error = message, errorDetail = detail))
        val gen = state.generation
        cancelError()
        cancelErrorClose = schedule(ERROR_CLOSE_MS) { if (state.phase == Phase.ERROR && state.generation == gen) closeNow() }
    }

    private fun closeNow() {
        cancelError()
        engine.stop()
        readyOnce = false
        set(VideoState(generation = state.generation))
    }

    private fun cancelError() {
        cancelErrorClose?.invoke()
        cancelErrorClose = null
    }

    private fun set(s: VideoState) {
        if (s == state) return // the player reports often (loading changes); nothing to redraw or tell
        val before = state
        state = s
        val playing = s.phase == Phase.PLAYING
        if (playing != claimed) { claimed = playing; outputs.claimSpeaker(playing) }
        val hold = playing && s.hasVideo
        if (hold != holding) { holding = hold; outputs.holdScreen(hold) }
        hub.publish(s)
        if (before.phase != s.phase) outputs.phaseChanged()
    }

    companion object {
        const val ERROR_CLOSE_MS = 8_000L
        const val SKIP_MS = 10_000L
        /** The speeds the dock offers: 1 is Normal. */
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
    }
}
