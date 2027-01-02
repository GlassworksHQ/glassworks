/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import dev.glassworks.shard.intercom.Pairing.Outcome
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pairing by hand: both panels show the same code, the other panel's person confirms, both pin each other, or neither. */
class PairingTest {
    private var now = 0L

    private inner class Panel(val name: String, val address: String) : Pairing.Ui {
        val identity = TestIdentity()
        val pinned = ArrayList<PanelDirectory.Paired>()
        var shownCode: String? = null
        var askedCode: String? = null
        val outcomes = ArrayList<Outcome>()
        /** Whether saving a paired panel works. */
        var keeps = true
        /** What sending gives back: an errno without a network. */
        var sends = 0
        var contacting: String? = null
        val names = ArrayList<String?>()
        override fun contacting(address: String) { contacting = address }
        lateinit var pairing: Pairing
        var deliver: (String, String) -> Unit = { _, _ -> }
        override fun confirmThere(name: String, code: String) { shownCode = code }
        override fun askHere(name: String, code: String) { askedCode = code }
        override fun done(name: String?, outcome: Outcome) { outcomes += outcome; names += name }
    }

    private fun panels(): Pair<Panel, Panel> {
        val a = Panel("Hall", "10.9.0.11")
        val b = Panel("Kitchen", "10.8.0.21")
        a.pairing = Pairing(a.identity, { a.name }, 5060, { now }, { _, _, body -> a.deliver(a.address, body); a.sends }, a, { a.pinned += it; a.keeps })
        b.pairing = Pairing(b.identity, { b.name }, 5060, { now }, { _, _, body -> b.deliver(b.address, body); b.sends }, b, { b.pinned += it; b.keeps })
        a.deliver = { from, body -> b.pairing.received(from, body) }
        b.deliver = { from, body -> a.pairing.received(from, body) }
        return a to b
    }

    @Test fun `both show the same code, a yes pins both`() {
        val (a, b) = panels()
        a.pairing.start(b.address, 5060)
        assertTrue(a.shownCode!!.matches(Regex("\\d{6}")))
        assertEquals(a.shownCode, b.askedCode)
        b.pairing.answer(true)
        assertEquals(b.identity.id, a.pinned.single().id)
        assertEquals(b.identity.fingerprint, a.pinned.single().fp)
        assertEquals(a.identity.id, b.pinned.single().id)
        assertEquals(listOf(Outcome.PAIRED), a.outcomes)
        assertEquals(listOf(Outcome.PAIRED), b.outcomes)
    }

    @Test fun `a no, or no answer in time, pins nothing on either side`() {
        val (a, b) = panels()
        a.pairing.start(b.address, 5060)
        b.pairing.answer(false)
        assertTrue(a.pinned.isEmpty() && b.pinned.isEmpty())
        assertEquals(listOf(Outcome.DECLINED), a.outcomes)

        now += Pairing.EXPIRES_MS * 2
        a.pairing.start(b.address, 5060)
        now += Pairing.EXPIRES_MS + 1
        a.pairing.expire(); b.pairing.expire()
        b.pairing.answer(true) // too late
        assertTrue(a.pinned.isEmpty() && b.pinned.isEmpty())
        assertEquals(Outcome.EXPIRED, a.outcomes.last())
    }

    @Test fun `a key swapped on the way shows different codes, and the person says no`() {
        val (a, b) = panels()
        val mallory = TestIdentity()
        // Mallory rewrites the adder's request to carry her key: the codes the two panels show differ.
        a.deliver = { from, body ->
            val m = JSONObject(body)
            if (m.optString("t") == "pair-request") m.put("pk", Identity.b64(mallory.publicKey))
            b.pairing.received(from, m.toString())
        }
        a.pairing.start(b.address, 5060)
        assertNotEquals(a.shownCode, b.askedCode)
        b.pairing.answer(false)
        assertTrue(a.pinned.isEmpty() && b.pinned.isEmpty())
    }

    @Test fun `a reveal that doesn't match its commitment ends it`() {
        val (a, b) = panels()
        a.deliver = { from, body ->
            val m = JSONObject(body)
            if (m.optString("t") == "pair-reveal") m.put("n", Identity.b64(ByteArray(Pairing.NONCE) { 7 }))
            b.pairing.received(from, m.toString())
        }
        a.pairing.start(b.address, 5060)
        assertNull("no card on the other panel", b.askedCode)
        assertTrue("nobody there has seen anything of it", b.outcomes.isEmpty())
        assertEquals("and the one who started it hears", listOf(Outcome.DECLINED), a.outcomes)
        b.pairing.answer(true)
        assertTrue(b.pinned.isEmpty())
    }

    @Test fun `an old confirmation replayed into a new pairing pins nothing`() {
        val (a, b) = panels()
        var lastConfirm: String? = null
        val toA = b.deliver
        b.deliver = { from, body ->
            if (JSONObject(body).optString("t") == "pair-confirm") lastConfirm = body
            toA(from, body)
        }
        a.pairing.start(b.address, 5060)
        b.pairing.answer(true)
        a.pinned.clear()
        now += Pairing.EXPIRES_MS * 2
        b.pairing.expire()
        // A second pairing gets as far as both codes, with new nonces; the old confirmation can't finish it.
        a.pairing.start(b.address, 5060)
        assertTrue(a.shownCode != null)
        a.pairing.received(b.address, lastConfirm!!)
        assertTrue(a.pinned.isEmpty())
        assertEquals(Outcome.FAILED, a.outcomes.last())
    }

    @Test fun `requests are rate-limited, and only one pairing runs at a time`() {
        val (a, b) = panels()
        val replies = ArrayList<String>()
        val toA = b.deliver
        b.deliver = { from, body -> replies += JSONObject(body).optString("t"); toA(from, body) }
        a.pairing.start(b.address, 5060)
        val other = Identity.newId()
        fun request(id: String, from: String) = b.pairing.received(from, JSONObject().put("v", 1).put("t", "pair-request").put("id", id)
            .put("name", "X").put("pk", Identity.b64(TestIdentity().publicKey)).put("port", 5060)
            .put("c", Identity.b64(ByteArray(32))).toString())
        replies.clear()
        request(other, "10.9.0.66")
        assertEquals("a second pairing while one runs gets a decline", listOf("pair-decline"), replies)
        assertEquals("the first stays the one under way", a.shownCode, b.askedCode)
        b.pairing.answer(false)

        // From one address: 3 a minute, then nothing until the minute's up.
        replies.clear()
        repeat(5) {
            now += 1_000
            val id = Identity.newId()
            request(id, "10.9.0.77")
            b.pairing.received("10.9.0.77", JSONObject().put("v", 1).put("t", "pair-decline").put("id", id).toString())
        }
        assertEquals(3, replies.count { it == "pair-reply" })
    }

    @Test fun `an address nobody answers at is over in seconds, and says which`() {
        val (a, b) = panels()
        a.deliver = { _, _ -> }
        a.pairing.start("10.8.0.99", 5060)
        assertEquals("10.8.0.99", a.contacting)
        now += Pairing.REPLY_MS
        a.pairing.expire()
        assertTrue("it has its time", a.outcomes.isEmpty())
        now += 1
        a.pairing.expire()
        assertEquals(listOf(Outcome.NO_ANSWER), a.outcomes)
        assertEquals("10.8.0.99", a.names.single())
        // And nothing is in the way of the right one.
        a.deliver = { from, body -> b.pairing.received(from, body) }
        a.pairing.start(b.address, 5060)
        assertEquals(a.shownCode, b.askedCode)
        b.pairing.answer(true)
        assertEquals(Outcome.PAIRED, a.outcomes.last())
    }

    @Test fun `the right address right after a wrong one doesn't wait for it`() {
        val (a, b) = panels()
        val deliver = a.deliver
        a.deliver = { _, _ -> }
        a.pairing.start("10.8.0.99", 5060)
        a.deliver = deliver
        a.pairing.start(b.address, 5060)
        assertTrue(a.outcomes.isEmpty())
        assertEquals(a.shownCode, b.askedCode)
    }

    @Test fun `without a network it's over at once`() {
        val (a, _) = panels()
        a.deliver = { _, _ -> }
        a.sends = 101
        a.pairing.start("10.8.0.99", 5060)
        assertEquals(listOf(Outcome.NO_ANSWER), a.outcomes)
        assertNull(a.contacting)
    }

    @Test fun `cancelling ends it on both panels, and the next can start`() {
        val (a, b) = panels()
        a.pairing.start(b.address, 5060)
        assertTrue(b.askedCode != null)
        a.pairing.cancel()
        assertEquals(listOf(Outcome.CANCELLED), a.outcomes)
        assertEquals(listOf(Outcome.DECLINED), b.outcomes)
        b.pairing.answer(true)
        assertTrue("too late", a.pinned.isEmpty() && b.pinned.isEmpty())
        a.pairing.start(b.address, 5060)
        b.pairing.answer(true)
        assertEquals(Outcome.PAIRED, a.outcomes.last())
        // Only what this panel started: the one that's asked can say no, and doesn't cancel.
        a.pairing.start(b.address, 5060)
        b.outcomes.clear()
        b.pairing.cancel()
        assertTrue(b.outcomes.isEmpty())
        b.pairing.answer(true)
        assertEquals(listOf(Outcome.PAIRED), b.outcomes)
    }

    @Test fun `a panel busy with another pairing says so at once`() {
        val (a, b) = panels()
        a.pairing.start(b.address, 5060)
        val c = Panel("Attic", "10.9.0.12")
        c.pairing = Pairing(c.identity, { c.name }, 5060, { now }, { _, _, body -> b.pairing.received(c.address, body); 0 }, c, { true })
        b.deliver = { from, body -> c.pairing.received(from, body) }
        c.pairing.start(b.address, 5060)
        assertEquals(listOf(Outcome.OTHER_BUSY), c.outcomes)
        assertEquals("the first goes on", a.shownCode, b.askedCode)
        assertTrue(a.outcomes.isEmpty())
    }

    @Test fun `a request whose sender went away doesn't block the next, and shows nothing`() {
        val (a, b) = panels()
        b.deliver = { _, _ -> }
        a.pairing.start(b.address, 5060)
        now += Pairing.REPLY_MS + 1
        b.pairing.expire()
        assertTrue(b.outcomes.isEmpty())
        b.deliver = { from, body -> a.pairing.received(from, body) }
        a.pairing.start(b.address, 5060)
        assertEquals(a.shownCode, b.askedCode)
    }

    @Test fun `a pairing given up before its code says nothing on the other panel`() {
        val (a, b) = panels()
        val toA = b.deliver
        b.deliver = { _, _ -> }
        a.pairing.start(b.address, 5060)
        a.pairing.cancel()
        assertTrue("nobody there saw it", b.outcomes.isEmpty())
        b.deliver = toA
        a.pairing.start(b.address, 5060)
        assertEquals(a.shownCode, b.askedCode)
    }

    @Test fun `the same address twice, or again after Cancel, shows one code on both, whatever answer comes late`() {
        val (a, b) = panels()
        val late = ArrayList<String>()
        val toA = b.deliver
        b.deliver = { _, body -> late += body }
        a.pairing.start(b.address, 5060)
        a.pairing.start(b.address, 5060)
        assertEquals("the first goes on", 1, late.size)
        b.deliver = toA
        a.pairing.received(b.address, late.single())
        assertTrue(a.shownCode != null)
        assertEquals(a.shownCode, b.askedCode)
        a.pairing.cancel()

        late.clear()
        b.deliver = { _, body -> late += body }
        a.pairing.start(b.address, 5060)
        a.pairing.cancel()
        a.shownCode = null
        a.pairing.start(b.address, 5060)
        b.deliver = toA
        a.pairing.received(b.address, late[0])
        assertNull("the answer to the one that was stopped", a.shownCode)
        a.pairing.received(b.address, late[1])
        assertEquals(a.shownCode, b.askedCode)
        b.pairing.answer(true)
        assertEquals(Outcome.PAIRED, a.outcomes.last())
    }

    @Test fun `an answer from a panel that doesn't name the request yet still counts`() {
        val (a, b) = panels()
        val toA = b.deliver
        for (c in listOf(null, JSONObject.NULL)) {
            b.deliver = { from, body -> toA(from, JSONObject(body).put("c", c).toString()) }
            a.shownCode = null
            a.pairing.start(b.address, 5060)
            assertTrue("$c", a.shownCode != null)
            assertEquals(a.shownCode, b.askedCode)
            a.pairing.cancel()
        }
    }

    /** An Intercom 1.1 that adds this panel: what it sends and how it reads the answer, by hand, as its code was. */
    @Test fun `a panel from before answers named their request still adds this one`() {
        val old = TestIdentity()
        val sent = ArrayList<JSONObject>()
        val b = Panel("Kitchen", "10.8.0.21")
        b.pairing = Pairing(b.identity, { b.name }, 5060, { now }, { _, _, body -> sent += JSONObject(body); 0 }, b, { b.pinned += it; true })
        fun message(type: String) = JSONObject().put("v", 1).put("t", type).put("id", old.id)
        val nonce = ByteArray(Pairing.NONCE) { it.toByte() }
        val commit = java.security.MessageDigest.getInstance("SHA-256").digest(nonce)
        b.pairing.received("10.9.0.11", message("pair-request").put("name", "Hall").put("pk", Identity.b64(old.publicKey)).put("port", 5060)
            .put("c", Identity.b64(commit)).toString())
        val reply = sent.single()
        assertEquals("pair-reply", reply.getString("t"))
        assertEquals("the value that was checked", Identity.b64(commit), reply.getString("c"))
        b.pairing.received("10.9.0.11", message("pair-reveal").put("n", Identity.b64(nonce)).toString())
        val theirs = Identity.unb64(reply.getString("n"))!!
        assertEquals(Pairing.code(old.publicKey, Identity.unb64(reply.getString("pk"))!!, nonce, theirs), b.askedCode)
        b.pairing.answer(true)
        assertEquals(old.id, b.pinned.single().id)
        val signed = (listOf("glassworks-pair/v1", old.id, b.identity.id) + listOf(old.publicKey, b.identity.publicKey, nonce, theirs).map(Identity::b64)).joinToString("\n")
        val confirm = sent.last()
        assertEquals("pair-confirm", confirm.getString("t"))
        assertTrue(Identity.verify(b.identity.publicKey, signed.toByteArray(), Identity.unb64(confirm.getString("sig"))!!))
    }

    @Test fun `a busy panel's no goes to a port there is`() {
        val (a, b) = panels()
        a.pairing.start(b.address, 5060)
        val ports = ArrayList<Int>()
        val c = Panel("Attic", "10.9.0.12")
        c.pairing = Pairing(c.identity, { c.name }, 5060, { now }, { _, port, _ -> ports += port; 0 }, c, { true })
        c.pairing.start(a.address, 5060)
        ports.clear()
        for (port in listOf(0, 70_000, 5070)) c.pairing.received("10.9.0.66", JSONObject().put("v", 1).put("t", "pair-request").put("id", Identity.newId()).put("port", port).toString())
        assertEquals(listOf(Pairing.DEFAULT_PORT, Pairing.DEFAULT_PORT, 5070), ports)
        c.pairing.cancel()
    }

    @Test fun `messages from the internet, or from this panel, are ignored`() {
        val (a, b) = panels()
        b.pairing.received("203.0.113.9", JSONObject().put("v", 1).put("t", "pair-request").put("id", Identity.newId()).toString())
        assertNull(b.askedCode)
        assertTrue(b.outcomes.isEmpty())
    }

    @Test fun `a pairing that can't be saved fails on both sides, never half-paired`() {
        val (a, b) = panels()
        b.keeps = false
        a.pairing.start(b.address, 5060)
        b.pairing.answer(true)
        assertEquals(listOf(Outcome.FAILED), b.outcomes)
        assertEquals("the other panel hears no, not a confirmation", listOf(Outcome.DECLINED), a.outcomes)
        assertTrue(a.pinned.isEmpty())
    }

    @Test fun `addresses match as addresses, however an IPv6 one is written`() {
        val (a, b) = panels()
        a.deliver = { _, body -> b.pairing.received("FD00:0:0:0::11", body) }
        b.deliver = { _, body -> a.pairing.received("fd00::21", body) }
        a.pairing.start("fd00:0::21", 5060)
        assertEquals(a.shownCode, b.askedCode)
        b.pairing.answer(true)
        assertEquals(listOf(Outcome.PAIRED), a.outcomes)
    }

    @Test fun `pairing code always uses ASCII digits regardless of system locale`() {
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
            val code = Pairing.code(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(16) { 3 }, ByteArray(16) { 4 })
            assertTrue("expected ASCII digits, got '$code'", code.matches(Regex("[0-9]{6}")))
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }
}
