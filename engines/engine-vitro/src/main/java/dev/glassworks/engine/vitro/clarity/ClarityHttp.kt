/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.clarity

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** How Clarity's harness reaches the fake Home Assistant: a GET, its status and (on 200) its body. */
fun interface ClarityHttp {
    fun get(url: String, timeoutMs: Int): Pair<Int, String?>

    companion object {
        private val LOOPBACK = setOf("127.0.0.1", "localhost")

        /**
         * HTTP to the fake on the loopback. No redirect is followed (CWE-918): whatever else answered on the port can't
         * send the harness, its nonce or its reads to another host; a 3xx is any other non-200, with no body read.
         */
        val Loopback = ClarityHttp { url, timeoutMs ->
            val target = URL(url)
            if (target.protocol != "http" || target.host !in LOOPBACK) throw IOException("Clarity only asks this device")
            val conn = target.openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.useCaches = false
                conn.instanceFollowRedirects = false
                val code = conn.responseCode
                code to (if (code == 200) conn.inputStream.bufferedReader().readText() else null)
            } finally {
                conn.disconnect()
            }
        }
    }
}
