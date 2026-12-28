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

    /**
     * Calls [uri]. The call's id comes with [SipEvent.Outgoing]. With [camera], the call offers this panel's camera:
     * [picture] then sends it once [Media.sending] says so.
     */
    fun dial(uri: String, camera: Boolean): Int

    fun answer(id: String, camera: Boolean): Int

    /**
     * [answer]s a panel's call with [header] (`X-Glassworks-Id`, [CallSignature]) on the 200 OK, which proves this panel
     * to the caller.
     */
    fun answer(id: String, header: String, camera: Boolean): Int = answer(id, camera)

    /** Declines an incoming call: 486 Busy Here. */
    fun decline(id: String): Int

    /**
     * Refuses an incoming call that isn't trusted, before it rings: 403, its phrase "Clocks disagree" when
     * [clocksDisagree] (the caller's card says so), "Forbidden" otherwise. The phrases are the bridge's (intercom.c).
     */
    fun refuse(id: String, clocksDisagree: Boolean = false): Int = decline(id)

    /** This panel's own SDP `a=fingerprint` on call [id]: what its answer's proof signs. */
    fun localFingerprint(id: String): String? = null

    fun hangUp(id: String): Int

    fun mute(id: String, muted: Boolean): Int

    /** Starts or stops this panel's camera on a call that's on. The other side hears of it ([SipEvent.Video] follows). */
    fun camera(id: String, on: Boolean): Int = 0

    /** Sends one picture of the camera on call [id]. True when the next one should be a keyframe. Any thread. */
    fun picture(id: String, picture: Picture): Boolean = false

    /** Attach the card's video surface to this call, or detach it when the card goes away. */
    fun display(id: String, surface: android.view.Surface?) {}

    /** The panel's addresses now: the agent forgets the old ones, binds these and registers again. */
    fun addresses(ips: List<String>): Int

    /** Returns once the agent's thread has finished what it was doing: after a closed call, its audio is closed too. */
    fun sync()

    /** Registers the account again, on the transports baresip has now ([RegistrationRetry]). */
    fun register(): Int

    /**
     * The panel-to-panel account (#2289): [aor] like `<sip:gw-<id>@panel>`, with no registrar, DTLS-SRTP required and
     * the `X-Glassworks-Id` header read off calls; null removes it. It sits beside the server account.
     */
    fun local(aor: String?): Int = 0

    /**
     * Calls another panel at [uri] from the panel-to-panel account. Before the INVITE goes, [sign] gets its Call-ID and
     * this panel's own SDP fingerprint and returns the header to put on it. The call's id comes with
     * [SipEvent.Outgoing].
     */
    fun dialPanel(uri: String, camera: Boolean, sign: (callId: String, fingerprint: String) -> String): Int = dial(uri, camera)

    /** Sends a pairing message ([Pairing]) to [uri] from the panel-to-panel account. */
    fun message(uri: String, body: String): Int = 0

    /** The call's playback gain, 0 to 1, applied to decoded audio before it plays ([CallVolume]). Any thread. */
    fun playbackGain(gain: Float)
}

/** What the SIP agent tells the intercom. [id] is the call's, [peer] its other side's SIP URI, [name] their name. */
sealed class SipEvent {
    data class Registered(val text: String) : SipEvent()
    data class RegisterFailed(val text: String) : SipEvent()
    /** A call came in; [panel] is set when it came to the panel-to-panel account. */
    data class Incoming(
        val id: String, val peer: String, val name: String?, val panel: PanelCall? = null, val media: Media = Media.NONE,
    ) : SipEvent()
    data class Outgoing(val id: String, val peer: String) : SipEvent()
    data class Ringing(val id: String) : SipEvent()
    /** The call is on; [panel] carries the answer's proof for a call this panel made to another. */
    data class Established(val id: String, val panel: PanelCall? = null, val media: Media = Media.NONE) : SipEvent()
    /** The call's video changed: either side started or stopped its camera. */
    data class Video(val id: String, val media: Media) : SipEvent()
    /** The other side didn't take the camera [Sip.camera] started. The call goes on. */
    data class CameraRefused(val id: String) : SipEvent()
    data class VideoSize(val id: String, val width: Int, val height: Int) : SipEvent()
    /** Redacted incoming RTP video packet counters for call [id]. */
    data class VideoStats(val id: String, val packetsReceived: Long, val packetsDropped: Long = 0L) : SipEvent()
    /** First incoming video frame rendered to the display surface for call [id]. */
    data class VideoFrameDisplayed(val id: String) : SipEvent()
    /** The call's media is encrypted (DTLS-SRTP done). */
    data class Secure(val id: String) : SipEvent()
    /** A pairing message ([Pairing]) from [source], the address it came from. */
    data class Message(val source: String, val body: String) : SipEvent()
    data class Closed(val id: String, val reason: String) : SipEvent()
    data class AudioError(val id: String, val text: String) : SipEvent()
}

/**
 * What a call between panels carries (#2289): where it came from, its `X-Glassworks-Id` header, and the other side's
 * SDP `a=fingerprint` (for an incoming call, the INVITE's; for an established call this panel made, the answer's).
 */
data class PanelCall(val source: String, val header: String?, val fingerprint: String?)
