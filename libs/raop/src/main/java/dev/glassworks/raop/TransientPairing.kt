package dev.glassworks.raop

import java.io.IOException
import java.security.SecureRandom

/**
 * The receiver's side of HomeKit transient pair-setup on one connection, as AirPlay 2 senders use it (feature bit 48).
 *
 * The sender posts M1 (`State` 1, `Method` 0, `Flags` 0x10) to `/pair-setup`; the receiver answers M2 with an SRP salt
 * and its public value. The sender posts M3 with its public value and proof, and the receiver answers M4 with its
 * own proof. SRP-6a runs in RFC 5054's 3072-bit group with SHA-512, as user `Pair-Setup` with the fixed PIN 3939.
 * There's no M5, M6 or pair-verify: once M4 is sent, both sides derive the RTSP channel's keys from the SRP session
 * key ([HapKeys.control]) and encrypt everything after it. Nothing is kept once the connection ends.
 *
 * Pairing without the transient flag (the Home app's and macOS's full pairing) is refused for now.
 */
internal class TransientPairing(private val random: SecureRandom = SecureRandom()) {
    private var srp: SrpServer? = null

    /** The channel's keys, once M4 has been sent with a good proof. */
    var keys: HapKeys? = null
        private set

    /** Answers one `/pair-setup` body. Throws [IOException] for a body that isn't TLV8. */
    fun handle(body: ByteArray): ByteArray {
        val tlv = Tlv8.decode(body)
        val state = tlv[Tlv8.STATE]?.singleOrNull()?.toInt()
        return when (state) {
            1 -> m2(tlv)
            3 -> m4(tlv)
            else -> { srp = null; error(2, Tlv8.ERROR_UNKNOWN) }
        }
    }

    private fun m2(tlv: Map<Int, ByteArray>): ByteArray {
        srp = null
        keys = null
        val method = tlv[Tlv8.METHOD]?.singleOrNull()?.toInt() ?: 0
        // TLV8 integers are little-endian, as short as their value.
        val flags = tlv[Tlv8.FLAGS]?.take(4)?.foldIndexed(0) { i, acc, b -> acc or ((b.toInt() and 0xFF) shl (8 * i)) } ?: 0
        if (method != 0 || (flags and Tlv8.FLAG_TRANSIENT) == 0) return error(2, Tlv8.ERROR_UNAVAILABLE)
        val s = SrpServer.create(SrpGroup.RFC5054_3072_SHA512, USERNAME, PIN, random).also { srp = it }
        return Tlv8.encode(Tlv8.STATE to byteArrayOf(2), Tlv8.SALT to s.salt, Tlv8.PUBLIC_KEY to s.publicKey)
    }

    private fun m4(tlv: Map<Int, ByteArray>): ByteArray {
        // One try per M1: a wrong proof starts the pairing over.
        val s = srp.also { srp = null } ?: return error(4, Tlv8.ERROR_UNKNOWN)
        val a = tlv[Tlv8.PUBLIC_KEY] ?: return error(4, Tlv8.ERROR_UNKNOWN)
        val proof = tlv[Tlv8.PROOF] ?: return error(4, Tlv8.ERROR_UNKNOWN)
        val serverProof = s.verifyClient(a, proof) ?: return error(4, Tlv8.ERROR_AUTHENTICATION)
        keys = HapKeys.control(s.sessionKey!!)
        return Tlv8.encode(Tlv8.STATE to byteArrayOf(4), Tlv8.PROOF to serverProof)
    }

    private fun error(state: Int, code: Int) =
        Tlv8.encode(Tlv8.STATE to byteArrayOf(state.toByte()), Tlv8.ERROR to byteArrayOf(code.toByte()))

    companion object {
        /** The SRP identity HomeKit pair-setup uses. */
        const val USERNAME = "Pair-Setup"
        /** The PIN every transient pairing uses: nobody types it, so it's public. */
        const val PIN = "3939"
    }
}
