/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.text.Spanned
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MdImageSpan
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.CardRead
import dev.glassworks.engine.vitro.ui.ImageBody
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.ImagePool
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.PlanPng
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32

/** One picture in cards of several sizes, asked for at once (#4153): how often it's fetched, and that every card gets it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SizedPictureLoadTest {
    private val asked = CopyOnWriteArrayList<String>()
    private val files = HashMap<String, ByteArray>()
    private val lifetimes = HashMap<String, String>()

    /** Files the server gives only once these are open. */
    private val held = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CountDownLatch>()
    private lateinit var server: HttpServer

    @Before fun serve() {
        VitroImageCache.clear()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool()
            createContext("/") { ex ->
                asked += ex.requestURI.path
                held[ex.requestURI.path]?.await(10, java.util.concurrent.TimeUnit.SECONDS)
                lifetimes[ex.requestURI.path]?.let { ex.responseHeaders.add("Cache-Control", it) }
                if (ex.requestURI.path == "/local/varies") ex.responseHeaders.add("Vary", "*")
                if (ex.requestURI.path == "/local/aged") ex.responseHeaders.add("Age", "40")
                val body = files[ex.requestURI.path]
                if (body == null) ex.sendResponseHeaders(404, -1) else { ex.sendResponseHeaders(200, if (ex.requestURI.path == "/chunked") 0L else body.size.toLong()); ex.responseBody.use { it.write(body) } }
                ex.close()
            }
            start()
        }
    }

    @After fun stop() {
        // Robolectric resets uptime between tests, while the decoder keeps the last trim deadline.
        PlanPng.resetForTests()
        server.stop(0)
    }

    private fun image(w: Int, h: Int, format: Bitmap.CompressFormat) =
        ByteArrayOutputStream().also { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).compress(format, 85, it) }.toByteArray()

    /** [png] made [bytes] longer by a chunk of zeros before its end, as the parity harness makes its oversized picture. */
    private fun padded(png: ByteArray, bytes: Int): ByteArray {
        val type = "vtPd".toByteArray()
        val data = ByteArray(bytes)
        val crc = CRC32().apply { update(type); update(data) }.value.toInt()
        fun int(v: Int) = ByteArray(4) { (v shr (24 - 8 * it)).toByte() }
        return png.copyOf(png.size - 12) + int(bytes) + type + data + int(crc) + png.copyOfRange(png.size - 12, png.size)
    }

    /** The long sides that cards [widths] px wide show of [path], in one row. */
    private fun shown(path: String, widths: List<Int>, room: Long? = null): List<Int> = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val store = EntityStore()
        val session = VitroSession(
            haBase = "http://127.0.0.1:${server.address.port}", store = store, accessToken = { "test-token" }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, _ -> {} }, callWs = { msg: JSONObject, done -> if (msg.optString("type") == "media_source/resolve_media") done(true, JSONObject().put("url", "/" + msg.getString("media_content_id").substringAfterLast('/')), null) else done(false, null, null) },
        )
        val ctx = testContext(a.get(), store, session = session)
        room?.let { session.big = BigPictures(it) }
        val row = LinearLayout(a.get())
        val seen = IntArray(widths.size)
        val cards = widths.map { w -> View(a.get()).also { row.addView(it, LinearLayout.LayoutParams(w, 100)) } }
        a.get().setContentView(row)
        cards.forEachIndexed { i, v -> SizedPicture(ctx, v) { PictureBox(v.width, 0, fills = true, most = 1440) }.load(path) { b -> if (b != null) seen[i] = maxOf(b.width, b.height) } }
        val end = System.currentTimeMillis() + 20_000
        while (seen.any { it == 0 } && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        seen.toList()
    }

    @Test fun markdownPicturesLoadAndTakeTapsWithSpacesAndUmlauts() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val path = "/local/Küche plan.png"
        files[path] = image(32, 24, Bitmap.CompressFormat.PNG)
        val svg = "data:image/svg+xml,%3Csvg width='32' height='24'%3E%3Ctitle%3EKüche plan%3C/title%3E%3Crect width='32' height='24'/%3E%3C/svg%3E"
        val taps = mutableListOf<String>()
        val store = EntityStore()
        val session = testSession(store, haBase = "http://127.0.0.1:${server.address.port}", navigate = { taps += it })
        val ctx = testContext(a.get(), store, session = session)
        val raw = JSONObject().put("type", "markdown").put("content", "Plan [![](<$path>)](/png) and [![](<$svg>)](/svg)")
        val card = MarkdownCardView(ctx, LovelaceParser.parseCard(raw))
        a.get().setContentView(card)
        ShadowLooper.idleMainLooper()
        val v = ParityViews.all(card).filterIsInstance<TextView>().single { it.text.startsWith("Plan") }
        val text = v.text as Spanned
        val images = text.getSpans(0, text.length, MdImageSpan::class.java)
        assertEquals(2, images.size)
        assertEquals("/local/K%C3%BCche%20plan.png", images.first().src)
        assertTrue(images.last().src.contains("K%C3%BCche%20plan"))
        assertEquals(32f, images.last().picture.svg?.intrinsicWidth)
        awaitCondition("PNG loaded", tick = { ShadowLooper.idleMainLooper() }) { images.first().picture.bitmap != null }
        assertEquals(listOf(path), asked)
        for (image in images) v.tapMarkdownAt(text.getSpanStart(image))
        assertEquals(listOf("/png", "/svg"), taps)
    }

    private fun gradient(format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(2200, 1238, Bitmap.Config.ARGB_8888)
        val paint = android.graphics.Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, 2200f, 1238f, 0xFF183058.toInt(), 0xFF88C0F0.toInt(), android.graphics.Shader.TileMode.CLAMP)
        }
        android.graphics.Canvas(bitmap).drawPaint(paint)
        return ByteArrayOutputStream().also { bitmap.compress(format, 85, it) }.toByteArray()
    }

    @Test fun oneDecodeAtFinalDepthForJpegPngAndChunked() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val session = testSession(haBase = "http://127.0.0.1:${server.address.port}")
        val ctx = testContext(a.get(), session.store, session = session)
        session.big = BigPictures(8L shl 20)
        val host = LinearLayout(a.get())
        a.get().setContentView(host)
        for (path in listOf("/image.jpg", "/image.png", "/chunked")) {
            val bytes = gradient(if (path.endsWith("png")) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG)
            files[path] = bytes
            lifetimes[path] = "no-store"
            val v = View(a.get())
            host.addView(v, LinearLayout.LayoutParams(648, 364))
            ShadowLooper.idleMainLooper()
            val owner = SizedPicture(ctx, v) { PictureBox(648, 364, true, 1440, maxPixels = BigPictures.MAX_CARD_PIXELS) }
            val replies = ArrayList<Pair<Int, Bitmap.Config?>>()
            val before = VitroCardContext.pendingImageLoads.get()
            owner.load(path) { if (it != null) replies += it.width to it.config }
            awaitImageLoads(before)
            assertEquals(path, listOf(704 to Bitmap.Config.ARGB_8888), replies)
            assertEquals(path, 1, asked.count { it == path })
            owner.clear()
            host.removeView(v)
        }
    }

    @Test fun heavyScrollKeepsWarmThumbnailsAvailable() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val session = testSession(haBase = "http://127.0.0.1:${server.address.port}")
        val ctx = testContext(a.get(), session.store, session = session)
        session.big = BigPictures(8L shl 20)
        val paths = List(8) { "/local/md-0${it + 1}.jpg" }
        val image = gradient(Bitmap.CompressFormat.JPEG)
        val column = LinearLayout(a.get()).apply { orientation = LinearLayout.VERTICAL }
        val rows = paths.map { url ->
            files[url] = image
            lifetimes[url] = "public, max-age=2678400"
            View(a.get()).also { column.addView(it, LinearLayout.LayoutParams(700, 393)) }
        }
        val scroll = android.widget.ScrollView(a.get()).apply { addView(column) }
        a.get().setContentView(scroll)
        ShadowLooper.idleMainLooper()
        val before = VitroCardContext.pendingImageLoads.get()
        val shown = arrayOfNulls<Bitmap>(paths.size)
        for ((i, v) in rows.withIndex()) {
            SizedPicture(ctx, v) { PictureBox(700, 393, true, 1440) }.load(paths[i]) { shown[i] = it }
        }
        awaitImageLoads(before)
        val thumbnails = paths.filterIndexed { i, _ -> shown[i]?.width == 550 }
        assertEquals("offscreen thumbnails were loaded", 4, thumbnails.size)
        var hits = 0
        for (y in listOf(786, 1572, 2358, 1572, 786, 0)) {
            scroll.scrollTo(0, y)
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(scroll.viewTreeObserver, "dispatchOnScrollChanged")
            ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
            awaitImageLoads(before)
            hits += thumbnails.count { path ->
                val key = VitroImageCache.accessKey(ctx.absoluteUrl(path)!!, false)
                VitroImageCache.getBitmap(key)?.width == 550
            }
        }
        assertEquals("every warm thumbnail is still available after each scroll", thumbnails.size * 6, hits)
    }

    @Test fun compressedPhotosGiveWayToThePagesThumbnails() {
        val url = "/local/large"
        lifetimes[url] = "max-age=600"
        files[url] = gradient(Bitmap.CompressFormat.JPEG)
        val key = VitroImageCache.accessKey("http://127.0.0.1:${server.address.port}$url", false)
        fun thumbnail(i: Int) = VitroImageCache.putBitmap("photo$i", Bitmap.createBitmap(1024, 512, Bitmap.Config.RGB_565), VitroImageCache.generation)
        repeat(11, ::thumbnail)
        shown(url, listOf(768))
        assertTrue(VitroImageCache.encoded(key) != null)
        thumbnail(11) // A plain LRU would drop photo0 instead of the newer compressed body.
        assertEquals(null, VitroImageCache.encoded(key))
        shown(url, listOf(896))
        assertEquals(12, (0..11).count { VitroImageCache.getBitmap("photo$it") != null })
        assertEquals(12288, VitroImageCache.bitmapSizeKb())
    }

    @Test fun compressedPhotosExpireOnTrimOrNewAccount() {
        val url = "/local/same"
        val key = VitroImageCache.accessKey("http://127.0.0.1:${server.address.port}$url", false)
        files[url] = gradient(Bitmap.CompressFormat.JPEG)
        lifetimes[url] = "public, max-age=60"
        VitroImageCache.noteToken("account-one")
        shown(url, listOf(768))
        assertTrue(VitroImageCache.encoded(key) != null)
        assertEquals(null, VitroImageCache.encoded(key.replaceFirst("signed|", "public|")))
        VitroImageCache.noteToken("account-two")
        assertEquals(null, VitroImageCache.encoded(key))
        shown(url, listOf(768))
        assertTrue(VitroImageCache.encoded(key) != null)
        VitroCardContext.clearImageCache() // sign-out
        assertEquals(null, VitroImageCache.encoded(key))
        shown(url, listOf(768))
        assertTrue(VitroImageCache.encoded(key) != null)
        VitroImageCache.trim(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(null, VitroImageCache.encoded(key))
    }

    @Test fun aBodyOverOneMiBDoesNotPushOutThumbnails() {
        val path = "/large.png"
        lifetimes[path] = "max-age=60"
        files[path] = padded(image(2200, 1238, Bitmap.CompressFormat.PNG), 1024 * 1024)
        val thumbnail = Bitmap.createBitmap(320, 180, Bitmap.Config.RGB_565)
        VitroImageCache.putBitmap("thumbnail", thumbnail, VitroImageCache.generation)
        shown(path, listOf(648))
        assertEquals(null, VitroImageCache.encoded(VitroImageCache.accessKey("http://127.0.0.1:${server.address.port}$path", false)))
        shown(path, listOf(750))
        assertEquals(2, asked.size)
        assertTrue(VitroImageCache.getBitmap("thumbnail") === thumbnail)
    }

    @Test fun cacheablePhotosPayForOneResponseAcrossSizesAndVisits() {
        for ((path, policy) in listOf("/api/media_player_proxy/player" to "max-age=3600", "/local/photo" to "public, max-age=2678400")) {
            files[path] = image(2200, 1238, Bitmap.CompressFormat.JPEG)
            lifetimes[path] = policy
            assertEquals(listOf(704), shown(path, listOf(648), 8L shl 20))
            assertEquals(listOf(768), shown(path, listOf(750), 8L shl 20))
            assertEquals(1, asked.count { it == path })
            VitroImageCache.clear()
            assertEquals(listOf(704), shown(path, listOf(648), 8L shl 20))
            assertEquals(2, asked.count { it == path })
        }
    }

    @Test fun aRetryStartsWithoutThePreviousExpiryOrBody() {
        val read = CardRead(false, null)
        fun respond(path: String, policy: String) {
            lifetimes[path] = policy
            files[path] = byteArrayOf(1)
            val conn = java.net.URL("http://127.0.0.1:${server.address.port}$path").openConnection() as java.net.HttpURLConnection
            try { read.response(conn) } finally { conn.disconnect() }
        }
        respond("/first", "public, max-age=60")
        assertTrue(read.expires > 0L)
        read.bytes = byteArrayOf(1)
        respond("/retry", "no-store")
        assertEquals(0L, read.expires)
        assertEquals(null, read.bytes)
    }

    @Test fun varyStarPreventsReuseEvenWithAFreshLifetime() {
        val path = "/local/varies"
        files[path] = image(2200, 1238, Bitmap.CompressFormat.JPEG)
        lifetimes[path] = "public, max-age=600"
        shown(path, listOf(648))
        shown(path, listOf(750))
        assertEquals(2, asked.size)
    }

    @Test fun aResponseAlreadyOlderThanMaxAgeIsNotKept() {
        val path = "/local/aged"
        files[path] = image(2200, 1238, Bitmap.CompressFormat.JPEG)
        lifetimes[path] = "private, max-age=30"
        shown(path, listOf(648))
        shown(path, listOf(750))
        assertEquals(2, asked.size)
    }

    @Test fun anExpiredBodyIsNotUsedForAnotherSize() {
        val path = "/local/expiry"
        files[path] = image(2200, 1238, Bitmap.CompressFormat.JPEG)
        lifetimes[path] = "private, max-age=30"
        shown(path, listOf(648))
        shown(path, listOf(750))
        assertEquals(1, asked.size)
        ShadowLooper.idleMainLooper(31, TimeUnit.SECONDS)
        shown(path, listOf(841))
        assertEquals(2, asked.size)
    }

    @Test fun onlyFreshBodiesCanBeUsedAcrossVisits() {
        for (policy in listOf("no-store", "no-cache, max-age=600", "private", "public, max-age=0")) {
            val path = "/local/uncached" + asked.size
            files[path] = image(2200, 1238, Bitmap.CompressFormat.JPEG)
            lifetimes[path] = policy
            assertEquals(listOf(704), shown(path, listOf(648), 8L shl 20))
            assertEquals(listOf(768), shown(path, listOf(750), 8L shl 20))
            assertEquals(policy, 2, asked.count { it == path })
        }
    }

    @Test fun aSharpPhotoThatCannotFitStillShowsItsOrdinaryCopy() {
        files["/wide.jpg"] = image(1920, 1080, Bitmap.CompressFormat.JPEG)
        assertEquals(listOf(480), shown("/wide.jpg", listOf(1008), room = 1024L * 1024))
        assertEquals(1, asked.size)
    }

    @Test fun oversizedAlbumAtFourWidthsWithLittleRoomLeft() {
        val path = "/album.oversized.png"
        val png = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/images/album.png").readBytes()
        files[path] = padded(png, 13 shl 20)
        // Enough room for the first 1008 × 567 estimate alone in the original loader.
        val widths = listOf(1008, 486, 747, 225)
        assertEquals(listOf(300, 300, 300, 300), shown(path, widths, room = 4_700_000L))
        assertEquals("one file spool for all four widths", 1, asked.size)
    }

    @Test fun oversizedAlbumNeedsOneSpoolEvenWhenOnlyTheFirstCardReservesColor() {
        val path = "/album.oversized.png"
        val png = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/fixtures/images/album.png").readBytes()
        files[path] = padded(png, 13 shl 20)
        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            val session = testSession(haBase = "http://127.0.0.1:${server.address.port}")
            val ctx = testContext(a.get(), session.store, session = session)
            // Draw 14, batch 1088. All four widths can use the original 300 px square.
            val widths = listOf(1008, 486, 747, 225)
            val seen = arrayOfNulls<Bitmap>(widths.size)
            widths.forEachIndexed { i, w ->
                val box = PictureBox(w, 0, fills = true, most = 8100, filterPng = true)
                ctx.loadImage(path, fullColor = i == 0, box = box) { seen[i] = it }
            }
            val end = System.currentTimeMillis() + 20_000
            while (seen.any { it == null } && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
            assertEquals(listOf(300, 300, 300, 300), seen.map { it?.width })
            assertEquals("another download can block on the one file spool", 1, asked.size)
            assertTrue(seen.all { it === seen[0] })
        }
    }

    @Test fun aPictureTooLargeForMemoryReachesEveryCard() {
        files["/big.png"] = padded(image(300, 300, Bitmap.CompressFormat.PNG), 13 shl 20)
        assertEquals(listOf(300, 300, 300, 300), shown("/big.png", listOf(150, 324, 400, 500)))
        assertEquals("fetched once: it has one size for all of them", 1, asked.size)
    }

    /** An SVG has no size to be scaled from: each card draws it at its own px, and cards of one size share it (#2207). */
    @Test fun anSvgIsDrawnAtEachCardsSize() {
        files["/plan.svg"] = """<svg xmlns="http://www.w3.org/2000/svg" width="1600" height="1000"><rect width="1600" height="1000" fill="#123456"/></svg>""".toByteArray()
        assertEquals(listOf(1000, 200, 640, 200), shown("/plan.svg", listOf(1000, 200, 640, 200)))
        assertEquals("once for each size: $asked", 3, asked.size)
        assertEquals("the small ones later, from the cache", listOf(640, 200), shown("/plan.svg", listOf(640, 200)))
        assertEquals("$asked", 3, asked.size)
    }

    @Test fun aSmallSvgIsCachedAtEachDrawnSize() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val session = testSession(haBase = "http://localhost:${server.address.port}")
        val ctx = testContext(a.get(), session.store, session = session)
        files["/portrait.svg"] = """<svg xmlns="http://www.w3.org/2000/svg" width="1000" height="1600"><rect width="1000" height="1600"/></svg>""".toByteArray()
        fun portrait(side: Int): Pair<Int, Int>? {
            val box = PictureBox(side, side, fills = true, most = 720, small = true)
            val got = ArrayList<Bitmap?>()
            ctx.loadImage("/portrait.svg", box = box) { got += it }
            val end = System.currentTimeMillis() + 10_000
            while (got.isEmpty() && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
            return got.single()?.let { it.width to it.height }
        }
        assertEquals(48 to 77, portrait(48))
        assertEquals(60 to 96, portrait(60))
        assertEquals(48 to 77, portrait(48))
        assertEquals("each size fetched only once", 2, asked.size)
    }

    @Test fun bothDepthsWaitForReconnectAfterAPartialJpeg() = retryBothDepths(200)

    @Test fun bothDepthsWaitForReconnectAfterProxyOrSignInFailure() {
        for (code in listOf(401, 502, 503, 504)) retryBothDepths(code)
    }

    private fun retryBothDepths(code: Int) = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val path = "/retry-$code.jpg"
        val body = gradient(Bitmap.CompressFormat.JPEG)
        server.createContext(path) { ex ->
            asked += path
            val first = asked.count { it == path } == 1
            if (first && code != 200) {
                ex.sendResponseHeaders(code, -1)
            } else {
                ex.responseHeaders.add("Cache-Control", "max-age=60")
                ex.responseHeaders.add("Connection", "close")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.write(body, 0, if (first) body.size / 2 else body.size)
                ex.responseBody.flush()
            }
            ex.close()
        }
        val listeners = mutableListOf<(Boolean) -> Unit>()
        val session = testSession(haBase = "http://127.0.0.1:${server.address.port}", watchConnection = { heard ->
            listeners += heard
            { listeners -= heard }
        })
        val ctx = testContext(a.get(), session.store, session = session)
        val key = VitroImageCache.accessKey(ctx.absoluteUrl(path)!!, false)
        val row = LinearLayout(a.get())
        a.get().setContentView(row)
        val owners = List(2) { View(a.get()).also { row.addView(it, LinearLayout.LayoutParams(700, 394)) } }
        ShadowLooper.idleMainLooper()
        val replies = List(2) { mutableListOf<Int?>() }
        var refused = 0
        val before = VitroCardContext.pendingImageLoads.get()
        owners.forEachIndexed { i, view ->
            ctx.loadImage(path, view, fullColor = i == 0, box = PictureBox(700, 394, true, 1440), refused = { refused++ }) {
                replies[i] += it?.width
            }
        }
        awaitImageLoads(before)
        assertEquals(1, asked.count { it == path })
        assertEquals(listOf(listOf(null), listOf(null)), replies)
        assertEquals(0, refused)
        assertEquals(null, VitroImageCache.encoded(key))
        assertTrue(!VitroImageCache.knowsShape(key))
        assertEquals(0, VitroImageCache.bitmapSizeKb())
        listeners.single()(true)
        ShadowLooper.idleMainLooper()
        awaitImageLoads(before)
        assertEquals(listOf(listOf(null, 704), listOf(null, 704)), replies)
        assertEquals(0, refused)
        assertTrue(listeners.isEmpty())
        VitroImageCache.clear()
    }

    @Test fun anotherDepthGetsOneTurnAfterAnUndecodable200() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val path = "/broken-first"
        val body = image(1920, 1080, Bitmap.CompressFormat.JPEG)
        server.createContext(path) { ex ->
            asked += path
            val bytes = if (asked.size == 1) ByteArray(200) else body
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        val session = testSession(haBase = "http://127.0.0.1:${server.address.port}")
        val ctx = testContext(a.get(), session.store, session = session)
        val before = VitroCardContext.pendingImageLoads.get()
        val replies = ArrayList<Int?>()
        repeat(4) { i ->
            ctx.loadImage(path, fullColor = i == 0, box = PictureBox(700, 0, true, 1440)) { replies += it?.width }
        }
        awaitImageLoads(before)
        assertEquals("one retry shared by all three low-depth waiters", 2, asked.size)
        assertEquals(listOf(null, 704, 704, 704), replies)
    }

    @Test fun cardsOfDifferentSizesShareOneResponse() {
        files["/photo.jpg"] = image(1920, 1080, Bitmap.CompressFormat.JPEG)
        assertEquals(listOf(640, 640, 480), shown("/photo.jpg", listOf(600, 620, 200)))
        assertEquals("one body for both sizes", 1, asked.size)
    }

    /** Home Assistant's media, too, whose address is asked for first (#4500). */
    @Test fun mediaOfOneSizeSharesAFetch() {
        files["/photo.jpg"] = image(1920, 1080, Bitmap.CompressFormat.JPEG)
        assertEquals(listOf(640, 640, 480), shown("media-source://media_source/local/photo.jpg", listOf(600, 620, 200)))
        assertEquals("once for the two large ones, once for the small: $asked", 2, asked.size)
        files.clear()
        shownNothing("media-source://media_source/local/gone.jpg", 3)
    }

    /**
     * Media whose address Home Assistant doesn't give: it says no, or the connection drops before it answers, or it never does. Each card
     * that waits for the picture's size hears that nothing came, and the next try asks again.
     */
    @Test fun mediaWithoutAnAddressKeepsNoCardWaiting() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        files["/photo.jpg"] = image(1920, 1080, Bitmap.CompressFormat.JPEG)
        var epoch = 1L
        val questions = ArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
        val session = VitroSession(
            haBase = "http://127.0.0.1:${server.address.port}", store = EntityStore(), accessToken = { "test-token" }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, _ -> {} }, callWs = { _: JSONObject, done -> questions += done },
            haConnectionEpoch = { epoch },
        )
        val ctx = testContext(a.get(), session.store, session = session)
        fun ask(): MutableList<Bitmap?> = ArrayList<Bitmap?>().also { got ->
            for (w in listOf(600, 620, 200)) ctx.loadImage("media-source://media_source/local/photo.jpg", box = PictureBox(w, 0, fills = true, most = 1440)) { got += it }
            ShadowLooper.idleMainLooper()
        }
        fun await(what: String, got: List<Bitmap?>, wanted: List<Int?>) {
            val end = System.currentTimeMillis() + 20_000
            while (got.size < 3 && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
            assertEquals(what, wanted, got.map { it?.width }.sortedByDescending { it ?: 0 })
        }
        val none = listOf<Int?>(null, null, null)
        val refused = ask()
        assertEquals("asked once for all three", 1, questions.size)
        questions[0](false, null, null)
        await("Home Assistant says no", refused, none)
        val dropped = ask()
        assertEquals("the next try asks again", 2, questions.size)
        epoch++
        questions[1](false, null, null)
        await("the connection dropped", dropped, none)
        val lost = ask()
        assertEquals(3, questions.size)
        epoch++
        val last = ask()
        assertEquals("a new connection, a new question", 4, questions.size)
        await("the one that was never answered", lost, none)
        questions[3](true, JSONObject().put("url", "/photo.jpg"), null)
        await("and now it's there", last, listOf(640, 640, 480))
        questions[2](true, JSONObject().put("url", "/photo.jpg"), null)
        ShadowLooper.idleMainLooper()
        assertEquals("an answer that comes too late changes nothing", listOf(3, 3), listOf(lost.size, last.size))
    }

    /** A picture-entity card of [width] px whose gate has a picture for each state, as high as they are, or [height] px. */
    private inner class Gate(a: Activity, width: Int, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT, photo: ByteArray? = null) {
        private val store = EntityStore()
        private val session = VitroSession(
            haBase = "http://127.0.0.1:${server.address.port}", store = store, accessToken = { "test-token" }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, _ -> {} }, callWs = { _: JSONObject, done -> done(false, null, null) },
        )
        private val config = LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"cover.gate","state_image":{"open":"/open.jpg","closed":"/closed.jpg","stuck":"/bad.jpg"}}"""))
        val card: PictureCardView
        val size get() = (ParityViews.all(card).filterIsInstance<ImageView>().first().drawable as? BitmapDrawable)?.bitmap?.let { it.width to it.height }

        init {
            files["/open.jpg"] = photo ?: image(1920, 1080, Bitmap.CompressFormat.JPEG)
            files["/closed.jpg"] = image(1280, 1280, Bitmap.CompressFormat.JPEG)
            files["/bad.jpg"] = ByteArray(200) // not a picture
            session.big = BigPictures(64L shl 20)
            store.putLocal(EntityState("cover.gate", "open", emptyMap()))
            card = PictureCardView(testContext(a, store, session = session), config)
            a.setContentView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(card, LinearLayout.LayoutParams(width, height)) })
        }

        fun turns(state: String) { store.putLocal(EntityState("cover.gate", state, emptyMap())); ShadowLooper.idleMainLooper() }

        fun await(what: String, wanted: Pair<Int, Int>) {
            until { size == wanted }
            // And stays so.
            repeat(20) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(5) }
            assertEquals(what, wanted, size)
        }

        fun until(there: () -> Boolean) {
            val end = System.currentTimeMillis() + 10_000
            while (!there() && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(5) }
        }
    }

    @Test fun twoNearbyPhotoWidthsShareTheSamePageLimit() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        files["/same.jpg"] = File("src/test/parity/fixtures/images/photo-large.jpg").readBytes()
        val store = EntityStore()
        val session = testSession(store, haBase = "http://localhost:${server.address.port}")
        val limit = 1_300_000L // Room for two dithered copies or one full-color image, including graphics memory.
        val budget = BigPictures(limit)
        session.big = budget
        val ctx = testContext(a.get(), store, session = session)
        val row = LinearLayout(a.get()).also { a.get().setContentView(it) }
        val seen = arrayOfNulls<Bitmap>(2)
        for ((i, width) in listOf(496, 499).withIndex()) {
            val view = View(a.get()).also { row.addView(it, LinearLayout.LayoutParams(width, 100)) }
            SizedPicture(ctx, view) { PictureBox(view.width, 0, true, 1440, jpegHeight = 0) }.load("/same.jpg") { seen[i] = it }
            awaitCondition("photo $i", tick = { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS) }) { seen[i] != null }
        }
        // The first card gives up full color on the picture thread. Its old pixels count through the next frame.
        assertTrue(seen.filterNotNull().count { it.config == Bitmap.Config.ARGB_8888 } < 2)
        awaitCondition("both reduced copies displayed", tick = { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS) }) {
            seen.all { it?.config == Bitmap.Config.RGB_565 } && !budget.releasing
        }
        assertEquals(listOf(496, 499), seen.map { it?.width })
        assertTrue("page holds ${budget.used} bytes", budget.used in 1..limit)
    }

    /** #5032: the browser scales this JPEG once. A second filter blurs the window grids and sun. */
    @Test fun thePhotographIsDrawnOneToOneAfterTheSidebarSettles() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val gate = Gate(a.get(), 498, photo = File("src/test/parity/fixtures/images/photo-large.jpg").readBytes())
        val image = ParityViews.all(gate.card).filterIsInstance<ImageView>().first()
        fun settle() {
            gate.until { gate.size != null && gate.size == (image.width to image.height) }
            assertEquals("one bitmap pixel per view pixel", image.width to image.height, gate.size)
            assertEquals(ImageView.ScaleType.FIT_XY, image.scaleType)
            assertTrue(image.imageMatrix.isIdentity)
        }
        settle()
        fun slide(width: Int) {
            val start = gate.card.width
            val before = asked.size
            val shown = gate.size
            for (i in 1..12) {
                gate.card.layoutParams = gate.card.layoutParams.apply { this.width = start + (width - start) * i / 12 }
                ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
                assertEquals("keep the last picture during the slide", shown, gate.size)
            }
            settle()
            assertEquals(width, gate.card.width)
            assertTrue("at most one read at the settled width", asked.size - before <= 1)
        }
        slide(754)
        slide(498)
    }

    /** The pictures of a `state_image` are as sharp as a card's own (#4500), and each is read by its own shape: a square one before it made the card higher. */
    @Test fun aStatesPictureIsReadByItsOwnShape() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val gate = Gate(a.get(), 600)
        gate.await("open", 598 to 336)
        val door = java.util.concurrent.CountDownLatch(1)
        held["/closed.jpg"] = door
        try {
            gate.turns("closed")
            gate.until { "/closed.jpg" in asked }
            assertTrue("/closed.jpg" in asked)
            assertEquals("the last one stays till it's there", 598 to 336, gate.size)
        } finally {
            door.countDown()
        }
        gate.await("closed", 640 to 640)
        gate.turns("open")
        gate.await("open again, no larger", 598 to 336)
        gate.turns("stuck")
        gate.until { "/bad.jpg" in asked }
        gate.turns("open")
        gate.await("and after a broken one", 598 to 336)
    }

    /** In a card that's as high as its place, the picture covers that, whatever was there before. */
    @Test fun aStatesPictureCoversACardOfAnotherHeight() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val gate = Gate(a.get(), 1200, 700)
        gate.await("open", 1280 to 720)
        gate.turns("closed")
        gate.await("closed", 1216 to 1216)
        gate.turns("open")
        gate.await("open again, not only as wide as the card", 1280 to 720)
    }

    /** A state that comes back before the other one's picture is there: the card goes on with the one it shows, which gets sharper as the card grows. */
    @Test fun aStateThatComesBackAtOnceKeepsItsPicture() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val gate = Gate(a.get(), 600)
        gate.await("open", 598 to 336)
        val door = java.util.concurrent.CountDownLatch(1)
        held["/closed.jpg"] = door
        gate.turns("closed")
        gate.until { "/closed.jpg" in asked }
        gate.turns("open")
        door.countDown()
        gate.await("still open", 598 to 336)
        gate.card.layoutParams = gate.card.layoutParams.apply { width = 1200 }
        gate.await("sharper in a wider card", 1198 to 674)
    }

    private inner class Plans(activity: Activity) {
        private val started = System.nanoTime()
        private val store = EntityStore()
        private val ctx = testContext(activity, store, session = testSession(store, haBase = "http://localhost:${server.address.port}"))
        private val row = LinearLayout(activity).also { activity.setContentView(it) }
        val widths = ArrayList<Int>()
        init {
            ctx.session.bigPictures(activity)
            files["/plan.png"] = java.io.File("src/test/parity/fixtures/images/thin-walls.png").readBytes()
        }
        fun load(w: Int = 223): View {
            val v = View(row.context).also { row.addView(it, LinearLayout.LayoutParams(w, 100)) }
            val n = widths.size
            SizedPicture(ctx, v) { PictureBox(v.width, 0, true, 1440, filterPng = true) }.load("/plan.png") {
                widths += it?.width ?: 0
            }
            awaitCondition("picture", tick = { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS) }) { widths.size > n }
            return v
        }
        fun resize(v: View, w: Int) {
            v.layoutParams.width = w
            v.layout(0, 0, w, v.height)
            advance(300)
        }
        fun advance(ms: Long) {
            ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
            awaitCondition("picture deliveries", tick = { ShadowLooper.idleMainLooper() }) { ImageLoads.startedSince(started) == 0 }
        }
    }

    @Test fun aPlanRecoversOnTheSameCardAfterTheLastLowMemorySignal() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val p = Plans(a.get())
        PlanPng.lowMemory()
        p.load()
        p.advance(5000)
        PlanPng.lowMemory()
        p.advance(6000)
        assertEquals(listOf(480), p.widths)
        assertEquals(1, asked.size)
        p.advance(5000)
        assertEquals(listOf(480, 223), p.widths)
        assertEquals(2, asked.size)
    }

    @Test fun aFallbackDoesNotPoisonAnotherCardAtTheSameAddress() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val p = Plans(a.get())
        PlanPng.lowMemory()
        val v = p.load()
        (v.parent as ViewGroup).removeView(v)
        p.advance(11000)
        p.load(148)
        assertEquals(listOf(480, 148), p.widths)
        assertEquals(2, asked.size)
    }

    @Test fun afterRecoveryAPhotoPngIsClassifiedOnlyOnce() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val p = Plans(a.get())
        val sky = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
        val row = IntArray(960) { android.graphics.Color.rgb(it / 4, 130, 220) }
        for (y in 0 until 540) sky.setPixels(row, 0, 960, 0, y, 960, 1)
        files["/plan.png"] = ByteArrayOutputStream().also { sky.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        sky.recycle()
        PlanPng.lowMemory()
        p.load()
        p.advance(11000)
        p.load(148)
        p.advance(30000)
        assertEquals("fallback, then one classification shared by both cards", 2, asked.size)
        assertTrue(p.widths.all { it == 480 })
    }

    @Test fun resizingUnderPressureKeepsTheFilteredPlanAndRetriesOnlyOnce() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val p = Plans(a.get())
        val v = p.load()
        assertEquals(listOf(223), p.widths)
        val limit = ImageBody.largestRead
        try {
            ImageBody.largestRead = 1
            p.resize(v, 248)
            assertEquals(2, asked.size)
            assertEquals(listOf(223), p.widths)
            p.advance(11000)
            p.advance(30000)
            assertEquals(3, asked.size)
            assertEquals(listOf(223), p.widths)
        } finally {
            ImageBody.largestRead = limit
        }
        p.resize(v, 260)
        assertEquals(listOf(223, 260), p.widths)
    }

    @Test fun aFailedSvgResizeWaitsForTheNextLayoutToTryAgain() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val gate = Gate(a.get(), 322) // 320 px inside the card's border
        gate.await("open", 480 to 270)
        val plan = """<svg xmlns="http://www.w3.org/2000/svg" width="800" height="400"><rect width="800" height="400"/></svg>""".toByteArray()
        files["/closed.jpg"] = plan
        gate.turns("closed")
        gate.await("the plan", 320 to 160)
        files.remove("/closed.jpg")
        gate.card.layoutParams = gate.card.layoutParams.apply { width = 642 }
        gate.until { asked.count { it == "/closed.jpg" } >= 2 && ImageLoads.size == 0 }
        gate.await("still showing the small plan", 320 to 160)
        assertEquals("no retry while idle", 2, asked.count { it == "/closed.jpg" })
        files["/closed.jpg"] = plan
        gate.card.viewTreeObserver.dispatchOnGlobalLayout()
        gate.await("the same box gets its sharp plan", 640 to 320)
        assertEquals("just one retry", 3, asked.count { it == "/closed.jpg" })
    }

    /** A photo there's no room for goes back to one small copy, which every card and the cache share: not one each. */
    @Test fun theSmallCopyIsSharedAndKept() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        files["/one.jpg"] = image(1920, 1080, Bitmap.CompressFormat.JPEG)
        val store = EntityStore()
        val session = VitroSession(
            haBase = "http://127.0.0.1:${server.address.port}", store = store, accessToken = { "test-token" }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, _ -> {} }, callWs = { _: JSONObject, done -> done(false, null, null) },
        )
        val ctx = testContext(a.get(), store, session = session)
        session.big = BigPictures(1024) // room for none
        val row = LinearLayout(a.get())
        a.get().setContentView(row)
        val seen = HashMap<Int, Bitmap>()
        fun card(i: Int, w: Int) {
            val v = View(a.get()).also { row.addView(it, LinearLayout.LayoutParams(w, 100)) }
            SizedPicture(ctx, v) { PictureBox(v.width, 0, fills = true, most = 1440) }.load("/one.jpg") { b -> if (b != null) seen[i] = b }
            val end = System.currentTimeMillis() + 20_000
            while (seen[i] == null && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(5) }
        }
        card(0, 1400)
        assertEquals("no room: the small one", 480, seen[0]!!.width)
        card(1, 1390)
        assertEquals("the second card's is the first one's", System.identityHashCode(seen[0]), System.identityHashCode(seen[1]))
        val fetched = asked.size
        card(2, 40)
        assertEquals("and a small card's, from the cache", System.identityHashCode(seen[0]), System.identityHashCode(seen[2]))
        assertEquals(fetched, asked.size)
    }

    /** A camera's still (picture-elements' `camera_image`, an area's) is read as before, however large its card. */
    @Test fun aCamerasStillIsNeverReadLarge() {
        files["/api/camera_proxy/camera.porch"] = image(1920, 1080, Bitmap.CompressFormat.JPEG)
        assertEquals(listOf(480, 480), shown("/api/camera_proxy/camera.porch?token=a", listOf(700, 200)))
    }

    /** One that isn't there fails for all of them at once, not one card after the other. */
    @Test fun aMissingPictureIsAskedForOnce() {
        shownNothing("/none.jpg", 3)
        assertEquals(1, asked.size)
    }

    @Test fun anotherSizeSharesA404UntilItIsDelivered() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val session = testSession(haBase = "http://localhost:${server.address.port}")
        val ctx = testContext(a.get(), session.store, session = session)
        val path = "/later.jpg"
        val before = VitroCardContext.pendingImageLoads.get()
        val results = ArrayList<Bitmap?>()
        val refused = ArrayList<Int>()
        fun ask(width: Int) {
            ctx.loadImage(path, box = PictureBox(width, 0, fills = true, most = 1440), refused = { refused += width }) { results += it }
        }

        ask(200)
        // Hold all workers after the first GET, without letting the main looper deliver the 404 yet.
        val idle = CountDownLatch(ImagePool.THREADS)
        val release = CountDownLatch(1)
        try {
            repeat(ImagePool.THREADS) { ImagePool.executor.execute { idle.countDown(); release.await() } }
            assertTrue(idle.await(10, TimeUnit.SECONDS))
            assertEquals(listOf(path), asked.toList())
            assertTrue(results.isEmpty())
            ask(300)
            ask(400)
        } finally {
            release.countDown()
        }
        awaitImageLoads(before)
        assertEquals(listOf<Bitmap?>(null, null, null), results)
        assertEquals(listOf(200, 300, 400), refused.sorted())
        assertEquals("one request for all three sizes", listOf(path), asked.toList())

        // The missing picture can appear later. A fresh request after delivery must reach the server.
        files[path] = image(80, 60, Bitmap.CompressFormat.JPEG)
        ask(300)
        awaitImageLoads(before)
        assertEquals(80, results.last()?.width)
        assertEquals(2, asked.size)
    }

    private fun shownNothing(path: String, cards: Int) = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val session = VitroSession(
            haBase = "http://127.0.0.1:${server.address.port}", store = EntityStore(), accessToken = { "test-token" }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, _ -> {} }, callWs = { _: JSONObject, done -> done(false, null, null) },
        )
        val ctx = testContext(a.get(), session.store, session = session)
        val row = LinearLayout(a.get())
        val views = List(cards) { i -> View(a.get()).also { row.addView(it, LinearLayout.LayoutParams(200 + 100 * i, 100)) } }
        a.get().setContentView(row)
        var ended = 0
        for (v in views) SizedPicture(ctx, v) { PictureBox(v.width, 0, fills = true, most = 1440) }.load(path) { ended++ }
        val end = System.currentTimeMillis() + 10_000
        while (ended < cards && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        assertEquals("each card hears that there's none", cards, ended)
    }
}
