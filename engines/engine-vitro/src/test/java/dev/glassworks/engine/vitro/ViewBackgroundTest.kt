/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.widget.ScrollView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.MediaSourceResolver
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.ViewBackgroundDrawable
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * View image backgrounds (`url(...)` and HA's object form) and the shared `media-source://` resolver (#3360).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewBackgroundTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var server: HttpServer? = null

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
        VitroImageCache.clear()
    }

    private fun testPngBytes(w: Int = 8, h: Int = 4, color: Int = 0xFF336699.toInt()): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun makeSession(
        haBase: String,
        store: EntityStore = EntityStore(),
        epoch: () -> Long = { 1L },
        callWs: (JSONObject, (Boolean, Any?, JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
    ) = VitroSession(
        haBase = haBase,
        store = store,
        accessToken = { "test-token" },
        callService = { _, _, _, _ -> },
        callWs = callWs,
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, done -> done(emptyMap()) },
        subscribeTemplate = { _, _ -> {} },
        haConnectionEpoch = epoch,
    )

    private fun drainMain(until: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!until() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (!until()) Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    // ---- Parsing ----

    @Test
    fun parseObjectAppliesHaDefaultsAndOptions() {
        val defaults = ViewImageBackground.parseObject(
            JSONObject("""{"image": "/local/wall.jpg"}"""),
            fallbackColor = 0xFF111111.toInt(),
        )!!
        assertEquals("/local/wall.jpg", defaults.image)
        assertEquals(ViewImageBackground.Size.Cover, defaults.size)
        assertEquals(ViewImageBackground.Align.Fraction(0.5f), defaults.alignX)
        assertEquals(ViewImageBackground.Align.Fraction(0.5f), defaults.alignY)
        assertFalse(defaults.repeatX)
        assertFalse(defaults.repeatY)
        assertEquals(1f, defaults.opacity, 0.0001f)
        assertFalse(defaults.fixed)

        // HA's hui-view-background: opacity 0 is falsy so opacity stays unset (100%).
        val zeroOpacity = ViewImageBackground.parseObject(
            JSONObject("""{"image": {"media_content_id": "media-source://media_source/local/a.png"}, "opacity": 0, "size": "contain", "alignment": "top right", "repeat": "repeat", "attachment": "fixed"}"""),
            fallbackColor = 0xFF111111.toInt(),
        )!!
        assertEquals("media-source://media_source/local/a.png", zeroOpacity.image)
        assertEquals(1f, zeroOpacity.opacity, 0.0001f)
        assertEquals(ViewImageBackground.Size.Contain, zeroOpacity.size)
        assertEquals(ViewImageBackground.Align.Fraction(1f), zeroOpacity.alignX)
        assertEquals(ViewImageBackground.Align.Fraction(0f), zeroOpacity.alignY)
        assertTrue(zeroOpacity.repeatX && zeroOpacity.repeatY)
        assertTrue(zeroOpacity.fixed)

        val partialOpacity = ViewImageBackground.parseObject(
            JSONObject("""{"image": "/local/a.png", "opacity": 40}"""),
            fallbackColor = 0xFF111111.toInt(),
        )!!
        assertEquals(0.4f, partialOpacity.opacity, 0.0001f)

        // Object without image returns null (falls back to theme background).
        assertNull(ViewImageBackground.parseObject(JSONObject("""{"opacity": 50}"""), 0xFF000000.toInt()))
    }

    @Test
    fun parseCssSupportsSingleLayerAndRejectsMultiLayerOrGradientMix() {
        val full = ViewImageBackground.parseCss(
            "#1a2b3c bottom left / contain no-repeat fixed url('/local/bg.png')",
            fallbackColor = 0xFF111111.toInt(),
        )!!
        assertEquals("/local/bg.png", full.image)
        assertEquals(0xFF1A2B3C.toInt(), full.color)
        assertEquals(ViewImageBackground.Size.Contain, full.size)
        assertEquals(ViewImageBackground.Align.Fraction(0f), full.alignX)
        assertEquals(ViewImageBackground.Align.Fraction(1f), full.alignY)
        assertFalse(full.repeatX)
        assertFalse(full.repeatY)
        assertTrue(full.fixed)

        val bare = ViewImageBackground.parseCss("url(/local/tile.png)", fallbackColor = 0xFF000000.toInt())!!
        assertEquals(ViewImageBackground.Size.Auto, bare.size)
        assertEquals(ViewImageBackground.Align.Fraction(0f), bare.alignX)
        assertEquals(ViewImageBackground.Align.Fraction(0f), bare.alignY)
        assertTrue(bare.repeatX && bare.repeatY)
        assertFalse(bare.fixed)

        // Multi-url, url+gradient, and var() are left to HA's frontend.
        assertNull(ViewImageBackground.parseCss("url('/local/a.png'), url('/local/b.png')", 0))
        assertNull(ViewImageBackground.parseCss("linear-gradient(#000, #fff), url('/local/a.png')", 0))
        assertNull(ViewImageBackground.parseCss("var(--bg) url('/local/a.png')", 0))
        assertNull(ViewImageBackground.parseCss("url('/local/a.png') / cover", 0))
    }

    @Test
    fun modelParsesViewBackgroundObjectAndScansImageEntity() {
        val dash = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views": [{
                        "title": "Main",
                        "background": {
                            "image": {"media_content_id": "media-source://image/image.front_porch"},
                            "size": "cover",
                            "opacity": 60
                        },
                        "cards": [{"type": "markdown", "content": "Hi"}]
                    }]
                }""",
            ),
        )
        val view = dash.views.single()
        assertNull("object form is stored in backgroundObject, not string", view.background)
        assertNotNull(view.backgroundObject)
        assertTrue("image.front_porch" in CardRouter.referencedEntities(view))

        val resolved = ThemeResolver.resolve(ThemeCatalog(), dark = true, viewBackgroundObject = view.backgroundObject)
        val bg = resolved.background as ThemeBackground.ImageUrl
        assertEquals("media-source://image/image.front_porch", bg.url)
        assertEquals(0.6f, bg.style.opacity, 0.001f)
    }

    // ---- Drawable geometry & opacity ----

    @Test
    fun drawableComputesCoverContainAutoAndPreservesNaturalSizeWhenDownsampled() {
        // 40x20 bitmap representing a downsampled 200x100 natural image at 1.5x density (300x150 device px).
        val bmp = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF00AAFF.toInt()) }

        // Cover on 600x450 box: natW=300, natH=150 -> scale = max(600/300, 450/150) = 3.0 -> 900x450, centered at x=-150.
        val cover = ViewBackgroundDrawable(
            bmp,
            ViewImageBackground("x", 0xFF000000.toInt(), size = ViewImageBackground.Size.Cover),
            dp = 1.5f,
            naturalWidth = 200,
            naturalHeight = 100,
        )
        cover.bounds = Rect(0, 0, 600, 450)
        assertEquals(-150f, cover.drawnRectForTests.left, 0.01f)
        assertEquals(0f, cover.drawnRectForTests.top, 0.01f)
        assertEquals(900f, cover.drawnRectForTests.width(), 0.01f)
        assertEquals(450f, cover.drawnRectForTests.height(), 0.01f)

        // Contain on 600x450 box, bottom right: scale = min(2.0, 3.0) = 2.0 -> 600x300, y=150.
        val contain = ViewBackgroundDrawable(
            bmp,
            ViewImageBackground(
                "x",
                0xFF000000.toInt(),
                size = ViewImageBackground.Size.Contain,
                alignX = ViewImageBackground.Align.Fraction(1f),
                alignY = ViewImageBackground.Align.Fraction(1f),
            ),
            dp = 1.5f,
            naturalWidth = 200,
            naturalHeight = 100,
        )
        contain.bounds = Rect(0, 0, 600, 450)
        assertEquals(0f, contain.drawnRectForTests.left, 0.01f)
        assertEquals(150f, contain.drawnRectForTests.top, 0.01f)
        assertEquals(600f, contain.drawnRectForTests.width(), 0.01f)
        assertEquals(300f, contain.drawnRectForTests.height(), 0.01f)

        // Auto uses naturalWidth * dp (300x150), not downsampled bitmap size (40x20).
        val auto = ViewBackgroundDrawable(
            bmp,
            ViewImageBackground(
                "x",
                0xFF000000.toInt(),
                size = ViewImageBackground.Size.Auto,
                alignX = ViewImageBackground.Align.Fraction(0f),
                alignY = ViewImageBackground.Align.Fraction(0f),
            ),
            dp = 1.5f,
            naturalWidth = 200,
            naturalHeight = 100,
        )
        auto.bounds = Rect(0, 0, 600, 450)
        assertEquals(300f, auto.drawnRectForTests.width(), 0.01f)
        assertEquals(150f, auto.drawnRectForTests.height(), 0.01f)
    }

    @Test
    fun drawableBlendsOpacityOverFallbackColor() {
        val src = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val drawable = ViewBackgroundDrawable(
            src,
            ViewImageBackground("x", fallbackColor = Color.BLACK, size = ViewImageBackground.Size.Cover, opacity = 0.5f),
            dp = 1f,
        )
        val out = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        drawable.bounds = Rect(0, 0, 20, 20)
        drawable.draw(Canvas(out))
        val pixel = out.getPixel(10, 10)
        // White at 50% opacity over opaque black yields mid-gray (~128).
        assertTrue("red channel ~128, got ${Color.red(pixel)}", Color.red(pixel) in 120..136)
        assertEquals(255, Color.alpha(pixel))
    }

    // ---- Shared media-source:// resolver ----

    @Test
    fun mediaSourceResolvesViaWsReResolvesOn401And403AndReconnectAndNeverLeaksSignedUrl() {
        val png = testPngBytes(12, 8, 0xFF228844.toInt())
        val secretSig1 = "SUPER_SECRET_AUTHSIG_EXPIRED_1"
        val secretSig2 = "SUPER_SECRET_AUTHSIG_FRESH_2"
        val secretSig3 = "SUPER_SECRET_AUTHSIG_AFTER_403_3"
        val secretSig4 = "SUPER_SECRET_AUTHSIG_RECONNECT_4"
        val httpHits = CopyOnWriteArrayList<String>()

        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/media/wall.png") { ex ->
                val query = ex.requestURI.rawQuery.orEmpty()
                httpHits += query
                val status = when {
                    secretSig1 in query -> 401
                    secretSig2 in query && httpHits.count { secretSig2 in it } == 1 -> 200
                    secretSig2 in query -> 403
                    else -> 200
                }
                if (status == 200) {
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, png.size.toLong())
                    ex.responseBody.use { it.write(png) }
                } else {
                    ex.sendResponseHeaders(status, -1)
                    ex.close()
                }
            }
            start()
        }
        server = srv
        val base = "http://127.0.0.1:${srv.address.port}"
        val wsCalls = AtomicInteger(0)
        val epoch = AtomicLong(1L)
        val sigs = arrayOf(secretSig1, secretSig2, secretSig3, secretSig4)
        val seenLoadDescriptions = CopyOnWriteArrayList<String>()

        val session = makeSession(
            haBase = base,
            epoch = { epoch.get() },
            callWs = { msg, done ->
                assertEquals("media_source/resolve_media", msg.getString("type"))
                val idx = wsCalls.getAndIncrement().coerceAtMost(sigs.lastIndex)
                seenLoadDescriptions += ImageLoads.describe()
                done(true, JSONObject().put("url", "/media/wall.png?authSig=${sigs[idx]}"), null)
            },
        )
        val ctx = VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))
        val mediaId = "media-source://media_source/local/wall.png"

        // 1. First load: WS returns sig1 -> HTTP 401 -> invalidates and re-resolves once -> sig2 -> HTTP 200.
        var got1: MediaSourceResolver.DecodedBitmap? = null
        var done1 = false
        MediaSourceResolver.loadDirect(ctx, mediaId, maxDim = 256) {
            got1 = it
            done1 = true
        }
        drainMain { done1 }
        assertNotNull("401 should trigger single re-resolve and succeed", got1)
        assertEquals(12, got1!!.naturalWidth)
        assertEquals(8, got1!!.naturalHeight)
        assertEquals(2, wsCalls.get())

        // 2. Second load on same epoch: reuses cached sig2 -> server now returns 403 -> re-resolves -> sig3 -> HTTP 200.
        var got2: MediaSourceResolver.DecodedBitmap? = null
        var done2 = false
        MediaSourceResolver.loadDirect(ctx, mediaId, maxDim = 256) {
            got2 = it
            done2 = true
        }
        drainMain { done2 }
        assertNotNull("403 should trigger single re-resolve and succeed", got2)
        assertEquals(3, wsCalls.get())

        // 3. Reconnect bumps haConnectionEpoch -> cached sig3 is dropped -> WS resolves sig4.
        epoch.set(2L)
        var got3: MediaSourceResolver.DecodedBitmap? = null
        var done3 = false
        MediaSourceResolver.loadDirect(ctx, mediaId, maxDim = 256) {
            got3 = it
            done3 = true
        }
        drainMain { done3 }
        assertNotNull("reconnect epoch bump should re-resolve fresh URL", got3)
        assertEquals(4, wsCalls.get())

        // 4. Signed URLs must NEVER appear in ImageLoads descriptions or VitroImageCache.
        val allDesc = (seenLoadDescriptions + ImageLoads.describe()).joinToString("\n")
        for (sig in sigs) {
            assertFalse("signed URL leaked into ImageLoads: $allDesc", sig in allDesc)
            assertNull(VitroImageCache.getBitmap("$base/media/wall.png?authSig=$sig"))
            assertNull(VitroImageCache.getBitmap("full:$base/media/wall.png?authSig=$sig"))
        }
    }

    @Test
    fun mediaSourceImageEntityResolvesFromEntityStoreAndNeverLoopsOnDouble401() {
        val png = testPngBytes(6, 6, 0xFFAA3355.toInt())
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/api/image_proxy/image.doorbell") { ex ->
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, png.size.toLong())
                ex.responseBody.use { it.write(png) }
            }
            createContext("/always401") { ex ->
                ex.sendResponseHeaders(401, -1)
                ex.close()
            }
            start()
        }
        server = srv
        val base = "http://127.0.0.1:${srv.address.port}"
        val store = EntityStore()
        store.putLocal(EntityState("image.doorbell", "2026-01-01T00:00:00Z", mapOf("access_token" to "tok123")))

        val wsCount = AtomicInteger(0)
        val session = makeSession(
            haBase = base,
            store = store,
            callWs = { _, done ->
                wsCount.incrementAndGet()
                done(true, JSONObject().put("url", "/always401?authSig=NEVER_LOG"), null)
            },
        )
        val ctx = VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))

        var entityBmp: MediaSourceResolver.DecodedBitmap? = null
        var entityDone = false
        MediaSourceResolver.loadDirect(ctx, "media-source://image/image.doorbell", maxDim = 128) {
            entityBmp = it
            entityDone = true
        }
        drainMain { entityDone }
        assertNotNull("image.* entity should resolve from EntityStore without WS", entityBmp)
        assertEquals(0, wsCount.get())

        // Persistent 401 retries at most once (2 WS calls total) and delivers null cleanly.
        var failedDone = false
        var failedBmp: MediaSourceResolver.DecodedBitmap? = entityBmp
        MediaSourceResolver.loadDirect(ctx, "media-source://media_source/local/locked.png", maxDim = 128) {
            failedBmp = it
            failedDone = true
        }
        drainMain { failedDone }
        assertNull(failedBmp)
        assertEquals("must retry 401 only once", 2, wsCount.get())
    }

    // ---- VitroView lifecycle & memory ----

    @Test
    fun fixedUsesHardwareLayerBackdropAndViewSwitchReleasesScrollBackground() {
        val dataPng = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACgAAAAYCAIAAAAH5iiXAAAAOElEQVR42mPQjm4hG53MsiYbMYxaPGrxqMWjFo9aTLTFtlVRZKNqvx6y0ajFoxaPWjxq8ajFRCMAc6iQXUrkKSEAAAAASUVORK5CYII="
        val vv = VitroView(activity, EntityStore(), Color.BLACK).apply {
            useTestSession(haBase = "http://homeassistant.local:8123")
        }
        val dash = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views": [
                        {
                            "title": "ScrollBg",
                            "path": "scroll",
                            "background": {"image": "$dataPng", "attachment": "scroll", "size": "cover", "opacity": 70},
                            "cards": [{"type": "markdown", "content": "View 1"}]
                        },
                        {
                            "title": "FixedBg",
                            "path": "fixed",
                            "background": {"image": "$dataPng", "attachment": "fixed", "size": "contain", "alignment": "top left"},
                            "cards": [{"type": "markdown", "content": "View 2"}]
                        },
                        {
                            "title": "Plain",
                            "path": "plain",
                            "cards": [{"type": "markdown", "content": "View 3"}]
                        }
                    ]
                }""",
            ),
        )
        vv.setDashboard(dash, "scroll")
        vv.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 960, 480)
        drainMain { vv.backdropController.activeImageDrawableForTests != null }

        // View 0: scroll attachment paints on the ScrollView's content child, leaving VitroView.backdrop hidden.
        val scroll0 = vv.viewCache[0] as ScrollView
        val scrollContent0 = scroll0.getChildAt(0)
        assertTrue("scroll background should be on scrollable content child", scrollContent0.background is ViewBackgroundDrawable)
        assertEquals(View.GONE, vv.backdrop.visibility)
        assertEquals(View.LAYER_TYPE_NONE, vv.backdrop.layerType)

        // Switch to View 1 (fixed): View 0's scroll-target background is cleared immediately, and fixed uses hardware layer.
        vv.openViewAsTab("fixed")
        drainMain { vv.backdrop.background is ViewBackgroundDrawable }
        assertNull("previous view's scroll background must be cleared on view switch", scrollContent0.background)
        assertEquals(View.VISIBLE, vv.backdrop.visibility)
        assertEquals(View.LAYER_TYPE_HARDWARE, vv.backdrop.layerType)
        assertSame(vv.backdrop.background, vv.backdropController.activeImageDrawableForTests)

        // Switch to View 2 (solid color): fixed wallpaper is released and backdrop returns to GONE / LAYER_TYPE_NONE.
        vv.openViewAsTab("plain")
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(vv.backdrop.background)
        assertNull(vv.backdropController.activeImageDrawableForTests)
        assertEquals(View.GONE, vv.backdrop.visibility)
        assertEquals(View.LAYER_TYPE_NONE, vv.backdrop.layerType)

        // Switch back to View 1, detach releases drawable, reattach restores it.
        vv.openViewAsTab("fixed")
        drainMain { vv.backdrop.background is ViewBackgroundDrawable }
        vv.backdropController.releaseForDetach()
        assertNull(vv.backdrop.background)
        assertNull(vv.backdropController.activeImageDrawableForTests)
        vv.backdropController.reattach()
        drainMain { vv.backdrop.background is ViewBackgroundDrawable }
        assertTrue(vv.backdrop.background is ViewBackgroundDrawable)

        // Decode target dimension tracks viewport size (clamped to MAX_IMAGE_DIM..2048).
        assertEquals(960, vv.backdropController.targetDecodeDim())
    }
}
