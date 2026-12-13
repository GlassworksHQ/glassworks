/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * One file from a `multipart/form-data` body (RFC 7578), read as it arrives: a page with no scripts uploads a file
 * with a plain form, and a file the size of a shard package is never held in memory. The form has the file as its only
 * field; anything else is refused.
 */
object MultipartFile {
    /** The boundary in a `multipart/form-data` [contentType], or null when it isn't one. */
    fun boundary(contentType: String?): String? {
        val parts = contentType?.split(';')?.map { it.trim() } ?: return null
        if (!parts.first().equals("multipart/form-data", ignoreCase = true)) return null
        val b = parts.drop(1).firstOrNull { it.startsWith("boundary=", ignoreCase = true) }?.substringAfter('=')?.removeSurrounding("\"") ?: return null
        return b.takeIf { it.length in 1..MAX_BOUNDARY && it.all { c -> c.code in 0x21..0x7e || c == ' ' } }
    }

    /**
     * The body of field [field]'s file in [input], a body with [boundary]: its part's headers read first, then a stream
     * that ends where the part does. That stream throws [IOException] if the body ends before the part's boundary (an
     * upload cut short). Throws [IOException] when the first part isn't [field]'s file.
     */
    fun open(input: InputStream, boundary: String, field: String): InputStream {
        if (line(input) != "--$boundary") throw IOException("not a multipart body")
        var disposition: String? = null
        repeat(MAX_HEADERS) {
            val h = line(input)
            if (h.isEmpty()) {
                val d = disposition ?: throw IOException("a part without Content-Disposition")
                if (!d.contains("name=\"" + field + "\"") || !d.contains("filename=")) throw IOException("the first part isn't the file")
                return UntilBoundary(input, "\r\n--$boundary".toByteArray(Charsets.ISO_8859_1))
            }
            if (h.startsWith("content-disposition:", ignoreCase = true)) disposition = h.substringAfter(':').trim()
        }
        throw IOException("too many part headers")
    }

    /** One CRLF-ended line, at most [MAX_LINE] bytes, without its CRLF. */
    private fun line(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("the body ended in a part's headers")
            if (b == '\n'.code) {
                val s = out.toString("ISO-8859-1")
                return s.removeSuffix("\r")
            }
            out.write(b)
            if (out.size() > MAX_LINE) throw IOException("a part header too long")
        }
    }

    /** [input] up to [delimiter], which it never returns; the end of [input] before it is an [IOException]. */
    private class UntilBoundary(private val input: InputStream, private val delimiter: ByteArray) : InputStream() {
        private val buf = ByteArray(BUFFER + delimiter.size)
        private var start = 0
        private var end = 0
        private var done = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (done) return -1
            if (len == 0) return 0
            while (true) {
                val at = indexOf()
                // Bytes certain to be the file's: before the delimiter, or before what could be its start.
                val safe = if (at >= 0) at else end - (delimiter.size - 1)
                if (safe > start) {
                    val n = minOf(len, safe - start)
                    System.arraycopy(buf, start, b, off, n)
                    start += n
                    return n
                }
                if (at >= 0) {
                    done = true
                    return -1
                }
                System.arraycopy(buf, start, buf, 0, end - start)
                end -= start
                start = 0
                val n = input.read(buf, end, buf.size - end)
                if (n < 0) throw IOException("the upload ended before the file did")
                end += n
            }
        }

        private fun indexOf(): Int {
            var i = start
            while (i <= end - delimiter.size) {
                var j = 0
                while (j < delimiter.size && buf[i + j] == delimiter[j]) j++
                if (j == delimiter.size) return i
                i++
            }
            return -1
        }
    }

    private const val MAX_BOUNDARY = 70
    private const val MAX_LINE = 1024
    private const val MAX_HEADERS = 8
    private const val BUFFER = 64 * 1024
}
