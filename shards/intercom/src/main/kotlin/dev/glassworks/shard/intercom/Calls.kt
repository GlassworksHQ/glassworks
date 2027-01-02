/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.os.SystemClock
import android.view.Surface
import dev.glassworks.shard.Claim
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** What the intercom shows: the call overlay ([OverlayCallScreen]), or a fake in tests. Called on the calls' thread. */
interface CallScreen {
    /** Someone's calling: who, with Answer and Decline. [camera]: answering here shows them this panel's camera. */
    fun incoming(caller: String, camera: Boolean, action: CallAction? = null)

    /** The panel is calling [target]. [camera]: they'll see this panel's camera once they answer. */
    fun calling(target: String, camera: Boolean)

    /**
     * A call is on with [peer] since [sinceMs] (the [Calls] clock's): a timer, the volume, Mute mic and Hang up, the
     * other side's picture ([video]), and this panel's [camera] when the other side would take it.
     */
    fun inCall(peer: String, sinceMs: Long, muted: Boolean, video: CallVideo? = null, camera: CameraButton? = null, action: CallAction? = null)

    fun videoSize(video: CallVideo, width: Int, height: Int) {}

    /** The panel's volume is now [level], 0 to 1: the card reads it out. */
    fun volume(level: Float) {}

    /** A call didn't go through, or broke off: [message] says why, for a moment. */
    fun failed(name: String, message: String) {}

    /** The other side hung up: [message] says so, for a moment. */
    fun ended(name: String, message: String) {}

    /** No call: take it down. */
    fun dismiss()
}

/** A ringtone while a call rings. */
interface Ringer {
    fun start()
    fun stop()

    /** The ring's volume setting changed: if it's ringing, it's heard now. */
    fun volume() {}
}

/** A single negotiated video stream. On the UI thread a new card can attach before the old one is destroyed. */
class CallVideo internal constructor(private val display: CallVideo.(Surface?) -> Unit) {
    private var current: Surface? = null

    fun attach(surface: Surface) {
        current = surface
        display(surface)
    }

    fun detach(surface: Surface) {
        if (current !== surface) return
        current = null
        display(null)
    }
}

/**
 * The intercom's one call at a time, as a state machine over the SIP agent's events and the owner's or Home
 * Assistant's commands. Everything runs on [thread], one task after another, so events and commands never race.
 *
 * The claims follow the call (docs/shards-authoring.md): the microphone and the speaker are taken when a call starts
 * ringing or is placed, before baresip opens any audio, and let go when it ends, once baresip has closed its
 * recorder ([Sip.sync]). A microphone voice won't give up (a conversation) declines an incoming call and fails a call
 * out, clearly, with nothing opened.
 */
class Calls(
    private val sip: Sip,
    private val microphone: Claim,
    private val speaker: Claim,
    private val screen: CallScreen,
    private val ringer: Ringer,
    private val thread: ExecutorService,
    /** The state or the last caller changed: tell Home Assistant. */
    private val changed: () -> Unit,
    /** A call rang: the ring event for Home Assistant. */
    private val rang: () -> Unit,
    private val log: (String) -> Unit,
    /** The account registered (true) or failed to, with the registrar's words. */
    private val registration: (Boolean, String) -> Unit = { _, _ -> },
    /** A call's audio opened (true) or closed (false): the call stream goes to full and back ([CallStream]). */
    private val audio: (Boolean) -> Unit = {},
    /** Calls between panels (#2289): who may ring, the proofs each way. Null: server calls only. */
    private val gate: PanelGate? = null,
    /** This panel's camera, for the other side to see. */
    private val camera: CallCamera = CallCamera.None,
    /** What a call's length is counted with. */
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    /** The optional button for this SIP address, and the event a person can request on its card. */
    private val actionConfig: (String) -> CallAction.Config? = { null },
    private val actionPressed: () -> Unit = {},
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    /** Redacted diagnostic snapshot changed (no credentials, caller PII, audio, or video frames). */
    private val onDiagnostics: (VideoDiagnostics) -> Unit = {},
    /** Runs something after so many milliseconds, on any thread; never once the shard stops. */
    private val later: (Long, () -> Unit) -> Unit = { _, _ -> },
    /** Why a call is over, in the panel's language, with the other side's name. Null: nothing is said. */
    private val why: (CallEnd, String) -> String? = { _, _ -> null },
    /** A try of the ring ([tryRing]) started (true) or is over (false), with why it couldn't ring. */
    private val tried: (ringing: Boolean, problem: Problem?) -> Unit = { _, _ -> },
) {
    /**
     * Redacted, machine-readable diagnostics for the active or most recent call (#4812).
     * Distinguishes missing video offer, lack of received RTP video packets, depacketizer/decoder drops, and
     * display failure without exposing credentials, caller identities, SDP, audio, or video frames.
     */
    data class VideoDiagnostics(
        /** `"none"`, `"active"`, or `"last"` (retained after hang-up so read-only diagnostics can explain a failed call). */
        val scope: String = "none",
        /** `"none"`, `"incoming"`, or `"outgoing"`. */
        val direction: String = "none",
        val audioEstablished: Boolean = false,
        /** Whether incoming video was offered/negotiated in SDP (`Media.receiving`). */
        val videoOffered: Boolean = false,
        /** `"none"`, `"recvonly"`, `"sendonly"`, or `"sendrecv"`. */
        val videoDirection: String = "none",
        val packetsReceived: Long = 0L,
        val packetsDropped: Long = 0L,
        val surfaceAttached: Boolean = false,
        val decoderConfigured: Boolean = false,
        val firstFrameDisplayed: Boolean = false,
        val width: Int = 0,
        val height: Int = 0,
    ) {
        /** Machine-readable diagnosis of the incoming video pipeline. */
        val diagnosis: String get() = when {
            scope == "none" || !audioEstablished -> "no_call"
            !videoOffered -> "no_video_offer"
            firstFrameDisplayed -> "displayed"
            packetsReceived == 0L -> "no_packets_received"
            !surfaceAttached -> "surface_not_attached"
            packetsDropped > 0L -> "packets_dropped"
            else -> "display_failed"
        }

        val isProblem: Boolean get() = diagnosis in setOf("no_packets_received", "surface_not_attached", "packets_dropped", "display_failed")
    }
    /** Where the call is. [word] is the state Home Assistant sees. */
    sealed class State(val word: String) {
        object Idle : State("idle")
        /** [panel]: the calling panel's id, for a call between panels. [camera]: the card says they'll see this panel. */
        data class Ringing(val id: String, val caller: String, val panel: String? = null, val camera: Boolean = false) : State("ringing")
        /** Calling out; [id] comes with the agent's first event about it. [panel]: the called panel's id. */
        data class Calling(val id: String?, val target: String, val hangUpWhenKnown: Boolean = false, val panel: String? = null) : State("calling")
        /** [camera]: whether this panel's camera is on, or null with nobody to show it to. */
        data class InCall(
            val id: String, val peer: String, val sinceMs: Long, val muted: Boolean, val video: CallVideo? = null,
            val camera: CameraButton? = null,
        ) : State("in_call")
    }

    @Volatile var state: State = State.Idle
        private set

    /** Who called last: their name, or their SIP user, for Home Assistant. Null until someone calls. */
    @Volatile var lastCaller: String? = null
        private set

    /** Redacted diagnostic state of the active or most recent call. */
    @Volatile var diagnostics: VideoDiagnostics = VideoDiagnostics()
        private set

    /** Call-ID of the active or most recently established call (for trailing `decoder_close` video stats). */
    private var lastCallId: String? = null

    /** The call being placed, or answered, offered this panel's camera. */
    private var offered = false
    /** The camera is open and its pictures go out. */
    private var filming = false
    /** Which try of the ring is playing ([tryRing]), or 0; and how many there have been. */
    private var trying = 0
    private var tries = 0

    private var action: CallAction? = null

    /** Someone here, or Home Assistant, ended this call: its end needs no explaining. */
    private var endedHere = false

    init {
        sip.listener = { e -> post { on(e) } }
    }

    /** The agent's events, on [thread]. */
    private fun on(e: SipEvent) {
        val s = state
        when (e) {
            is SipEvent.Incoming -> incoming(e)
            is SipEvent.Outgoing -> if (s is State.Calling && s.id == null) {
                state = s.copy(id = e.id)
                if (s.hangUpWhenKnown) sip.hangUp(e.id)
            }
            is SipEvent.Established -> when {
                s is State.Ringing && s.id == e.id -> established(e.id, s.caller, e.media, direction = "incoming")
                s is State.Calling && s.id == e.id && s.panel != null -> answeredByPanel(s, e)
                s is State.Calling && s.id == e.id -> established(e.id, shown(s.target), e.media, direction = "outgoing")
            }
            is SipEvent.Video -> if (s is State.InCall && e.id == s.id) videoChanged(s, e.media)
            is SipEvent.CameraRefused -> cameraLost(e.id)
            is SipEvent.VideoSize -> if (s is State.InCall && e.id == s.id && s.video != null) {
                updateDiagnostics(diagnostics.copy(
                    decoderConfigured = true,
                    width = e.width,
                    height = e.height,
                    firstFrameDisplayed = false,
                ))
                screen.videoSize(s.video, e.width, e.height)
            }
            is SipEvent.VideoStats -> if ((s is State.InCall && e.id == s.id) || (s is State.Idle && diagnostics.scope == "last" && e.id == lastCallId)) {
                updateDiagnostics(diagnostics.copy(
                    packetsReceived = maxOf(diagnostics.packetsReceived, e.packetsReceived),
                    packetsDropped = maxOf(diagnostics.packetsDropped, e.packetsDropped),
                ))
            }
            is SipEvent.VideoFrameDisplayed -> if (s is State.InCall && e.id == s.id) {
                updateDiagnostics(diagnostics.copy(firstFrameDisplayed = true))
            }
            is SipEvent.Secure -> if (idOf(s) == e.id) log("call media encrypted")
            is SipEvent.Message -> gate?.message(e.source, e.body)
            is SipEvent.Closed -> if (idOf(s) == e.id) {
                if (!endedHere) explain(s, e.reason)
                ended(e.reason)
            }
            is SipEvent.AudioError -> log("audio error: ${e.text}")
            is SipEvent.Registered -> registration(true, e.text)
            is SipEvent.RegisterFailed -> registration(false, e.text)
            is SipEvent.Ringing -> {}
        }
    }

    /** The card says why the call is over, when nobody here ended it. A caller who gave up before an answer is no news. */
    private fun explain(s: State, reason: String) {
        when (s) {
            is State.Calling -> {
                if (reason.isBlank()) return
                val name = if (s.panel != null) s.target else shown(s.target)
                val text = if (s.panel != null) gate?.failed(name, reason) else why(CallEnd.ofCall(reason), name)
                if (text != null) screen.failed(name, text)
            }
            is State.InCall -> {
                val end = CallEnd.ofTalk(reason) ?: return
                val text = why(end, s.peer) ?: return
                if (end == CallEnd.HUNG_UP) screen.ended(s.peer, text) else screen.failed(s.peer, text)
            }
            else -> {}
        }
    }

    /** What the card shows for a SIP URI: its user part (`door`), never the server's address. */
    private fun shown(uri: String): String = uri.removePrefix("sip:").substringBefore('@').ifBlank { uri }

    private fun incoming(e: SipEvent.Incoming) {
        var panel: String? = null
        var caller = e.name ?: shown(e.peer)
        if (e.panel != null) {
            // With no server behind it, a panel rings only for a panel it knows, on a local address, that proves it.
            when (val check = gate?.incoming(e.id, e.panel) ?: PanelGate.Check.Refused(CallSignature.Verdict.UNKNOWN_PANEL, null)) {
                is PanelGate.Check.Refused -> {
                    log("refused a call to the panel account (${check.why.name.lowercase()})")
                    // The caller's card says the clocks disagree, not just "refused", when that's why.
                    sip.refuse(e.id, clocksDisagree = check.why == CallSignature.Verdict.CLOCKS_DISAGREE)
                    return
                }
                is PanelGate.Check.Trusted -> { panel = check.panelId; caller = check.name }
            }
        }
        lastCaller = caller
        // Someone's at the door whatever happens next: Home Assistant hears it rang, after it knows who.
        changed()
        rang()
        if (state != State.Idle) {
            sip.decline(e.id)
            return
        }
        if (!microphone.take()) {
            log("declined a call from $caller: the microphone is busy")
            sip.decline(e.id)
            return
        }
        if (!speaker.take()) {
            log("declined a call from $caller: the speaker is busy")
            microphone.release()
            sip.decline(e.id)
            return
        }
        val seen = camera.ready && e.media.canSend
        state = State.Ringing(e.id, caller, panel, seen)
        // A display name can be anything. Match the SIP user, only on the accepted incoming server call.
        action = if (e.panel == null) actionFor(e.peer) else null
        // A ring being tried out becomes the call's, with the speaker it holds.
        if (trying != 0) tried(false, null)
        trying = 0
        ringer.start()
        screen.incoming(caller, seen, visibleAction())
        changed()
    }

    /** Each call gets its own button, even if the caller or the SIP Call-ID repeats. Never replay a late press. */
    private fun actionFor(peer: String): CallAction? {
        val config = actionConfig(peer) ?: return null
        return CallAction(config, elapsedMs) { button ->
            val at = elapsedMs()
            post {
                if (visibleAction() !== button || elapsedMs() - at !in 0..ACTION_MAX_AGE_MS || actionConfig(peer) != config) return@post
                actionPressed()
            }
        }
    }

    private fun visibleAction() = action?.takeIf { it.config.visibleIn(state) }

    /** A panel this one called answered: on only if the answer proves it's that panel. */
    private fun answeredByPanel(s: State.Calling, e: SipEvent.Established) {
        val check = gate?.answered(e.id, s.panel!!, e.panel ?: PanelCall("", null, null))
            ?: PanelGate.Check.Refused(CallSignature.Verdict.NO_HEADER, s.panel)
        if (check is PanelGate.Check.Refused) {
            log("hung up on ${s.panel!!.take(4)}…: its answer didn't prove it (${check.why.name.lowercase()})")
            if (!endedHere) screen.failed(s.target, gate?.failed(s.target, "", check.why) ?: s.target)
            sip.hangUp(e.id)
            ended("")
            return
        }
        // The bridge muted the microphone on this call when the answer came (intercom.c, ESTABLISHED): it opens now
        // that the answer proved it's that panel, so nothing of this room reaches whoever else might have answered.
        sip.mute(e.id, false)
        established(e.id, s.target, e.media, direction = "outgoing")
    }

    private fun established(id: String, peer: String, media: Media, direction: String = "incoming") {
        ringer.stop()
        audio(true)
        lastCallId = id
        val since = clock()
        val s = State.InCall(id, peer, since, muted = false, video = if (media.receiving) videoFor(id) else null,
            camera = if (media.canSend && camera.ready) CameraButton(on = offered && media.sending) else null)
        show(s)
        updateDiagnostics(VideoDiagnostics(
            scope = "active",
            direction = direction,
            audioEstablished = true,
            videoOffered = media.receiving,
            videoDirection = videoDirection(media),
        ))
        film(s, media)
        // The camera went away while it rang (the privacy switch), or they didn't take it: nobody waits for a picture.
        if (offered && media.canSend && s.camera?.on != true) sip.camera(id, false)
        changed()
    }

    private fun show(s: State.InCall) {
        state = s
        screen.inCall(s.peer, s.sinceMs, s.muted, s.video, s.camera, visibleAction())
    }

    /** Either side started or stopped its camera. */
    private fun videoChanged(s: State.InCall, media: Media) {
        // The old card's eventual detach is stale once we replace the stream.
        if (s.video != null && !media.receiving) sip.display(s.id, null)
        updateDiagnostics(diagnostics.copy(
            videoOffered = diagnostics.videoOffered || media.receiving,
            videoDirection = videoDirection(media),
        ))
        val now = s.copy(
            video = if (!media.receiving) null else s.video ?: videoFor(s.id),
            // The other side can always take what it took before: while this camera is off, its answers don't say.
            camera = s.camera ?: if (media.canSend && camera.ready) CameraButton(on = false) else null,
        )
        if (now != s) show(now)
        // They stopped taking this panel's picture (a hold, say). It goes out again on a tap here, not on their word.
        if (filming && !media.sending) return cameraLost(s.id)
        film(now, media)
    }

    /** Opens the camera once the call may send it and this side wants to, and closes it the moment either isn't so. */
    private fun film(s: State.InCall, media: Media) {
        val on = s.camera?.on == true && media.sending
        if (on == filming) return
        filming = on
        if (!on) return camera.stop()
        camera.start(media.maxPixels, send = { sip.picture(s.id, it) }, lost = { post { cameraLost(s.id) } })
    }

    private fun stopFilming() {
        if (filming) camera.stop()
        filming = false
    }

    /**
     * The camera went away during call [id]: the privacy switch, another app, it never opened, or the other side didn't
     * take it. The call goes on.
     */
    private fun cameraLost(id: String) {
        val s = state as? State.InCall ?: return
        if (s.id != id || s.camera?.on != true) return
        stopFilming()
        sip.camera(id, false)
        show(s.copy(camera = CameraButton(on = false)))
    }

    /** The panel took the camera's pictures away while a call was sending them ([dev.glassworks.shard.ShardEvent.ClaimHeld]). */
    fun cameraTaken() = post { if (filming) (state as? State.InCall)?.let { cameraLost(it.id) } }

    /** The owner turned the camera off for calls, during one maybe. */
    fun cameraOff() = post { (state as? State.InCall)?.let { cameraLost(it.id) } }

    /** Surface callbacks cross to the SIP executor. A late callback cannot attach to a different call. */
    private fun videoFor(id: String) = CallVideo { surface ->
        post {
            if ((state as? State.InCall)?.video === this) {
                val attached = surface != null
                if (diagnostics.surfaceAttached != attached) {
                    updateDiagnostics(diagnostics.copy(surfaceAttached = attached))
                }
                sip.display(id, surface)
            }
        }
    }

    /** The call ended: its audio first, then the claims, so voice gets a microphone nobody holds. */
    private fun ended(reason: String) {
        action = null
        endedHere = false
        stopFilming()
        offered = false
        ringer.stop()
        sip.sync()
        audio(false)
        microphone.release()
        speaker.release()
        state = State.Idle
        if (diagnostics.scope == "active") {
            updateDiagnostics(diagnostics.copy(scope = "last"))
        }
        screen.dismiss()
        if (reason.isNotBlank()) log("call ended: $reason")
        changed()
    }

    private fun updateDiagnostics(next: VideoDiagnostics) {
        if (next == diagnostics) return
        diagnostics = next
        onDiagnostics(next)
    }

    private fun videoDirection(media: Media): String = when {
        media.receiving && media.sending -> "sendrecv"
        media.receiving -> "recvonly"
        media.sending -> "sendonly"
        else -> "none"
    }

    private fun idOf(s: State): String? = when (s) {
        is State.Ringing -> s.id
        is State.Calling -> s.id
        is State.InCall -> s.id
        State.Idle -> null
    }

    /**
     * Why a command didn't happen. [key] names its words in the shard's catalog (`intercom.problem.<key>`), so Home
     * Assistant shows it in the panel's language; [code] is baresip's errno when it refused.
     */
    data class Problem(val key: String, val code: Int = 0)

    /** Runs [block] on [thread] later; dropped once the intercom has stopped, so a late event can't throw. */
    private fun post(block: () -> Unit) {
        try { thread.execute(block) } catch (e: java.util.concurrent.RejectedExecutionException) { /* stopped */ }
    }

    /**
     * Runs [block] on [thread] and waits for what it returns: a problem, or null. A command that times out is
     * cancelled, so one still queued never runs late; one already running finishes, and its state reaches Home
     * Assistant as usual.
     */
    private fun await(block: () -> Problem?): Problem? {
        val task = try {
            thread.submit(Callable(block))
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            return STOPPED
        }
        return try {
            task.get(WAIT_S, TimeUnit.SECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            task.cancel(false)
            TIMED_OUT
        } catch (e: java.util.concurrent.ExecutionException) {
            FAILED
        } catch (e: java.util.concurrent.CancellationException) {
            STOPPED
        }
    }

    /** Calls [uri], a full SIP URI. Returns a problem, or null once the call is placed. */
    fun dial(uri: String): Problem? = await {
        if (state != State.Idle) return@await BUSY
        if (!microphone.take()) return@await MICROPHONE_BUSY
        if (!speaker.take()) {
            microphone.release()
            return@await SPEAKER_BUSY
        }
        tryOver()
        state = State.Calling(null, uri)
        offered = camera.ready
        val err = sip.dial(uri, offered)
        if (err != 0) {
            microphone.release()
            speaker.release()
            state = State.Idle
            log("couldn't place the call ($err)")
            return@await Problem(CANT_CALL, err)
        }
        screen.calling(shown(uri), offered)
        changed()
        null
    }

    /**
     * Calls another panel ([PanelDirectory.Entry]) from the panel-to-panel account; [sign] makes the INVITE's proof
     * once its Call-ID and this panel's fingerprint exist. The same path for the settings' Call button and Home
     * Assistant's `call` with a panel's name.
     */
    fun dialPanel(name: String, panelId: String, uri: String, sign: (callId: String, fingerprint: String) -> String): Problem? = await {
        if (state != State.Idle) return@await BUSY
        if (!microphone.take()) return@await MICROPHONE_BUSY
        if (!speaker.take()) {
            microphone.release()
            return@await SPEAKER_BUSY
        }
        tryOver()
        state = State.Calling(null, name, panel = panelId)
        offered = camera.ready
        val err = sip.dialPanel(uri, offered, sign)
        if (err != 0) {
            microphone.release()
            speaker.release()
            state = State.Idle
            log("couldn't place the call ($err)")
            return@await Problem(CANT_CALL, err)
        }
        screen.calling(name, offered)
        changed()
        null
    }

    /**
     * Answers the call that's ringing. [here]: someone did it on this panel's screen. Their camera goes on then, if
     * it's on for calls and the card said so. When Home Assistant answers, nobody here agreed to be seen: it waits for a
     * tap.
     */
    fun answer(here: Boolean): Problem? = await {
        val s = state as? State.Ringing ?: return@await NO_CALL
        offered = here && s.camera && camera.ready
        ringer.stop()
        val header = s.panel?.let { gate?.answerHeader(s.id, it) }
        val err = if (s.panel != null && header != null) sip.answer(s.id, header, offered) else sip.answer(s.id, offered)
        if (err != 0) {
            log("couldn't answer ($err)")
            // Home Assistant hears it from its action. Someone at the panel tapped Answer, and the card would only go.
            if (here) why(CallEnd.CANT_ANSWER, s.caller)?.let { screen.failed(s.caller, it) }
            ended("")
            Problem(CANT_ANSWER, err)
        } else null
    }

    /** Declines a ringing call, or hangs up the one that's on. */
    fun hangUp(): Problem? = await {
        if (state == State.Idle) return@await NO_CALL
        hangUpNow()
        null
    }

    /** Mutes or unmutes the panel's microphone in the call that's on. */
    fun mute(muted: Boolean): Problem? = await {
        val s = state as? State.InCall ?: return@await NO_CALL
        val err = sip.mute(s.id, muted)
        if (err != 0) {
            log("couldn't mute ($err)")
            return@await Problem(CANT_MUTE, err)
        }
        show(s.copy(muted = muted))
        null
    }

    /** Shows the other side this panel's camera, or stops. The camera itself follows once both sides agree ([film]). */
    fun camera(on: Boolean): Problem? = await {
        val s = state as? State.InCall ?: return@await NO_CALL
        if (s.camera == null || (on && !camera.ready)) return@await NO_CAMERA
        // Off now, whatever the other side answers.
        if (!on) stopFilming()
        show(s.copy(camera = CameraButton(on)))
        val err = sip.camera(s.id, on)
        if (err != 0) {
            log("couldn't change the video ($err)")
            cameraLost(s.id)
            return@await Problem(CANT_CAMERA, err)
        }
        null
    }

    /**
     * The overlay was closed from the panel's frame: a ringing call is declined, a call out or on hangs up. Nothing
     * happens without a call (its own dismissal at the end of one).
     */
    fun closedFromFrame() {
        post { if (state != State.Idle) hangUpNow() }
    }

    private fun hangUpNow() {
        action = null
        endedHere = true
        when (val s = state) {
            is State.Ringing -> if (sip.decline(s.id) != 0) ended("")
            is State.InCall -> if (sip.hangUp(s.id) != 0) ended("")
            is State.Calling -> if (s.id == null) state = s.copy(hangUpWhenKnown = true) else if (sip.hangUp(s.id) != 0) ended("")
            State.Idle -> {}
        }
    }

    /** On [thread], as the shard stops: the call ends now, and the claims go with it. */
    fun endNow() {
        if (state != State.Idle) {
            hangUpNow()
            ended("")
        } else if (tryOver()) speaker.release()
    }

    /** Rings for a few seconds with no call, so the owner hears the ringtone and its volume; or stops that. */
    fun tryRing() = post {
        if (state != State.Idle) return@post tried(false, BUSY)
        if (tryOver()) {
            speaker.release()
            return@post
        }
        if (!speaker.take()) return@post tried(false, SPEAKER_BUSY)
        val mine = ++tries
        trying = mine
        ringer.start()
        tried(true, null)
        later(TRY_MS) { post { if (trying == mine && tryOver()) speaker.release() } }
    }

    /** Another ringtone was chosen: a ring being tried out plays it. A call's ring stays as it is. */
    fun ringtoneChanged() = post { if (trying != 0) ringer.start() }

    /** Stops a ring being tried out, and says whether there was one. The speaker is still held: the caller's to let go. */
    private fun tryOver(): Boolean {
        if (trying == 0) return false
        trying = 0
        ringer.stop()
        tried(false, null)
        return true
    }

    companion object {
        private const val ACTION_MAX_AGE_MS = 2_000L
        val BUSY = Problem("busy")
        val MICROPHONE_BUSY = Problem("microphone_busy")
        val SPEAKER_BUSY = Problem("speaker_busy")
        val NO_CALL = Problem("no_call")
        val NO_CAMERA = Problem("no_camera")
        val TIMED_OUT = Problem("timed_out")
        val FAILED = Problem("failed")
        val STOPPED = Problem("stopped")
        const val CANT_CALL = "cant_call"
        const val CANT_ANSWER = "cant_answer"
        const val CANT_MUTE = "cant_mute"
        const val CANT_CAMERA = "cant_camera"
        private const val WAIT_S = 5L
        const val TRY_MS = 6_000L
    }
}
