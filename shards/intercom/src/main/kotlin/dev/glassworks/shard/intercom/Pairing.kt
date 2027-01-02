/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Pairing a panel by hand (#2289), for one discovery and Home Assistant can't find: numeric comparison with
 * commit-then-reveal, so neither side can pick its nonce after seeing the other's and grind for a matching code.
 *
 * 1. The adder sends `pair-request`: its id, name, public key, port, and `c = SHA-256(nonceA)`.
 * 2. The other panel answers `pair-reply`: its id, name, public key, port and `nonceB`.
 * 3. The adder sends `pair-reveal` with `nonceA`, which must hash to `c`.
 * 4. Both compute the same 6-digit [code] from both keys and nonces. The adder shows it ("Confirm on <name>"); the
 *    other panel asks its person, with the code, on a card that never rings.
 * 5. On Confirm the other panel pins the adder and sends `pair-confirm`, signed with its identity key over the whole
 *    exchange; the adder checks the signature and pins it too. Decline, a timeout or a bad signature pin nothing.
 *
 * At most one pairing is under way, and the other panel takes 3 requests a minute and 10 an hour from an address,
 * from local addresses only. A request nobody answers is over after [REPLY_MS], and codes expire after [EXPIRES_MS]. The
 * adder can [cancel], and the other panel hears it. All on the intercom's thread.
 */
class Pairing(
    private val me: PanelIdentity,
    private val myName: () -> String,
    private val myPort: Int,
    private val now: () -> Long,
    /** Sends a message: 0, or an errno when it couldn't even leave. */
    private val send: (address: String, port: Int, body: String) -> Int,
    private val ui: Ui,
    /** Keeps a paired panel; false if it couldn't be saved, and then the pairing failed. */
    private val pin: (PanelDirectory.Paired) -> Boolean,
    private val random: SecureRandom = SecureRandom(),
    private val log: (String) -> Unit = {},
    /** Whether a pairing message's source is on this network ([PanelDirectory.local]). */
    private val isLocal: (String) -> Boolean = PanelDirectory::isLocal,
) {
    /** What the person sees. */
    interface Ui {
        /** On the adder: nothing has answered at [address] yet. */
        fun contacting(address: String) {}
        /** On the adder: compare [code] with the other panel's, and confirm there. */
        fun confirmThere(name: String, code: String)
        /** On the other panel: [name] wants to pair; the person's yes or no comes back through [Pairing.answer]. A card that never rings. */
        fun askHere(name: String, code: String)
        /** It's over: [paired] with [name], or why not ([Outcome]). [name] is the address for [Outcome.NO_ANSWER]. */
        fun done(name: String?, outcome: Outcome)
    }

    enum class Outcome {
        PAIRED, DECLINED, EXPIRED, FAILED,
        /** This panel has another pairing under way, which goes on. */
        BUSY,
        /** Nothing answered at the address. */
        NO_ANSWER,
        /** The other panel has another pairing under way. */
        OTHER_BUSY,
        /** The person who started it stopped it. */
        CANCELLED,
    }

    private class Session(
        val adder: Boolean,
        val address: String,
        var port: Int,
        val started: Long,
        val myNonce: ByteArray,
        var otherId: String? = null,
        var otherName: String? = null,
        var otherPk: ByteArray? = null,
        var otherNonce: ByteArray? = null,
        var commit: ByteArray? = null,
        var code: String? = null,
    )

    private var session: Session? = null
    private val requests = HashMap<String, ArrayDeque<Long>>()

    /** The adder: starts pairing with the panel at [address]:[port], instead of one that hasn't answered yet. */
    fun start(address: String, port: Int) {
        expire()
        session?.let { s ->
            if (!s.adder || s.otherId != null) return ui.done(null, Outcome.BUSY)
            // The same one again: its answer is on its way, and couldn't be told from the second's.
            if (PanelDirectory.same(s.address, address) && s.port == port) return ui.contacting(s.address)
            drop(s)
        }
        val nonce = nonce()
        session = Session(adder = true, address = address, port = port, started = now(), myNonce = nonce)
        val err = send(address, port, body("pair-request").put("name", myName()).put("pk", Identity.b64(me.publicKey))
            .put("port", myPort).put("c", Identity.b64(sha256(nonce))).toString())
        // An answer can already have come, with both panels in one test.
        val s = session?.takeIf { it.myNonce === nonce && it.otherId == null } ?: return
        if (err == 0) ui.contacting(s.address) else end(Outcome.NO_ANSWER)
    }

    /** The adder's person stopped it, at any point before the other panel confirmed. */
    fun cancel() {
        val s = session?.takeIf { it.adder } ?: return
        drop(s)
        ui.done(s.otherName, Outcome.CANCELLED)
    }

    /** Forgets [s], and tells the other panel, which may be asking its person already. */
    private fun drop(s: Session) {
        session = null
        send(s.address, s.port, body("pair-decline").toString())
    }

    /** A pairing message from [address] (the SIP MESSAGE's source). */
    fun received(address: String, text: String) {
        expire()
        val m = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (m.optInt("v") != 1) return
        val id = m.optString("id").takeIf(Identity.ID::matches) ?: return
        if (id == me.id || !isLocal(address)) return
        when (m.optString("t")) {
            "pair-request" -> request(address, id, m)
            "pair-reply" -> reply(address, id, m)
            "pair-reveal" -> reveal(address, id, m)
            "pair-confirm" -> confirm(address, id, m)
            "pair-decline" -> session?.takeIf { PanelDirectory.same(it.address, address) }?.let {
                when {
                    // Given up before there was a code: nobody here has seen anything of it.
                    !it.adder && it.otherId == id && it.code == null -> session = null
                    it.otherId == id -> end(Outcome.DECLINED)
                    // Before its answer it's a panel that has another pairing under way.
                    it.adder && it.otherId == null -> end(Outcome.OTHER_BUSY)
                }
            }
        }
    }

    /** The other panel's person answered the card. */
    fun answer(yes: Boolean) {
        val s = session?.takeIf { !it.adder && it.code != null } ?: return
        val reply = s.port
        if (!yes) {
            send(s.address, reply, body("pair-decline").toString())
            return end(Outcome.DECLINED)
        }
        if (!pin(PanelDirectory.Paired(s.otherId!!, s.otherName!!, s.otherPk!!, listOf(PanelDirectory.normal(s.address)), s.port))) {
            send(s.address, reply, body("pair-decline").toString())
            return end(Outcome.FAILED)
        }
        send(s.address, reply, body("pair-confirm").put("sig", Identity.b64(me.sign(transcript(s)))).toString())
        end(Outcome.PAIRED)
    }

    /** Called every few seconds: a pairing past its time ends. */
    fun expire() {
        val s = session ?: return
        val age = now() - s.started
        when {
            age > EXPIRES_MS -> end(Outcome.EXPIRED)
            s.code != null || age <= REPLY_MS -> {}
            s.adder -> {
                drop(s)
                ui.done(s.address, Outcome.NO_ANSWER)
            }
            // The adder went away before there was a code. Nobody here has seen anything of it.
            else -> session = null
        }
    }

    private fun request(address: String, id: String, m: JSONObject) {
        if (!admit(address)) return
        if (session != null) {
            send(address, port(m), body("pair-decline").toString())
            return
        }
        val pk = key(m) ?: return
        val commit = m.optString("c").let(Identity::unb64)?.takeIf { it.size == 32 } ?: return
        val name = name(m) ?: return
        val s = Session(adder = false, address = address, port = port(m), started = now(), myNonce = nonce(),
            otherId = id, otherName = name, otherPk = pk, commit = commit)
        session = s
        send(address, s.port, body("pair-reply").put("name", myName()).put("pk", Identity.b64(me.publicKey))
            .put("port", myPort).put("n", Identity.b64(s.myNonce)).put("c", Identity.b64(commit)).toString())
    }

    private fun reply(address: String, id: String, m: JSONObject) {
        val s = session?.takeIf { it.adder && PanelDirectory.same(it.address, address) && it.otherId == null } ?: return
        // It says which request it answers, since 1.2: one that was stopped may have crossed it.
        if (!m.isNull("c") && m.optString("c") != Identity.b64(sha256(s.myNonce))) return
        s.otherId = id
        s.otherName = name(m) ?: return end(Outcome.FAILED)
        s.otherPk = key(m) ?: return end(Outcome.FAILED)
        s.otherNonce = m.optString("n").let(Identity::unb64)?.takeIf { it.size == NONCE } ?: return end(Outcome.FAILED)
        s.port = port(m)
        send(address, s.port, body("pair-reveal").put("n", Identity.b64(s.myNonce)).toString())
        s.code = code(me.publicKey, s.otherPk!!, s.myNonce, s.otherNonce!!)
        ui.confirmThere(s.otherName!!, s.code!!)
    }

    private fun reveal(address: String, id: String, m: JSONObject) {
        val s = session?.takeIf { !it.adder && PanelDirectory.same(it.address, address) && it.otherId == id && it.code == null } ?: return
        val nonce = m.optString("n").let(Identity::unb64)?.takeIf { it.size == NONCE }
        if (nonce == null || !MessageDigest.isEqual(sha256(nonce), s.commit)) {
            log("pairing: the other panel's nonce didn't match its commitment")
            // No code yet, so nobody here knows of it. The other panel hears that it's over.
            return drop(s)
        }
        s.otherNonce = nonce
        s.code = code(s.otherPk!!, me.publicKey, nonce, s.myNonce)
        ui.askHere(s.otherName!!, s.code!!)
    }

    private fun confirm(address: String, id: String, m: JSONObject) {
        val s = session?.takeIf { it.adder && PanelDirectory.same(it.address, address) && it.otherId == id && it.code != null } ?: return
        val sig = m.optString("sig").let(Identity::unb64) ?: return end(Outcome.FAILED)
        if (!Identity.verify(s.otherPk!!, transcript(s), sig)) {
            log("pairing: the confirmation's signature didn't verify")
            return end(Outcome.FAILED)
        }
        if (!pin(PanelDirectory.Paired(id, s.otherName!!, s.otherPk!!, listOf(PanelDirectory.normal(address)), s.port))) return end(Outcome.FAILED)
        end(Outcome.PAIRED)
    }

    /** What the other panel signs on Confirm: both ids, both keys and both nonces, adder first. */
    private fun transcript(s: Session): ByteArray {
        val (aId, aPk, aN, bId, bPk, bN) = if (s.adder) {
            Sextet(me.id, me.publicKey, s.myNonce, s.otherId!!, s.otherPk!!, s.otherNonce!!)
        } else {
            Sextet(s.otherId!!, s.otherPk!!, s.otherNonce!!, me.id, me.publicKey, s.myNonce)
        }
        return (listOf(TRANSCRIPT, aId, bId) + listOf(aPk, bPk, aN, bN).map(Identity::b64)).joinToString("\n").toByteArray()
    }

    private data class Sextet(val a: String, val b: ByteArray, val c: ByteArray, val d: String, val e: ByteArray, val f: ByteArray)

    private fun end(outcome: Outcome) {
        val name = session?.let { it.otherName ?: it.address.takeIf { _ -> outcome == Outcome.NO_ANSWER } }
        session = null
        ui.done(name, outcome)
    }

    private fun admit(address: String): Boolean {
        val t = now()
        val times = requests.getOrPut(address) { ArrayDeque() }
        while (times.isNotEmpty() && t - times.first() > HOUR_MS) times.removeFirst()
        if (times.size >= PER_HOUR || times.count { t - it < MINUTE_MS } >= PER_MINUTE) return false
        times.addLast(t)
        return true
    }

    private fun body(type: String) = JSONObject().put("v", 1).put("t", type).put("id", me.id)
    private fun nonce() = ByteArray(NONCE).also(random::nextBytes)
    private fun key(m: JSONObject) = m.optString("pk").let(Identity::unb64)?.takeIf { it.size in 64..200 }
    private fun name(m: JSONObject) = m.optString("name").trim().take(64).takeIf { it.isNotEmpty() }
    private fun port(m: JSONObject) = m.optInt("port", DEFAULT_PORT).takeIf { it in 1..65535 } ?: DEFAULT_PORT

    companion object {
        /** The first line of what the other panel signs on Confirm. */
        private const val TRANSCRIPT = "glassworks-pair/v1"
        const val EXPIRES_MS = 120_000L
        /** How long the other panel has to answer a request. It does that itself, so a moment is enough. */
        const val REPLY_MS = 10_000L
        const val PER_MINUTE = 3
        const val PER_HOUR = 10
        const val NONCE = 16
        const val DEFAULT_PORT = 5060
        private const val MINUTE_MS = 60_000L
        private const val HOUR_MS = 3_600_000L

        private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

        /**
         * The code both panels show: 6 digits of SHA-256 over both public keys (in byte order, so both sides agree)
         * and both nonces, the adder's first.
         */
        fun code(adderPk: ByteArray, otherPk: ByteArray, adderNonce: ByteArray, otherNonce: ByteArray): String {
            val (lo, hi) = if (compare(adderPk, otherPk) <= 0) adderPk to otherPk else otherPk to adderPk
            val h = sha256(lo + hi + adderNonce + otherNonce)
            val n = ((h[0].toLong() and 0xff) shl 24 or ((h[1].toLong() and 0xff) shl 16) or ((h[2].toLong() and 0xff) shl 8) or (h[3].toLong() and 0xff))
            return String.format(java.util.Locale.ROOT, "%06d", n % 1_000_000)
        }

        private fun compare(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
                if (d != 0) return d
            }
            return a.size - b.size
        }
    }
}
