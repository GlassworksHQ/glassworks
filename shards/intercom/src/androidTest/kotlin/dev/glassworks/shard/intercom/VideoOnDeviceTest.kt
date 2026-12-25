/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.media.Image
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.glassworks.shard.CameraPlane
import dev.glassworks.shard.testing.FakeCameraFrame
import dev.glassworks.shard.testing.FakeCameraPlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * What only a device can say of a call's video: its own H.264 encoder over this shard's native copy, and the bridge's
 * entry points. Run by hand on a device or an emulator, with native/build.sh's output for its ABI:
 * `./gradlew -p shards/intercom -Pglassworks.mavenLocal connectedDebugAndroidTest`.
 */
@RunWith(AndroidJUnit4::class)
class VideoOnDeviceTest {
    @Before fun load() = NativeBaresip.load()

    /** Four colors, one a corner, as (luma, Cb, Cr): top left, top right, bottom left, bottom right. */
    private val corners = listOf(Triple(200, 90, 100), Triple(150, 200, 90), Triple(90, 100, 200), Triple(40, 160, 160))

    /** The corners on a frame as a camera gives it: chroma interleaved, rows padded. */
    private fun frame(width: Int, height: Int, degrees: Int): FakeCameraFrame {
        fun corner(x: Int, y: Int, w: Int, h: Int) = corners[(if (x * 2 < w) 0 else 1) + (if (y * 2 < h) 0 else 2)]
        val stride = width + 32
        val y = ByteArray(stride * height)
        for (r in 0 until height) for (c in 0 until width) y[r * stride + c] = corner(c, r, width, height).first.toByte()
        val uv = ByteArray(stride * height / 2)
        for (r in 0 until height / 2) for (c in 0 until width / 2) {
            val (_, cb, cr) = corner(c, r, width / 2, height / 2)
            uv[r * stride + c * 2] = cb.toByte()
            uv[r * stride + c * 2 + 1] = cr.toByte()
        }
        fun chroma(from: Int): CameraPlane = FakeCameraPlane(ByteBuffer.wrap(uv, from, uv.size - from).slice(), stride, 2)
        return FakeCameraFrame(width, height, listOf(FakeCameraPlane(ByteBuffer.wrap(y), stride, 1), chroma(0), chroma(1)), degrees)
    }

    private fun encode(width: Int, height: Int, degrees: Int, maxPixels: Int): Pair<SendSize, List<Picture>> {
        val size = SendSize.of(width, height, degrees, maxPixels)!!
        val out = CopyOnWriteArrayList<Picture>()
        var failed = false
        // The other side loses the fifth picture, once.
        val encoder = AvcEncoder(size, { p -> out += p; out.size == 5 }, { failed = true }, { Log.i(TAG, it) })
        val picture = CameraPicture().apply { copy(frame(width, height, degrees)) }
        for (i in 0 until FRAMES) {
            encoder.encode(picture, i * 66_667L)
            Thread.sleep(40)
        }
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (out.size < FRAMES / 2 && System.nanoTime() < until) Thread.sleep(20)
        encoder.close()
        assertFalse(failed)
        return size to out.toList()
    }

    private fun nals(p: Picture): List<ByteArray> {
        val at = ArrayList<Int>()
        for (i in 0..p.size - 4) if (p.data[i].toInt() == 0 && p.data[i + 1].toInt() == 0 && p.data[i + 2].toInt() == 1) at += i + 3
        return at.mapIndexed { k, from -> p.data.copyOfRange(from, if (k + 1 < at.size) at[k + 1] - 3 else p.size) }
    }

    /** The last of [pictures], decoded by the device: its corners' colors. */
    private fun decode(size: SendSize, pictures: List<Picture>): List<Triple<Int, Int, Int>> {
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height), null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var colors: List<Triple<Int, Int, Int>>? = null
            var next = 0
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (System.nanoTime() < until) {
                if (next <= pictures.size) {
                    val i = codec.dequeueInputBuffer(5_000)
                    if (i >= 0 && next == pictures.size) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        next++
                    } else if (i >= 0) {
                        val p = pictures[next++]
                        codec.getInputBuffer(i)!!.put(p.data, 0, p.size)
                        codec.queueInputBuffer(i, 0, p.size, p.ptsUs, 0)
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o < 0) continue
                if (info.size > 0) colors = codec.getOutputImage(o)!!.use(::colors)
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            return checkNotNull(colors) { "nothing decoded" }
        } finally {
            codec.release()
        }
    }

    private fun colors(image: Image): List<Triple<Int, Int, Int>> {
        val crop = image.cropRect
        fun at(plane: Int, x: Int, y: Int): Int {
            val p = image.planes[plane]
            val half = if (plane == 0) 1 else 2
            return p.buffer.get((crop.top + y) / half * p.rowStride + (crop.left + x) / half * p.pixelStride).toInt() and 0xFF
        }
        return listOf(1 to 1, 3 to 1, 1 to 3, 3 to 3).map { (x, y) ->
            val px = crop.width() * x / 4
            val py = crop.height() * y / 4
            Triple(at(0, px, py), at(1, px, py), at(2, px, py))
        }
    }

    private fun check(width: Int, height: Int, degrees: Int, maxPixels: Int, expected: List<Int>) {
        val (size, pictures) = encode(width, height, degrees, maxPixels)
        val what = "${width}x$height turned $degrees to ${size.width}x${size.height}"
        assertTrue("$what: ${pictures.size} pictures", pictures.size >= FRAMES / 2)
        assertTrue("$what: starts with a keyframe", pictures.first().key)
        for (key in pictures.filter { it.key }) {
            val types = nals(key).map { it[0].toInt() and 31 }
            assertTrue("$what: parameter sets before the picture, $types", types.indexOf(7) in 0 until types.indexOf(5) && 8 in types)
        }
        assertEquals("$what: Baseline", 66, nals(pictures.first()).first { it[0].toInt() and 31 == 7 }[1].toInt())
        assertTrue("$what: a keyframe soon after it was asked for", pictures.drop(5).take(6).any { it.key })
        val got = decode(size, pictures)
        expected.map(corners::get).zip(got).forEachIndexed { i, (want, have) ->
            val off = maxOf(Math.abs(want.first - have.first), Math.abs(want.second - have.second), Math.abs(want.third - have.third))
            assertTrue("$what: corner $i is $have, not $want", off <= 12)
        }
        Log.i(TAG, "$what: ${pictures.size} pictures, keyframes at ${pictures.indices.filter { pictures[it].key }}, ${pictures.sumOf { it.size }} bytes")
    }

    @Test fun theDevicesEncoderSendsWhatTheCameraSeesUpright() {
        check(1280, 720, 0, 921_600, listOf(0, 1, 2, 3))
        check(1280, 720, 0, 307_200, listOf(0, 1, 2, 3))
        check(640, 480, 180, 307_200, listOf(3, 2, 1, 0))
        // A quarter turn clockwise: the bottom left comes to the top left.
        check(1280, 720, 90, 921_600, listOf(2, 0, 3, 1))
        check(640, 480, 270, 307_200, listOf(1, 3, 0, 2))
    }

    /** Every changed entry point, called for real: a signature that differs from Kotlin's fails here and nowhere else. */
    @Test(timeout = 20_000) fun theBridgeTakesACallWithACamera() {
        val sip = NativeBaresip()
        val events = CopyOnWriteArrayList<SipEvent>()
        sip.listener = { events += it }
        assertEquals(0, sip.start(SipConfig.config(Build.VERSION.SDK_INT)))
        try {
            assertEquals(0, sip.addresses(listOf("127.0.0.1")))
            assertEquals(0, sip.local(SipConfig.panelAor("Test")))
            var signed = ""
            assertEquals(0, sip.dialPanel("sip:gw-panel@127.0.0.1:5999", camera = true) { id, fingerprint -> signed = "$id $fingerprint"; "proof" })
            val id = events.filterIsInstance<SipEvent.Outgoing>().single().id
            assertTrue(signed, signed.startsWith("$id SHA-256 "))
            val picture = Picture(ByteArray(64), 64, key = true, ptsUs = 1)
            assertFalse("nothing goes out before the call is on", sip.picture(id, picture))
            assertFalse(sip.picture("no such call", picture))
            assertNotEquals(0, sip.camera(id, true))
            assertNotEquals(0, sip.answer("no such call", camera = true))
            assertNotEquals(0, sip.answer("no such call", "proof", camera = true))
            assertNotEquals("no server account", 0, sip.dial("sip:door@127.0.0.1:5999", camera = true))
            assertEquals(0, sip.hangUp(id))
        } finally {
            sip.stop()
        }
    }

    /** Stopping used to wait for good: the loop was cancelled while another thread held its lock. */
    @Test(timeout = 20_000) fun theBridgeStopsAndStartsAgain() {
        val sip = NativeBaresip()
        repeat(5) {
            assertEquals(0, sip.start(SipConfig.config(Build.VERSION.SDK_INT)))
            assertEquals(0, sip.addresses(listOf("127.0.0.1")))
            assertEquals(0, sip.local(SipConfig.panelAor("Test")))
            sip.stop()
        }
    }

    private companion object {
        const val TAG = "VideoOnDevice"
        const val FRAMES = 20
    }
}
