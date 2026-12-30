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

/** A reply on the panel's disk: how long it is, and the file to play if the panel has to say it. Delete it after. */
internal class LoadedReply(val file: File, val millis: Long)

/** Downloads a reply from Home Assistant and measures it. */
internal object ReplyFiles {
    /** Ten minutes at Home Assistant's highest rate for speech stay under it. */
    private const val MAX_BYTES = 16L * 1024 * 1024

    /** The reply at [url] in [dir], or null when it can't be had or measured. Blocks. Its address is never logged. */
    fun load(url: String, dir: File): LoadedReply? {
        dir.mkdirs()
        val file = File.createTempFile("reply", null, dir)
        val millis = try {
            if (AddressDownload(url, MAX_BYTES).to(file) == null) length(file) else null
        } catch (_: CancellationException) {
            null
        } catch (e: Exception) {
            VoiceLog.w("Could not measure the reply (${e.javaClass.simpleName})")
            null
        }
        if (millis != null && millis > 0) return LoadedReply(file, millis)
        file.delete()
        return null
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
