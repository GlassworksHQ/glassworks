/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ImageBody
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.MediaSourceResolver
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroSession
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * `media-source://` (string and `{ media_content_id }` object form) and leading-whitespace / protocol-relative URLs
 * across `picture`, `picture-entity`, `picture-glance`, `picture-elements` and `picture-elements` `image` elements (#3353).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaSourceImageTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var server: HttpServer? = null

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
        VitroImageCache.clear()
    }

    private fun testPngBytes(w: Int = 10, h: Int = 6, color: Int = 0xFF3377AA.toInt()): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun drainMain(until: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!until() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (!until()) Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun allImageViews(root: View): List<ImageView> = buildList {
        if (root is ImageView) add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) addAll(allImageViews(root.getChildAt(i)))
    }

    private fun firstImageView(root: View): ImageView = allImageViews(root).first()

    @Test
    fun pictureCardsAndPictureElementsLoadMediaSourceStringAndObjectWithoutLeakingSignedUrl() {
        val png = testPngBytes(16, 10)
        val sig1 = "CARD_SECRET_EXPIRED_401"
        val sig2 = "CARD_SECRET_FRESH_OK"
        val sig3 = "CARD_SECRET_RECONNECT_OK"
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/media/photo.png") { ex ->
                val q = ex.requestURI.rawQuery.orEmpty()
                if (sig1 in q) {
                    ex.sendResponseHeaders(401, -1)
                    ex.close()
                } else {
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, png.size.toLong())
                    ex.responseBody.use { it.write(png) }
                }
            }
            start()
        }
        server = srv
        val base = "http://127.0.0.1:${srv.address.port}"
        val wsCalls = AtomicInteger(0)
        val epoch = AtomicLong(1L)
        val seenDescriptions = CopyOnWriteArrayList<String>()
        val sigs = listOf(sig1, sig2, sig3)
        val store = EntityStore().apply {
            putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen")))
        }
        val session = VitroSession(
            haBase = base,
            store = store,
            accessToken = { "test-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
            callWs = { msg, done ->
                if (msg.optString("type") == "media_source/resolve_media") {
                    seenDescriptions += ImageLoads.describe()
                    val n = wsCalls.incrementAndGet()
                    val sig = sigs[(n - 1).coerceAtMost(sigs.lastIndex)]
                    done(true, JSONObject().put("url", "/media/photo.png?authSig=$sig"), null)
                } else {
                    done(false, null, null)
                }
            },
            haConnectionEpoch = { epoch.get() },
        )
        val ctx = VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))

        // 1. picture card with object form: first signed URL returns 401 -> invalidates and retries once.
        val pictureCard = PictureCardView(
            ctx,
            CardConfig(
                "picture",
                raw = JSONObject("""{"type":"picture","image":{"media_content_id":"media-source://media_source/local/photo.png","media_content_type":"image/png"}}"""),
            ),
        )
        val picImg = firstImageView(pictureCard)
        drainMain { picImg.drawable is BitmapDrawable }
        assertTrue("picture card decoded media-source object", picImg.drawable is BitmapDrawable)
        assertEquals(2, wsCalls.get())

        // 2. picture-entity with string media-source:// reuses epoch cache.
        val entityCard = PictureCardView(
            ctx,
            CardConfig(
                "picture-entity",
                raw = JSONObject("""{"type":"picture-entity","entity":"light.kitchen","image":"media-source://media_source/local/photo.png"}"""),
            ),
        )
        val entityImg = firstImageView(entityCard)
        drainMain { entityImg.drawable is BitmapDrawable }
        assertTrue("picture-entity decoded media-source string", entityImg.drawable is BitmapDrawable)
        assertEquals(2, wsCalls.get())

        // 3. picture-elements card AND nested `image` element (with `state_image` media-source object) after reconnect
        // epoch bump re-resolve fresh signed URL.
        epoch.set(2L)
        val elementsCard = PictureElementsCardView(
            ctx,
            CardConfig(
                "picture-elements",
                raw = JSONObject(
                    """{
                        "type": "picture-elements",
                        "image": {"media_content_id": "media-source://media_source/local/photo.png"},
                        "elements": [{
                            "type": "image",
                            "entity": "light.kitchen",
                            "state_image": {"on": {"media_content_id": "media-source://media_source/local/photo.png"}},
                            "style": {"left": "50%", "top": "50%"}
                        }]
                    }""",
                ),
            ),
        )
        val elImgs = allImageViews(elementsCard)
        assertEquals("floorplan image + image element", 2, elImgs.size)
        drainMain { elImgs.all { it.drawable is BitmapDrawable } }
        assertTrue("picture-elements and image element decoded media-source", elImgs.all { it.drawable is BitmapDrawable })
        assertEquals(3, wsCalls.get())

        // 4. Signed URLs never enter ImageLoads or VitroImageCache.
        val allDesc = (seenDescriptions + ImageLoads.describe()).joinToString("\n")
        for (sig in sigs) {
            assertFalse("signed URL leaked to ImageLoads: $allDesc", sig in allDesc)
            assertNull(VitroImageCache.getBitmap("$base/media/photo.png?authSig=$sig"))
            assertNull(VitroImageCache.getBitmap("$base/media/photo.png?authSig=$sig#argb8888"))
        }
    }

    @Test
    fun leadingWhitespaceAndProtocolRelativeImageUrlsResolveAndLoad() {
        val png = testPngBytes(8, 8)
        val haAuth = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val foreignAuth = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/local/a.png") { ex ->
                haAuth += ex.requestHeaders.getFirst("Authorization")
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, png.size.toLong())
                ex.responseBody.use { it.write(png) }
            }
            start()
        }
        val foreign = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                foreignAuth += ex.requestHeaders.getFirst("Authorization")
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, png.size.toLong())
                ex.responseBody.use { it.write(png) }
            }
            start()
        }
        server = srv
        try {
            val base = "http://127.0.0.1:${srv.address.port}"
            val foreignHost = "127.0.0.1:${foreign.address.port}"

            assertEquals("$base/local/a.png", ImageBody.resolve(" /local/a.png", base))
            assertEquals("http://example.com/a.png", ImageBody.resolve("//example.com/a.png", base))
            assertEquals("http://example.com/a.png", ImageBody.resolve("/\t/example.com/a.png", base))
            assertEquals("http://example.com/a.png", ImageBody.resolve("\\\\example.com/a.png", base))
            assertEquals("http://example.com/a.png", ImageBody.resolve("/\\example.com/a.png", base))

            val session = VitroSession(
                haBase = base,
                store = EntityStore(),
                accessToken = { "test-token" },
                callService = { _, _, _, _ -> },
                navigate = {},
                openMoreInfo = {},
                fetchHistory = { _, _, done -> done(emptyMap()) },
                subscribeTemplate = { _, _ -> {} },
            )
            val ctx = VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))

            // Leading-whitespace path on HA loads and sends HA's token to HA's own origin.
            val haCard = PictureCardView(
                ctx,
                CardConfig("picture", raw = JSONObject().put("type", "picture").put("image", " /local/a.png")),
            )
            val haIv = firstImageView(haCard)
            drainMain { haIv.drawable is BitmapDrawable }
            assertNotNull((haIv.drawable as? BitmapDrawable)?.bitmap)
            assertEquals(listOf("Bearer test-token"), haAuth)

            // Every browser-resolved protocol-relative form (including tabs and backslashes) loads from the foreign
            // origin and never sends HA's token there.
            val foreignForms = listOf(
                "//$foreignHost/f1.png",
                "/\t/$foreignHost/f2.png",
                "\\\\$foreignHost/f3.png",
                "/\\$foreignHost/f4.png",
                " //$foreignHost/f5.png",
            )
            for (rawUrl in foreignForms) {
                val card = PictureCardView(
                    ctx,
                    CardConfig("picture", raw = JSONObject().put("type", "picture").put("image", rawUrl)),
                )
                val iv = firstImageView(card)
                drainMain { iv.drawable is BitmapDrawable }
                assertNotNull("failed to load $rawUrl", (iv.drawable as? BitmapDrawable)?.bitmap)
            }
            assertEquals(foreignForms.size, foreignAuth.size)
            assertTrue("HA token leaked to foreign host: $foreignAuth", foreignAuth.all { it == null })
        } finally {
            foreign.stop(0)
        }
    }

    @Test
    fun referencedEntitiesIncludesMediaSourceImageEntitiesOnCardsAndElements() {
        val dash = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views": [{
                        "title": "Home",
                        "cards": [
                            {
                                "type": "picture",
                                "image": {"media_content_id": "media-source://image/image.driveway"}
                            },
                            {
                                "type": "picture-elements",
                                "image": "/local/floor.png",
                                "elements": [{
                                    "type": "image",
                                    "image": "media-source://image/image.overlay_base",
                                    "dark_mode_image": {"media_content_id": "media-source://image/image.overlay_dark"},
                                    "state_image": {
                                        "on": "media-source://image/image.overlay_on"
                                    }
                                }]
                            }
                        ]
                    }]
                }""",
            ),
        )
        val refs = CardRouter.referencedEntities(dash.views.single())
        assertTrue("image.driveway" in refs)
        assertTrue("image.overlay_base" in refs)
        assertTrue("image.overlay_dark" in refs)
        assertTrue("image.overlay_on" in refs)
    }

    @Test
    fun pictureCardRefreshesWhenMediaSourceImageEntityUpdates() {
        val png1 = testPngBytes(8, 8, color = 0xFFCC2222.toInt())
        val png2 = testPngBytes(8, 8, color = 0xFF22CC44.toInt())
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/api/image_proxy/image.driveway") { ex ->
                val body = if ("token=tok2" in ex.requestURI.rawQuery.orEmpty()) png2 else png1
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            start()
        }
        server = srv
        val base = "http://127.0.0.1:${srv.address.port}"
        val store = EntityStore().apply {
            putLocal(EntityState("image.driveway", "2026-12-22T01:00:00+00:00", mapOf("access_token" to "tok1")))
        }
        val session = VitroSession(
            haBase = base,
            store = store,
            accessToken = { "test-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
        )
        val ctx = VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))
        val card = PictureCardView(
            ctx,
            CardConfig("picture", raw = JSONObject("""{"type":"picture","image":{"media_content_id":"media-source://image/image.driveway"}}""")),
        )
        activity.setContentView(card)
        val iv = firstImageView(card)
        drainMain { (iv.drawable as? BitmapDrawable)?.bitmap != null }
        val firstPixel = (iv.drawable as BitmapDrawable).bitmap.getPixel(4, 4)

        store.putLocal(EntityState("image.driveway", "2026-12-22T02:00:00+00:00", mapOf("access_token" to "tok2")))
        drainMain { (iv.drawable as? BitmapDrawable)?.bitmap?.getPixel(4, 4) != firstPixel }
        val secondPixel = (iv.drawable as BitmapDrawable).bitmap.getPixel(4, 4)
        assertFalse("picture card refreshed bitmap on image entity update", firstPixel == secondPixel)
    }

    @Test
    fun signedUrlsKeepTheLast64UsedWithoutEvictingAnUnansweredRequest() {
        val requests = mutableListOf<String>()
        val held = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
        val ctx = testContext(activity, session = testSession(callWs = { msg, done ->
            val id = msg.getString("media_content_id").substringAfterLast('/')
            requests += id
            if (id == "held") held += done else done(true, JSONObject().put("url", "/media/$id"), null)
        }))
        val replies = mutableListOf<String?>()
        fun resolve(id: String) = MediaSourceResolver.resolve(ctx, "media-source://media_source/local/$id") { replies += it }
        resolve("held")
        repeat(64) { resolve("$it") }
        resolve("0")
        resolve("64")
        resolve("0")
        resolve("1")
        resolve("held")
        held.single()(true, JSONObject().put("url", "/media/held"), null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(70, replies.size)
        assertEquals(2, replies.count { it == "/media/held" })
        assertEquals("recently used", 1, requests.count { it == "0" })
        assertEquals("least recently used needs a new URL", 2, requests.count { it == "1" })
    }

    @Test
    fun mediaSourceImagesCacheAndJoinInFlightByUnsignedIdSessionEpochAndColorDepth() {
        val png = testPngBytes(12, 8)
        val httpCalls = AtomicInteger(0)
        val wsCalls = AtomicInteger(0)
        val sigSecret = "NEVER_CACHE_THIS_SIG"
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/media/floor.png") { ex ->
                httpCalls.incrementAndGet()
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, png.size.toLong())
                ex.responseBody.use { it.write(png) }
            }
            start()
        }
        server = srv
        val base = "http://127.0.0.1:${srv.address.port}"
        val epoch = AtomicLong(1L)
        val mediaId = "media-source://media_source/local/floor.png"
        val pendingWs = CopyOnWriteArrayList<(Boolean, Any?, JSONObject?) -> Unit>()

        fun makeCtx(holdWs: Boolean = false): VitroCardContext {
            val session = VitroSession(
                haBase = base,
                store = EntityStore(),
                accessToken = { "test-token" },
                callService = { _, _, _, _ -> },
                navigate = {},
                openMoreInfo = {},
                fetchHistory = { _, _, done -> done(emptyMap()) },
                subscribeTemplate = { _, _ -> {} },
                callWs = { msg, done ->
                    if (msg.optString("type") == "media_source/resolve_media") {
                        val n = wsCalls.incrementAndGet()
                        val answer = JSONObject().put("url", "/media/floor.png?authSig=${sigSecret}_$n")
                        if (holdWs) pendingWs += { ok, res, err -> done(ok, res, err) }
                        else done(true, answer, null)
                    } else {
                        done(false, null, null)
                    }
                },
                haConnectionEpoch = { epoch.get() },
            )
            return VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))
        }

        // 1. Two concurrent loads in the same session join in-flight: 1 WS resolve and 1 HTTP download.
        val ctx1 = makeCtx(holdWs = true)
        var b1: Bitmap? = null
        var b2: Bitmap? = null
        ctx1.loadImage(mediaId) { b1 = it }
        ctx1.loadImage(mediaId) { b2 = it }
        assertEquals("concurrent loads share one WS resolve", 1, wsCalls.get())
        assertEquals(1, pendingWs.size)
        pendingWs.removeAt(0)(true, JSONObject().put("url", "/media/floor.png?authSig=${sigSecret}_1"), null)
        drainMain { b1 != null && b2 != null }
        assertNotNull(b1)
        assertTrue("concurrent loads receive the same cached bitmap", b1 === b2)
        assertEquals("concurrent loads perform only one HTTP download", 1, httpCalls.get())

        // 2. Subsequent load (e.g. floorplan toggle back on) hits bitmap cache: 0 extra WS or HTTP calls.
        var b3: Bitmap? = null
        ctx1.loadImage(mediaId) { b3 = it }
        drainMain { b3 != null }
        assertTrue("repeat load reuses cached bitmap", b3 === b1)
        assertEquals(1, wsCalls.get())
        assertEquals(1, httpCalls.get())

        // 3. Different color depth (fullColor = true) uses its own cache entry (same epoch WS URL still cached).
        var bFull: Bitmap? = null
        ctx1.loadImage(mediaId, fullColor = true) { bFull = it }
        drainMain { bFull != null }
        assertNotNull(bFull)
        assertFalse("fullColor uses separate bitmap entry", bFull === b1)
        assertEquals(1, wsCalls.get())
        assertEquals(2, httpCalls.get())

        // 4. Connection epoch change misses cache and re-resolves + re-fetches.
        epoch.set(2L)
        var bReconnect: Bitmap? = null
        ctx1.loadImage(mediaId) { bReconnect = it }
        assertEquals(2, wsCalls.get())
        pendingWs.removeAt(0)(true, JSONObject().put("url", "/media/floor.png?authSig=${sigSecret}_2"), null)
        drainMain { bReconnect != null }
        assertNotNull(bReconnect)
        assertEquals(3, httpCalls.get())

        // 5. Different session does not share another session's cached media-source entry.
        val ctx2 = makeCtx(holdWs = false)
        var bOtherSession: Bitmap? = null
        ctx2.loadImage(mediaId) { bOtherSession = it }
        drainMain { bOtherSession != null }
        assertNotNull(bOtherSession)
        assertEquals(3, wsCalls.get())
        assertEquals(4, httpCalls.get())

        // 6. Signed URL never enters cache keys or diagnostic logs.
        assertFalse(sigSecret in ImageLoads.describe())
        assertNull(VitroImageCache.getBitmap("$base/media/floor.png?authSig=${sigSecret}_1"))

        // A thumbnail and a full-size request for the same media ID must work in either order.
        fun picture(ctx: VitroCardContext, cap: Int): Bitmap {
            var got: Bitmap? = null
            ctx.loadImage(mediaId, maxDim = cap) { got = it }
            drainMain { got != null }
            return requireNotNull(got)
        }
        val small = picture(ctx2, 3)
        assertEquals(3, small.width)
        assertTrue(small === picture(ctx2, 3))
        assertTrue(bOtherSession === picture(ctx2, VitroCardContext.MAX_IMAGE_DIM))
        val ctx3 = makeCtx()
        assertEquals(3, picture(ctx3, 3).width)
        assertEquals(12, picture(ctx3, VitroCardContext.MAX_IMAGE_DIM).width)
    }

    @Test
    fun mediaSourceImageEntityRetriesAfterFailedLoadAndClearsWhenPictureLost() {
        val png = testPngBytes(12, 12)
        val shouldFail = java.util.concurrent.atomic.AtomicBoolean(true)
        val httpCalls = AtomicInteger(0)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/api/image_proxy/image.doorbell") { ex ->
                httpCalls.incrementAndGet()
                if (shouldFail.get()) {
                    ex.sendResponseHeaders(500, -1)
                    ex.close()
                } else {
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, png.size.toLong())
                    ex.responseBody.use { it.write(png) }
                }
            }
            start()
        }
        server = srv
        val base = "http://127.0.0.1:${srv.address.port}"
        val store = EntityStore()
        store.putLocal(EntityState("image.doorbell", "2026-12-22T01:00:00Z", mapOf("access_token" to "tok1")))
        val session = VitroSession(
            haBase = base,
            store = store,
            accessToken = { "test-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
        )
        val ctx = VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))

        val picCard = PictureCardView(
            ctx,
            CardConfig("picture", raw = JSONObject("""{"type":"picture","image":"media-source://image/image.doorbell"}""")),
        )
        val elCard = PictureElementsCardView(
            ctx,
            CardConfig("picture-elements", raw = JSONObject("""{"type":"picture-elements","image":"media-source://image/image.doorbell"}""")),
        )
        val picIv = firstImageView(picCard)
        val elIv = firstImageView(elCard)

        // 1. Initial load returns HTTP 500: both cards remain empty and clear their pending URL.
        drainMain { httpCalls.get() >= 1 && ImageLoads.describe().isEmpty() }
        assertNull("picture card stays empty after failed load", picIv.drawable)
        assertNull("picture-elements stays empty after failed load", elIv.drawable)

        // 2. Server recovers; another state update with the SAME URL retries and succeeds on both cards.
        shouldFail.set(false)
        store.putLocal(EntityState("image.doorbell", "2026-12-22T01:00:00Z", mapOf("access_token" to "tok1", "friendly_name" to "Doorbell")))
        drainMain { picIv.drawable is BitmapDrawable && elIv.drawable is BitmapDrawable }
        assertTrue("picture card retried and loaded bitmap", picIv.drawable is BitmapDrawable)
        assertTrue("picture-elements retried and loaded bitmap", elIv.drawable is BitmapDrawable)

        // 3. Entity loses its access_token / entity_picture: both cards clear the old picture instead of keeping it.
        store.putLocal(EntityState("image.doorbell", "unavailable", emptyMap()))
        drainMain { picIv.drawable == null && elIv.drawable == null }
        assertNull("picture card cleared old bitmap when entity lost picture", picIv.drawable)
        assertNull("picture-elements cleared old bitmap when entity lost picture", elIv.drawable)
    }

    @Test
    fun repeatedNoStateYetDoesNotClearShownOrLoadingMediaImage() {
        val png = testPngBytes(12, 12, color = 0xFF4488CC.toInt())
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/media/front.png") { ex ->
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, png.size.toLong())
                ex.responseBody.use { it.write(png) }
            }
            start()
        }
        server = srv
        val base = "http://127.0.0.1:${srv.address.port}"
        val store = EntityStore() // unloaded: isMissing("image.front") == false
        val pendingWs = CopyOnWriteArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
        val session = VitroSession(
            haBase = base,
            store = store,
            accessToken = { "test-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
            callWs = { msg, done ->
                if (msg.optString("type") == "media_source/resolve_media") {
                    pendingWs += done
                } else {
                    done(false, null, null)
                }
            },
        )
        val ctx = VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))

        val picCard = PictureCardView(
            ctx,
            CardConfig("picture", raw = JSONObject("""{"type":"picture","image":"media-source://image/image.front"}""")),
        )
        val elCard = PictureElementsCardView(
            ctx,
            CardConfig("picture-elements", raw = JSONObject("""{"type":"picture-elements","image":"media-source://image/image.front"}""")),
        )
        val host = android.widget.LinearLayout(activity).apply {
            addView(picCard)
            addView(elCard)
        }
        activity.setContentView(host)
        shadowOf(Looper.getMainLooper()).idle()
        val picIv = firstImageView(picCard)
        val elIv = firstImageView(elCard)
        assertTrue("resolve_media request started while store unloaded", pendingWs.isNotEmpty())

        // Repeated "no state yet" while load is still in-flight must NOT cancel or clear the pending load.
        store.renotifyAll()
        shadowOf(Looper.getMainLooper()).idle()
        while (pendingWs.isNotEmpty()) {
            pendingWs.removeAt(0)(true, JSONObject().put("url", "/media/front.png?authSig=OK"), null)
        }
        drainMain { picIv.drawable is BitmapDrawable && elIv.drawable is BitmapDrawable }
        assertTrue("picture card finished in-flight load after renotifyAll", picIv.drawable is BitmapDrawable)
        assertTrue("picture-elements finished in-flight load after renotifyAll", elIv.drawable is BitmapDrawable)

        // Repeated "no state yet" while image is already shown must NOT clear it.
        store.renotifyAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("picture card kept shown bitmap on repeated null before load", picIv.drawable is BitmapDrawable)
        assertTrue("picture-elements kept shown bitmap on repeated null before load", elIv.drawable is BitmapDrawable)

        // Once store marks snapshot loaded and entity is confirmed missing, both cards clear.
        store.markSnapshot(emptySet())
        drainMain { picIv.drawable == null && elIv.drawable == null }
        assertNull("picture card cleared once entity confirmed missing", picIv.drawable)
        assertNull("picture-elements cleared once entity confirmed missing", elIv.drawable)
    }
}
