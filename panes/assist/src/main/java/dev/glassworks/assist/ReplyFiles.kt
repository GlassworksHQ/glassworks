/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.media.MediaExtractor
import android.media.MediaFormat
import dev.glassworks.voice.AddressDownload
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException

/** A reply on the panel's disk: how long it is, and the file to play if the panel has to say it, until its [ReplyLoad] closes. */
internal class LoadedReply(val file: File, val millis: Long)

/** One reply on its way to the panel's disk. It owns its file. */
internal interface ReplyLoad {
    /** The reply, or null when it can't be had or measured, or after [close]. Blocks. Called once. */
    fun get(): LoadedReply?

    /** Stops a download that still runs and deletes the file. Any thread, more than once. */
    fun close()
}

/** Downloads the reply at [url] from Home Assistant into [dir] and measures it. Its address is never logged. */
internal class ReplyDownload(url: String, private val dir: File) : ReplyLoad {
    private val download = AddressDownload(url, MAX_BYTES)
    private var file: File? = null
    private var closed = false

    @Suppress("TooGenericExceptionCaught") // whatever a download or Android's extractor throws, the panel says the reply another way
    override fun get(): LoadedReply? {
        val millis = try {
            dir.mkdirs()
            val into = File.createTempFile("reply", null, dir)
            // Closed in the meantime: nobody else deletes it.
            synchronized(this) { file = into; if (closed) { into.delete(); return null } }
            if (download.to(into) == null) length(into) else null
        } catch (_: CancellationException) {
            null
        } catch (e: Exception) { // a full disk too
            VoiceLog.w("Could not load the reply (${e.javaClass.simpleName})")
            null
        }
        synchronized(this) {
            val got = file
            if (!closed && got != null && millis != null && millis > 0) return LoadedReply(got, millis)
            got?.delete()
            return null
        }
    }

    override fun close() {
        download.stop()
        synchronized(this) { closed = true; file?.delete() }
    }

    private companion object {
        /** Ten minutes at Home Assistant's highest rate for speech stay under it. */
        const val MAX_BYTES = 16L * 1024 * 1024
    }

    /**
     * Counted from the sound itself: Home Assistant writes the file while it converts it, so a header can be wrong or say nothing.
     */
    private fun length(file: File): Long? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
                ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            if (format.getString(MediaFormat.KEY_MIME) == "audio/raw") {
                val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).toLong() * format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) * 2
                val buffer = ByteBuffer.allocate(1 shl 20)
                var bytes = 0L
                while (true) {
                    val n = extractor.readSampleData(buffer, 0)
                    if (n < 0) break
                    bytes += n
                    extractor.advance()
                }
                return bytes * 1000 / rate
            }
            var last = 0L
            var step = 0L
            while (extractor.sampleTime >= 0) {
                val at = extractor.sampleTime
                if (at > last) step = at - last
                last = maxOf(last, at)
                if (!extractor.advance()) break
            }
            return (last + step) / 1000
        } finally {
            extractor.release()
        }
    }
}
