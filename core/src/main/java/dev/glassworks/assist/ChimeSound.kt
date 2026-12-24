/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A short sound ready to play: 16-bit little-endian mono [pcm] at [rate] Hz. */
class ChimeSound(val rate: Int, val pcm: ByteArray) {
    val millis: Long get() = pcm.size / 2 * 1000L / rate

    /** As a `.wav` file, which [ChimeSounds.wav] reads back. */
    fun toWav(): ByteArray = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        put("data".toByteArray()).putInt(pcm.size).put(pcm)
    }.array()
}

/** A file [ChimeSounds.decode] doesn't take. */
class ChimeSoundException(message: String, val kind: Kind) : Exception(message) {
    enum class Kind { NOT_AUDIO, TOO_LONG }
}

/**
 * Turns a sound file somebody picked into a [ChimeSound], whole, so it plays with no delay and through the chime player
 * as the built-in ones do ([Chimes]). WAV is read here; anything else (MP3, FLAC, OGG, M4A) goes through Android's decoders.
 */
object ChimeSounds {
    /** The longest sound taken. Decoded sounds stay in memory, and these are cues, not music. */
    const val MAX_SECONDS = 10

    /** MP3 pads its ends, so a 10-second file decodes to a little more. */
    private const val PADDING_MS = 500

    /** The most decoded audio held at once: ten seconds of 192 kHz 16-bit stereo is under 8 MB. */
    private const val MAX_DECODED_BYTES = 16 * 1024 * 1024
    private const val DECODE_TIMEOUT_MS = 20_000L
    private const val WAIT_US = 10_000L
    private val RATES = 4_000..192_000

    private const val PCM = 1
    private const val FLOAT = 3
    private const val EXTENSIBLE = 0xFFFE

    /** [file] decoded. Blocks; a [ChimeSoundException] says why it can't be used, an [IOException] that it can't be read. */
    fun decode(file: File): ChimeSound {
        val head = ByteArray(12)
        val read = file.inputStream().use { it.read(head) }
        return if (read == head.size && tag(head, 0) == "RIFF" && tag(head, 8) == "WAVE") wav(file.readBytes()) else platform(file)
    }

    /** A `.wav` file's sound: 8, 16, 24 or 32-bit PCM, or 32-bit float, of any number of channels. */
    fun wav(file: ByteArray): ChimeSound {
        if (file.size < 12 || tag(file, 0) != "RIFF" || tag(file, 8) != "WAVE") throw notAudio("not a WAV file")
        val b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
        var format = 0; var channels = 0; var rate = 0; var bits = 0
        var at = 12
        while (at + 8 <= file.size) {
            val size = b.getInt(at + 4).toLong() and 0xFFFFFFFFL
            val body = at + 8
            when (tag(file, at)) {
                "fmt " -> {
                    if (size < 16 || body + 16 > file.size) throw notAudio("a damaged WAV header")
                    format = b.getShort(body).toInt() and 0xFFFF
                    channels = b.getShort(body + 2).toInt() and 0xFFFF
                    rate = b.getInt(body + 4)
                    bits = b.getShort(body + 14).toInt() and 0xFFFF
                    // WAVE_FORMAT_EXTENSIBLE: the real format is the first two bytes of its sub-format.
                    if (format == EXTENSIBLE && size >= 40 && body + 26 <= file.size) format = b.getShort(body + 24).toInt() and 0xFFFF
                }
                "data" -> {
                    // A streamed WAV can claim more than it has.
                    val end = minOf(body + size, file.size.toLong()).toInt()
                    return mono(b, body, end, rate, channels, sample(format, bits))
                }
            }
            // Chunks are padded to an even length.
            val next = body + size + (size and 1)
            if (next > file.size) break
            at = next.toInt()
        }
        throw notAudio("a WAV file with no sound in it")
    }

    /** A sample's width in bytes, and how to read one as 16-bit. */
    private class Sample(val width: Int, val at: (ByteBuffer, Int) -> Int)

    private fun sample(format: Int, bits: Int): Sample = when {
        format == PCM && bits == 8 -> Sample(1) { b, i -> ((b.get(i).toInt() and 0xFF) - 128) shl 8 }
        format == PCM && bits == 16 -> Sample(2) { b, i -> b.getShort(i).toInt() }
        // Little-endian: the two bytes that count most are the last two.
        format == PCM && bits == 24 -> Sample(3) { b, i -> b.getShort(i + 1).toInt() }
        format == PCM && bits == 32 -> Sample(4) { b, i -> b.getShort(i + 2).toInt() }
        format == FLOAT && bits == 32 -> Sample(4) { b, i -> (b.getFloat(i).coerceIn(-1f, 1f) * 32767).toInt() }
        else -> throw notAudio("WAV format $format with $bits bits")
    }

    /** The samples of [b] from [from] until [to], every frame's channels averaged into one. */
    private fun mono(b: ByteBuffer, from: Int, to: Int, rate: Int, channels: Int, sample: Sample): ChimeSound {
        if (rate !in RATES || channels !in 1..8) throw notAudio("$rate Hz, $channels channels")
        val frame = sample.width * channels
        val frames = (to - from) / frame
        if (frames <= 0) throw notAudio("no sound in it")
        if (frames > maxFrames(rate)) throw tooLong()
        val out = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) sum += sample.at(b, from + f * frame + c * sample.width)
            out.putShort((sum / channels).toShort())
        }
        return ChimeSound(rate, out.array())
    }

    /** [file] through Android's extractor and decoder. */
    private fun platform(file: File): ChimeSound {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull { mime(extractor.getTrackFormat(it)).startsWith("audio/") }
                ?: throw notAudio("no audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(mime(format))
            codec.configure(format, null, null, 0)
            codec.start()
            return drain(extractor, codec)
        } catch (e: IOException) {
            // The extractor doesn't know the file, or there is no decoder for it.
            throw undecodable(e)
        } catch (e: IllegalStateException) {
            // The decoder gave up: a CodecException is one.
            throw undecodable(e)
        } catch (e: IllegalArgumentException) {
            // The decoder doesn't take the track's format.
            throw undecodable(e)
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    private fun drain(extractor: MediaExtractor, codec: MediaCodec): ChimeSound {
        val out = java.io.ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        val deadline = System.nanoTime() + DECODE_TIMEOUT_MS * 1_000_000
        var fed = false
        var rate = 0; var channels = 0; var bits = 16; var float = false
        while (true) {
            if (System.nanoTime() > deadline) throw notAudio("decoding took too long")
            if (!fed) {
                val i = codec.dequeueInputBuffer(WAIT_US)
                if (i >= 0) {
                    val n = extractor.readSampleData(codec.getInputBuffer(i) ?: throw notAudio("no input buffer"), 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fed = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, WAIT_US)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = codec.outputFormat
                // Left at 0 when the decoder doesn't say, which mono() turns down.
                if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                // KEY_PCM_ENCODING, from API 24: 16-bit when it isn't there.
                float = f.containsKey("pcm-encoding") && f.getInteger("pcm-encoding") == android.media.AudioFormat.ENCODING_PCM_FLOAT
                bits = if (float) 32 else 16
            }
            if (o < 0) continue
            if (info.size > 0) {
                val buf = codec.getOutputBuffer(o) ?: throw notAudio("no output buffer")
                val bytes = ByteArray(info.size)
                buf.position(info.offset)
                buf.get(bytes)
                out.write(bytes)
            }
            codec.releaseOutputBuffer(o, false)
            if (rate > 0 && channels > 0 && out.size() > maxFrames(rate) * channels * bits / 8) throw tooLong()
            if (out.size() > MAX_DECODED_BYTES) throw notAudio("${out.size()} bytes")
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        val pcm = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        return mono(pcm, 0, pcm.capacity(), rate, channels, sample(if (float) FLOAT else PCM, bits))
    }

    private fun maxFrames(rate: Int): Long = rate * (MAX_SECONDS * 1000L + PADDING_MS) / 1000
    private fun mime(f: MediaFormat): String = f.getString(MediaFormat.KEY_MIME).orEmpty()
    private fun tag(b: ByteArray, at: Int) = String(b, at, 4, Charsets.ISO_8859_1)
    private fun notAudio(why: String) = ChimeSoundException(why, ChimeSoundException.Kind.NOT_AUDIO)
    private fun undecodable(e: Exception) = ChimeSoundException("no decoder took it: $e", ChimeSoundException.Kind.NOT_AUDIO)
    private fun tooLong() = ChimeSoundException("longer than $MAX_SECONDS s", ChimeSoundException.Kind.TOO_LONG)
}
