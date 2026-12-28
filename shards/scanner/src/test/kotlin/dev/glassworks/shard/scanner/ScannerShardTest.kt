/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.scanner

import android.os.Looper
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.shard.Claim
import dev.glassworks.shard.testing.FakeCameraFrame
import dev.glassworks.shard.testing.FakeCameraPlane
import dev.glassworks.shard.testing.FakeShardContext
import dev.glassworks.shard.testing.cameraFrame
import dev.glassworks.shard.testing.claimHeld
import dev.glassworks.shard.testing.press
import dev.glassworks.shard.testing.runShard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScannerShardTest {
    private val panel = FakeShardContext(RuntimeEnvironment.getApplication(), id = "scanner")

    /** A camera's frame of [text]'s code, turned as a camera mounted at [rotation] sees it, its rows padded as cameras pad them. */
    private fun frame(text: String, format: BarcodeFormat, rotation: Int = 0): FakeCameraFrame {
        val w = 320
        val h = 240
        val code = MultiFormatWriter().encode(text, format, 200, 120)
        fun upright(x: Int, y: Int): Byte {
            val dark = x in 60 until 60 + code.width && y in 60 until 60 + code.height && code.get(x - 60, y - 60)
            return if (dark) 20 else 0xE0.toByte()
        }
        val across = if (rotation % 180 == 0) w else h
        val down = if (rotation % 180 == 0) h else w
        val stride = across + 16
        val bytes = ByteArray(stride * down - 16)
        for (y in 0 until down) for (x in 0 until across) {
            bytes[y * stride + x] = when (rotation) {
                0 -> upright(x, y)
                90 -> upright(w - 1 - y, x)
                180 -> upright(w - 1 - x, h - 1 - y)
                else -> upright(y, h - 1 - x)
            }
        }
        return FakeCameraFrame(across, down, listOf(FakeCameraPlane(ByteBuffer.wrap(bytes), stride, 1)), rotation)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun until(what: String, yes: () -> Boolean) {
        repeat(500) { idle(); if (yes()) return; Thread.sleep(10) }
        throw AssertionError("never $what")
    }

    private fun ScannerShard.scan() { panel.press(entities()[0] as ButtonEntity); idle() }
    private fun ScannerShard.code() = entities()[1].shownState()

    @Test fun `a product's barcode reaches Home Assistant, and the camera goes off`() = panel.runShard(ScannerShard()) { shard ->
        shard.scan()
        until("looking") { panel.camera.analyzer != null }
        panel.cameraFrame(shard)
        assertTrue("nothing to read yet", panel.sentEvents.isEmpty())
        panel.cameraFrame(shard, frame("4006381333931", BarcodeFormat.EAN_13))
        until("read") { panel.sentEvents.isNotEmpty() }
        assertEquals(listOf("shard_scanner_scanned" to "product"), panel.sentEvents)
        assertEquals("4006381333931", shard.code())
        until("off") { !panel.camera.isHeld }
        assertNull(panel.overlays.current)
        // And again.
        shard.scan()
        until("looking again") { panel.camera.analyzer != null }
        panel.cameraFrame(shard, frame("https://example.com", BarcodeFormat.QR_CODE))
        until("read again") { panel.sentEvents.size == 2 }
        assertEquals("shard_scanner_scanned" to "qr", panel.sentEvents[1])
    }

    @Test fun `it reads a code however the camera is mounted`() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val picture = Picture.of(frame("4006381333931", BarcodeFormat.EAN_13, rotation))
            assertEquals("$rotation", 320 to 240, picture.width to picture.height)
            assertEquals("$rotation", "4006381333931", CodeReader().read(picture)?.text)
        }
        assertNull(CodeReader().read(Picture.of(FakeCameraFrame.gray(320, 240))))
    }

    @Test fun `closing the card says so and lets go of the camera`() = panel.runShard(ScannerShard()) { shard ->
        shard.scan()
        until("looking") { panel.camera.analyzer != null }
        panel.overlays.current!!.dismiss()
        until("off") { !panel.camera.isHeld }
        assertEquals(listOf("shard_scanner_scanned" to "nothing"), panel.sentEvents)
        assertNull(shard.code())
    }

    @Test fun `hiding drops even a queued code and showing resumes the same scan`() = panel.runShard(ScannerShard()) { shard ->
        shard.scan()
        until("looking") { panel.camera.analyzer != null }
        val card = panel.overlays.current!!
        val view = card.view as ScanView
        val old = panel.camera.analyzer!!
        panel.cameraFrame(shard, frame("queued", BarcodeFormat.QR_CODE))
        view.onVisibilityAggregated(false)
        until("released") { !panel.camera.isHeld }
        assertTrue(panel.sentEvents.isEmpty())
        assertNull(shard.code())
        view.onVisibilityAggregated(true)
        view.onVisibilityAggregated(true)
        until("looking again") { panel.camera.analyzer != null }
        assertEquals(2, panel.camera.takes)
        assertEquals(1, panel.overlays.shown.size)
        assertEquals(60_000L, card.options.timeoutMs)
        old.analyze(frame("late", BarcodeFormat.QR_CODE))
        idle()
        assertTrue(panel.sentEvents.isEmpty())
        panel.cameraFrame(shard, frame("visible", BarcodeFormat.QR_CODE))
        until("read") { panel.sentEvents.isNotEmpty() }
        assertEquals("visible", shard.code())
        assertEquals(listOf("shard_scanner_scanned" to "qr"), panel.sentEvents)
        until("off") { !panel.camera.isHeld }
    }

    @Test fun `a scan that ends while hidden never reopens the camera`() = panel.runShard(ScannerShard()) { shard ->
        shard.scan()
        until("looking") { panel.camera.analyzer != null }
        val card = panel.overlays.current!!
        val view = card.view as ScanView
        view.onVisibilityAggregated(false)
        until("released") { !panel.camera.isHeld }
        card.dismiss()
        view.onVisibilityAggregated(true)
        idle()
        assertNull(view.onVisibility)
        assertEquals(1, panel.camera.takes)
        assertEquals(listOf("shard_scanner_scanned" to "nothing"), panel.sentEvents)
        assertNull(shard.code())
    }

    @Test fun `stopping a hidden scan abandons it silently`() {
        val shard = ScannerShard()
        lateinit var view: ScanView
        panel.runShard(shard) {
            shard.scan()
            until("looking") { panel.camera.analyzer != null }
            view = panel.overlays.current!!.view as ScanView
            view.onVisibilityAggregated(false)
        }
        view.onVisibilityAggregated(true)
        idle()
        assertTrue(panel.sentEvents.isEmpty())
        assertEquals(1, panel.camera.takes)
        assertTrue(!panel.camera.isHeld)
    }

    @Test fun `without a camera the card says why, and a second press opens no second card`() = panel.runShard(ScannerShard()) { shard ->
        panel.claimHeld(shard, Claim.Kind.CAMERA, true)
        shard.scan()
        shard.scan()
        assertEquals(1, panel.overlays.shown.size)
        val card = panel.overlays.current!!.view as android.view.ViewGroup
        until("told") { (card.getChildAt(1) as android.widget.TextView).text == "scanner.nocamera" }
    }

    @Test fun `with the privacy switch on it says so, and goes on when it's off again`() = panel.runShard(ScannerShard()) { shard ->
        shard.scan()
        until("looking") { panel.camera.analyzer != null }
        val line = (panel.overlays.current!!.view as android.view.ViewGroup).getChildAt(1) as android.widget.TextView
        until("ready") { line.text == "scanner.hold" }
        panel.claimHeld(shard, Claim.Kind.CAMERA, true)
        until("told") { line.text == "scanner.nocamera" }
        panel.claimHeld(shard, Claim.Kind.CAMERA, false)
        until("ready again") { line.text == "scanner.hold" }
    }

    @Test fun `a shard that stops during a scan says nothing more, and a late press starts nothing`() {
        val shard = ScannerShard()
        panel.runShard(shard) {
            shard.scan()
            until("looking") { panel.camera.analyzer != null }
            // Home Assistant's press, still on its way to the main thread when the shard stops.
            panel.press(shard.entities()[0] as ButtonEntity)
        }
        idle()
        assertTrue(panel.sentEvents.toString(), panel.sentEvents.isEmpty())
        assertEquals(1, panel.overlays.shown.size)
        assertNull(panel.overlays.current)
        assertTrue(!panel.camera.isHeld)
    }

    @Test fun `no camera behind a card the panel doesn't show`() {
        // As a panel during Do Not Disturb: the card waits, unseen.
        val hidden = object : dev.glassworks.shard.OverlayHost by panel.overlays {
            override fun show(view: android.view.View, options: dev.glassworks.shard.OverlayOptions): dev.glassworks.shard.Overlay {
                val card = panel.overlays.show(view, options)
                return object : dev.glassworks.shard.Overlay by card { override val isShowing = false }
            }
        }
        val quiet = object : dev.glassworks.shard.ShardContext by panel { override val overlays get() = hidden }
        val shard = ScannerShard()
        shard.start(quiet)
        shard.scan()
        until("ended") { panel.sentEvents == listOf("shard_scanner_scanned" to "nothing") }
        assertEquals(0, panel.camera.takes)
        shard.stop()
    }
}
