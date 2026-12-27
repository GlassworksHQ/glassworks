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
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import dev.glassworks.engine.vitro.ui.ViewBackdropController
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.ViewBackgroundDrawable
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
 * Page image backgrounds decode at the size the viewport draws them at, keep three photo views within the
 * 12 MB backdrop cache, and guard against recycled bitmaps (#4153).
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
    fun largePhotoBackdropDecodesSharpAndThreeViewsStayCachedInTwelveMegabytes() = withDisplay(1280, 800, 1f) {
        val photos = listOf(
            softPhotoJpeg(1920, 1080, 0xFF103060.toInt(), 0xFF90C8F0.toInt()),
            softPhotoJpeg(1920, 1080, 0xFF204820.toInt(), 0xFFB8E090.toInt()),
            softPhotoJpeg(1920, 1080, 0xFF581838.toInt(), 0xFFF0A880.toInt()),
        )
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
                        {"title": "V2", "path": "v2", "background": {"image": "/local/wall-2.jpg", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "2"}]}
                    ]
                }""",
            ),
        )
        vv.setDashboard(dash, "v0")
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)

        val bitmaps = ArrayList<Bitmap>(3)
        for (i in 0..2) {
            if (i > 0) vv.openViewAsTab("v$i")
            drainMain { vv.backdropController.activeImageDrawableForTests != null && vv.backdropController.activeImageDrawableForTests!!.bitmap !in bitmaps }
            val bmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
            assertEquals("view $i decoded at 1:1 cover size, not halved to 960", 1472, bmp.width)
            assertEquals("view $i height follows 16:9", 828, bmp.height)
            assertEquals("opaque photo wallpaper uses dithered 16-bit RGB_565", Bitmap.Config.RGB_565, bmp.config)
            bitmaps += bmp
        }

        // All three views fit within MAX_BACKDROP_BYTES (12 MB) and switch synchronously with zero reloads.
        assertEquals(3, VitroImageCache.backdropCountForTests())
        assertTrue("3 photo backdrops fit within 12 MB", VitroImageCache.backdropBytesForTests() <= VitroImageCache.MAX_BACKDROP_BYTES)
        for (i in listOf(0, 1, 2, 0)) {
            vv.openViewAsTab("v$i")
            assertSame("view $i must hit backdrop cache synchronously", bitmaps[i], vv.backdropController.activeImageDrawableForTests?.bitmap)
        }
        shadowOf(Looper.getMainLooper()).idle()
        for (i in 0..2) assertEquals("view $i fetched exactly once", 1, hits[i].get())
    }

    @Test
    fun transparentSmallAndExplicitSizeBackdropsKeepExpectedSizeAndDepth() = withDisplay(1280, 800, 1.5f) {
        val alphaPng = translucentPng(1920, 1080)
        val photo = softPhotoJpeg(1920, 1080, 0xFF203050.toInt(), 0xFFA0D0F0.toInt())
        val smallTile = translucentPng(64, 48)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/alpha.png") { ex ->
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, alphaPng.size.toLong())
                ex.responseBody.use { it.write(alphaPng) }
            }
            createContext("/local/shared.jpg") { ex ->
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, photo.size.toLong())
                ex.responseBody.use { it.write(photo) }
            }
            createContext("/local/tile.png") { ex ->
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, smallTile.size.toLong())
                ex.responseBody.use { it.write(smallTile) }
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
                        {"title": "Alpha", "path": "alpha", "background": {"image": "/local/alpha.png", "size": "contain", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "A"}]},
                        {"title": "SmallExplicit", "path": "small", "background": "0 0 / 28px 48px repeat fixed url('/local/shared.jpg')", "cards": [{"type": "markdown", "content": "S"}]},
                        {"title": "FullCover", "path": "cover", "background": {"image": "/local/shared.jpg", "size": "cover", "attachment": "fixed"}, "cards": [{"type": "markdown", "content": "C"}]},
                        {"title": "TinyTile", "path": "tiny", "background": "0 0 / auto repeat fixed url('/local/tile.png')", "cards": [{"type": "markdown", "content": "T"}]}
                    ]
                }""",
            ),
        )
        vv.setDashboard(dash, "alpha")
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)

        // 1. Translucent PNG stays ARGB_8888 and decodes sharp for contain (1280x720).
        drainMain { vv.backdropController.activeImageDrawableForTests != null }
        val alphaBmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
        assertEquals(1280, alphaBmp.width)
        assertEquals(720, alphaBmp.height)
        assertEquals(Bitmap.Config.ARGB_8888, alphaBmp.config)

        // 2. Explicit small size (28x48 CSS px @ 1.5x = 42x72 px) decodes small (128x72), not full screen.
        vv.openViewAsTab("small")
        drainMain { vv.backdropController.activeImageDrawableForTests != null && vv.backdropController.activeImageDrawableForTests!!.bitmap !== alphaBmp }
        val smallBmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
        assertEquals(128, smallBmp.width)
        assertEquals(72, smallBmp.height)

        // 3. Same URL with cover must not reuse the tiny explicit-size cache entry.
        vv.openViewAsTab("cover")
        drainMain { vv.backdropController.activeImageDrawableForTests != null && vv.backdropController.activeImageDrawableForTests!!.bitmap !== smallBmp }
        val coverBmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
        assertEquals(1472, coverBmp.width)
        assertEquals(828, coverBmp.height)

        // 4. Small auto tile (64x48) is never upscaled and stays ARGB_8888.
        vv.openViewAsTab("tiny")
        drainMain { vv.backdropController.activeImageDrawableForTests != null && vv.backdropController.activeImageDrawableForTests!!.bitmap !== coverBmp }
        val tileBmp = vv.backdropController.activeImageDrawableForTests!!.bitmap
        assertEquals(64, tileBmp.width)
        assertEquals(48, tileBmp.height)
        assertEquals(Bitmap.Config.ARGB_8888, tileBmp.config)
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
    fun backdropTargetSizesEachBackgroundModeAndNeverUpscales() {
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

        val explicitSmall = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Px(28f), ViewImageBackground.Length.Px(48f)),
            1280, 800, 1.5f, 1280,
        )
        assertEquals(72, explicitSmall.maxDim)
        assertEquals(128, explicitSmall.box.longSide(1920, 1080))
        assertEquals(48, explicitSmall.box.longSide(28, 48))

        val explicitW = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(ViewImageBackground.Length.Percent(0.5f), null),
            1280, 800, 1f, 1280,
        )
        assertEquals(640, explicitW.maxDim)
        assertEquals(640, explicitW.box.longSide(1920, 1080))

        val explicitH = ViewBackdropController.backdropTarget(
            ViewImageBackground.Size.Explicit(null, ViewImageBackground.Length.Px(400f)),
            1280, 800, 1f, 1280,
        )
        assertEquals(400, explicitH.maxDim)
        assertEquals(768, explicitH.box.longSide(1920, 1080))
    }
}
