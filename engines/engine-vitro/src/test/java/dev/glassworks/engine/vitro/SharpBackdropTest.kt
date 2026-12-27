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
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.DataImageLoader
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

    private fun flushDebounce() {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ViewBackdropController.RESIZE_DEBOUNCE_MS))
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
            val box = target.box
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

        // Long scrolling cover upgrades cleanly once the tall surface settles (250 ms debounce), bounded by MAX_BACKDROP_PIXELS.
        vv.openViewAsTab("cov")
        val scrollCov = (vv.viewCache[1] as ScrollView).getChildAt(0)
        drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 960 }
        scrollCov.layout(0, 0, 1280, 2400)
        flushDebounce()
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

            // Rotate to 1280x800 (80% of 1280 = 1024 > 800): keeps firstBmp visible while 1024x1024 loads after debounce.
            activity.resources.displayMetrics.widthPixels = 1280
            activity.resources.displayMetrics.heightPixels = 800
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            vv.viewportChanged()
            flushDebounce()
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
            flushDebounce()
            assertEquals("no reload when current bitmap is already sharp enough", 2, hits.get())

            // Density change updates drawable dp immediately and without reloading.
            activity.resources.displayMetrics.density = 1.5f
            vv.viewportChanged()
            assertEquals(1.5f, vv.backdropController.activeImageDrawableForTests!!.dp, 0.001f)
            flushDebounce()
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
        assertEquals("16:9 covers 1280x800 at 1:1", 1472, cover.box.longSide(1920, 1080))
        assertEquals("16:10 covers 1280x800 exact", 1280, cover.box.longSide(1920, 1200))
        assertEquals("4K covers 1280x800 at 1:1", 1472, cover.box.longSide(3840, 2160))
        assertEquals("never larger than the picture", 800, cover.box.longSide(800, 600))

        val contain = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Contain, 1280, 800, 1f, 1280)
        assertEquals(1280, contain.box.longSide(1920, 1080))
        assertEquals(832, contain.box.longSide(1080, 1920))

        val auto = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Auto, 1280, 800, 1f, 1280)
        assertEquals("small tile stays natural size", 48, auto.box.longSide(28, 48))
        assertEquals("large photo caps at display long side", 1280, auto.box.longSide(1920, 1080))

        // Unknown surface (scrolling before layout) and small explicit sizes (<= cap/2) keep main's ordinary decode while carrying MAX_BACKDROP_PIXELS.
        val unlaid = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Cover, 0, 0, 1f, 1280)
        assertEquals(1280, unlaid.maxDim)
        assertEquals(0, unlaid.box.width)
        assertEquals(ViewBackdropController.MAX_BACKDROP_PIXELS, unlaid.box.maxPixels)

        val explicitSmall = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Px(28f), ViewImageBackground.Length.Px(48f)),
            1280, 800, 1.5f, 1280,
        )
        assertEquals(1280, explicitSmall.maxDim)
        assertEquals(0, explicitSmall.box.width)
        assertEquals(ViewBackdropController.MAX_BACKDROP_PIXELS, explicitSmall.box.maxPixels)

        val explicitPxAt1x = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Px(480f), null),
            1280, 800, 1f, 1280,
        )
        assertEquals(0, explicitPxAt1x.box.width)
        val explicitPxAt2x = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Px(480f), null),
            1280, 800, 2f, 1280,
        )
        assertEquals(960, explicitPxAt2x.box.longSide(1600, 1600))

        val explicitLargeW = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Percent(0.8f), null),
            1280, 800, 1f, 1280,
        )
        assertEquals(1280, explicitLargeW.maxDim)
        assertEquals(1024, explicitLargeW.box.longSide(1920, 1080))

        val explicitLargeH = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(null, ViewImageBackground.Length.Percent(0.35f)),
            1280, 2400, 1f, 1280,
        )
        assertEquals(1280, explicitLargeH.maxDim)
        assertEquals(1280, explicitLargeH.box.longSide(1920, 1080))
    }

    @Test
    fun squareBackdropAreaLimitHoldsOnCoverUnlaidAndSmallExplicitPaths() {
        val prevLimit = ImageBody.largestRead
        val squarePng = translucentPng(2048, 2048)
        val tinyTile = translucentPng(28, 48)
        val maxBytes = VitroImageCache.MAX_BACKDROP_BYTES / 2
        try {
            // 1 GB panel (12 MiB largestRead): 2048x2048 PNG on 1920x1200 (maxDim=2048) must NOT decode to 16 MiB on any path.
            ImageBody.largestRead = 12L * 1024 * 1024
            val cover = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Cover, 1920, 1200, 1f, 2048)
            val coverBmp = ImageBody.decodeBytes(squarePng, fullColor = true, maxDim = cover.maxDim, box = cover.box)!!
            assertEquals(1024, coverBmp.width)
            assertEquals(1024, coverBmp.height)
            assertTrue("cover 1 GB bytes (${coverBmp.allocationByteCount}) <= 6 MiB", coverBmp.allocationByteCount <= maxBytes)

            val unlaid = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Cover, 0, 0, 1f, 2048)
            val unlaidBmp = ImageBody.decodeBytes(squarePng, fullColor = true, maxDim = unlaid.maxDim, box = unlaid.box)!!
            assertEquals(1024, unlaidBmp.width)
            assertEquals(1024, unlaidBmp.height)
            assertTrue("unlaid bytes (${unlaidBmp.allocationByteCount}) <= 6 MiB", unlaidBmp.allocationByteCount <= maxBytes)

            val smallExplicit = ViewBackdropController.backdropTarget(
                ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Px(8f), null),
                1920, 1200, 1f, 2048,
            )
            val explicitHugeBmp = ImageBody.decodeBytes(squarePng, fullColor = true, maxDim = smallExplicit.maxDim, box = smallExplicit.box)!!
            assertEquals(1024, explicitHugeBmp.width)
            assertTrue("small explicit huge PNG bytes (${explicitHugeBmp.allocationByteCount}) <= 6 MiB", explicitHugeBmp.allocationByteCount <= maxBytes)

            val explicitTinyBmp = ImageBody.decodeBytes(tinyTile, fullColor = true, maxDim = smallExplicit.maxDim, box = smallExplicit.box)!!
            assertEquals(28, explicitTinyBmp.width)
            assertEquals(48, explicitTinyBmp.height)

            // 2 GB panel (18 MiB largestRead): cover can decode up to 1216x1216 (5.64 MiB <= 6 MiB).
            ImageBody.largestRead = 18L * 1024 * 1024
            val cover2g = ImageBody.decodeBytes(squarePng, fullColor = true, maxDim = cover.maxDim, box = cover.box)!!
            assertEquals(1216, cover2g.width)
            assertEquals(1216, cover2g.height)
            assertTrue("cover 2 GB bytes (${cover2g.allocationByteCount}) <= 6 MiB", cover2g.allocationByteCount <= maxBytes)
        } finally {
            ImageBody.largestRead = prevLimit
        }
    }

    @Test
    fun growingScrollPageDeduplicatesDownloadsBySteppedDecodeSizeAndSerializesLoads() = withDisplay(1280, 800, 1f) {
        val wide = softPhotoJpeg(1920, 1080, 0xFF143058.toInt(), 0xFF70A8D8.toInt())
        val hits = AtomicInteger()
        val inFlight = AtomicInteger()
        val maxConcurrent = AtomicInteger()
        val holdNext = java.util.concurrent.atomic.AtomicBoolean(false)
        val secondStarted = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(4)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = workers
            createContext("/local/grow.jpg") { ex ->
                val cur = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, ::maxOf)
                try {
                    hits.incrementAndGet()
                    if (holdNext.compareAndSet(true, false)) {
                        secondStarted.countDown()
                        releaseSecond.await(10, TimeUnit.SECONDS)
                    }
                    ex.responseHeaders.add("Content-Type", "image/jpeg")
                    ex.sendResponseHeaders(200, wide.size.toLong())
                    ex.responseBody.use { it.write(wide) }
                } finally {
                    inFlight.decrementAndGet()
                }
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
                            {"title": "G", "path": "g", "background": {"image": "/local/grow.jpg", "size": "cover", "attachment": "scroll"}, "cards": [{"type": "markdown", "content": "G"}]}
                        ]
                    }""",
                ),
            )
            vv.setDashboard(dash, "g")
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            drainMain { vv.backdropController.activeImageDrawableForTests != null }
            val scroll = (vv.viewCache[0] as ScrollView).getChildAt(0)
            scroll.layout(0, 0, 1280, 800)
            flushDebounce()
            drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 1472 }
            val afterInitial = hits.get()

            // Small growth within the same 64-px step (800 -> 801 -> 802 -> 810 all want 1472) starts zero downloads.
            for (h in listOf(801, 802, 810)) {
                scroll.layout(0, 0, 1280, h)
            }
            flushDebounce()
            assertEquals("same 64-px step must not download again", afterInitial, hits.get())

            // Rapid growth across multiple steps debounces into a single download for the settled height (1200 -> 1664).
            val beforeGrow = hits.get()
            maxConcurrent.set(0)
            holdNext.set(true)
            for (h in listOf(900, 901, 902, 1200)) {
                scroll.layout(0, 0, 1280, h)
            }
            flushDebounce()
            assertTrue("single settled upgrade download started", secondStarted.await(5, TimeUnit.SECONDS))
            assertEquals("at most one load running while page grows", 1, maxConcurrent.get())
            assertEquals("debounced growth starts exactly one download", beforeGrow + 1, hits.get())
            releaseSecond.countDown()
            drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 1664 }
            assertEquals(1664, vv.backdropController.activeImageDrawableForTests!!.bitmap.width)
            assertEquals(beforeGrow + 1, hits.get())
        } finally {
            releaseSecond.countDown()
            workers.shutdownNow()
        }
    }

    @Test
    fun densityChangeAppliesImmediatelyAndResizeMatchesOrdinaryDecodeRule() = withDisplay(800, 800, 1f) {
        val sq = softPhotoJpeg(1600, 1600, 0xFF203860.toInt(), 0xFF90B8E0.toInt())
        val wide = softPhotoJpeg(1920, 1080, 0xFF284820.toInt(), 0xFF98D088.toInt())
        val hitsSq = AtomicInteger()
        val secondStarted = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = workers
            createContext("/local/dp.jpg") { ex ->
                if (hitsSq.incrementAndGet() == 2) {
                    secondStarted.countDown()
                    releaseSecond.await(10, TimeUnit.SECONDS)
                }
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, sq.size.toLong())
                ex.responseBody.use { it.write(sq) }
            }
            createContext("/local/ord.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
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
                            {"title": "Dp", "path": "dp", "background": "0 0 / 480px auto no-repeat fixed url('/local/dp.jpg')", "cards": [{"type": "markdown", "content": "D"}]},
                            {"title": "Ord", "path": "ord", "background": "0 0 / 768px auto no-repeat fixed url('/local/ord.jpg')", "cards": [{"type": "markdown", "content": "O"}]}
                        ]
                    }""",
                ),
            )
            // 1. Density 1f -> 2f on 1280x800: drawable.dp updates immediately while sharper 960x960 copy is still loading.
            activity.resources.displayMetrics.widthPixels = 1280
            activity.resources.displayMetrics.heightPixels = 800
            vv.setDashboard(dash, "dp")
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 800 }
            assertEquals(1f, vv.backdropController.activeImageDrawableForTests!!.dp, 0.001f)

            activity.resources.displayMetrics.density = 2f
            vv.viewportChanged()
            assertEquals("density must apply to shown drawable immediately", 2f, vv.backdropController.activeImageDrawableForTests!!.dp, 0.001f)
            flushDebounce()
            assertTrue("sharper copy for new density started", secondStarted.await(5, TimeUnit.SECONDS))
            releaseSecond.countDown()
            drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 960 }
            assertEquals(2f, vv.backdropController.activeImageDrawableForTests!!.dp, 0.001f)

            // 2. Resize from 800x800 (768px explicit decodes 768x432) to 1280x800 (ordinary rule decodes 960x540):
            //    must NOT keep 768; must upgrade to 960 like a fresh load.
            activity.resources.displayMetrics.density = 1f
            activity.resources.displayMetrics.widthPixels = 800
            activity.resources.displayMetrics.heightPixels = 800
            vv.openViewAsTab("ord")
            vv.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 800, 800)
            drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 768 }
            assertEquals(768, vv.backdropController.activeImageDrawableForTests!!.bitmap.width)

            activity.resources.displayMetrics.widthPixels = 1280
            activity.resources.displayMetrics.heightPixels = 800
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            vv.viewportChanged()
            flushDebounce()
            drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 960 }
            assertEquals(960, vv.backdropController.activeImageDrawableForTests!!.bitmap.width)
        } finally {
            releaseSecond.countDown()
            workers.shutdownNow()
        }
    }

    @Test
    fun threeWidePagesFitOnTwoGigPanelsWhileOneGigStaysAtTwelveMib() = withDisplay(1280, 800, 1f) {
        val photos = listOf(
            softPhotoJpeg(1920, 1080, 0xFF102850.toInt(), 0xFF6098D0.toInt()),
            softPhotoJpeg(1920, 1080, 0xFF184828.toInt(), 0xFF80C888.toInt()),
            softPhotoJpeg(1920, 1080, 0xFF501830.toInt(), 0xFFD88898.toInt()),
        )
        val hits = Array(3) { AtomicInteger() }
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            for (i in 0..2) {
                createContext("/local/w16x9-$i.jpg") { ex ->
                    hits[i].incrementAndGet()
                    ex.responseHeaders.add("Content-Type", "image/jpeg")
                    ex.sendResponseHeaders(200, photos[i].size.toLong())
                    ex.responseBody.use { it.write(photos[i]) }
                }
            }
            start()
        }
        server = srv
        val prevLimit = ImageBody.largestRead
        try {
            val dash = LovelaceParser.parseDashboard(
                JSONObject(
                    """{
                        "views": [
                            {"title": "W0", "path": "w0", "background": {"image": "/local/w16x9-0.jpg", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "0"}]},
                            {"title": "W1", "path": "w1", "background": {"image": "/local/w16x9-1.jpg", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "1"}]},
                            {"title": "W2", "path": "w2", "background": {"image": "/local/w16x9-2.jpg", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "2"}]}
                        ]
                    }""",
                ),
            )
            // >= 2 GB panel: 15 MiB budget holds all three 1472x828 ARGB_8888 (4.65 MiB each = 13.95 MiB) wallpapers.
            ImageBody.largestRead = BigPictures.largestRead(BigPictures.limitOf(2_000L * 1024 * 1024, null))
            assertEquals(VitroImageCache.LARGE_BACKDROP_BYTES, VitroImageCache.maxBackdropBytes())
            val vv2g = VitroView(activity, EntityStore(), Color.BLACK).apply {
                useTestSession(haBase = "http://127.0.0.1:${srv.address.port}")
                session!!.big = BigPictures(12L * 1024 * 1024)
            }
            vv2g.setDashboard(dash, "w0")
            vv2g.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv2g.layout(0, 0, 1280, 800)
            val bmps = ArrayList<Bitmap>(3)
            for (i in 0..2) {
                if (i > 0) vv2g.openViewAsTab("w$i")
                drainMain { vv2g.backdropController.activeImageDrawableForTests?.bitmap?.let { it.width == 1472 && it !in bmps } == true }
                bmps += vv2g.backdropController.activeImageDrawableForTests!!.bitmap
            }
            assertEquals(3, VitroImageCache.backdropCountForTests())
            assertTrue(VitroImageCache.backdropBytesForTests() <= VitroImageCache.LARGE_BACKDROP_BYTES)
            for (i in listOf(0, 1, 2, 0)) {
                vv2g.openViewAsTab("w$i")
                assertSame(bmps[i], vv2g.backdropController.activeImageDrawableForTests?.bitmap)
            }
            shadowOf(Looper.getMainLooper()).idle()
            for (i in 0..2) assertEquals(1, hits[i].get())

            // 1 GB panel: stays at 12 MiB (2 of 3 fit).
            VitroImageCache.clearBackdrops()
            ImageBody.largestRead = BigPictures.largestRead(BigPictures.limitOf(1_000L * 1024 * 1024, null))
            assertEquals(VitroImageCache.MAX_BACKDROP_BYTES, VitroImageCache.maxBackdropBytes())
            val vv1g = VitroView(activity, EntityStore(), Color.BLACK).apply {
                useTestSession(haBase = "http://127.0.0.1:${srv.address.port}")
                session!!.big = BigPictures(8L * 1024 * 1024)
            }
            vv1g.setDashboard(dash, "w0")
            vv1g.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv1g.layout(0, 0, 1280, 800)
            val bmps1g = ArrayList<Bitmap>(3)
            for (i in 0..2) {
                if (i > 0) vv1g.openViewAsTab("w$i")
                drainMain { vv1g.backdropController.activeImageDrawableForTests?.bitmap?.let { it.width == 1472 && it !in bmps1g } == true }
                bmps1g += vv1g.backdropController.activeImageDrawableForTests!!.bitmap
            }
            assertEquals(2, VitroImageCache.backdropCountForTests())
            assertTrue(VitroImageCache.backdropBytesForTests() <= VitroImageCache.MAX_BACKDROP_BYTES)
        } finally {
            ImageBody.largestRead = prevLimit
        }
    }

    @Test
    fun resizeThenFailureKeepsExistingPictureVisible() = withDisplay(800, 1280, 1f) {
        val photo = softPhotoJpeg(1600, 1600, 0xFF183050.toInt(), 0xFF88B8E0.toInt())
        val hits = AtomicInteger()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/rf.jpg") { ex ->
                if (hits.incrementAndGet() == 1) {
                    ex.responseHeaders.add("Content-Type", "image/jpeg")
                    ex.sendResponseHeaders(200, photo.size.toLong())
                    ex.responseBody.use { it.write(photo) }
                } else {
                    ex.sendResponseHeaders(503, -1)
                    ex.close()
                }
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
                        {"title": "R", "path": "r", "background": "0 0 / 80% auto no-repeat fixed url('/local/rf.jpg')", "cards": [{"type": "markdown", "content": "R"}]}
                    ]
                }""",
            ),
        )
        vv.setDashboard(dash, "r")
        vv.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 800, 1280)
        drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 800 }
        val firstBmp = vv.backdropController.activeImageDrawableForTests!!.bitmap

        // Rotate to 1280x800 -> reload fails with 503 -> existing 800x800 copy stays visible without flashing flat color.
        activity.resources.displayMetrics.widthPixels = 1280
        activity.resources.displayMetrics.heightPixels = 800
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        vv.viewportChanged()
        flushDebounce()
        drainMain { hits.get() == 2 && "backdrop" !in dev.glassworks.engine.vitro.ui.ImageLoads.describe() }
        assertEquals("resize reload must have fired", 2, hits.get())
        assertSame("failed resize reload must keep the existing picture on screen", firstBmp, vv.backdropController.activeImageDrawableForTests?.bitmap)
        assertEquals(View.VISIBLE, vv.backdrop.visibility)
    }

    @Test
    fun smallTileThenCoverWithSamePictureRejectsSmallCachedCopy() = withDisplay(1280, 800, 1f) {
        val wide = softPhotoJpeg(1920, 1080, 0xFF103050.toInt(), 0xFF80C0E0.toInt())
        val other = softPhotoJpeg(16, 16, 0xFF404040.toInt(), 0xFF606060.toInt())
        val hits = AtomicInteger()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/shared.jpg") { ex ->
                hits.incrementAndGet()
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, wide.size.toLong())
                ex.responseBody.use { it.write(wide) }
            }
            createContext("/local/other.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, other.size.toLong())
                ex.responseBody.use { it.write(other) }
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
                        {"title": "Tile", "path": "tile", "background": "0 0 / 8px auto repeat fixed url('/local/shared.jpg')", "cards": [{"type": "markdown", "content": "T"}]},
                        {"title": "Other", "path": "other", "background": {"image": "/local/other.jpg", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "O"}]},
                        {"title": "Cover", "path": "cover", "background": {"image": "/local/shared.jpg", "size": "cover", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "C"}]}
                    ]
                }""",
            ),
        )
        vv.setDashboard(dash, "tile")
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 960 }
        assertEquals(960, vv.backdropController.activeImageDrawableForTests!!.bitmap.width)

        // Switch away so cover hits the cache lookup path (not sameShown), then switch to cover: must reject 960 and decode 1472.
        vv.openViewAsTab("other")
        drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 16 }
        vv.openViewAsTab("cover")
        drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 1472 }
        assertEquals(1472, vv.backdropController.activeImageDrawableForTests!!.bitmap.width)
        assertEquals(2, hits.get())
    }

    @Test
    fun inlineSvgBackdropEnforcesAreaLimitOnBothPrimaryAndFallbackPaths() {
        val svgUri = "data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' width='200' height='200' viewBox='0 0 200 200'><rect width='200' height='200' fill='%23336699'/></svg>"
        val maxBytes = VitroImageCache.MAX_BACKDROP_BYTES / 2
        val unlaid = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Cover, 0, 0, 1f, 2048)
        val cover = ViewBackdropController.backdropTarget(ViewImageBackground.Size.Cover, 1920, 1200, 1f, 2048)
        for (target in listOf(unlaid, cover)) {
            var got: Bitmap? = null
            val latch = CountDownLatch(1)
            DataImageLoader.load(
                uri = svgUri,
                fullColor = true,
                pool = java.util.concurrent.Executor { it.run() },
                main = android.os.Handler(Looper.getMainLooper()),
                context = activity,
                maxDim = target.maxDim,
                box = target.box,
                needsFrontend = { _, _ -> },
            ) { bmp ->
                got = bmp
                latch.countDown()
            }
            drainMain { latch.count == 0L }
            val bmp = got!!
            assertTrue("inline SVG bytes (${bmp.allocationByteCount}) <= 6 MiB", bmp.allocationByteCount <= maxBytes)
            assertTrue("inline SVG long side <= 1254", maxOf(bmp.width, bmp.height) <= 1254)
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun oddSizesAndTurnedPhotoReuseCachedBackdropWithoutReload() = withDisplay(1280, 800, 1f) {
        fun encode(w: Int, h: Int, fmt: Bitmap.CompressFormat): ByteArray {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF335577.toInt()) }
            return ByteArrayOutputStream().also { bmp.compress(fmt, 85, it) }.toByteArray()
        }
        fun turnedJpeg(w: Int, h: Int): ByteArray {
            val raw = encode(w, h, Bitmap.CompressFormat.JPEG)
            fun u(v: Int, n: Int) = ByteArray(n) { (v shr (8 * (n - 1 - it))).toByte() }
            val entry = u(0x0112, 2) + u(3, 2) + u(1, 4) + u(6, 2) + u(0, 2)
            val exif = "Exif\u0000\u0000".toByteArray() + "MM".toByteArray() + u(42, 2) + u(8, 4) + u(1, 2) + entry + u(0, 4)
            val size = exif.size + 2
            return raw.copyOf(2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (size shr 8).toByte(), size.toByte()) + exif + raw.copyOfRange(2, raw.size)
        }
        val cases = listOf(
            Triple("odd.jpg", "image/jpeg", encode(1999, 1333, Bitmap.CompressFormat.JPEG)),
            Triple("odd.png", "image/png", encode(2561, 1441, Bitmap.CompressFormat.PNG)),
            Triple("odd.webp", "image/webp", encode(3001, 4001, Bitmap.CompressFormat.WEBP)),
            Triple("turned.jpg", "image/jpeg", turnedJpeg(1999, 1333)),
        )
        val other = encode(16, 16, Bitmap.CompressFormat.PNG)
        val hits = cases.associate { it.first to AtomicInteger() }
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            for ((name, mime, bytes) in cases) {
                createContext("/local/$name") { ex ->
                    hits.getValue(name).incrementAndGet()
                    ex.responseHeaders.add("Content-Type", mime)
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
            createContext("/local/other-odd.png") { ex ->
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, other.size.toLong())
                ex.responseBody.use { it.write(other) }
            }
            start()
        }
        server = srv
        val vv = VitroView(activity, EntityStore(), Color.BLACK).apply {
            useTestSession(haBase = "http://127.0.0.1:${srv.address.port}")
        }
        for ((name, _, _) in cases) {
            VitroImageCache.clearBackdrops()
            val dash = LovelaceParser.parseDashboard(
                JSONObject(
                    """{
                        "views": [
                            {"title": "Pic", "path": "pic", "background": {"image": "/local/$name", "size": "cover", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "P"}]},
                            {"title": "Other", "path": "other", "background": {"image": "/local/other-odd.png", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "O"}]}
                        ]
                    }""",
                ),
            )
            vv.setDashboard(dash, "pic")
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            drainMain { vv.backdropController.activeImageDrawableForTests != null }
            val firstBmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
            assertEquals("$name loaded once initially", 1, hits.getValue(name).get())

            // Second apply (same view / viewport refresh) must reuse firstBmp without downloading again.
            vv.viewportChanged()
            flushDebounce()
            shadowOf(Looper.getMainLooper()).idle()
            assertSame("$name second apply must reuse bitmap", firstBmp, vv.backdropController.activeImageDrawableForTests?.bitmap)
            assertEquals("$name second apply must not reload", 1, hits.getValue(name).get())

            // Switch away and back: cache lookup must reuse firstBmp synchronously with zero reload.
            vv.openViewAsTab("other")
            drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap?.width == 16 }
            vv.openViewAsTab("pic")
            assertSame("$name switch-back must reuse cached bitmap synchronously", firstBmp, vv.backdropController.activeImageDrawableForTests?.bitmap)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("$name switch-back must not reload", 1, hits.getValue(name).get())
        }
    }

    @Test
    fun pictureBoxDrawnCapsAreaStrictlyWithinMaxPixelsAndKeepsUncappedRounding() {
        val maxPx = ViewBackdropController.MAX_BACKDROP_PIXELS
        // 16:9 cover in 2048x2048 previously rounded to 1672x941 = 1,573,352 > 1,572,864 (over 6 MiB, so two evicted in 12 MiB).
        val capped = dev.glassworks.engine.vitro.ui.PictureBox(2048, 2048, fills = true, most = 2048, maxPixels = maxPx)
        val (cw, ch) = capped.drawn(16f / 9f)!!
        assertTrue("capped SVG area must stay <= maxPixels (${cw}x$ch = ${cw.toLong() * ch})", cw.toLong() * ch <= maxPx)
        assertEquals(1672 to 940, cw to ch)
        // Two such ARGB_8888 backdrops fit in the 12 MiB 1 GB backdrop cache without evicting each other.
        assertTrue("two capped ARGB_8888 backdrops fit in 12 MiB", 2L * cw * ch * 4 <= VitroImageCache.MAX_BACKDROP_BYTES)

        // When maxPixels == 0, existing roundToInt() rounding is preserved.
        val uncapped = dev.glassworks.engine.vitro.ui.PictureBox(101, 0, fills = false, most = 1000, maxPixels = 0)
        assertEquals(101 to 57, uncapped.drawn(16f / 9f))
    }

    @Test
    fun reducedInlineSvgFallbackIsAcceptedForSameTargetAndRetriedOnResize() = withDisplay(1280, 800) {
        val svgData = "data:image/svg+xml;base64," + android.util.Base64.encodeToString(
            """<svg xmlns="http://www.w3.org/2000/svg" width="1600" height="900" viewBox="0 0 1600 900"><rect width="1600" height="900" fill="#204060"/></svg>""".toByteArray(),
            android.util.Base64.NO_WRAP,
        )
        val sizedAttempts = AtomicInteger()
        val fallbackAttempts = AtomicInteger()
        var failSized = true
        val orig = DataImageLoader.rasterizer
        DataImageLoader.rasterizer = { svg, ctx, maxDim, nat, box ->
            if (box != null && box.width > 0) {
                sizedAttempts.incrementAndGet()
                if (failSized) throw OutOfMemoryError("simulated sized SVG OOM")
            } else {
                fallbackAttempts.incrementAndGet()
            }
            orig(svg, ctx, maxDim, nat, box)
        }
        try {
            val vv = VitroView(activity, EntityStore(), Color.BLACK).apply { useTestSession() }
            val dash = LovelaceParser.parseDashboard(
                JSONObject(
                    """{
                        "views": [
                            {"title": "Svg", "path": "svg", "background": {"image": "$svgData", "size": "cover", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "S"}]}
                        ]
                    }""",
                ),
            )
            vv.setDashboard(dash, "svg")
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            drainMain { vv.backdropController.activeImageDrawableForTests != null }
            val reducedBmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
            assertEquals("sized attempt ran once and fell back", 1, sizedAttempts.get())
            assertEquals("fallback ran once", 1, fallbackAttempts.get())
            assertEquals("fallback rasterized at maxDim=1280 instead of cover=1422", 1280, reducedBmp.width)

            // Re-applying for the exact same target must accept the reduced fallback without retrying.
            vv.viewportChanged()
            flushDebounce()
            shadowOf(Looper.getMainLooper()).idle()
            assertSame("same target reuses reduced fallback", reducedBmp, vv.backdropController.activeImageDrawableForTests?.bitmap)
            assertEquals("no repeat sized failure on same target", 1, sizedAttempts.get())
            assertEquals("no repeat fallback on same target", 1, fallbackAttempts.get())

            // Resizing to a different target must retry and succeed once memory allows.
            failSized = false
            vv.measure(View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1400, 800)
            vv.viewportChanged()
            flushDebounce()
            drainMain { vv.backdropController.activeImageDrawableForTests?.bitmap !== reducedBmp }
            assertEquals("resize retried sized draw", 2, sizedAttempts.get())
            assertTrue("resized SVG is sharper (${vv.backdropController.activeImageDrawableForTests!!.bitmap.width})", vv.backdropController.activeImageDrawableForTests!!.bitmap.width > reducedBmp.width)
        } finally {
            DataImageLoader.rasterizer = orig
        }
    }

    @Test
    fun glassIdentityIncludesDensityAndReusesWhenDensityUnchanged() = withDisplay(1280, 800, density = 1f) {
        val tile = softPhotoJpeg(300, 200, 0xFF103050.toInt(), 0xFF70A0D0.toInt())
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/tile-glass.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, tile.size.toLong())
                ex.responseBody.use { it.write(tile) }
            }
            start()
        }
        server = srv
        val prevWorker = dev.glassworks.engine.vitro.ui.CardGlass.worker
        dev.glassworks.engine.vitro.ui.CardGlass.worker = java.util.concurrent.Executor { it.run() }
        try {
            val themeJson = JSONObject(
                mapOf(
                    "ha-card-background" to "rgba(255, 255, 255, 0.25)",
                    dev.glassworks.engine.vitro.ui.CardGlass.VARIABLE to "blur(8px)",
                ),
            )
            val catalog = dev.glassworks.engine.vitro.theme.ThemeCatalog.parse(
                JSONObject().put("default_theme", "Glass").put("default_dark_theme", "Glass").put("themes", JSONObject().put("Glass", themeJson)),
            )
            val vv = VitroView(activity, EntityStore(), Color.BLACK).apply {
                useTestSession(haBase = "http://127.0.0.1:${srv.address.port}")
                holdFirstBuildForStatesMs = 0
                setThemes(catalog)
            }
            activity.setContentView(android.widget.FrameLayout(activity).apply { addView(vv, android.widget.FrameLayout.LayoutParams(1280, 800)) })
            val dash = LovelaceParser.parseDashboard(
                JSONObject(
                    """{
                        "views": [
                            {"title": "Glass", "path": "glass", "background": {"image": "/local/tile-glass.jpg", "size": "100px auto", "repeat": "repeat", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "G"}]}
                        ]
                    }""",
                ),
            )
            vv.setDashboard(dash, "glass")
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            drainMain { vv.backdropController.activeImageDrawableForTests != null }
            vv.viewTreeObserver.dispatchOnPreDraw()
            shadowOf(Looper.getMainLooper()).idle()

            val glass = vv.backdropController.glass
            assertEquals("glass blurred once initially", 1, glass.picturesMade)

            // Same density reuses the blurred glass picture without rebuilding.
            vv.viewportChanged()
            flushDebounce()
            vv.viewTreeObserver.dispatchOnPreDraw()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("unchanged density reuses glass picture", 1, glass.picturesMade)

            // Density change (1 -> 2) with fixed surface dimensions refreshes the blurred glass picture.
            activity.resources.displayMetrics.density = 2f
            vv.viewportChanged()
            vv.viewTreeObserver.dispatchOnPreDraw()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("density change rebuilds glass picture for new tile period", 2, glass.picturesMade)
        } finally {
            dev.glassworks.engine.vitro.ui.CardGlass.worker = prevWorker
        }
    }
}
