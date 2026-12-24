/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.media.MediaCodec
import dev.glassworks.shard.CameraAnalyzer
import dev.glassworks.shard.ShardCamera
import dev.glassworks.shard.testing.FakeCameraFrame
import dev.glassworks.shard.testing.FakeCameraPlane
import dev.glassworks.shard.testing.FakeShardCamera
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The panel's camera on its way to a call: the size it goes out at, the card's own small copy, and the claim. */
class CameraPictureTest {
    @Test fun `what goes out is upright, in whole macroblocks and no larger than the other side takes`() {
        assertEquals(SendSize(1280, 720, 1, 0, 0), SendSize.of(1280, 720, 0, 921_600))
        assertEquals(SendSize(720, 1280, 1, 0, 0), SendSize.of(1280, 720, 90, 921_600))
        // Half of 720 isn't whole macroblocks: the 8 rows too many go evenly from both edges, on an even row.
        assertEquals(SendSize(640, 352, 2, 0, 4), SendSize.of(1280, 720, 0, 307_200))
        assertEquals(SendSize(640, 480, 1, 0, 0), SendSize.of(640, 480, 180, 307_200))
        assertEquals(SendSize(960, 528, 2, 0, 6), SendSize.of(1920, 1080, 0, 921_600))
        assertNull(SendSize.of(8, 8, 0, 307_200))
        assertNull(SendSize.of(1280, 720, 0, 1))
    }

    /** 4x2: black on the left, white on the right as the camera sees it, or [luma]. */
    private fun frame(degrees: Int, luma: List<Int> = listOf(16, 16, 235, 235, 16, 16, 235, 235)) = FakeCameraFrame(4, 2, listOf(
        FakeCameraPlane(ByteBuffer.wrap(ByteArray(8) { luma[it].toByte() }), 4, 1),
        FakeCameraPlane(ByteBuffer.wrap(ByteArray(2) { 0x80.toByte() }), 2, 1),
        FakeCameraPlane(ByteBuffer.wrap(ByteArray(2) { 0x80.toByte() }), 2, 1),
    ), degrees)

    private fun view(degrees: Int, luma: List<Int>? = null, side: Int = 4) =
        CameraPicture().apply { copy(if (luma == null) frame(degrees) else frame(degrees, luma)) }.selfView(side)

    @Test fun `the card's own picture is a mirror, upright whichever way the camera sits`() {
        val b = 0xFF000000.toInt()
        val w = 0xFFFFFFFF.toInt()
        val straight = view(0)
        assertEquals(4 to 2, straight.width to straight.height)
        assertArrayEquals(intArrayOf(w, w, b, b, w, w, b, b), straight.argb)
        assertArrayEquals(intArrayOf(b, b, w, w, b, b, w, w), view(180).argb)
        // Turned a quarter: the frame's left edge is the top, then the bottom.
        val quarter = view(90)
        assertEquals(2 to 4, quarter.width to quarter.height)
        assertArrayEquals(intArrayOf(b, b, b, b, w, w, w, w), quarter.argb)
        assertArrayEquals(intArrayOf(w, w, w, w, b, b, b, b), view(270).argb)
        // The turn itself is clockwise: the frame's bottom left comes up top left, which a mirror shows top right.
        assertArrayEquals(intArrayOf(b, w), view(90, listOf(16, 16, 16, 16, 235, 16, 16, 16)).argb.copyOf(2))
        assertEquals("small enough for the card", 2 to 1, view(0, side = 2).let { it.width to it.height })
    }

    @Test fun `every keyframe carries the parameter sets, given once`() {
        val sets = AvcEncoder.ParameterSets()
        assertNull(sets.picture(byteArrayOf(1, 2), MediaCodec.BUFFER_FLAG_CODEC_CONFIG, 0))
        repeat(2) {
            val key = sets.picture(byteArrayOf(5), MediaCodec.BUFFER_FLAG_KEY_FRAME, 7)!!
            assertTrue(key.key)
            assertArrayEquals(byteArrayOf(1, 2, 5), key.data.copyOf(key.size))
        }
        assertArrayEquals(byteArrayOf(6), sets.picture(byteArrayOf(6), 0, 8)!!.data)
        assertNull(sets.picture(ByteArray(0), 0, 9))
        // Some give the SPS and the PPS one after the other. New ones later replace both.
        for (n in listOf<Byte>(3, 8)) {
            assertNull(sets.picture(byteArrayOf(n), MediaCodec.BUFFER_FLAG_CODEC_CONFIG, 10))
            assertNull(sets.picture(byteArrayOf(4), MediaCodec.BUFFER_FLAG_CODEC_CONFIG, 10))
            assertArrayEquals(byteArrayOf(n, 4, 5), sets.picture(byteArrayOf(5), MediaCodec.BUFFER_FLAG_KEY_FRAME, 11)!!.data)
        }
    }

    @Test fun `the device's own encoder comes before Android's`() {
        assertEquals(listOf("OMX.rk.video_encoder.avc", "c2.qti.avc.encoder", "c2.android.avc.encoder", "OMX.google.h264.encoder"),
            listOf("c2.android.avc.encoder", "OMX.rk.video_encoder.avc", "OMX.google.h264.encoder", "c2.qti.avc.encoder").sortedBy(AvcEncoder::software))
    }

    private val log = CopyOnWriteArrayList<String>()
    private val shared = FakeShardCamera()
    private var wanted = true
    private var broken = false
    private val camera = PanelCamera(shared, { wanted }, { log += "preview" }, {}, { size, send, _ ->
        log += "encoder ${size.width}x${size.height}"
        object : PictureEncoder {
            override fun encode(picture: CameraPicture, ptsUs: Long) {
                check(!broken) { "the codec died" }
                send(Picture(ByteArray(1), 1, true, ptsUs))
            }
            override fun close() { log += "closed" }
        }
    })

    /** Starts it and waits until it analyzes frames. */
    private fun on(send: (Picture) -> Boolean = { log += "sent"; false }, lost: () -> Unit = { log += "lost" }) {
        camera.start(921_600, send, lost)
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (shared.analyzer == null && System.nanoTime() < until) Thread.sleep(5)
    }

    @Test fun `the camera is held only while the call sends it`() {
        assertTrue(camera.ready)
        wanted = false
        assertFalse(camera.ready)
        wanted = true
        assertFalse(shared.isHeld)
        on()
        assertEquals(PanelCamera.FPS, shared.maxFps)
        shared.push(FakeCameraFrame.gray(64, 32))
        shared.push(FakeCameraFrame.gray(64, 32))
        assertEquals(listOf("encoder 64x32", "sent", "preview", "sent"), log)
        val analyzer = shared.analyzer!!
        camera.stop()
        assertFalse(shared.isHeld)
        assertEquals("closed", log.last())
        analyzer.analyze(FakeCameraFrame.gray(64, 32))
        assertEquals("a frame that comes late goes nowhere", "closed", log.last())
        camera.stop()
        assertEquals(1, log.count { it == "closed" })
    }

    @Test fun `a turned panel gets a new encoder, and a codec that dies says so once`() {
        on()
        shared.push(FakeCameraFrame.gray(64, 32))
        shared.push(FakeCameraFrame.gray(32, 64))
        assertEquals(listOf("encoder 64x32", "closed", "encoder 32x64"), log.filter { it.startsWith("enc") || it == "closed" })
        broken = true
        shared.push(FakeCameraFrame.gray(32, 64))
        shared.push(FakeCameraFrame.gray(32, 64))
        assertEquals(1, log.count { it == "lost" })
        camera.stop()
        assertFalse(shared.isHeld)
    }

    @Test fun `a camera that opens but won't start for the call is let go and lost`() {
        val lost = CountDownLatch(1)
        val released = CountDownLatch(1)
        val failing = object : ShardCamera by shared {
            override fun analyze(maxFps: Float, analyzer: CameraAnalyzer?) = throw IllegalStateException("disconnected")
            override fun release() { shared.release(); released.countDown() }
        }
        val camera = PanelCamera(failing, { true }, {}, {}, { _, _, _ -> error("no frame came") })
        camera.start(921_600, { false }, lost::countDown)
        assertTrue(lost.await(5, TimeUnit.SECONDS) && released.await(5, TimeUnit.SECONDS))
        assertFalse(shared.isHeld)
        camera.shutdown()
    }

    @Test fun `a camera that won't open is lost, not waited for`() {
        shared.available = false
        val lost = CountDownLatch(1)
        camera.start(921_600, { false }, lost::countDown)
        assertTrue(lost.await(5, TimeUnit.SECONDS))
        camera.shutdown()
    }
}
