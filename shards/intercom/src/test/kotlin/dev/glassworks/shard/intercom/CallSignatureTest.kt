/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import dev.glassworks.shard.intercom.CallSignature.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A panel trusts a call (or an answer) only when it's signed for it, by a panel it knows, now, once, for this media. */
class CallSignatureTest {
    private val caller = TestIdentity()
    private val callee = TestIdentity()
    private val stranger = TestIdentity()
    private var now = 1_800_000_000L
    private val seen = SeenCalls({ now })
    private val fp = "sha-256 AB:CD:EF:01"
    private val trusted = mapOf(caller.id to caller.fingerprint)

    private fun check(header: String?, me: String = callee.id, callId: String = "c1@panel", sdpFp: String? = fp) =
        CallSignature.verify(header, me, callId, sdpFp, now, { trusted[it] }, seen).first

    @Test fun `a known panel's call, signed for this one, now, once`() {
        val h = CallSignature.header(caller, callee.id, "c1@panel", now, fp)
        assertEquals(Verdict.OK, check(h))
        assertEquals("the same Call-ID again is a replay", Verdict.REPLAYED, check(h))
    }

    @Test fun `a call signed for another panel is refused here`() {
        val forSomeoneElse = CallSignature.header(caller, stranger.id, "c2@panel", now, fp)
        assertEquals(Verdict.NOT_FOR_US, check(forSomeoneElse, callId = "c2@panel"))
    }

    @Test fun `a stranger, or a known id with another key, is refused`() {
        assertEquals(Verdict.UNKNOWN_PANEL, check(CallSignature.header(stranger, callee.id, "c3@panel", now, fp), callId = "c3@panel"))
        // The caller's id, signed with another key: the key doesn't hash to the fingerprint we trust for that id.
        val impostor = object : PanelIdentity by stranger { override val id = caller.id }
        assertEquals(Verdict.BAD_SIGNATURE, check(CallSignature.header(impostor, callee.id, "c4@panel", now, fp), callId = "c4@panel"))
    }

    @Test fun `other media, another call, or no fingerprint at all is refused`() {
        val h = CallSignature.header(caller, callee.id, "c5@panel", now, fp)
        assertEquals(Verdict.BAD_SIGNATURE, check(h, callId = "c5@panel", sdpFp = "sha-256 00:11:22:33"))
        assertEquals(Verdict.BAD_SIGNATURE, check(h, callId = "another@panel"))
        assertEquals(Verdict.NO_FINGERPRINT, check(h, callId = "c5@panel", sdpFp = null))
        assertEquals(Verdict.NO_HEADER, check(null))
    }

    @Test fun `clocks a minute apart or more disagree, and say so`() {
        val h = CallSignature.header(caller, callee.id, "c6@panel", now - 61, fp)
        assertEquals(Verdict.CLOCKS_DISAGREE, check(h, callId = "c6@panel"))
        val fine = CallSignature.header(caller, callee.id, "c7@panel", now + 59, fp)
        assertEquals(Verdict.OK, check(fine, callId = "c7@panel"))
    }

    @Test fun `a malformed header is no header`() {
        assertNull(CallSignature.parse("v=2;id=0123456789abcdef"))
        assertNull(CallSignature.parse("v=1;id=xyz;to=0123456789abcdef;ts=1;pk=AA;sig=AA"))
        assertEquals(Verdict.NO_HEADER, check("garbage"))
    }
}
