/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ChimeSoundTest {
    private fun bytes(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

    /** A WAV with a chunk of an odd length before its data, as editors write. */
    private fun wav(format: Int, bits: Int, data: ByteArray, channels: Int = 1, rate: Int = 48_000, claims: Int = data.size): ByteArray =
        bytes(12 + 24 + 12 + 8 + data.size) {
            put("RIFF".toByteArray()).putInt(0).put("WAVE".toByteArray())
            put("fmt ".toByteArray()).putInt(16).putShort(format.toShort()).putShort(channels.toShort()).putInt(rate)
            putInt(rate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort())
            put("LIST".toByteArray()).putInt(3).putInt(0)
            put("data".toByteArray()).putInt(claims).put(data)
        }

    private fun samples(s: ChimeSound) = ShortArray(s.pcm.size / 2).also { ByteBuffer.wrap(s.pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }.toList().map { it.toInt() }

    @Test fun everyWidthReadsAs16Bit() {
        assertEquals(listOf(0, -32768, 32512), samples(ChimeSounds.wav(wav(1, 8, byteArrayOf(-128, 0, -1)))))
        assertEquals(listOf(1000, -1000), samples(ChimeSounds.wav(wav(1, 16, bytes(4) { putShort(1000).putShort(-1000) }))))
        assertEquals(listOf(1000, -1000), samples(ChimeSounds.wav(wav(1, 24, bytes(6) { put(7).putShort(1000).put(7).putShort(-1000) }))))
        assertEquals(listOf(1000, -1000), samples(ChimeSounds.wav(wav(1, 32, bytes(8) { putInt(1000 shl 16).putInt(-1000 shl 16) }))))
        assertEquals(listOf(16383, -32767), samples(ChimeSounds.wav(wav(3, 32, bytes(8) { putFloat(0.5f).putFloat(-3f) }))))
    }

    @Test fun channelsAreAveraged() {
        val s = ChimeSounds.wav(wav(1, 16, bytes(8) { putShort(1000).putShort(3000).putShort(-10).putShort(10) }, channels = 2))
        assertEquals(listOf(2000, 0), samples(s))
        assertEquals(48_000, s.rate)
    }

    @Test fun whatItWritesItReadsBack() {
        val s = ChimeSound(Chimes.RATE, Chimes.wake)
        val back = ChimeSounds.wav(s.toWav())
        assertEquals(s.rate, back.rate)
        assertEquals(1_100L, back.millis)
        assertArrayEquals(s.pcm, back.pcm)
    }

    @Test fun aStreamedFileThatClaimsMoreThanItHasPlaysWhatItHas() {
        assertEquals(listOf(5), samples(ChimeSounds.wav(wav(1, 16, bytes(2) { putShort(5) }, claims = -1))))
    }

    private fun refused(file: ByteArray) = assertThrows(ChimeSoundException::class.java) { ChimeSounds.wav(file) }.kind

    @Test fun whatIsNoSoundIsRefused() {
        val not = ChimeSoundException.Kind.NOT_AUDIO
        assertEquals(not, refused("<!doctype html><p>Not found</p>".toByteArray()))
        assertEquals("ADPCM", not, refused(wav(2, 4, ByteArray(8))))
        assertEquals("no samples", not, refused(wav(1, 16, ByteArray(0))))
        assertEquals("no channels", not, refused(wav(1, 16, ByteArray(8), channels = 0)))
        assertEquals("no rate", not, refused(wav(1, 16, ByteArray(8), rate = 0)))
        val whole = wav(1, 16, ByteArray(8))
        for (n in 0 until whole.size - 8) assertEquals("cut at $n", not, refused(whole.copyOf(n)))
    }

    @Test fun aSongIsTooLong() {
        val ten = ChimeSounds.MAX_SECONDS * 8_000 * 2
        assertEquals(10_000L, ChimeSounds.wav(wav(1, 16, ByteArray(ten), rate = 8_000)).millis)
        val padded = ten + 8_000 // half a second more, for an MP3's padding
        assertEquals(10_500L, ChimeSounds.wav(wav(1, 16, ByteArray(padded), rate = 8_000)).millis)
        assertEquals(ChimeSoundException.Kind.TOO_LONG, refused(wav(1, 16, ByteArray(padded + 2), rate = 8_000)))
    }
}
