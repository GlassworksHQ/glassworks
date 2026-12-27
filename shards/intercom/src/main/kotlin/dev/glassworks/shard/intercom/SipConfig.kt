/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/** baresip's config text and the account line, from the shard's settings. Pure: tests check them directly. */
object SipConfig {
    /** The first SDK with the AAudio calls baresip's aaudio module makes; below it, OpenSL ES plays and records. */
    const val AAUDIO_SDK = 28

    /** Where baresip listens for SIP, on every address: the port door stations call. */
    const val SIP_PORT = 5060
    /** The audio ports: RTP and RTCP for the calls baresip allows at once, with room to spare. */
    const val RTP_FIRST = 10000
    const val RTP_LAST = 10100

    /** How long an unanswered incoming call rings, in seconds: two minutes, or less if the caller hangs up. */
    const val RING_S = 120

    /**
     * The config file for an Android [sdk] level. The audio modules follow the SDK (native/build.sh links AAudio's
     * newer calls weak, so they must never run below [AAUDIO_SDK]), and Opus is mono: baresip's AAudio player opens
     * one channel only. No module is loaded that the shard doesn't use, and nothing reads a file. baresip accepts an
     * incoming call itself (`call_accept`: without its menu module nothing else would, and the call would get no
     * answer at all). An unanswered call stops ringing after two minutes (`call_local_timeout`, chosen, not baresip's
     * default by chance). One call at a time is [Calls]' rule, which declines a second call itself; baresip allows two
     * (`call_max_calls`) so a call still closing can't make it refuse the next with "486 Max Calls" (S1 run).
     */
    fun config(sdk: Int): String {
        val audio = if (sdk >= AAUDIO_SDK) "aaudio" else "opensles"
        val modules = listOf("g711", "opus", audio, "auconv", "auresamp", "stun", "ice", "srtp", "dtls_srtp")
        return buildString {
            line("poll_method", "epoll")
            line("sip_listen", "0.0.0.0:$SIP_PORT")
            line("call_accept", "yes")
            line("call_max_calls", "2")
            line("call_local_timeout", RING_S.toString())
            line("audio_player", "$audio,")
            line("audio_source", "$audio,")
            line("audio_alert", "$audio,")
            line("audio_srate", "48000")
            line("audio_channels", "1")
            line("auplay_channels", "1")
            line("ausrc_channels", "1")
            line("opus_stereo", "no")
            line("opus_sprop_stereo", "no")
            line("rtp_stats", "yes")
            // The panel's camera (native/jni/video.c). Pictures leave at up to 4 Mbit/s, so a keyframe, many times the size
            // of the pictures around it, still arrives in under a tenth of a second.
            line("video_source", "camera,")
            line("video_sendrate", "4000000")
            // A small, fixed range, so a firewall between panels can allow it (README, Good to know).
            line("rtp_ports", "$RTP_FIRST-$RTP_LAST")
            for (m in modules) line("module", "$m.so")
        }
    }

    private fun StringBuilder.line(name: String, value: String) = append(name).append('\t').append(value).append('\n')

    /** An account's settings, as the owner typed them. */
    data class Account(val server: String, val user: String, val displayName: String)

    /**
     * The account line baresip takes (`"Name" <sip:user@server>;params`), without the password, or null when the
     * account isn't complete or has something that would break the line. The panel answers by hand: an incoming
     * call rings until someone (or Home Assistant) answers.
     */
    fun aor(a: Account): String? {
        val server = a.server.trim().removePrefix("sip:")
        val user = a.user.trim()
        if (!SERVER.matches(server) || !USER.matches(user)) return null
        val name = a.displayName.trim().filter { it >= ' ' && it != '"' && it != '\\' }.take(NAME_MAX)
        val who = if (name.isEmpty()) "" else "\"$name\" "
        return who + "<sip:" + user + "@" + server + ">;regint=" + REGISTER_S + ";answermode=manual"
    }

    /** The panel-to-panel account's user (#2289): every panel answers other panels at sip:gw-panel@<its address>. */
    const val PANEL_USER = "gw-panel"

    /**
     * The panel-to-panel account (#2289): no registrar, DTLS-SRTP required, answered by hand like the server's. [name]
     * is what another panel shows for a call from this one.
     */
    fun panelAor(name: String): String {
        val n = name.trim().filter { it >= ' ' && it != '"' && it != '\\' }.take(NAME_MAX)
        val who = if (n.isEmpty()) "" else "\"$n\" "
        return who + "<sip:" + PANEL_USER + "@panel.invalid>;regint=0;mediaenc=dtls_srtp;answermode=manual"
    }

    /**
     * A target Home Assistant or the owner gives (`door`, `101`, `sip:door@192.0.2.10`) as a SIP URI, completed with
     * the account's [server], or null when it isn't one.
     */
    fun target(to: String, server: String): String? {
        val t = to.trim()
        return when {
            t.startsWith("sip:") -> t.takeIf { URI.matches(it) }
            USER.matches(t) && SERVER.matches(host(server)) -> "sip:" + t + "@" + host(server)
            else -> null
        }
    }

    private fun host(server: String) = server.trim().removePrefix("sip:")

    /** Match a single SIP user, never the caller's display name, host, or a prefix of another extension. */
    internal fun matchesCaller(peer: String, caller: String): Boolean {
        val uri = peer.substringBefore(';').substringBefore('?')
        return URI.matches(uri) && uri.substringAfter("sip:").substringBefore('@') == caller
    }

    /**
     * How often the account registers again, in seconds. Often enough that a NAT between the panel and its server
     * keeps the way in open for the server's INVITE: at ten minutes an emulator's two NATs had forgotten it and calls
     * never arrived (docs/research/sip-intercom-baresip.md). One small request a minute; Asterisk's minimum.
     */
    const val REGISTER_S = 60

    private const val NAME_MAX = 64

    /** A host name or address, with an optional port: no spaces, quotes or the characters that end a SIP URI. */
    private val SERVER = Regex("^[A-Za-z0-9.\\-]+(:[0-9]{1,5})?$|^\\[[0-9A-Fa-f:.]+](:[0-9]{1,5})?$")

    /** A SIP user part: letters, digits and the unreserved marks. */
    private val USER = Regex("^[A-Za-z0-9._~+\\-]{1,64}$")

    private val URI = Regex("^sip:[A-Za-z0-9._~+\\-]{1,64}@([A-Za-z0-9.\\-]+|\\[[0-9A-Fa-f:.]+])(:[0-9]{1,5})?$")
}
