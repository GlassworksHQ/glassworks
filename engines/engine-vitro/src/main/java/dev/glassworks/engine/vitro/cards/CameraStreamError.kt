/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/** The error codes a camera stream's failure reason leads with (`start_failed: not_connected: …`), for [LiveCameraFeed]. */
internal object CameraStreamError {
    /** The codes leading [reason]: a word each, nothing else. */
    private fun codesOf(reason: String): List<String> =
        reason.split(": ").take(2).takeWhile { it.matches(CODE) }

    fun codeOf(reason: String): String = codesOf(reason).joinToString(": ").ifEmpty { "error" }

    /** The stream failed because there was no connection to Home Assistant, which isn't the camera failing. */
    fun notConnected(reason: String): Boolean = "not_connected" in codesOf(reason)

    private val CODE = Regex("[a-z][a-z0-9_]{0,39}")
}
