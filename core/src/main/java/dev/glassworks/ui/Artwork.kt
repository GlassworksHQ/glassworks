/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Covers for the audio halo ([dev.glassworks.ui.halo.AudioHalo]), fetched or decoded off the main thread on one
 * thread of their own and scaled down to about the size of the sheet's cover. The video pane fetches a link's artwork; the music pane fetches Music
 * Assistant's and decodes the image AirPlay sends. [done] may run on any thread, with null if the image can't be read.
 */
object Artwork {
    private const val MAX_PX = 288
    private const val MAX_BYTES = 4 * 1024 * 1024
    private val worker by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "artwork").apply { isDaemon = true } } }

    /** The image at [url] (http or https), at most 4 MB whatever the server says. */
    fun fetch(url: String, done: (Bitmap?) -> Unit) {
        worker.execute {
            val bmp = runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8_000; c.readTimeout = 8_000
                try {
                    if (c.responseCode !in 200..299) return@runCatching null
                    // contentLength, not contentLengthLong (API 24): -1 when unknown, and the read below caps it anyway.
                    if (c.contentLength > MAX_BYTES) return@runCatching null
                    // At most 4 MB: a sender on the network could point at an endless stream.
                    val bytes = c.inputStream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > MAX_BYTES) return@runCatching null
                        }
                        out.toByteArray()
                    }
                    scaled(bytes)
                } finally { c.disconnect() }
            }.getOrNull()
            done(bmp)
        }
    }

    /** An image already in hand (AirPlay's cover), decoded on the same thread. */
    fun decode(bytes: ByteArray, done: (Bitmap?) -> Unit) {
        worker.execute { done(if (bytes.size > MAX_BYTES) null else runCatching { scaled(bytes) }.getOrNull()) }
    }

    /** Decodes [bytes] at the smallest power-of-two step that stays at least [MAX_PX] on both sides. */
    fun scaled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        // Both sides bounded: a 32768×256 strip must not decode at full width for a 72 dp cover.
        while (bounds.outWidth / sample > MAX_PX * 2 || bounds.outHeight / sample > MAX_PX * 2) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
