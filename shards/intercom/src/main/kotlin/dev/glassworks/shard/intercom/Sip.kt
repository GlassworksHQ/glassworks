/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/**
 * The SIP user agent the intercom drives: baresip through JNI ([NativeBaresip]), or a fake in tests. Every call
 * returns 0 or an errno, like baresip. Events arrive on [listener] from the agent's own thread.
 */
interface Sip {
    /** Called with each event, on the agent's thread. */
    var listener: (SipEvent) -> Unit

    /** Starts the agent with a config file's [config] text. */
    fun start(config: String): Int

    /** Stops it: every call ends, the account goes, its thread ends. */
    fun stop()

    /** Replaces the account: [aor] without a password, which comes alone ([password]); null [aor] removes it. */
    fun account(aor: String?, password: String?): Int

    /** Calls [uri]. The call's id comes with [SipEvent.Outgoing]. */
    fun dial(uri: String): Int

    fun answer(id: String): Int

    /** Declines an incoming call: 486 Busy Here. */
    fun decline(id: String): Int

    fun hangUp(id: String): Int

    fun mute(id: String, muted: Boolean): Int

    /** The panel's addresses now: the agent forgets the old ones, binds these and registers again. */
    fun addresses(ips: List<String>): Int

    /** Returns once the agent's thread has finished what it was doing: after a closed call, its audio is closed too. */
    fun sync()

    /** Registers the account again, on the transports baresip has now ([RegistrationRetry]). */
    fun register(): Int

    /** The call's playback gain, 0 to 1, applied to decoded audio before it plays ([CallVolume]). Any thread. */
    fun playbackGain(gain: Float)
}

/** What the SIP agent tells the intercom. [id] is the call's, [peer] its other side's SIP URI, [name] their name. */
sealed class SipEvent {
    data class Registered(val text: String) : SipEvent()
    data class RegisterFailed(val text: String) : SipEvent()
    data class Incoming(val id: String, val peer: String, val name: String?) : SipEvent()
    data class Outgoing(val id: String, val peer: String) : SipEvent()
    data class Ringing(val id: String) : SipEvent()
    data class Established(val id: String) : SipEvent()
    data class Closed(val id: String, val reason: String) : SipEvent()
    data class AudioError(val id: String, val text: String) : SipEvent()
}
