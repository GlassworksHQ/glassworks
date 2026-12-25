/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.guestwifi

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

/** The text phones read as a Wi-Fi network, and its QR code. */
internal object WifiCode {
    /** `WIFI:T:WPA;S:Guests;P:secret;;`, as ZXing first wrote it down and every phone's camera reads it. No [password] is an open network. */
    fun text(network: String, password: String, hidden: Boolean): String = buildString {
        append("WIFI:T:").append(if (password.isEmpty()) "nopass" else "WPA").append(";S:").append(escaped(network)).append(';')
        if (password.isNotEmpty()) append("P:").append(escaped(password)).append(';')
        if (hidden) append("H:true;")
        append(';')
    }

    /** The characters that mean something in that text, with a backslash before each. */
    private fun escaped(s: String) = s.replace(Regex("""([\\;,":])"""), """\\$1""")

    /** The QR code of [text]: its rows, true where it's dark, with no margin. */
    fun modules(text: String): List<BooleanArray> {
        val matrix = Encoder.encode(text, ErrorCorrectionLevel.M, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")).matrix
        return List(matrix.height) { y -> BooleanArray(matrix.width) { x -> matrix.get(x, y).toInt() == 1 } }
    }
}
