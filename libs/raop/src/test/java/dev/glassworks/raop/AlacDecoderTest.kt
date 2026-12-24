package dev.glassworks.raop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes ffmpeg's ALAC (src/test/resources/make-alac-fixtures.sh) and checks every sample against the
 * source: ALAC is lossless, so anything but an exact match is a decoder bug. The source takes every path
 * the decoder has: predicted and verbatim frames, zero runs, matrixed stereo, mono and a partial last frame.
 */
class AlacDecoderTest {
    @Test fun stereoMatchesTheSourceExactly() = check("alac-stereo.caf", "alac-source-stereo.s16le", 2)

    @Test fun monoMatchesTheSourceExactly() = check("alac-mono.caf", "alac-source-mono.s16le", 1)

    @Test fun readsAirPlaysFmtpLine() {
        val c = AlacConfig.fromFmtp("96 352 0 16 40 10 14 2 255 0 0 44100")
        assertEquals(AlacConfig(frameLength = 352, bitDepth = 16, pb = 40, mb = 10, kb = 14, channels = 2, maxRun = 255, sampleRate = 44100), c)
    }

    @Test fun aTruncatedFrameThrowsInsteadOfReadingPastIt() {
        val caf = CafFile.read(resource("alac-stereo.caf"))
        val dec = AlacDecoder(AlacConfig.fromCookie(caf.cookie)!!)
        val p = caf.packets[0]
        val out = ShortArray(dec.config.frameLength * 2)
        try {
            dec.decode(caf.data, p.first, 40, out)
            throw AssertionError("expected AlacException")
        } catch (_: AlacException) {
        }
    }

    private fun check(caf: String, source: String, channels: Int) {
        val file = CafFile.read(resource(caf))
        val config = AlacConfig.fromCookie(file.cookie)!!
        assertEquals(channels, config.channels)
        val dec = AlacDecoder(config)
        val pcm = ShortArray(config.frameLength * channels)
        val got = ArrayList<Short>()
        for ((off, len) in file.packets) {
            val n = dec.decode(file.data, off, len, pcm)
            for (i in 0 until n * channels) got += pcm[i]
        }
        val want = ByteBuffer.wrap(resource(source)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { b -> ShortArray(b.remaining()).also { b.get(it) } }
        assertEquals(want.size, got.size)
        assertArrayEquals(want, got.toShortArray())
    }

    private fun resource(name: String) = javaClass.classLoader!!.getResourceAsStream(name)!!.readBytes()
}
