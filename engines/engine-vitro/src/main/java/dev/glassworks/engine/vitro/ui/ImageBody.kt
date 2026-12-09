/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.glassworks.engine.vitro.island.VitroIslandServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * A picture's URL and body as [VitroCardContext.loadImage] reads them: the URL as the browser parses an `img`'s `src`,
 * and the body decoded downsampled, held in memory up to [MAX_IMAGE_BYTES] and spooled to a file past it (#1783: HA's
 * img shows a picture of any size).
 */
internal object ImageBody {
    /** The largest encoded image read into memory. A larger one is spooled to a file, up to [MAX_SPOOLED_IMAGE_BYTES]. */
    const val MAX_IMAGE_BYTES = 12 shl 20

    /** The largest encoded image spooled to a file and decoded; past it the load fails (null). */
    const val MAX_SPOOLED_IMAGE_BYTES = 64L shl 20

    /** Free space left on the cache's volume after a spool, whatever the picture's size: the panel's flash is small. */
    const val SPOOL_RESERVE_BYTES = 32L shl 20

    /** The cache dir's folder for spooled pictures: emptied once per process, before the first spool. */
    const val SPOOL_DIR = "vitro-spool"

    /** One spool at a time: three loader threads at the cap at once would be three times its disk. */
    private val spooling = Semaphore(1)

    /** Whether this process has emptied [SPOOL_DIR] yet: a process killed mid-write (low memory) leaves its file. */
    private val swept = AtomicBoolean(false)

    /** Tests: the next spool sweeps [SPOOL_DIR] again, as a new process's first would. */
    internal fun forgetSweepForTests() = swept.set(false)

    /**
     * [raw] as the browser reads an `img`'s `src` (the WHATWG URL parser): C0 controls and spaces stripped from both
     * ends, ASCII tab, LF and CR removed everywhere, and what's left percent-encoded as the parser encodes it (a space,
     * `"`, `<`, `>`, a C0 control, DEL and any non-ASCII character, as UTF-8; in the path also `` ` ``, `{` and `}`; in a
     * query also `'`). A `%` stays, as the parser leaves it. HA's `hassUrl` keeps all of it (#1783).
     */
    fun browserUrl(raw: String): String {
        val url = raw.trim { it <= ' ' }.filterNot { it == '\t' || it == '\n' || it == '\r' }
        val out = StringBuilder(url.length)
        var part = 0 // 0: before the query, 1: the query, 2: the fragment (never sent)
        var i = 0
        while (i < url.length) {
            // By code point (Character.codePointAt, not String.codePoints: that's API 24), so a character past the BMP
            // is encoded as its four UTF-8 bytes, not as two lone surrogates.
            val cp = Character.codePointAt(url, i)
            val n = Character.charCount(cp)
            val ch = url[i]
            if (ch == '?' && part == 0) part = 1 else if (ch == '#' && part < 2) part = 2
            val encode = cp <= 0x20 || cp >= 0x7F || ch == '"' || ch == '<' || ch == '>' ||
                (part == 0 && (ch == '`' || ch == '{' || ch == '}')) || (part == 1 && ch == '\'')
            if (!encode) {
                out.append(ch)
            } else {
                url.substring(i, i + n).toByteArray(Charsets.UTF_8).forEach { b -> out.append('%').append("%02X".format(b.toInt() and 0xFF)) }
            }
            i += n
        }
        return out.toString()
    }

    /** [raw] as the loader fetches it: [browserUrl], then an http(s) URL as it is and any other on [haBase]. */
    fun absolute(raw: String, haBase: String): String {
        val url = browserUrl(raw)
        return when {
            url.startsWith("http://") || url.startsWith("https://") -> url
            url.startsWith("/") -> haBase.trimEnd('/') + url
            else -> haBase.trimEnd('/') + "/" + url
        }
    }

    /** The options that decode the image [bounds] measured within [VitroCardContext.MAX_IMAGE_DIM] on its long edge. */
    private fun options(bounds: BitmapFactory.Options, fullColor: Boolean): BitmapFactory.Options? {
        val longest = max(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / sample > VitroCardContext.MAX_IMAGE_DIM) sample *= 2
        return BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (fullColor) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
        }
    }

    /** An encoded image, downsampled to [VitroCardContext.MAX_IMAGE_DIM] on its long edge; null when it isn't one. */
    fun decodeBytes(bytes: ByteArray, fullColor: Boolean = false): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = options(bounds, fullColor) ?: return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /** [decodeBytes] of the image in [file], read from the file, never whole into memory. */
    private fun decodeFile(file: File, fullColor: Boolean): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val opts = options(bounds, fullColor) ?: return null
        return BitmapFactory.decodeFile(file.path, opts)
    }

    /**
     * An image response's body ([expected] its declared length, or -1) decoded as [decodeBytes] does: held in memory up
     * to [max] bytes, else written to a file in [cacheDir]'s [SPOOL_DIR] up to [spoolMax] and decoded from it, one at a
     * time and only with [SPOOL_RESERVE_BYTES] left free after it, the file deleted after. Null when it's past
     * [spoolMax], the disk hasn't the room, it can't be read or it isn't an image.
     */
    fun decode(
        input: InputStream,
        expected: Long,
        cacheDir: File,
        max: Int = MAX_IMAGE_BYTES,
        spoolMax: Long = MAX_SPOOLED_IMAGE_BYTES,
        fullColor: Boolean,
        reserve: Long = SPOOL_RESERVE_BYTES,
        svg: ((bytes: ByteArray, length: Int, total: Long) -> Bitmap?)? = null,
    ): Bitmap? {
        if (expected > spoolMax) return null
        if (expected in 1..max.toLong()) {
            val bytes = runCatching { VitroIslandServer.readCapped(input, max, expected = expected) }.getOrNull() ?: return null
            return decodeBytes(bytes, fullColor) ?: svg?.invoke(bytes, bytes.size, bytes.size.toLong())
        }
        val head = ByteArrayOutputStream(if (expected > 0) 0 else 64 shl 10)
        val buf = ByteArray(64 shl 10)
        if (expected <= max) {
            while (true) {
                val n = input.read(buf)
                if (n < 0) return head.toByteArray().let { decodeBytes(it, fullColor) ?: svg?.invoke(it, it.size, it.size.toLong()) }
                head.write(buf, 0, n)
                if (head.size() > max) break
            }
        }
        val dir = File(cacheDir, SPOOL_DIR)
        spooling.acquire()
        try {
            if (swept.compareAndSet(false, true)) dir.listFiles()?.forEach { it.delete() }
            dir.mkdirs()
            // The room it may take: its declared length, else the cap, and the reserve on top.
            val room = (if (expected > 0) expected else spoolMax) + reserve
            if (dir.usableSpace < room) return null
            val file = File.createTempFile("image", ".tmp", dir)
            try {
                var written = head.size().toLong()
                file.outputStream().buffered().use { out ->
                    head.writeTo(out)
                    head.reset()
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        written += n
                        if (written > spoolMax) return null
                        out.write(buf, 0, n)
                    }
                }
                // Not a bitmap: an SVG this big is one Vitro doesn't draw, and [svg] says so from its start alone.
                return decodeFile(file, fullColor) ?: svg?.let { f ->
                    val start = ByteArray(4096)
                    val n = file.inputStream().use { it.read(start) }.coerceAtLeast(0)
                    f(start, n, written)
                }
            } finally {
                file.delete()
            }
        } finally {
            spooling.release()
        }
    }
}
