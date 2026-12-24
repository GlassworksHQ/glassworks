package dev.glassworks.raop

import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * HomeKit's TLV8, the body of `/pair-setup` and `/pair-verify`: a one-byte type, a one-byte length, then up to 255
 * bytes of value. A longer value is split into 255-byte fragments of the same type, one after another.
 */
internal object Tlv8 {
    /** The pairing method: 0 for pair-setup. */
    const val METHOD = 0x00
    /** A pairing identifier. */
    const val IDENTIFIER = 0x01
    /** The SRP salt (16 bytes). */
    const val SALT = 0x02
    /** An SRP or Curve25519 public key. */
    const val PUBLIC_KEY = 0x03
    /** An SRP proof. */
    const val PROOF = 0x04
    /** Encrypted data with its authentication tag. */
    const val ENCRYPTED_DATA = 0x05
    /** The pairing step: 1 for M1, 2 for M2 and so on. */
    const val STATE = 0x06
    /** An error code, one of the `ERROR_` values. */
    const val ERROR = 0x07
    /** An Ed25519 signature. */
    const val SIGNATURE = 0x0A
    /** Pairing flags: [FLAG_TRANSIENT] asks for a transient pairing. */
    const val FLAGS = 0x13
    /** Separates two items of the same type in a list; has no value. */
    const val SEPARATOR = 0xFF

    /** The flag that asks for a transient pairing: M1 to M4, no long-term keys kept. */
    const val FLAG_TRANSIENT = 0x10

    /** Something went wrong that has no other code. */
    const val ERROR_UNKNOWN = 0x01
    /** A proof or signature didn't verify: the wrong PIN, for one. */
    const val ERROR_AUTHENTICATION = 0x02
    /** The receiver can't pair this way. */
    const val ERROR_UNAVAILABLE = 0x06

    /** Encodes [items] in order, splitting values longer than 255 bytes. An empty value is one empty item. */
    fun encode(vararg items: Pair<Int, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((type, value) in items) {
            require(type in 0..0xFF) { "TLV8 type out of range: $type" }
            var o = 0
            do {
                val n = minOf(255, value.size - o)
                out.write(type)
                out.write(n)
                out.write(value, o, n)
                o += n
            } while (o < value.size)
        }
        return out.toByteArray()
    }

    /**
     * Decodes [bytes] into a map by type. Fragments of one value (items of the same type, one after another) are
     * joined. Throws [IOException] for a truncated item or a type that appears twice apart.
     */
    fun decode(bytes: ByteArray): Map<Int, ByteArray> {
        val items = LinkedHashMap<Int, ByteArrayOutputStream>()
        var last = -1
        var p = 0
        while (p < bytes.size) {
            if (p + 2 > bytes.size) throw IOException("truncated TLV8 item")
            val type = bytes[p].toInt() and 0xFF
            val len = bytes[p + 1].toInt() and 0xFF
            if (p + 2 + len > bytes.size) throw IOException("truncated TLV8 value")
            val at = p + 2
            p = at + len
            if (type == SEPARATOR) { last = -1; continue }
            if (type != last && type in items) throw IOException("TLV8 type $type appears twice")
            items.getOrPut(type) { ByteArrayOutputStream(len) }.write(bytes, at, len)
            last = type
        }
        return items.mapValuesTo(LinkedHashMap()) { it.value.toByteArray() }
    }
}
