/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import android.view.View
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.PictureHeaderFooterView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.CRC32

/**
 * Image URLs HA's `img` draws that Vitro's loader drew at 0 px (#1783): a picture over the loader's in-memory cap, which
 * HA shows as any other, and a URL with whitespace around it, which the browser trims from `src`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageUrlLoadTest {
    private val pendingBefore = VitroCardContext.pendingImageLoads.get()
    private val requests = CopyOnWriteArrayList<String>()

    /** A real 40 x 20 PNG, and the same picture padded past the in-memory cap with a chunk decoders skip. */
    private val small = png(40, 20)
    private val oversized = padded(small, VitroCardContext.MAX_IMAGE_BYTES + (1 shl 20))

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            requests += path
            val body = if (path.contains("oversized")) oversized else small
            // `chunked` answers with no Content-Length (0 in HttpServer), as a streamed file does.
            ex.sendResponseHeaders(200, if (path.contains("chunked")) 0 else body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"

    @After fun stop() {
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        server.stop(0)
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = base, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, showToast = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun load(url: String): Bitmap? {
        var got: Bitmap? = null
        var done = false
        ctx().loadImage(url) { got = it; done = true }
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertTrue("the load finished", done)
        return got
    }

    @Test fun aPictureOverTheInMemoryCapIsDrawnAsHaShowsIt() {
        // HA's img shows a picture of any size; Vitro refused one over 12 MiB and its card drew it at 0 px.
        val bmp = load("/local/plan.oversized.png")
        assertNotNull("drawn", bmp)
        assertEquals(40, bmp!!.width)
        assertEquals(20, bmp.height)
    }

    @Test fun aPictureOverTheCapWithNoDeclaredLengthIsDrawnToo() {
        val bmp = load("/local/plan.oversized.chunked.png")
        assertNotNull("drawn", bmp)
        assertEquals(40, bmp!!.width)
    }

    @Test fun aSmallPictureWithNoDeclaredLengthIsReadInMemory() {
        val bmp = load("/local/banner.chunked.png")
        assertNotNull("drawn", bmp)
        assertEquals(40, bmp!!.width)
    }

    @Test fun aPictureOverTheCapLeavesNoFileBehind() {
        load("/local/plan.oversized.png")
        val left = activity.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("vitro-image") }
        assertTrue("spooled pictures are deleted once decoded: $left", left.isEmpty())
    }

    @Test fun aPictureFarPastAnyCapIsStillRefused() {
        // The spool has its own cap: a body past it is never written out in full.
        assertNull(VitroCardContext.decodeImageBody(java.io.ByteArrayInputStream(oversized), expected = -1L, spoolDir = activity.cacheDir, max = 1 shl 10, spoolMax = 1L shl 20, fullColor = false))
    }

    @Test fun anImageUrlIsTrimmedAsTheBrowserTrimsSrc() {
        // The browser strips ASCII whitespace around `src` (and tabs and newlines in it); HA's hassUrl keeps it.
        // java.net.URL already drops what's around the URL: what's in it (a YAML block scalar's newline) it keeps.
        val bmp = load("/local/banner.png \t\n")
        assertNotNull("drawn", bmp)
        val split = load("/local/ban\nner.png")
        assertNotNull("a newline in the URL is dropped, as the browser drops it", split)
        val tabbed = load("/local/ban\tner\r.png")
        assertNotNull("a tab or a carriage return in it too", tabbed)
        // One fetch: the three are one URL to the browser, so one picture in the cache.
        assertEquals(listOf("/local/banner.png"), requests.toList())
    }

    @Test fun aPictureHeaderWhoseUrlEndsInWhitespaceTakesItsImagesShape() {
        val pic = PictureHeaderFooterView(ctx(), JSONObject("""{"type": "picture", "image": "/local/banner.png  "}"""))
        activity.setContentView(pic)
        shadowOf(Looper.getMainLooper()).idle()
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        val w = (400 * activity.resources.displayMetrics.density).toInt()
        pic.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals("the image's own shape, 2:1, not 0 px", w / 2, pic.measuredHeight)
    }

    private companion object {
        fun chunk(kind: String, data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            fun int(v: Int) = out.write(byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte()))
            int(data.size)
            val k = kind.toByteArray(Charsets.US_ASCII)
            out.write(k)
            out.write(data)
            int(CRC32().apply { update(k); update(data) }.value.toInt())
            return out.toByteArray()
        }

        /** An 8-bit RGB PNG of [w] x [h], one color. */
        fun png(w: Int, h: Int): ByteArray {
            val ihdr = java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(2).put(0).put(0).put(0).array()
            val raw = ByteArrayOutputStream()
            repeat(h) { raw.write(0); repeat(w) { raw.write(byteArrayOf(0x40, 0x80.toByte(), 0xC0.toByte())) } }
            val z = ByteArrayOutputStream().also { o -> java.util.zip.DeflaterOutputStream(o).use { it.write(raw.toByteArray()) } }
            return byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10) +
                chunk("IHDR", ihdr) + chunk("IDAT", z.toByteArray()) + chunk("IEND", ByteArray(0))
        }

        /**
         * [png] at [size] bytes: a private ancillary chunk (`vtPd`, which decoders skip) of zeros before its IEND, as the
         * parity fixtures' `*.oversized.png` (tools/vitro-parity/fakehome.py).
         */
        fun padded(png: ByteArray, size: Int): ByteArray {
            val iend = png.size - 12
            val pad = size - png.size - 12
            return png.copyOfRange(0, iend) + chunk("vtPd", ByteArray(pad)) + png.copyOfRange(iend, png.size)
        }
    }
}
