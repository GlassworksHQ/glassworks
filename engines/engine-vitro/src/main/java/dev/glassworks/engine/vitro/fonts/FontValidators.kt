/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import java.io.File
import java.net.HttpURLConnection

/** Two optional lines beside the URL-hashed font. No URLs or arbitrary request headers on disk. */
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

    fun encode(headers: Map<String, String>): ByteArray? {
        if (headers.isEmpty()) return null
        val lines = headers[TAG].orEmpty() + "\n" + headers[DATE].orEmpty()
        return lines.toByteArray().takeIf { it.size <= MAX_BYTES }
    }

    fun read(font: File): Map<String, String>? {
        val file = metadata(font)
        if (file.length() !in 1..MAX_BYTES.toLong()) return null
        val lines = file.readText().split('\n')
        if (lines.size != 2) return null
        return headers(lines[0], lines[1]).takeIf { it.isNotEmpty() }
    }
}
