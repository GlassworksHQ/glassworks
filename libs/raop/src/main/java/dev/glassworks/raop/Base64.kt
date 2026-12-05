package dev.glassworks.raop

/**
 * Standard base64 (RFC 4648), because `java.util.Base64` needs API 26 and `android.util.Base64` isn't on
 * the JVM. Decoding takes what AirPlay senders send: no `=` padding, and whitespace in SDP values.
 */
internal object Base64 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val VALUES = IntArray(128) { -1 }.also { v -> ALPHABET.forEachIndexed { i, c -> v[c.code] = i } }

    fun encode(b: ByteArray): String {
        val sb = StringBuilder((b.size + 2) / 3 * 4)
        var i = 0
        while (i < b.size) {
            val n = minOf(3, b.size - i)
            var v = 0
            for (j in 0 until 3) v = (v shl 8) or (if (j < n) b[i + j].toInt() and 0xFF else 0)
            for (j in 0 until 4) sb.append(if (j <= n) ALPHABET[(v ushr (18 - 6 * j)) and 63] else '=')
            i += 3
        }
        return sb.toString()
    }

    fun decodeOrNull(s: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream(s.length * 3 / 4)
        var acc = 0
        var bits = 0
        for (c in s) {
            if (c == '=') break
            if (c.isWhitespace()) continue
            val v = if (c.code < 128) VALUES[c.code] else -1
            if (v < 0) return null
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) { bits -= 8; out.write((acc ushr bits) and 0xFF) }
        }
        return out.toByteArray()
    }

    fun decode(s: String): ByteArray = requireNotNull(decodeOrNull(s)) { "not base64" }
}
