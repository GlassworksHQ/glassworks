/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import dev.glassworks.engine.vitro.ui.ImageBody
import dev.glassworks.engine.vitro.ui.ViewBackdropController
import dev.glassworks.engine.vitro.ui.ViewBackgroundDrawable
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroView
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Page image backgrounds decode sharp in full color within area and intermediate-decode limits, size scrolling
 * backgrounds against their painting surface, refresh on resize/rotation/density changes without flashing, and
 * preserve URL-SVG intrinsic repeat periods (#4153).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SharpBackdropTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var server: HttpServer? = null

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
        VitroImageCache.clear()
    }

    private fun withDisplay(w: Int, h: Int, density: Float = 1f, block: () -> Unit) {
        val dm = activity.resources.displayMetrics
        val oldW = dm.widthPixels
        val oldH = dm.heightPixels
        val oldD = dm.density
        dm.widthPixels = w
        dm.heightPixels = h
        dm.density = density
        try {
            block()
        } finally {
            dm.widthPixels = oldW
            dm.heightPixels = oldH
            dm.density = oldD
        }
    }

    private fun softPhotoJpeg(w: Int, h: Int, topColor: Int, bottomColor: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), topColor, bottomColor, Shader.TileMode.CLAMP)
        }
        Canvas(bmp).drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    private fun translucentPng(w: Int, h: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.argb(128, 30, 120, 200)) }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun drainMain(until: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!until() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (!until()) Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun tallTransparentBackdropBoundsIntermediateDecodeAndResultArea() {
        val prevLimit = ImageBody.largestRead
        try {
            ImageBody.largestRead = 12L * 1024 * 1024
            // 2560x3840 transparent PNG at sample=1 would be 37.5 MiB; fittedSampleOf must step to sample=2 (9.375 MiB).
            val sample = ImageBody.fittedSampleOf(2560, 3840, 2048, rawBpp = 4)
            assertEquals(2, sample)
            val peakBytes = (2560L / sample) * (3840L / sample) * 4L
            assertTrue("peak intermediate ($peakBytes B) must fit within largestRead", peakBytes <= ImageBody.largestRead)

            // Area limit caps a 2:3 cover decode on 1440x720 to <= 6.0 MiB ARGB_8888 (1024x1536), not 10.7 MiB (1365x2048).
            val target = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Cover, 1440, 720, 1.5f, 1440)
            val box = target.box!!
            assertEquals(1536, box.longSide(2560, 3840))
            val png = translucentPng(2560, 3840)
            val decoded = ImageBody.decodeBytes(png, fullColor = true, maxDim = target.maxDim, box = box)!!
            assertEquals(1024, decoded.width)
            assertEquals(1536, decoded.height)
            assertEquals(Bitmap.Config.ARGB_8888, decoded.config)
            assertTrue("result fits in half the backdrop budget", decoded.allocationByteCount <= VitroImageCache.MAX_BACKDROP_BYTES / 2)
        } finally {
            ImageBody.largestRead = prevLimit
        }
    }

    @Test
    fun largePhotoBackdropDecodesSharpInFullColorAndBoundsCache() = withDisplay(1280, 800, 1f) {
        val photos = listOf(
            softPhotoJpeg(1920, 1200, 0xFF103060.toInt(), 0xFF90C8F0.toInt()),
            softPhotoJpeg(1920, 1200, 0xFF204820.toInt(), 0xFFB8E090.toInt()),
            softPhotoJpeg(1920, 1200, 0xFF581838.toInt(), 0xFFF0A880.toInt()),
        )
        val coverWide = softPhotoJpeg(1920, 1080, 0xFF122848.toInt(), 0xFF6090C0.toInt())
        val hits = Array(3) { AtomicInteger() }
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            for (i in 0..2) {
                createContext("/local/wall-$i.jpg") { ex ->
                    hits[i].incrementAndGet()
                    ex.responseHeaders.add("Content-Type", "image/jpeg")
                    ex.sendResponseHeaders(200, photos[i].size.toLong())
                    ex.responseBody.use { it.write(photos[i]) }
                }
            }
            createContext("/local/wide.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, coverWide.size.toLong())
                ex.responseBody.use { it.write(coverWide) }
            }
            start()
        }
        server = srv
        val vv = VitroView(activity, EntityStore(), Color.BLACK).apply {
            useTestSession(haBase = "http://127.0.0.1:${srv.address.port}")
        }
        val dash = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views": [
                        {"title": "V0", "path": "v0", "background": {"image": "/local/wall-0.jpg", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "0"}]},
                        {"title": "V1", "path": "v1", "background": {"image": "/local/wall-1.jpg", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "1"}]},
                        {"title": "V2", "path": "v2", "background": {"image": "/local/wall-2.jpg", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "2"}]},
                        {"title": "Wide", "path": "wide", "background": {"image": "/local/wide.jpg", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "W"}]}
                    ]
                }""",
            ),
        )
        vv.setDashboard(dash, "v0")
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)

        // Three 16:10 1280x800 ARGB_8888 views (3.91 MiB each = 11.72 MiB) all fit in 12 MiB and switch synchronously.
        val bitmaps = ArrayList<Bitmap>(3)
        for (i in 0..2) {
            if (i > 0) vv.openViewAsTab("v$i")
            drainMain { vv.backdropController.activeImageDrawableForTests != null && vv.backdropController.activeImageDrawableForTests!!.bitmap !in bitmaps }
            val bmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
            assertEquals(1280, bmp.width)
            assertEquals(800, bmp.height)
            assertEquals("backgrounds stay full color ARGB_8888", Bitmap.Config.ARGB_8888, bmp.config)
            bitmaps += bmp
        }
        assertEquals(3, VitroImageCache.backdropCountForTests())
        assertTrue(VitroImageCache.backdropBytesForTests() <= VitroImageCache.MAX_BACKDROP_BYTES)
        for (i in listOf(0, 1, 2, 0)) {
            vv.openViewAsTab("v$i")
            assertSame(bitmaps[i], vv.backdropController.activeImageDrawableForTests?.bitmap)
        }
        shadowOf(Looper.getMainLooper()).idle()
        for (i in 0..2) assertEquals(1, hits[i].get())

        // 16:9 1920x1080 cover on 1280x800 decodes at 1472x828 ARGB_8888 (4.65 MiB) and stays within 12 MiB total.
        vv.openViewAsTab("wide")
        drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 1472 }
        val wideBmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
        assertEquals(1472, wideBmp.width)
        assertEquals(828, wideBmp.height)
        assertEquals(Bitmap.Config.ARGB_8888, wideBmp.config)
        assertTrue(VitroImageCache.backdropBytesForTests() <= VitroImageCache.MAX_BACKDROP_BYTES)
    }

    @Test
    fun scrollingBackdropUsesContentSurfaceAndNeverShrinksBelowMain() = withDisplay(1280, 800, 1f) {
        val sq = softPhotoJpeg(1200, 1200, 0xFF305070.toInt(), 0xFF90B0D0.toInt())
        val wide = softPhotoJpeg(1920, 1080, 0xFF204060.toInt(), 0xFF80C0E0.toInt())
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/sq.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, sq.size.toLong())
                ex.responseBody.use { it.write(sq) }
            }
            createContext("/local/long-cover.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
            }
            start()
        }
        server = srv
        val vv = VitroView(activity, EntityStore(), Color.BLACK).apply {
            useTestSession(haBase = "http://127.0.0.1:${srv.address.port}")
        }
        val manyCards = (1..24).joinToString(",") { """{"type":"markdown","content":"Line $it\n\nMore text for a tall scrolling view."}""" }
        val dash = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views": [
                        {"title": "Pct", "path": "pct", "background": "0 0 / auto 25% no-repeat scroll url('/local/sq.jpg')", "cards": [$manyCards]},
                        {"title": "Cov", "path": "cov", "background": {"image": "/local/long-cover.jpg", "size": "cover", "attachment": "scroll"}, "cards": [$manyCards]}
                    ]
                }""",
            ),
        )
        vv.setDashboard(dash, "pct")
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        val scrollPct = (vv.viewCache[0] as ScrollView).getChildAt(0)
        // Simulate a 2400 px tall scrolling surface.
        scrollPct.layout(0, 0, 1280, 2400)
        drainMain { vv.backdropController.activeImageDrawableForTests != null }
        val pctDrawable = vv.backdropController.activeImageDrawableForTests!!
        // Must stay at full 1200x1200 (never degraded to 256x256) and paint 25% of 2400 = 600x600.
        assertEquals(1200, pctDrawable.bitmap.width)
        assertEquals(1200, pctDrawable.bitmap.height)
        pctDrawable.bounds = Rect(0, 0, 1280, 2400)
        assertEquals(600f, pctDrawable.drawnRectForTests.width(), 0.5f)
        assertEquals(600f, pctDrawable.drawnRectForTests.height(), 0.5f)

        // Long scrolling cover upgrades cleanly once the tall surface is laid out, bounded by MAX_BACKDROP_PIXELS.
        vv.openViewAsTab("cov")
        val scrollCov = (vv.viewCache[1] as ScrollView).getChildAt(0)
        drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 960 }
        scrollCov.layout(0, 0, 1280, 2400)
        drainMain { (vv.backdropController.activeImageDrawableForTests?.bitmap?.width ?: 0) > 960 }
        val covBmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
        assertEquals(1664, covBmp.width)
        assertEquals(936, covBmp.height)
    }

    @Test
    fun resizeRotationAndDensityChangeRefreshTargetWithoutFlashing() = withDisplay(800, 1280, 1f) {
        val photo = softPhotoJpeg(1600, 1600, 0xFF183050.toInt(), 0xFF88B8E0.toInt())
        val hits = AtomicInteger()
        val secondStarted = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = workers
            createContext("/local/rot.jpg") { ex ->
                if (hits.incrementAndGet() == 2) {
                    secondStarted.countDown()
                    releaseSecond.await(10, TimeUnit.SECONDS)
                }
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, photo.size.toLong())
                ex.responseBody.use { it.write(photo) }
            }
            start()
        }
        server = srv
        try {
            val vv = VitroView(activity, EntityStore(), Color.BLACK).apply {
                useTestSession(haBase = "http://127.0.0.1:${srv.address.port}")
            }
            val dash = LovelaceParser.parseDashboard(
                JSONObject(
                    """{
                        "views": [
                            {"title": "R", "path": "r", "background": "0 0 / 80% auto no-repeat fixed url('/local/rot.jpg')", "cards": [{"type": "markdown", "content": "R"}]}
                        ]
                    }""",
                ),
            )
            vv.setDashboard(dash, "r")
            vv.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 800, 1280)
            drainMain { vv.backdropController.activeImageDrawableForTests != null }
            val firstBmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
            assertEquals("portrait 80% of 800 = 640 <= cap/2 uses 800x800", 800, firstBmp.width)
            assertEquals(1, hits.get())

            // Rotate to 1280x800 (80% of 1280 = 1024 > 800): keeps firstBmp visible while 1024x1024 loads.
            activity.resources.displayMetrics.widthPixels = 1280
            activity.resources.displayMetrics.heightPixels = 800
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            vv.viewportChanged()
            assertTrue("replacement fetch started", secondStarted.await(5, TimeUnit.SECONDS))
            assertSame("current picture must remain on screen while replacement loads", firstBmp, vv.backdropController.activeImageDrawableForTests?.bitmap)
            releaseSecond.countDown()

            drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 1024 }
            val rotatedDrawable = vv.backdropController.activeImageDrawableForTests!!
            assertEquals(1024, rotatedDrawable.bitmap.width)
            assertEquals(1024, rotatedDrawable.bitmap.height)
            rotatedDrawable.bounds = Rect(0, 0, 1280, 800)
            assertEquals(1024f, rotatedDrawable.drawnRectForTests.width(), 0.5f)
            assertEquals(2, hits.get())

            // Rotating back to 800x1280 needs <= 960, which the 1024 bitmap already satisfies -> zero reload.
            activity.resources.displayMetrics.widthPixels = 800
            activity.resources.displayMetrics.heightPixels = 1280
            vv.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 800, 1280)
            vv.viewportChanged()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("no reload when current bitmap is already sharp enough", 2, hits.get())

            // Density change updates drawable dp without reloading.
            activity.resources.displayMetrics.density = 1.5f
            vv.viewportChanged()
            assertEquals(1.5f, vv.backdropController.activeImageDrawableForTests!!.dp, 0.001f)
            assertEquals(2, hits.get())
        } finally {
            releaseSecond.countDown()
            workers.shutdownNow()
        }
    }

    @Test
    fun urlSvgBackdropPreservesIntrinsicAspectAndRepeatPeriod() = withDisplay(1440, 720, 1f) {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="300" height="200" viewBox="0 0 300 200"><rect width="300" height="200" fill="#224466"/></svg>""".toByteArray()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/tile.svg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/svg+xml")
                ex.sendResponseHeaders(200, svg.size.toLong())
                ex.responseBody.use { it.write(svg) }
            }
            start()
        }
        server = srv
        val vv = VitroView(activity, EntityStore(), Color.BLACK).apply {
            useTestSession(haBase = "http://127.0.0.1:${srv.address.port}")
        }
        val dash = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views": [
                        {"title": "Svg", "path": "svg", "background": "0 0 / 8px auto repeat fixed url('/local/tile.svg')", "cards": [{"type": "markdown", "content": "S"}]}
                    ]
                }""",
            ),
        )
        vv.setDashboard(dash, "svg")
        vv.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1440, 720)
        drainMain { vv.backdropController.activeImageDrawableForTests != null }
        val drawable = vv.backdropController.activeImageDrawableForTests!!
        drawable.bounds = Rect(0, 0, 1440, 720)
        // Small explicit tile stays high-res (1440x960) and preserves CSS 3:2 repeat period: 8 x 5.333 px, not 8 x 5.
        assertEquals(1440, drawable.bitmap.width)
        assertEquals(960, drawable.bitmap.height)
        assertEquals(8f, drawable.drawnRectForTests.width(), 0.01f)
        assertEquals(8f * 2f / 3f, drawable.drawnRectForTests.height(), 0.01f)
    }

    @Test
    fun drawableGuardsRecycledBitmapAcrossConstructionBoundsAndDraw() {
        val out = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val style = ViewImageBackground("x", fallbackColor = Color.BLUE, size = ViewImageBackground.Size.Cover, repeatX = true, repeatY = true)

        // Recycle after construction, then resize and draw.
        val live = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val drawable = ViewBackgroundDrawable(live, style, dp = 1f)
        live.recycle()
        drawable.bounds = Rect(0, 0, 32, 32)
        drawable.draw(Canvas(out))
        assertEquals(Color.BLUE, out.getPixel(16, 16))

        // Already recycled before construction (repeating shader must not throw).
        val dead = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { recycle() }
        val deadDrawable = ViewBackgroundDrawable(dead, style, dp = 1f)
        deadDrawable.bounds = Rect(0, 0, 32, 32)
        deadDrawable.draw(Canvas(out))
        assertNotNull(deadDrawable)
        assertEquals(Color.BLUE, out.getPixel(16, 16))
    }

    @Test
    fun backdropTargetSizesEachBackgroundModeAndNeverShrinksBelowMain() {
        val cover = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Cover, 1280, 800, 1f, 1280)
        assertEquals("16:9 covers 1280x800 at 1:1", 1472, cover.box!!.longSide(1920, 1080))
        assertEquals("16:10 covers 1280x800 exact", 1280, cover.box.longSide(1920, 1200))
        assertEquals("4K covers 1280x800 at 1:1", 1472, cover.box.longSide(3840, 2160))
        assertEquals("never larger than the picture", 800, cover.box.longSide(800, 600))

        val contain = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Contain, 1280, 800, 1f, 1280)
        assertEquals(1280, contain.box!!.longSide(1920, 1080))
        assertEquals(832, contain.box.longSide(1080, 1920))

        val auto = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Auto, 1280, 800, 1f, 1280)
        assertEquals("small tile stays natural size", 48, auto.box!!.longSide(28, 48))
        assertEquals("large photo caps at display long side", 1280, auto.box.longSide(1920, 1080))

        // Unknown surface (scrolling before layout) and small explicit sizes (<= cap/2) keep main's default decode.
        val unlaid = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Cover, 0, 0, 1f, 1280)
        assertEquals(1280, unlaid.maxDim)
        assertNull(unlaid.box)

        val explicitSmall = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Px(28f), ViewImageBackground.Length.Px(48f)),
            1280, 800, 1.5f, 1280,
        )
        assertEquals(1280, explicitSmall.maxDim)
        assertNull(explicitSmall.box)

        val explicitPxAt1x = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Px(480f), null),
            1280, 800, 1f, 1280,
        )
        assertNull(explicitPxAt1x.box)
        val explicitPxAt2x = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Px(480f), null),
            1280, 800, 2f, 1280,
        )
        assertEquals(960, explicitPxAt2x.box!!.longSide(1600, 1600))

        val explicitLargeW = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Percent(0.8f), null),
            1280, 800, 1f, 1280,
        )
        assertEquals(1280, explicitLargeW.maxDim)
        assertEquals(1024, explicitLargeW.box!!.longSide(1920, 1080))

        val explicitLargeH = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(null, ViewImageBackground.Length.Percent(0.35f)),
            1280, 2400, 1f, 1280,
        )
        assertEquals(1280, explicitLargeH.maxDim)
        assertEquals(1280, explicitLargeH.box!!.longSide(1920, 1080))
    }
}
