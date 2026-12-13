/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import dev.glassworks.shard.Claim
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** What the intercom shows: the call overlay ([OverlayCallScreen]), or a fake in tests. Called on the calls' thread. */
interface CallScreen {
    /** Someone's calling: who, with Answer and Decline. */
    fun incoming(caller: String)

    /** The panel is calling [target]. */
    fun calling(target: String)

    /** A call is on with [peer] since [sinceMs] (the [Calls] clock's): a timer, the volume, Mute mic and Hang up. */
    fun inCall(peer: String, sinceMs: Long, muted: Boolean)

    /** The panel's volume is now [level], 0 to 1: the card reads it out. */
    fun volume(level: Float) {}

    /** No call: take it down. */
    fun dismiss()
}

/** A ringtone while a call rings. */
interface Ringer {
    fun start()
    fun stop()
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
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Where the call is. [word] is the state Home Assistant sees. */
    sealed class State(val word: String) {
        object Idle : State("idle")
        data class Ringing(val id: String, val caller: String) : State("ringing")
        /** Calling out; [id] comes with the agent's first event about it. */
        data class Calling(val id: String?, val target: String, val hangUpWhenKnown: Boolean = false) : State("calling")
        data class InCall(val id: String, val peer: String, val sinceMs: Long, val muted: Boolean) : State("in_call")
    }

    @Volatile var state: State = State.Idle
        private set

    /** Who called last: their name, or their SIP user, for Home Assistant. Null until someone calls. */
    @Volatile var lastCaller: String? = null
        private set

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
                s is State.Ringing && s.id == e.id -> established(e.id, s.caller)
                s is State.Calling && s.id == e.id -> established(e.id, shown(s.target))
            }
            is SipEvent.Closed -> if (idOf(s) == e.id) ended(e.reason)
            is SipEvent.AudioError -> log("audio error: ${e.text}")
            is SipEvent.Registered -> registration(true, e.text)
            is SipEvent.RegisterFailed -> registration(false, e.text)
            is SipEvent.Ringing -> {}
        }
    }

    /** What the card shows for a SIP URI: its user part (`door`), never the server's address. */
    private fun shown(uri: String): String = uri.removePrefix("sip:").substringBefore('@').ifBlank { uri }

    private fun incoming(e: SipEvent.Incoming) {
        val caller = e.name ?: shown(e.peer)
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
        state = State.Ringing(e.id, caller)
        ringer.start()
        screen.incoming(caller)
        changed()
    }

    private fun established(id: String, peer: String) {
        ringer.stop()
        audio(true)
        val since = clock()
        state = State.InCall(id, peer, since, muted = false)
        screen.inCall(peer, since, muted = false)
        changed()
    }

    /** The call ended: its audio first, then the claims, so voice gets a microphone nobody holds. */
    private fun ended(reason: String) {
        ringer.stop()
        sip.sync()
        audio(false)
        microphone.release()
        speaker.release()
        state = State.Idle
        screen.dismiss()
        if (reason.isNotBlank()) log("call ended: $reason")
        changed()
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
        state = State.Calling(null, uri)
        val err = sip.dial(uri)
        if (err != 0) {
            microphone.release()
            speaker.release()
            state = State.Idle
            return@await Problem(CANT_CALL, err)
        }
        screen.calling(shown(uri))
        changed()
        null
    }

    /** Answers the call that's ringing. */
    fun answer(): Problem? = await {
        val s = state as? State.Ringing ?: return@await NO_CALL
        ringer.stop()
        val err = sip.answer(s.id)
        if (err != 0) { ended(""); Problem(CANT_ANSWER, err) } else null
    }

    /** Declines a ringing call, or hangs up the one that's on. */
    fun hangUp(): Problem? = await {
        when (val s = state) {
            is State.Ringing -> { if (sip.decline(s.id) != 0) ended(""); null }
            is State.InCall -> { if (sip.hangUp(s.id) != 0) ended(""); null }
            is State.Calling -> {
                if (s.id == null) state = s.copy(hangUpWhenKnown = true)
                else if (sip.hangUp(s.id) != 0) ended("")
                null
            }
            State.Idle -> NO_CALL
        }
    }

    /** Mutes or unmutes the panel's microphone in the call that's on. */
    fun mute(muted: Boolean): Problem? = await {
        val s = state as? State.InCall ?: return@await NO_CALL
        val err = sip.mute(s.id, muted)
        if (err != 0) return@await Problem(CANT_MUTE, err)
        state = s.copy(muted = muted)
        screen.inCall(s.peer, s.sinceMs, muted)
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
        }
    }

    companion object {
        val BUSY = Problem("busy")
        val MICROPHONE_BUSY = Problem("microphone_busy")
        val SPEAKER_BUSY = Problem("speaker_busy")
        val NO_CALL = Problem("no_call")
        val TIMED_OUT = Problem("timed_out")
        val FAILED = Problem("failed")
        val STOPPED = Problem("stopped")
        const val CANT_CALL = "cant_call"
        const val CANT_ANSWER = "cant_answer"
        const val CANT_MUTE = "cant_mute"
        private const val WAIT_S = 5L
    }
}
