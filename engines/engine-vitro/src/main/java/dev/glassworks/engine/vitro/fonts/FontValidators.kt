/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import java.io.File
import java.net.HttpURLConnection
import java.security.MessageDigest

/** Bind the two validators to the cached sfnt, even if a different writer replaces only the font. No URLs or arbitrary request headers on disk. */
internal object FontValidators {
    private const val MAX_BYTES = 2048
    private const val TAG = "If-None-Match"
    private const val DATE = "If-Modified-Since"

    fun metadata(font: File) = File(font.path + ".validators")

    fun headers(connection: HttpURLConnection): Map<String, String> =
        headers(connection.getHeaderField("ETag"), connection.getHeaderField("Last-Modified"))

    private fun headers(tag: String?, date: String?) = buildMap {
        if (!tag.isNullOrBlank() && tag.all { it in ' '..'~' }) put(TAG, tag)
        if (!date.isNullOrBlank() && date.all { it in ' '..'~' }) put(DATE, date)
    }

    private fun digest(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun encode(headers: Map<String, String>, sfnt: ByteArray): ByteArray? {
        if (headers.isEmpty()) return null
        val lines = digest(sfnt) + "\n" + headers[TAG].orEmpty() + "\n" + headers[DATE].orEmpty()
        return lines.toByteArray().takeIf { it.size <= MAX_BYTES }
    }

    class Snapshot(val headers: Map<String, String>, private val sha256: String) {
        fun matches(font: File) = font.length() in 1..WebFonts.MAX_FONT_BYTES.toLong() && digest(font.readBytes()) == sha256
    }

    fun read(font: File): Snapshot? {
        val file = metadata(font)
        if (file.length() !in 1..MAX_BYTES.toLong()) return null
        val lines = file.readText().split('\n')
        if (lines.size != 3) return null
        val values = headers(lines[1], lines[2]).takeIf { it.isNotEmpty() } ?: return null
        return Snapshot(values, lines[0]).takeIf { it.matches(font) }
    }
}
