/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/**
 * The `X-Glassworks-Id` header on a panel-to-panel INVITE and on its 200 OK (#2289):
 * `v=1;id=<signer>;to=<other>;ts=<unix seconds>;pk=<base64url>;sig=<base64url>`: the signer's public identity key,
 * which must hash to the fingerprint we trust for that panel, and the signature its key made over
 * [signed]: the signer, the other panel, the Call-ID, the time and the signer's own SDP `a=fingerprint`. So it can't be
 * replayed to another panel (the other side is in it), in another call (the Call-ID), later (the time), or with other
 * media (the DTLS certificate the fingerprint names; baresip refuses media whose certificate doesn't match it).
 */
object CallSignature {
    const val HEADER = "X-Glassworks-Id"
    /** How far a signature's time may be from ours, either way. */
    const val SKEW_S = 60L

    fun signed(signer: String, other: String, callId: String, ts: Long, fingerprint: String): ByteArray =
        listOf("glassworks-intercom/v1", signer, other, callId, ts.toString(), fingerprint.trim()).joinToString("\n").toByteArray()

    /** The header's value for a call this panel ([me]) makes or answers. */
    fun header(me: PanelIdentity, other: String, callId: String, ts: Long, fingerprint: String): String =
        listOf(
            "v" to "1", "id" to me.id, "to" to other, "ts" to ts.toString(), "pk" to Identity.b64(me.publicKey),
            "sig" to Identity.b64(me.sign(signed(me.id, other, callId, ts, fingerprint))),
        ).joinToString(";") { (k, v) -> "$k=$v" }

    /** A header read off a message: who says they signed it, for whom, when, their public key and the signature. */
    class Parsed(val id: String, val to: String, val ts: Long, val pk: ByteArray, val sig: ByteArray)

    fun parse(value: String?): Parsed? {
        if (value == null) return null
        val f = value.split(';').mapNotNull { it.trim().split('=', limit = 2).takeIf { p -> p.size == 2 } }.associate { it[0] to it[1] }
        if (f["v"] != "1") return null
        val id = f["id"]?.takeIf(Identity.ID::matches) ?: return null
        val to = f["to"]?.takeIf(Identity.ID::matches) ?: return null
        val ts = f["ts"]?.toLongOrNull() ?: return null
        val pk = f["pk"]?.let(Identity::unb64)?.takeIf { it.size in 64..200 } ?: return null
        val sig = f["sig"]?.let(Identity::unb64)?.takeIf { it.size in 8..80 } ?: return null
        return Parsed(id, to, ts, pk, sig)
    }

    /** Why a call from (or the answer of) another panel isn't trusted, or [OK]. */
    enum class Verdict { OK, NO_HEADER, NOT_FOR_US, UNKNOWN_PANEL, NO_FINGERPRINT, CLOCKS_DISAGREE, REPLAYED, BAD_SIGNATURE }

    /**
     * Checks what [header] says against what we know: [me] is who it must be for, [trustedFp] gives the identity
     * fingerprint we trust for a known panel (pinned by pairing, else Home Assistant's, else DNS-SD's) or null,
     * [fingerprint] is the SDP `a=fingerprint` that came with it, [now] is our time in seconds, and [seen] remembers
     * Call-IDs so none is accepted twice.
     */
    fun verify(
        header: String?, me: String, callId: String, fingerprint: String?, now: Long,
        trustedFp: (String) -> String?, seen: SeenCalls,
    ): Pair<Verdict, String?> {
        val h = parse(header) ?: return Verdict.NO_HEADER to null
        if (h.to != me) return Verdict.NOT_FOR_US to h.id
        val trusted = trustedFp(h.id) ?: return Verdict.UNKNOWN_PANEL to h.id
        if (Identity.fingerprint(h.pk) != trusted) return Verdict.BAD_SIGNATURE to h.id
        val fp = fingerprint?.trim()?.takeIf { it.isNotEmpty() } ?: return Verdict.NO_FINGERPRINT to h.id
        if (kotlin.math.abs(now - h.ts) > SKEW_S) return Verdict.CLOCKS_DISAGREE to h.id
        if (!Identity.verify(h.pk, signed(h.id, me, callId, h.ts, fp), h.sig)) return Verdict.BAD_SIGNATURE to h.id
        if (!seen.first(h.id, callId)) return Verdict.REPLAYED to h.id
        return Verdict.OK to h.id
    }
}

/** Call-IDs already accepted, per panel, for a while past the signature window: a second one is a replay. */
class SeenCalls(private val now: () -> Long, private val keepS: Long = 2 * CallSignature.SKEW_S + 60) {
    private val seen = LinkedHashMap<String, Long>()

    /** True the first time [callId] comes from [id]; false after. */
    @Synchronized fun first(id: String, callId: String): Boolean {
        val t = now()
        seen.entries.removeAll { t - it.value > keepS }
        return seen.putIfAbsent("$id $callId", t) == null
    }
}
