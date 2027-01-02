/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.camera.CameraDoorbell
import dev.glassworks.engine.vitro.camera.CameraFitFrame
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraMicrophone
import dev.glassworks.engine.vitro.camera.CameraSlot
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamChoice
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraStreamVideoSize
import dev.glassworks.engine.vitro.camera.CameraVideoBudget
import dev.glassworks.engine.vitro.camera.PlannedStream
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.whileShown

/**
 * One camera's live picture for a card or the More-Info sheet. Main thread only.
 *
 * With [stream] true (HA's `camera_view: live`, and More Info) it is HA's `ha-camera-stream`: it reads the camera's
 * `camera/capabilities`, runs the players [CameraStreamChoice] picks (WebRTC, then HLS, then MJPEG, as HA does) in
 * [host] over the card's still, and falls back down that chain when one fails. A still snapshot ([onBitmap]) shows
 * first, as HA's poster does. When MJPEG fails too, snapshots of [picture] are polled every [POLL_MS] and MJPEG is
 * retried every [RETRY_MS]; its first frame stops the polling again.
 *
 * With [stream] false (HA's `camera_view: auto`) there is no stream: a snapshot now and every [SNAPSHOT_MS], as
 * HA's `hui-image` refreshes a camera picture.
 *
 * Lifecycle: [start] when the card is on screen, [setActive] false while it is hidden (another view in front, HA's
 * own page over the dashboard) and true when it shows again, [stop] when the card goes. A camera that plays video
 * holds one of the panel's [CameraVideoBudget] slots while it's active; without one it plays MJPEG until one frees.
 * A player that throws counts as that player failing (logged once by [VitroFailures]), never as the card's crash.
 *
 * What failed is tried again later, as HA's `ha-camera-stream` forgets what its players reported when Home Assistant
 * comes back: when HA's connection is back after a drop ([connectionRestored]; a camera fails all the way down to
 * stills while HA restarts), when the camera shows after a hide of [LONG_HIDE_MS] or more (the screen woke up), and
 * after a growing pause while a camera that offers video plays MJPEG because its video failed ([CameraVideoRetry]). Cards
 * keep MJPEG on screen until the replacement video draws, and so does More Info for such a timed try. Otherwise More
 * Info returns to the poster while the video connects.
 *
 * Where a wall panel departs from HA's frontend, it changes only how soon a camera plays, never what it shows:
 * - HA's `camera/capabilities` answer is shared by every picture of the camera on the connection ([CameraKnowledge]),
 *   and asked as soon as the card is built, before it's on screen; WebRTC's player gets ready ([CameraPlayers.prewarm])
 *   once HA says the camera offers it. If shared setup stalls, [CameraPreparation] temporarily
 *   gives its slot to the fallback, without counting a failed connection.
 * - HLS loads beside WebRTC only after WebRTC has gone [EXTRA_DELAY_MS] without video, and stops as soon as WebRTC
 *   has video: HA runs both until both have loaded, and then shows WebRTC (muted, as here), so the second decoder and
 *   HA's HLS stream worker would only cost.
 * - WebRTC playing alone (no slot for HLS beside it) gets [ALONE_TIMEOUT_MS], from the moment its view has a surface
 *   to draw on, to show video before HLS takes over, rather than the player's own 20 s; a camera whose WebRTC failed to
 *   connect plays HLS first for a while ([CameraKnowledge.webRtcFailedRecently]).
 * - A camera that shows HLS keeps it as its main player: WebRTC loads beside it only in a spare slot ([mainOf]).
 * - Vitro's own, where what shows does change: HLS with no first frame for 30 s fails, and the choice moves on
 *   ([dev.glassworks.engine.vitro.camera.HlsCameraStream.NO_VIDEO_MS]); HA's `ha-hls-player` waits for good.
 * - [foreground] (More Info's) takes a slot from a card behind it when every slot is held ([CameraVideoBudget]).
 * - Out of sight for half a minute it rests as if hidden ([CameraRest]).
 * - Off screen ([setOnScreen] false: its card scrolled out of sight) the players stop drawing, and after [PARK_MS]
 *   its slot goes to a camera on screen that waits for one.
 * - A player that keeps nothing worth keeping while paused ([CameraStream.closeWhenHidden]: WebRTC) is closed when
 *   the camera hides, and opened again when it shows.
 * - The card's [still] is hidden while a stream's picture shows: it isn't drawn under every video frame. HA's is the
 *   `<video>`'s `poster`, which the browser drops once the video plays, so the bands of a letterboxed video
 *   (`contain` in a card of another shape) show the card's background. The still shows again at once whenever
 *   nothing plays over it: the stream stops, fails, falls back, pauses, or stops drawing off screen; then the next
 *   picture drawn on screen hides it again.
 */
internal class LiveCameraFeed(
    private val ctx: VitroCardContext,
    private val entityId: String,
    private val picture: () -> String?,
    private val stream: Boolean = true,
    /** Where the players' views go, full size, over the still. */
    private val host: ViewGroup? = null,
    private val fit: CameraFit = CameraFit(),
    /** The live picture's size once a player knows it: HA's card takes the video's shape without `aspect_ratio`. */
    private val onVideoSize: ((width: Int, height: Int) -> Unit)? = null,
    /** The card's type, for the log when a player throws. */
    private val cardType: String? = null,
    /** More Info's camera: HA's dialog plays over the dashboard, so it takes a slot from a card behind it if it must. */
    private val foreground: Boolean = false,
    /** The card's still under [host] ([onBitmap]'s view): hidden while a stream's picture covers it. */
    private val still: View? = null,
    /** Null for a hui-image that takes its shape from the first picture. */
    initialAspect: Float? = PictureAspect.DEFAULT,
    private val onBitmap: (Bitmap) -> Unit,
) {
    private val pollMs = if (stream) POLL_MS else SNAPSHOT_MS
    /** Only a two-way More Info dialog opts in. Detach before closing the player so Stop runs on its worker. */
    var onMicrophone: ((CameraMicrophone?) -> Unit)? = null
    var onTalkUnavailable: (() -> Unit)? = null

    internal val sound = CameraFeedSound()
    var onFrameVisibility: ((Boolean) -> Unit)? = null
    var onSnapshotError: (() -> Unit)? = null
    var onStreamStatus: ((CameraStatus) -> Unit)? = null
    private var unwatchConnection: (() -> Unit)? = null
    private var unwatchDevice: (() -> Unit)? = null

    /** More Info can give playback to HA before opening a decoder, including on a failed capabilities request. */
    var deferToFrontend: (() -> Boolean)? = null

    /** What the connection knows of its cameras: their capabilities, a WebRTC that failed to connect. */
    private val knowledge = CameraKnowledge.of(ctx.store)
    private val preparation = CameraPreparation(ctx, entityId, ::preparationChanged)
    /** The player whose picture the card shows, or its [still] stands in for. */
    val stillKind = CameraStillKind(ctx, preparation, still) { capabilities ?: knowledge.capabilities(entityId) }

    private fun preparationChanged() {
        cancelTimers()
        // Reclaim our temporary HLS slot if there is no spare. Otherwise keep its picture
        // until WebRTC draws. CameraVideoBudget still arbitrates every decoder.
        if (!preparation.waiting && CameraVideoBudget.inUse >= CameraVideoBudget.max && hlsVideo == true) {
            hlsVideo = null
            extraDue = false
        }
        recompute()
    }

    /** The kinds whose fallback was logged this run: one line each. */
    private val logged = HashSet<CameraStreamKind>()

    /** [setActive]'s ask: the card shows. [active] is that, not [offScreenOut], and not resting ([rest]). */
    private var shown = true

    /** The card is on screen ([setOnScreen]). Read on the players' threads too (their listener's wantsFrames). */
    @Volatile
    private var onScreen = true

    /** A sheet or modal dialog covers this dashboard camera ([setCovered]). Never set on [foreground] feeds. */
    @Volatile
    private var coveredBySheet = false

    private val renders: Boolean get() = onScreen && !coveredBySheet

    /** Off screen for [PARK_MS]: its slots give way to a camera on screen ([CameraVideoBudget.park]). */
    private var parked = false

    /** Out of sight for a while, it rests as hidden ([CameraRest]); not More Info's, the only one that's heard, nor one that starts slowly. */
    private val rest = CameraRest(ctx.main, { running && shown && !foreground && !startsSlowly },
        { CameraVideoBudget.inUse < CameraVideoBudget.max }) { if (running) applyActive() }

    /** The last player took long to its first picture ([CameraRest.slow]). */
    private var startsSlowly = false

    /** Off screen, its main player's slot went to a camera on screen: it rests, as hidden, until it's on screen again. */
    private var offScreenOut = false

    private val parkTask = Runnable {
        if (!running || !active || onScreen) return@Runnable
        parked = true
        held.toList().let { kinds -> if (kinds.isNotEmpty()) park(mainOf(kinds)) }
    }

    /** WebRTC has had [EXTRA_DELAY_MS] to show video: HLS may load beside it now. */
    private var extraDue = false
    private var extraDuePosted = false

    private val extraDueTask = Runnable {
        extraDuePosted = false
        extraDue = true
        recompute()
    }

    private var aloneDeadlinePosted = false

    private val aloneDeadline = Runnable {
        aloneDeadlinePosted = false
        if (!running || !active || webRtcVideo != null || slots[CameraStreamKind.WEB_RTC] == null) return@Runnable
        // WebRTC alone, still without video: it can't connect, most likely. HLS takes over, here and for a while on
        // the camera's other pictures.
        knowledge.webRtcFailed(entityId)
        log(CameraStreamKind.WEB_RTC, "no video within $ALONE_TIMEOUT_MS ms with no HLS beside it")
        closeSlot(CameraStreamKind.WEB_RTC)
        failed(CameraStreamKind.WEB_RTC)
    }

    private var running = false

    /** Read on the players' threads too (their listener's wantsFrames). */
    @Volatile
    private var active = true
    private var polling = false

    /** Frames a player delivered this run: a still requested before the latest one never covers it. */
    private var streamFrames = 0

    private val snapshots = CameraSnapshots(ctx, picture, { streamFrames }, still ?: host, fit.mode != "contain", initialAspect, stream, onBitmap) {
        onSnapshotError?.invoke()
    }

    /** Bumped by [stop] to discard capabilities answers from a previous run. */
    private var generation = 0

    /**
     * `camera/capabilities`' kinds; null until HA answers. HA's answer, an empty one included, is kept across runs (HA
     * asks again only for another entity); a request that failed is not: MJPEG plays meanwhile, and it's asked again.
     */
    private var capabilities: List<CameraStreamKind>? = null
    private var capabilitiesAsked = false

    /** The last `camera/capabilities` request failed: MJPEG plays until a later one answers. */
    var capabilitiesFailed = false
        private set

    /** The wait before asking again after a failed request: doubled each time, up to [CAPABILITIES_RETRY_MAX_MS]. */
    private var capabilitiesRetryMs = CAPABILITIES_RETRY_MS

    private val askAgain = Runnable {
        if (running && active && capabilities == null) askCapabilities()
    }

    /** What HLS and WebRTC reported this run (HA's `hasVideo`): true with video, false failed, null loading. */
    private var hlsVideo: Boolean? = null
    private var webRtcVideo: Boolean? = null

    /** MJPEG failed: snapshots poll until [retry] opens it again. */
    private var mjpegDown = false

    /**
     * When [setActive] last hid it ([SystemClock.elapsedRealtime], which counts the device's deep sleep: a panel whose
     * screen slept for hours was hidden that long): a long hide tries what failed again on show.
     */
    private var hiddenAt = 0L

    /** On MJPEG because its video failed: when to try the video again. */
    private val videoRetry = CameraVideoRetry(ctx.main, mayTry = { running && active && renders },
        careful = { knowledge.twoWayAudio(entityId) == true || CameraDoorbell.suspected(entityId, ctx.store) }) { retryFailed() }

    /** No video slot was free: MJPEG plays until [CameraVideoBudget] calls back. */
    private var capped = false

    /**
     * A second video player (HLS beside WebRTC) had no slot of its own: the card plays the one it has until
     * [CameraVideoBudget] calls back. Each video player holds a slot: a decoder each.
     */
    private var starved = false

    /** The video kinds that hold a [CameraVideoBudget] slot. */
    private val held = HashSet<CameraStreamKind>()

    private val slots = LinkedHashMap<CameraStreamKind, CameraSlot>()
    private var recomputePosted = false

    private val pollTick = object : Runnable {
        override fun run() {
            if (!polling) return
            // A URL can first arrive between ticks. Give that GET its full interval, even across a poll.
            val remaining = if (stream) 0L else snapshots.expireIfDue(pollMs)
            if (remaining > 0) {
                ctx.main.postDelayed(this, remaining)
                return
            }
            if (!polling) return
            snapshot()
            ctx.main.postDelayed(this, pollMs)
        }
    }

    private val retry = Runnable {
        if (running && active && mjpegDown) {
            mjpegDown = false
            recompute()
        }
    }

    private val recomputeTask = Runnable { recomputePosted = false; recompute() }

    private var prefetched = false
    init { prefetchOnOpen() }

    /** Prefetches capabilities and warms WebRTC once on open; never while a prepared view is hidden. */
    internal fun prefetchOnOpen() {
        if (prefetched || !stream || !ctx.whileShown.now || !preparation.offersStream()) return
        prefetched = true; preparation.prefetch(knowledge)
    }

    val isPolling: Boolean get() = polling

    /** Whether [start] or [startOffScreen] has run and [stop] hasn't. */
    val isRunning: Boolean get() = running
    internal val isHidden: Boolean get() = !shown

    /** The kinds of player running now, in start order (tests, Clarity). */
    val runningKinds: List<CameraStreamKind> get() = slots.keys.toList()

    /** Selected player with a frame on record. A retained slot can be waiting to draw again after resume. */
    val shownKind: CameraStreamKind?
        get() = slots.entries.firstOrNull { (_, s) -> s.hasFrame && s.frame.alpha > 0f }?.key

    /** A camera with known capabilities can prepare its players while the view builds. */
    val capabilitiesKnown: Boolean get() = stream && knowledge.capabilities(entityId) != null

    /** Whether it runs, plays (shown) and is on screen now. Tests. */
    internal val stateForTests: Triple<Boolean, Boolean, Boolean> get() = Triple(running, shown, onScreen)
    /** Each picture a snapshot asks for. Tests. */
    internal var snapshotsForTests: ((String) -> Unit)? = null

    fun start() = startInternal(offScreenAway = 0, offScreenScreen = 0)

    /** Starts a `!foreground` live camera off screen: prefetches one snapshot and rests until scrolled into the wake band. */
    fun startOffScreen(away: Int, screen: Int) =
        if (foreground || !stream) start() else startInternal(away.coerceAtLeast(1), screen)

    private fun startInternal(offScreenAway: Int, offScreenScreen: Int) {
        if (running) return
        running = true
        live += this
        unwatchConnection = CameraStatus.watch(ctx, entityId) { if (running && onStreamStatus != null) scheduleRecompute() }
        unwatchDevice = ctx.store.subscribe(EntityStore.DISPLAY_KEY) { ctx.main.post { videoRetry.changed(); if (running && slots[CameraStreamKind.WEB_RTC]?.passive == true) recompute() } }
        CameraPlayerWatch.once { kind -> for (feed in live.toList()) feed.playersChanged(kind) }
        val defer = offScreenAway > 0
        active = !defer
        shown = true
        if (defer) onScreen = false
        offScreenOut = false
        parked = false
        extraDue = false
        logged.clear()
        streamFrames = 0
        hlsVideo = null
        webRtcVideo = null
        mjpegDown = false
        capped = false
        starved = false
        videoRetry.reset()
        stillKind.reset()
        if (stream) capabilities = knowledge.capabilities(entityId).also { if (it == null) capabilitiesAsked = false }
        if (defer) {
            rest.startResting(offScreenAway, offScreenScreen)
            snapshot()
            return
        }
        snapshot()
        if (!stream) { startPolling(); return }
        if (capabilities == null) askCapabilities() else recompute()
        if (!onScreen) schedulePark().also { rest.start() }
    }

    /** Moves a `!foreground` camera straight into rest when off screen on first layout or returning to a view. */
    fun restImmediately(away: Int, screen: Int, onlyIfMayRest: Boolean = false) {
        if (!running || foreground || !stream || (onlyIfMayRest && startsSlowly)) return
        onScreen = false
        applyRendering()
        rest.startResting(away, screen)
        applyActive()
        snapshot()
    }

    /** Hidden (false) or shown again (true): players pause and resume, and the video slot goes back meanwhile. */
    fun setActive(active: Boolean) {
        if (!running) return
        shown = active
        if (!shown && !this.active) snapshots.invalidate() // A resting camera can still be waiting for its poster's layout.
        applyActive()
    }

    /** Pauses/resumes drawing of `!foreground` dashboard cameras behind a sheet or modal dialog without closing streams. */
    fun setCovered(covered: Boolean) {
        if (foreground || coveredBySheet == covered) return
        coveredBySheet = covered
        applyRendering()
    }

    private fun applyRendering() {
        val draw = renders
        for (kind in slots.keys.toList()) {
            val slot = slots[kind] ?: continue
            if (!onScreen) slot.drawing = false
            if (guard(kind) { slot.stream.setRendering(draw) } == null) { closeSlot(kind); failed(kind) }
        }
        updateStill()
        videoRetry.changed()
    }

    /** The card is [away] px out of sight, 0 for on screen, in a window of [screen] px: [setOnScreen], and it may rest or wake ([CameraRest]). */
    fun seen(away: Int, screen: Int, scrolled: Boolean = true) {
        setOnScreen(away == 0)
        rest.seen(away, screen, scrolled)
    }

    /**
     * The card is on screen (true) or scrolled out of sight (false). Off screen its players stop drawing at once (they
     * keep their connection, so they show again at once), and after [PARK_MS] its slot goes to the next camera on
     * screen that needs one; if one does, it rests as hidden until it's back on screen.
     */
    fun setOnScreen(onScreen: Boolean) {
        if (this.onScreen == onScreen) return
        this.onScreen = onScreen
        ctx.main.removeCallbacks(parkTask)
        applyRendering()
        if (!running) return
        if (!onScreen) {
            schedulePark()
            return
        }
        parked = false
        for (kind in held.toList()) CameraVideoBudget.park(this to kind, false)
        if (offScreenOut) {
            offScreenOut = false
            // Its slot went while it was still active (the pause was posted): it asks for one again.
            if (active) scheduleRecompute() else applyActive()
        } else if (onStreamStatus != null) scheduleRecompute()
    }

    private fun schedulePark() {
        ctx.main.removeCallbacks(parkTask)
        ctx.main.postDelayed(parkTask, PARK_MS)
    }

    /** [kind]'s slot (the main player's) gives way, while off screen, to a camera on screen that needs one. */
    private fun park(kind: CameraStreamKind) {
        CameraVideoBudget.park(this to kind, true) {
            held -= kind
            closeReplaced(kind)
            offScreenOut = true
            // Not from inside the budget's call: the rest of the camera rests as hidden, next.
            ctx.main.post { if (running && offScreenOut) applyActive() }
        }
    }

    /** Pauses or resumes the players as [shown] and [offScreenOut] say. */
    private fun applyActive() {
        val active = shown && !offScreenOut && !rest.resting
        if (this.active == active) return
        this.active = active
        if (!active) {
            snapshots.invalidate()
            preparation.stop()
            hiddenAt = SystemClock.elapsedRealtime()
            // Paused, nothing plays over the still; a resumed player shows a first frame again before it covers it.
            for (slot in slots.values) slot.drawing = false
            updateStill()
            stopPolling()
            videoRetry.paused()
            cancelTimers()
            // Its slots go back: nothing to park until it shows again.
            ctx.main.removeCallbacks(parkTask)
            parked = false
            ctx.main.removeCallbacks(retry)
            ctx.main.removeCallbacks(askAgain)
            ctx.main.removeCallbacks(recomputeTask)
            recomputePosted = false
            // A player that can't pause is closed: it never keeps decoding once its slot goes back. (Not a failure of
            // the kind: a failed MJPEG would start polling, and nothing polls while the camera is hidden.) One that
            // keeps nothing worth keeping paused (WebRTC's) is closed too, and opened again on show.
            for (kind in slots.keys.toList()) {
                val slot = slots[kind] ?: continue
                if (slot.stream.closeWhenHidden) {
                    closeReplaced(kind)
                } else if (guard(kind) { slot.stream.setActive(false) } == null) {
                    closeSlot(kind)
                }
            }
            releaseSlots()
            capped = false
            return
        }
        if (!stream) {
            snapshot()
            startPolling()
            return
        }
        // Hidden long enough for the screen to have slept: what failed before may play now (HA restarted meanwhile).
        if (hiddenAt > 0L && SystemClock.elapsedRealtime() - hiddenAt >= LONG_HIDE_MS && forgetFailures()) videoRetry.reset()
        // WebRTC connects afresh: HLS beside it waits its turn again.
        extraDue = false
        // A closed or paused player shows nothing of before: a fresh still while the stream connects, as the one there can be hours old.
        if (!snapshots.hasIntrinsicPoster()) snapshot()
        // A video camera takes its slot again first; without one it goes to MJPEG (recompute closes the rest). A camera
        // that was capped before it hid starts over too: recompute asks for a slot, or waits for one, from its plan now.
        capped = false
        starved = false
        val video = slots.keys.filter { it != CameraStreamKind.MJPEG }
        if (video.isNotEmpty()) {
            val main = mainOf(video)
            if (!acquireSlot(main, extra = false)) {
                capped = true
            } else {
                // An extra whose slot went meanwhile is closed; it comes back when a slot is spare (recompute).
                for (kind in video) if (kind != main && !acquireSlot(kind, extra = true)) {
                    closeSlot(kind)
                    starved = true
                }
            }
        }
        for (kind in slots.keys.toList()) {
            if (capped && kind != CameraStreamKind.MJPEG) continue
            val slot = slots[kind] ?: continue
            slot.markStarted(slot.stream.surfaceReady, SystemClock.elapsedRealtime())
            // A player that can't resume has failed, as one that can't start.
            if (guard(kind) { slot.stream.setActive(true) } == null) {
                closeSlot(kind)
                failed(kind)
            }
        }
        if (mjpegDown) {
            startPolling()
            ctx.main.postDelayed(retry, RETRY_MS)
        }
        // Shown again after a failed capabilities request: ask now (the connection may be back).
        if (capabilities == null && !capabilitiesAsked) askCapabilities()
        recompute()
        if (!onScreen) schedulePark().also { rest.start() }
    }

    fun stop() {
        running = false
        live -= this
        preparation.stop()
        unwatchConnection?.invoke()
        unwatchConnection = null
        unwatchDevice?.invoke()
        stopPolling()
        videoRetry.reset()
        cancelTimers()
        ctx.main.removeCallbacks(parkTask)
        parked = false
        offScreenOut = false
        rest.stop()
        snapshots.invalidate()
        generation++
        ctx.main.removeCallbacks(retry)
        ctx.main.removeCallbacks(recomputeTask)
        ctx.main.removeCallbacks(askAgain)
        recomputePosted = false
        // A capabilities request still out lands on nothing; the next start asks again.
        if (capabilities == null) capabilitiesAsked = false
        for (kind in slots.keys.toList()) closeSlot(kind)
        releaseSlots()
        capped = false
        updateStill()
    }

    /**
     * Home Assistant's connection is back after a drop. Each player hears it (a WebRTC stream waiting to reconnect tries
     * now); the kinds that failed meanwhile are tried again, from WebRTC down, and a failed capabilities request is
     * asked again now. A player that still plays is left alone. Hidden, it all waits for [setActive] true.
     */
    fun reconnected() {
        if (!running) return
        for ((kind, slot) in slots.entries.toList()) {
            if (guard(kind) { slot.stream.connectionRestored() } == null) {
                closeSlot(kind)
                failed(kind)
            }
        }
        if (!stream) return
        // Players keep drawing while capabilities are refreshed, now or when the camera shows.
        capabilities = null
        capabilitiesAsked = false
        capabilitiesFailed = false
        if (active) {
            ctx.main.removeCallbacks(askAgain)
            capabilitiesRetryMs = CAPABILITIES_RETRY_MS
            askCapabilities()
        }
        videoRetry.reset()
        retryFailed()
    }

    /**
     * A player for [kind] registered while the camera runs (WebRTC's, after the camera chose without it): what failed of
     * that kind is forgotten and the choice runs again, so a camera on HLS for want of WebRTC takes WebRTC up. Hidden, it
     * waits for [setActive] true, which runs the choice again anyway.
     */
    private fun playersChanged(kind: CameraStreamKind) {
        if (!running || !stream) return
        when (kind) {
            CameraStreamKind.WEB_RTC -> if (slots[kind] == null) {
                // A new player: the failures before it, the connection's memory of them too, were the old one's.
                knowledge.webRtcPlayed(entityId)
                if (webRtcVideo == false) webRtcVideo = null
            }
            CameraStreamKind.HLS -> if (hlsVideo == false && slots[kind] == null) hlsVideo = null
            CameraStreamKind.MJPEG -> Unit
        }
        if (active) recompute()
    }

    /** Forgets what failed and runs the choice again: true when something had. WebRTC goes first again, alone a while. */
    private fun retryFailed() {
        if (!forgetFailures()) return
        extraDue = false
        cancelTimers()
        recompute()
    }

    /** HLS's and WebRTC's failures and MJPEG's go: the choice starts over from what HA offers. True when any did. */
    private fun forgetFailures(): Boolean {
        var any = false
        if (hlsVideo == false) {
            hlsVideo = null
            any = true
        }
        if (webRtcVideo == false) {
            webRtcVideo = null
            knowledge.webRtcPlayed(entityId)
            any = true
        }
        if (mjpegDown) {
            mjpegDown = false
            ctx.main.removeCallbacks(retry)
            any = true
        }
        return any
    }

    private fun cancelTimers() {
        if (extraDuePosted) { extraDuePosted = false; ctx.main.removeCallbacks(extraDueTask) }
        cancelAloneDeadline()
    }

    private fun cancelAloneDeadline() {
        if (aloneDeadlinePosted) { aloneDeadlinePosted = false; ctx.main.removeCallbacks(aloneDeadline) }
    }

    private fun askCapabilities() {
        if (capabilitiesAsked) return
        capabilitiesAsked = true
        if (!preparation.offersStream()) {
            // HA's frontend doesn't ask a camera without the STREAM feature: MJPEG.
            capabilities = emptyList()
            recompute()
            return
        }
        val asked = generation
        knowledge.ask(entityId, preparation::sendCapabilities) { ok, kinds ->
            run {
                if (asked != generation) return@run
                if (ok && kinds != null) {
                    capabilities = kinds
                    capabilitiesFailed = false
                    capabilitiesRetryMs = CAPABILITIES_RETRY_MS
                } else {
                    // HA's frontend shows no stream when this fails; every camera has MJPEG, so Vitro plays that now.
                    // A failure is often passing (the connection dropped): not kept, asked again after a while.
                    capabilitiesFailed = true
                    capabilitiesAsked = false
                    if (running && active) {
                        ctx.main.removeCallbacks(askAgain)
                        ctx.main.postDelayed(askAgain, capabilitiesRetryMs)
                        capabilitiesRetryMs = (capabilitiesRetryMs * 2).coerceAtMost(CAPABILITIES_RETRY_MAX_MS)
                    }
                }
                recompute()
            }
        }
    }

    private fun scheduleRecompute() {
        if (recomputePosted) return
        recomputePosted = true
        ctx.main.post(recomputeTask)
    }

    /** Runs the players the choice asks for now: closes the others, opens the missing ones, shows the visible one. */
    private fun recompute() {
        if (!running || !active || !stream) return
        val offered = capabilities ?: (if (capabilitiesFailed) emptyList() else return)
        if (followPolicy() || deferToFrontend?.invoke() == true) return
        val supported = CameraStreamChoice.playable(offered) {
            (it != CameraStreamKind.WEB_RTC || !preparation.waiting) && ctx.cameraPlayers?.supports(it) == true
        }
        val both = CameraStreamKind.HLS in supported && CameraStreamKind.WEB_RTC in supported
        // WebRTC failed to connect a moment ago, on this picture of the camera or another: HLS first.
        if (both && webRtcVideo == null && knowledge.webRtcFailedRecently(entityId)) webRtcVideo = false
        var plan = CameraStreamChoice.streams(supported, hlsVideo, webRtcVideo)
        if (both && webRtcVideo == true && hlsVideo == null) {
            // WebRTC has video, which HA settles on once HLS has loaded too (muted): HLS needn't load.
            plan = plan.filter { it.kind != CameraStreamKind.HLS }
        } else if (both && webRtcVideo == null && hlsVideo == null && !extraDue) {
            // Both loading: WebRTC alone, shown, for its first [EXTRA_DELAY_MS]; HLS joins if it has no video by then.
            plan = listOf(PlannedStream(CameraStreamKind.WEB_RTC, true))
            if (!extraDuePosted) {
                extraDuePosted = true
                ctx.main.postDelayed(extraDueTask, EXTRA_DELAY_MS)
            }
        }
        val video = plan.filter { it.kind != CameraStreamKind.MJPEG }
        if (video.isNotEmpty()) {
            // A player the plan dropped gives its slot back first, so the camera's next kind (HLS after WebRTC failed)
            // can take it.
            for (kind in held.toList()) if (video.none { it.kind == kind }) {
                closeSlot(kind)
                releaseSlot(kind)
            }
            // The main player (the kind HA settles on) takes its slot first; the one HA loads beside it is an extra.
            val main = mainOf(video.map { it.kind })
            val extra = video.firstOrNull { it.kind != main }?.kind
            // A main player until now that loads beside the new one (HLS with no video yet, once WebRTC can play) is an
            // extra from here, before the new one asks, so a full budget hands its slot over. False: a camera waited.
            val extraLost = extra != null && extra in held && !acquireSlot(extra, extra = true)
            if (capped || !acquireSlot(main, extra = false)) {
                capped = true
                releaseHeld()
                plan = listOf(PlannedStream(CameraStreamKind.MJPEG, true))
            } else {
                starved = extra != null && (extraLost || !acquireSlot(extra, extra = true))
                if (starved) {
                    // No spare slot: the main player alone, shown (clear until its first frame, over the still).
                    plan = plan.filter { it.kind != extra }.map { if (it.kind == main) it.copy(visible = true) else it }
                }
            }
        } else {
            releaseSlots()
        }
        // On MJPEG because the camera's video failed (not for want of a slot): video is tried again after a while.
        val videoFailed = !capped && video.isEmpty() && supported.any { it != CameraStreamKind.MJPEG }
        val videoDraws = plan.any { it.visible && it.kind != CameraStreamKind.MJPEG && slots[it.kind]?.hasFrame == true }
        val videoComes = capped && video.isNotEmpty() || capabilitiesFailed || preparation.waiting && CameraStreamKind.WEB_RTC in offered
        stillKind.choose(plan, videoComes, video = if (videoDraws) true else if (videoFailed) false else null)
        val wanted = plan.associateBy { it.kind }
        // Cards keep their last MJPEG picture while a video slot warms up. More Info follows
        // ha-camera-stream's keyed repeat: only the selected streams remain, with the poster behind them. Not for a
        // timed try, which HA doesn't make: one that fails again shouldn't be seen.
        val bridge = (!foreground || videoRetry.freeSlotOnly) && slots[CameraStreamKind.MJPEG]?.hasFrame == true && CameraStreamKind.MJPEG !in wanted &&
            plan.none { p -> p.visible && slots[p.kind]?.hasFrame == true }
        for (kind in slots.keys.toList()) {
            if (kind !in wanted && !(bridge && kind == CameraStreamKind.MJPEG)) closeSlot(kind)
        }
        for (p in plan) {
            if (p.kind == CameraStreamKind.MJPEG && mjpegDown) continue
            val slot = slots[p.kind] ?: open(p.kind) ?: continue
            slot.frame.alpha = if (p.visible) 1f else 0f
            if (p.kind == CameraStreamKind.MJPEG) slot.frame.fit = fit.of(stillKind.now)
            if (p.visible && slot.hasFrame) sizeFrom(slot, force = true)
        }
        updateStill()
        // `_webRtcFailed`: WebRTC, the camera's only stream type, failed to connect.
        onStreamStatus?.invoke(CameraStatus.reported(ctx, entityId, plan, slots, shownKind,
            webRtcFailed = webRtcVideo == false && offered == listOf(CameraStreamKind.WEB_RTC)))
        onMicrophone?.invoke(slots[CameraStreamKind.WEB_RTC]?.takeIf { it.frame.alpha > 0f }?.stream?.microphone)
        sound.follow(slots.values, foreground, knowledge.twoWayAudio(entityId))
        // The still polls only while nothing streams: once MJPEG (or video) draws, its frames are the picture.
        if (slots.values.any { it.hasFrame && it.frame.alpha > 0f }) stopPolling()
        // WebRTC alone (no slot for HLS, its turn not come yet, or HLS not loaded) gets a shorter wait for video when
        // HLS could take over.
        val alone = extraDue && webRtcVideo == null && hlsVideo == null && both &&
            slots[CameraStreamKind.WEB_RTC] != null && slots[CameraStreamKind.HLS] == null
        if (!alone) {
            cancelAloneDeadline()
        } else if (!aloneDeadlinePosted) {
            // Counted from the player's surface, the first moment a frame could be on screen: not from its start, which
            // [VitroView] puts inside the view's build (a heavy view's build on the S1 took seconds of it). A view not
            // laid out yet waits for its surface ([CameraStream.Listener.onSurfaceReady] recomputes); the player's
            // own timeout still bounds a surface that never comes.
            val since = slots[CameraStreamKind.WEB_RTC]?.surfaceAt ?: -1L
            if (since >= 0) {
                aloneDeadlinePosted = true
                ctx.main.postDelayed(aloneDeadline, (since + ALONE_TIMEOUT_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            }
        }
        when {
            videoFailed -> videoRetry.failed()
            capped -> videoRetry.cancel()
            slots.any { (kind, slot) -> kind != CameraStreamKind.MJPEG && slot.hasFrame && slot.frame.alpha > 0f } -> videoRetry.played()
        }
    }

    /** A delayed player goes once its camera can talk or has a doorbell. A normal one is never swapped for a delayed one. */
    private fun followPolicy(): Boolean {
        val passive = knowledge.passiveCamera(entityId, ctx.store)
        if (slots[CameraStreamKind.WEB_RTC]?.passive == true && !passive) closeReplaced(CameraStreamKind.WEB_RTC)
        return (slots[CameraStreamKind.WEB_RTC] == null && preparation.retarget(passive)).also { if (it) preparationChanged() }
    }

    private fun open(kind: CameraStreamKind): CameraSlot? {
        val players = ctx.cameraPlayers
        val target = host
        val passive = kind == CameraStreamKind.WEB_RTC && knowledge.passiveCamera(entityId, ctx.store)
        val talk = foreground && onMicrophone != null && kind == CameraStreamKind.WEB_RTC && knowledge.twoWayAudio(entityId) == true
        val created = if (players == null || target == null) null else guard(kind) {
            if (talk) players.createForTalk(entityId) else players.factory(kind, passive)?.create(entityId, kind)
        }
        if (talk && created?.microphone == null) onTalkUnavailable?.invoke()
        if (created == null) {
            // No player for it here (or it threw): that kind failed, as HA's player reports `hasVideo: false`.
            failed(kind)
            return null
        }
        val frame = CameraFitFrame(requireNotNull(target).context, fit.of(if (kind == CameraStreamKind.MJPEG) stillKind.now else kind))
        val slot = CameraSlot(created, frame, passive)
        slots[kind] = slot
        val ok = guard(kind) {
            frame.addView(created.view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            requireNotNull(target).addView(frame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            if (hasLayerUnsafeChild(frame)) dev.glassworks.engine.vitro.ui.LayerPool.liftLayersAbove(frame)
            created.listener = listenerFor(kind, slot)
            sound.listenTo(created)
            slot.markStarted(created.surfaceReady, SystemClock.elapsedRealtime())
            created.start()
            if (kind == CameraStreamKind.WEB_RTC) preparation.watch(passive)
            if (!renders) created.setRendering(false)
        }
        if (ok == null) {
            closeSlot(kind)
            failed(kind)
            return null
        }
        return slot
    }

    private fun listenerFor(kind: CameraStreamKind, slot: CameraSlot) = object : CameraStream.Listener {
        private fun current() = running && slots[kind] === slot

        /** Each frame only until this run's picture is on screen: then the still is covered, and the size known. */
        override val wantsFrames: Boolean get() = !slot.drawing && renders && active

        override fun onFirstFrame(sinceStartMs: Long) {
            if (!current()) return
            slot.hasFrame = true
            slot.drawing = true
            streamFrames++
            startsSlowly = CameraRest.slow(kind, CameraRest.sinceSurfaceMs(slot.startedAt, slot.surfaceAt, sinceStartMs, SystemClock.elapsedRealtime()))
            when (kind) {
                CameraStreamKind.HLS -> hlsVideo = true
                CameraStreamKind.WEB_RTC -> {
                    webRtcVideo = true
                    knowledge.webRtcPlayed(entityId)
                }
                CameraStreamKind.MJPEG -> Unit
            }
            sizeFrom(slot, force = true)
            if (slot.frame.alpha > 0f) stopPolling()
            updateStill()
            scheduleRecompute()
        }

        override fun onFrameRendered() {
            if (!current()) return
            streamFrames++
            // Its size is read when it changes, not every frame (a player that skips frames says so: onVideoSize).
            sizeFrom(slot)
            if (!slot.drawing && active && onScreen) {
                slot.drawing = true
                updateStill()
                if (onStreamStatus != null) scheduleRecompute()
            }
        }

        override fun onVideoSize() {
            if (current() && slot.hasFrame) sizeFrom(slot)
        }

        override fun onSurfaceReady() {
            if (!current()) return
            // A new surface (the first, or one after the last went): WebRTC's wait for video starts over from it.
            slot.surfaceAt = SystemClock.elapsedRealtime()
            if (kind == CameraStreamKind.WEB_RTC) cancelAloneDeadline()
            scheduleRecompute()
        }

        override fun onSurfaceLost() {
            if (!current()) return
            // No surface, no frame on screen: the wait stops until the next one ([onSurfaceReady]).
            slot.surfaceAt = -1L
            if (kind == CameraStreamKind.WEB_RTC) cancelAloneDeadline()
        }

        override fun onError(reason: String) {
            if (!current()) return
            // WebRTC that never showed video, and not for want of HA's connection: it can't connect. HLS first for a
            // while, on every picture of the camera.
            if (kind == CameraStreamKind.WEB_RTC && webRtcVideo != true && !CameraStreamError.notConnected(reason)) knowledge.webRtcFailed(entityId)
            log(kind, reason)
            closeSlot(kind)
            failed(kind)
        }

        override fun onEnded() = onError("ended")
    }

    private fun sizeFrom(slot: CameraSlot, force: Boolean = false) = slot.syncSize(force, onVideoSize)

    private var stillHidden = false

    private fun updateStill() {
        val showing = running && active && onScreen
        if (showing) onFrameVisibility?.invoke(shownKind != null)
        val view = still ?: return
        val covered = showing && slots.values.any { it.coversStill }
        if (covered == stillHidden) return
        stillHidden = covered
        view.visibility = if (covered) View.INVISIBLE else View.VISIBLE
    }

    /** [kind] can't play (now): the choice moves on, and a failed MJPEG falls back to polled stills. */
    private fun failed(kind: CameraStreamKind) {
        when (kind) {
            CameraStreamKind.HLS -> hlsVideo = false
            CameraStreamKind.WEB_RTC -> webRtcVideo = false
            CameraStreamKind.MJPEG -> {
                mjpegDown = true
                startPolling()
                ctx.main.removeCallbacks(retry)
                ctx.main.postDelayed(retry, RETRY_MS)
            }
        }
        scheduleRecompute()
    }

    /**
     * Closes [kind]'s player for a new one later (hidden, its slot given up): that one has shown nothing yet, so the
     * kind is loading again, as a new player is. A failure stays.
     */
    private fun closeReplaced(kind: CameraStreamKind) {
        closeSlot(kind)
        if (kind == CameraStreamKind.WEB_RTC && webRtcVideo == true) webRtcVideo = null
        if (kind == CameraStreamKind.HLS && hlsVideo == true) hlsVideo = null
    }

    private fun closeSlot(kind: CameraStreamKind) {
        val slot = slots.remove(kind) ?: return
        if (kind == CameraStreamKind.WEB_RTC) {
            if (!preparation.waiting) preparation.stop()
            onMicrophone?.invoke(null)
        }
        slot.drawing = false
        // The still first, so no frame passes with neither the player's picture nor the still.
        updateStill()
        slot.stream.listener = null
        guard(kind) { slot.stream.close() }
        runCatching { (slot.frame.parent as? ViewGroup)?.removeView(slot.frame) }
    }

    /**
     * A [CameraVideoBudget] slot for this camera's [kind] player (one per video player). An [extra] (the player HA
     * loads beside the main one) gives its slot up to a camera that needs one for its main player: it's closed at
     * once, and the main player goes on alone.
     */
    private fun acquireSlot(kind: CameraStreamKind, extra: Boolean): Boolean {
        // A player held already changes role in the budget: an extra that became the main one (HLS once WebRTC failed)
        // is promoted, and a main player that became the extra (HLS once WebRTC can play) is demoted.
        val onYield = if (!extra) null else ({
            held -= kind
            closeSlot(kind)
            starved = true
            scheduleRecompute()
        })
        // A card's main player gives its slot to More Info's camera when that one finds every slot held: the card
        // plays MJPEG meanwhile, first in line for the next slot.
        val onPreempt = if (extra || foreground) null else ({
            held -= kind
            closeReplaced(kind)
            capped = true
            scheduleRecompute()
        })
        val ok = CameraVideoBudget.acquire(this to kind, extra, onYield, foreground, onPreempt, videoRetry.freeSlotOnly) {
            // A slot freed: a camera that played MJPEG, or its main player alone, for want of one takes up video again.
            ctx.main.post {
                if (running && active && (capped || starved)) {
                    capped = false
                    starved = false
                    recompute()
                }
            }
        }
        if (ok) {
            held += kind
            // Off screen long enough already: the new slot gives way to a camera on screen too.
            if (parked && !extra) park(kind)
        } else {
            // A main player demoted to an extra while a camera waits: it gave its slot back.
            held -= kind
        }
        return ok
    }

    private fun releaseSlot(kind: CameraStreamKind) { held -= kind; CameraVideoBudget.release(this to kind) }

    /**
     * The camera's main player among [kinds]: HLS while it shows video as the main player (HA shows HLS until WebRTC has
     * loaded, so a full budget never trades that picture for a WebRTC that may not connect); else WebRTC when it's there
     * (HA's `_streams` settles on it once both have loaded, frontend 20261028.8); else the one video kind.
     */
    private fun mainOf(kinds: List<CameraStreamKind>): CameraStreamKind =
        if (CameraStreamKind.HLS in kinds && hlsVideo == true && CameraVideoBudget.holdsMain(this to CameraStreamKind.HLS)) CameraStreamKind.HLS
        else if (CameraStreamKind.WEB_RTC in kinds) CameraStreamKind.WEB_RTC else kinds.first()

    private fun releaseHeld() { for (kind in held.toList()) releaseSlot(kind) }

    private fun releaseSlots() { for (kind in CameraStreamKind.values()) if (kind != CameraStreamKind.MJPEG) releaseSlot(kind) }

    /**
     * One line per kind and run when a player fails, with its error code only: HA's messages can carry a camera's
     * stream address, and a WebRTC one its network's.
     */
    private fun log(kind: CameraStreamKind, reason: String) {
        if (!logged.add(kind)) return
        runCatching { Log.i(TAG, "camera.…: ${kind.name.lowercase()} fell back (${CameraStreamError.codeOf(reason)})") }
    }

    /** Runs a player's [block]; a throw is that player failing, logged once, never the card's crash. */
    private fun <T> guard(kind: CameraStreamKind, block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        VitroFailures.report("camera-${kind.name.lowercase()}", cardType, e)
        null
    }

    private fun startPolling() {
        if (polling || !running) return
        polling = true
        ctx.main.removeCallbacks(pollTick)
        ctx.main.postDelayed(pollTick, pollMs)
    }

    private fun stopPolling() {
        if (polling) { polling = false; ctx.main.removeCallbacks(pollTick) }
    }

    fun pictureAvailable() { if (running && (active || (shown && rest.resting)) && streamFrames == 0) snapshot() }

    private fun snapshot() {
        val pic = picture() ?: return
        snapshotsForTests?.invoke(pic)
        snapshots.load(pic)
    }

    companion object {
        private const val TAG = "VitroCamera"

        const val POLL_MS = 1_500L

        /** How long WebRTC plays alone before HLS loads beside it, if it has no video by then. */
        const val EXTRA_DELAY_MS = 1_500L

        /** How long WebRTC playing alone has to show video, from its view's surface, when HLS could take over. */
        const val ALONE_TIMEOUT_MS = 8_000L

        /** How long a card is off screen before its slot gives way to a camera on screen. */
        const val PARK_MS = 2_000L

        /** HA's `hui-image` refresh of a camera snapshot (`camera_view: auto`). */
        const val SNAPSHOT_MS = 10_000L
        const val RETRY_MS = 10_000L

        /** The first wait before asking `camera/capabilities` again after a failed request, and the longest. */
        const val CAPABILITIES_RETRY_MS = 10_000L
        const val CAPABILITIES_RETRY_MAX_MS = 300_000L

        /** A hide this long (HA's frontend closes a hidden page's WebRTC after 60 s) tries what failed again on show. */
        const val LONG_HIDE_MS = 60_000L

        /** The feeds started and not stopped, for [connectionRestored]. Main thread. */
        private val live = LinkedHashSet<LiveCameraFeed>()

        /** Tests: every feed still running stops, so none hears what a later test does. */
        internal fun stopAllForTests() = live.toList().forEach { it.stop() }

        /**
         * Home Assistant's connection is back after a drop: every running feed of the engine whose entities are [store]
         * (the cards' and More Info's, whichever context built them) hears it ([reconnected]). Main thread.
         */
        fun connectionRestored(store: EntityStore) {
            CameraKnowledge.of(store).forget()
            for (feed in live.toList()) if (feed.ctx.store === store) feed.reconnected()
        }
    }
}
