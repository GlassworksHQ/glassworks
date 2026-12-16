/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import android.util.Base64
import java.net.URLDecoder

internal object FontRequests {
    /** A `data:` URI's bytes (base64 or percent-encoded), or null past [maxBytes]. */
    fun decodeDataUri(uri: String, maxBytes: Int): ByteArray? {
        val comma = uri.indexOf(',')
        if (comma < 0) return null
        val meta = uri.substring(5, comma)
        val data = uri.substring(comma + 1)
        val bytes = try {
            if (meta.endsWith(";base64", ignoreCase = true)) Base64.decode(data, Base64.DEFAULT)
            else URLDecoder.decode(data.replace("+", "%2B"), "ISO-8859-1").toByteArray(Charsets.ISO_8859_1)
        } catch (_: Exception) {
            return null
        }
        return bytes.takeIf { it.size <= maxBytes }
    }
}
