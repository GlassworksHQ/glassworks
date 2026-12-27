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
import dev.glassworks.engine.vitro.ui.ImageBody
import dev.glassworks.engine.vitro.ui.ImagePool
import dev.glassworks.engine.vitro.ui.SnapshotFetch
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

    private val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path d="M0 0h24v24H0z"/></svg>""".toByteArray()

    /** A `stall` picture's body stops past the in-memory cap until this opens (its load holds the spool meanwhile). */
    private val stallGate = java.util.concurrent.CountDownLatch(1)

    /**
     * A `slow` picture's body comes a byte a second until this opens (its load holds one of the loader's threads
     * meanwhile, and never reaches the read timeout).
     */
    private val slowGate = java.util.concurrent.CountDownLatch(1)

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            requests += path
            haAuth += path to (ex.requestHeaders.getFirst("Authorization") ?: "")
            // HA (or its proxy) sending a picture elsewhere: to the CDN, to another of its own paths, or round in a loop.
            val redirect = when {
                path.contains("to-cdn") -> "http://$cdnHost/cdn/" + path.substringAfterLast('/')
                path.contains("to-self") -> "/local/banner.png"
                path.contains("loop") -> path
                else -> null
            }
            if (redirect != null) {
                ex.responseHeaders.add("Location", redirect)
                ex.sendResponseHeaders(if (path.contains("307")) 307 else 302, -1)
                ex.close()
                return@createContext
            }
            if (path.contains("slow")) {
                ex.sendResponseHeaders(200, small.size.toLong())
                ex.responseBody.use { out ->
                    var sent = 0
                    while (sent < small.size - 1 && !slowGate.await(1, java.util.concurrent.TimeUnit.SECONDS)) {
                        out.write(small, sent++, 1)
                        out.flush()
                    }
                    out.write(small, sent, small.size - sent)
                }
                return@createContext
            }
            if (path == "/local/utf16") {
                val body = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 2 1\"/>".toByteArray(Charsets.UTF_16)
                ex.responseHeaders.add("Content-Type", "image/svg+xml")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
                return@createContext
            }
            (svgs[path] ?: svgs["/local/plan.svg"]?.takeIf { path.startsWith("/local/many/") })?.let { body ->
                ex.responseHeaders.add("Content-Type", "image/svg+xml")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
                return@createContext
            }
            val body = if (path.contains("oversized") || path.contains("stall")) oversized else small
            // `chunked` (and `stall`) answer with no Content-Length (0 in HttpServer), as a streamed file does.
            ex.sendResponseHeaders(200, if (path.contains("chunked") || path.contains("stall")) 0 else body.size.toLong())
            ex.responseBody.use { out ->
                if (path.contains("stall")) {
                    val first = ImageBody.MAX_IMAGE_BYTES + (512 shl 10)
                    out.write(body, 0, first)
                    out.flush()
                    stallGate.await(60, java.util.concurrent.TimeUnit.SECONDS)
                    out.write(body, first, body.size - first)
                } else {
                    out.write(body)
                }
            }
        }
        // One thread per request: a stalled body doesn't hold the others' answers.
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        start()
    }
    private val base: String = "http://127.0.0.1:${server.address.port}"

    /** Each request HA's server had, and the `Authorization` it came with ("" for none). */
    private val haAuth = CopyOnWriteArrayList<Pair<String, String>>()
    private val bearer = "Bearer ${FakeHaServer.TOKEN}"

    /** Another host's pictures (a CDN's), and the `Authorization` each request came with ("" for none). */
    private val cdnRequests = CopyOnWriteArrayList<Pair<String, String>>()
    private val cdn = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            cdnRequests += ex.requestURI.path to (ex.requestHeaders.getFirst("Authorization") ?: "")
            // A third-party host sending a picture back to HA's origin (#1846).
            if (ex.requestURI.path.contains("to-ha")) {
                ex.responseHeaders.add("Location", "$base/local/banner.png")
                ex.sendResponseHeaders(302, -1)
                ex.close()
                return@createContext
            }
            val body = if (ex.requestURI.path.endsWith(".svg")) svg else small
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }
    private val cdnHost: String = "127.0.0.1:${cdn.address.port}"

    /** The SVG pictures the server has (#1804), and what the loader said about the ones it can't draw. */
    private val svgs: Map<String, ByteArray> by lazy {
        val open = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 200 100\" width=\"200\" height=\"100\">"
        mapOf(
            "/local/plan.svg" to "$open<rect width=\"200\" height=\"100\" fill=\"#a3be8c\"/></svg>",
            "/local/shadow.svg" to "$open<defs><filter id=\"s\"><feGaussianBlur stdDeviation=\"2\"/></filter></defs><rect width=\"9\" height=\"9\" filter=\"url(#s)\"/></svg>",
            "/local/broken.svg" to "<svg><g></svg>",
            "/local/plan2.svg" to "$open<rect width=\"200\" height=\"100\" fill=\"#a3be8c\"/></svg>",
            "/local/plan3.svg" to "$open<rect width=\"200\" height=\"100\" fill=\"#a3be8c\"/></svg>",
            "/local/commented.svg" to "<!--${"x".repeat(5000)}-->$open<rect width=\"200\" height=\"100\"/></svg>",
            "/local/huge.svg" to "$open<!--${"x".repeat(dev.glassworks.engine.vitro.ui.SvgPicture.MAX_SVG_BYTES)}--><rect width=\"200\" height=\"100\"/></svg>",
        ).mapValues { it.value.toByteArray() }
    }
    private val svgFallbacks = CopyOnWriteArrayList<Pair<String, String>>()

    @org.junit.Before fun newSession() {
        ImageBody.resetSpoolForTests()
        dev.glassworks.engine.vitro.ui.SvgFallback.clear()
        dev.glassworks.engine.vitro.ui.SvgPicture.resetForTests()
    }

    @After fun stop() {
        stallGate.countDown()
        slowGate.countDown()
        dev.glassworks.engine.vitro.ui.SvgFallback.clear()
        dev.glassworks.engine.vitro.ui.SvgPicture.resetForTests()
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        ImageBody.resetSpoolForTests()
        server.stop(0)
        (server.executor as? java.util.concurrent.ExecutorService)?.shutdownNow()
        cdn.stop(0)
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx(haBase: String = base) = VitroCardContext(
        context = activity, haBase = haBase, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, showToast = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        svgNeedsFrontend = { url, why -> svgFallbacks += url to why },
    )

    private fun load(url: String, haBase: String = base): Bitmap? {
        var got: Bitmap? = null
        var done = false
        ctx(haBase).loadImage(url) { got = it; done = true }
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

    private val spool get() = java.io.File(activity.cacheDir, ImageBody.SPOOL_DIR)
    private fun spooled() = spool.listFiles().orEmpty().toList()

    @Test fun aCancelledSnapshotGivesUpItsSpoolWaitWithoutNeedingAFreeWorker() {
        val release = ImageBody.holdSpoolForTests()
        val busy = java.util.concurrent.CountDownLatch(ImagePool.THREADS)
        val resume = java.util.concurrent.CountDownLatch(1)
        val request = SnapshotFetch()
        val results = mutableListOf<Bitmap?>()
        try {
            ctx().loadSnapshot("/camera.oversized.png", request) { results += it }
            // All three workers have moved on, so the GET has left its retry waiting for the spool.
            repeat(ImagePool.THREADS) {
                ImagePool.executor.execute {
                    busy.countDown()
                    resume.await(10, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
            assertTrue(busy.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1, requests.count { it == "/camera.oversized.png" })
            assertTrue(results.isEmpty())
            request.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf<Bitmap?>(null), results)
        } finally {
            resume.countDown()
            release()
        }
    }

    @Test fun aPictureOverTheCapLeavesNoFileBehind() {
        load("/local/plan.oversized.png")
        assertTrue("spooled pictures are deleted once decoded: ${spooled()}", spooled().isEmpty())
    }

    @Test fun aPictureFarPastAnyCapIsStillRefusedAndLeavesNoFile() {
        // The spool has its own cap: a body past it is never written out in full, and what was written goes.
        assertNull(ImageBody.decode(java.io.ByteArrayInputStream(oversized), expected = -1L, cacheDir = activity.cacheDir, max = 1 shl 10, spoolMax = 1L shl 20, fullColor = false))
        assertTrue("the file is deleted on the cap's early return: ${spooled()}", spooled().isEmpty())
    }

    @Test fun aBodyThatFailsMidSpoolLeavesNoFile() {
        val failing = object : java.io.InputStream() {
            var left = 3 shl 10
            override fun read(): Int = if (left-- > 0) 0 else throw java.io.IOException("connection reset")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) throw java.io.IOException("connection reset")
                val n = minOf(len, left)
                left -= n
                return n
            }
        }
        val thrown = runCatching { ImageBody.decode(failing, expected = -1L, cacheDir = activity.cacheDir, max = 1 shl 10, fullColor = false) }
        assertTrue("the failure reaches the load, which draws nothing", thrown.isFailure)
        assertTrue("and its file is gone: ${spooled()}", spooled().isEmpty())
    }

    @Test fun aSpoolTheDiskHasNoRoomForIsRefused() {
        // Its declared length (else the cap) and the reserve must fit in what the cache's volume has free.
        assertNull(ImageBody.decode(java.io.ByteArrayInputStream(oversized), expected = oversized.size.toLong(), cacheDir = activity.cacheDir,
            max = 1 shl 10, fullColor = false, reserve = Long.MAX_VALUE / 2))
        assertTrue(spooled().isEmpty())
    }

    @Test fun aSpoolLeftByAKilledProcessIsSweptBeforeTheFirstSpool() {
        // A process the low-memory killer ended mid-write leaves its file; the next process's first spool empties the folder.
        spool.mkdirs()
        val stale = java.io.File(spool, "image123.tmp").apply { writeBytes(ByteArray(10)) }
        ImageBody.forgetSweepForTests()
        assertNotNull(load("/local/plan.oversized.png"))
        assertTrue("swept: ${spooled()}", !stale.exists() && spooled().isEmpty())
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

    @Test fun anInnerSpaceIsRequestedPercentEncodedAsTheBrowserEncodesIt() {
        // Java's URL sends a space as it stands, which is no request line; the browser encodes it (%20).
        assertNotNull(load("/local/my banner.png"))
        assertEquals(listOf("/local/my banner.png"), requests.toList())
    }

    @Test fun anImageUrlIsParsedAsTheWhatwgParserParsesSrc() {
        // Ends: every C0 control and space. Inside: tab, LF and CR removed, and what's left encoded as the parser does.
        assertEquals("/local/a.png", ImageBody.browserUrl("\u000c\u0000 /local/a.png \u000b\u001f"))
        assertEquals("/local/a%20b.png", ImageBody.browserUrl("/local/a b.png"))
        assertEquals("/local/a%0Cb.png", ImageBody.browserUrl("/local/a\u000cb.png"))
        assertEquals("/local/caf%C3%A9%F0%9F%8F%A0.png", ImageBody.browserUrl("/local/caf\u00e9\ud83c\udfe0.png"))
        assertEquals("/local/%22%3C%3E%60%7B%7D%25.png", ImageBody.browserUrl("/local/\"<>`{}%25.png"))
        assertEquals("a path's quote, a query's apostrophe", "/local/x%22.png?a=%27b%27&c=`{}`", ImageBody.browserUrl("/local/x\".png?a='b'&c=`{}`"))
        assertEquals("a % stays", "/local/a%2Fb%zz.png", ImageBody.browserUrl("/local/a%2Fb%zz.png"))
    }

    @Test fun anSvgPictureByUrlIsDrawnAsTheImgShowsIt() {
        // HA's img draws any SVG; Vitro's bitmap decoder none: AndroidSVG draws it, at its own 2:1 (#1804).
        val bmp = load("/local/plan.svg")
        assertNotNull("drawn", bmp)
        assertEquals(VitroCardContext.MAX_IMAGE_DIM, bmp!!.width)
        assertEquals(VitroCardContext.MAX_IMAGE_DIM / 2, bmp.height)
        assertEquals(0xFFA3BE8C.toInt(), bmp.getPixel(10, 10))
        assertTrue("nothing to hand off", svgFallbacks.isEmpty())
    }

    @Test fun anSvgItDoesntDrawAsHaDoesSendsItsViewToHaOnceAndIsntFetchedAgain() {
        assertNull(load("/local/shadow.svg"))
        assertEquals(listOf("$base/local/shadow.svg" to "a filter"), svgFallbacks.toList())
        assertEquals("a filter", dev.glassworks.engine.vitro.ui.SvgFallback.reason("$base/local/shadow.svg"))
        assertNull("again: what the session learned", load("/local/shadow.svg"))
        assertEquals("not fetched again", 1, requests.count { it == "/local/shadow.svg" })
        assertEquals("nor said again", 1, svgFallbacks.size)
    }

    @Test fun aDeclaredSvgTheSniffOrTheParseRejectsGoesToHaNotBlank() {
        // Served as an SVG (its name, or image/svg+xml) but not seen as one (a comment past the sniff's 4 KB, UTF-16):
        // recorded, so its view goes to HA's frontend, as before #1804, never a blank picture fetched again each time.
        assertNull(load("/local/commented.svg"))
        assertNull(load("/local/utf16"))
        assertEquals(listOf("$base/local/commented.svg", "$base/local/utf16"), svgFallbacks.map { it.first })
        assertNull(load("/local/utf16"))
        assertEquals("not fetched again", 1, requests.count { it == "/local/utf16" })
    }

    @Test fun everySpellingOfARejectedSvgFindsItsRecord() {
        // Two spellings of one picture load once (they wait on one fetch): the record is the full URL's, so a card that
        // names it either way goes to HA's frontend (CodeRabbit on #1811).
        assertNull(load("$base/local/shadow.svg"))
        val card = { image: String -> dev.glassworks.engine.vitro.model.LovelaceParser.parseCard(JSONObject().put("type", "picture").put("image", image)) }
        assertTrue(dev.glassworks.engine.vitro.ui.SvgFallback.cardReason(card("/local/shadow.svg"), base) != null)
        assertTrue(dev.glassworks.engine.vitro.ui.SvgFallback.cardReason(card("$base/local/shadow.svg"), base) != null)
        assertNull("nor fetched again by the other spelling", load("/local/shadow.svg"))
        assertEquals(1, requests.count { it == "/local/shadow.svg" })
    }

    @Test fun slowSvgsDontHoldUpABitmap() {
        // Two big floor plans took the loader's three threads for a second or two, and every bitmap on the view waited
        // behind them (#1811). SVGs are drawn on a thread of their own: three still drawing, a picture still comes.
        val gate = java.util.concurrent.CountDownLatch(1)
        dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = { gate.await(20, java.util.concurrent.TimeUnit.SECONDS) }
        try {
            val c = ctx()
            for (svg in listOf("/local/plan.svg", "/local/plan2.svg", "/local/plan3.svg")) c.loadImage(svg) {}
            var picture: Bitmap? = null
            c.loadImage("/local/banner.png") { picture = it }
            val deadline = System.nanoTime() + 10_000_000_000L
            while (picture == null && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
                Thread.sleep(5)
            }
            assertNotNull("the picture came while three SVGs were still being drawn", picture)
        } finally {
            gate.countDown()
            dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = null
        }
    }

    @Test fun aBodyPastTheSpoolsCapIsShownToTheSvgCheckBeforeItsDropped() {
        // Past spoolMax the loader gave up before its SVG check: a declared SVG that big was left an empty picture. Now
        // the check hears its size (its start when it had one), declared length or streamed (CodeRabbit on #1811).
        val body = ByteArray(3000) { 'x'.code.toByte() }
        var heard = -1L
        assertNull(ImageBody.decode(java.io.ByteArrayInputStream(body), expected = 3000L, cacheDir = activity.cacheDir, max = 1 shl 10,
            spoolMax = 2048, fullColor = false) { _, _, total -> heard = total; null })
        assertEquals("its declared length", 3000L, heard)
        heard = -1L
        assertNull(ImageBody.decode(java.io.ByteArrayInputStream(body), expected = -1L, cacheDir = activity.cacheDir, max = 1 shl 10,
            spoolMax = 2048, fullColor = false) { _, _, total -> heard = total; null })
        assertTrue("what came past the cap: $heard", heard > 2048)
        assertTrue(spooled().isEmpty())
    }

    @Test fun aPicturePastTheSvgQueuesRoomWaitsItsTurn() {
        // The queue has an end (each waiting SVG holds its markup), but a picture past it isn't dropped: it asks again
        // until there's room, so it's drawn when the thread frees, never left blank, never recorded (#1811 review).
        val gate = java.util.concurrent.CountDownLatch(1)
        dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = { gate.await(20, java.util.concurrent.TimeUnit.SECONDS) }
        val got = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        try {
            val c = ctx()
            for (n in 0..dev.glassworks.engine.vitro.ui.SvgPicture.MAX_SVG_QUEUE + 1) {
                val url = "/local/many/$n.svg"
                c.loadImage(url) { got[url] = it != null }
            }
            val until = System.nanoTime() + 1_500_000_000L
            while (System.nanoTime() < until) {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
                Thread.sleep(5)
            }
            assertTrue("nothing given while the thread is busy: $got", got.isEmpty())
        } finally {
            gate.countDown()
            dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = null
        }
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals("every one drawn, the one past the queue too", dev.glassworks.engine.vitro.ui.SvgPicture.MAX_SVG_QUEUE + 2, got.count { it.value })
        assertTrue("nothing recorded", svgFallbacks.isEmpty() && dev.glassworks.engine.vitro.ui.SvgFallback.isEmpty)
    }

    /** [url] loaded on [c], the main looper turned until its picture comes (10 s at most): whether it came, and what. */
    private fun loadNow(c: VitroCardContext, url: String): Pair<Boolean, Bitmap?> {
        var came = false
        var got: Bitmap? = null
        c.loadImage(url) { got = it; came = true }
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!came && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
            Thread.sleep(5)
        }
        return came to got
    }

    @Test fun aSlowDrawIsWaitedForAndDelivered() {
        // A big plan on the S1 may need 6 to 10 s: it's waited for, one draw, never a second one beside it, and its
        // bitmap is delivered when it comes within the budget (#1811 review).
        val renders = java.util.concurrent.atomic.AtomicInteger()
        dev.glassworks.engine.vitro.ui.SvgPicture.drawTimeoutMs = 1_500
        dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = { renders.incrementAndGet(); Thread.sleep(300) }
        try {
            val drawn = loadNow(ctx(), "/local/plan.svg")
            assertNotNull("delivered: $drawn", drawn.second)
            assertEquals("one draw", 1, renders.get())
            assertTrue("nothing recorded: ${svgFallbacks.toList()}", svgFallbacks.isEmpty())
        } finally {
            dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = null
            dev.glassworks.engine.vitro.ui.SvgPicture.drawTimeoutMs = dev.glassworks.engine.vitro.ui.SvgPicture.DRAW_TIMEOUT_MS
        }
    }

    @Test fun aDrawPastItsBudgetGoesToHaAndTheNextIsStillDrawn() {
        // Past the whole budget: recorded (its view goes to HA's frontend), its thread left to it and replaced. One draw
        // left running turns nothing off: the next SVG is drawn on the fresh thread (#1811 review).
        val stuck = java.util.concurrent.CountDownLatch(1)
        val renders = java.util.concurrent.atomic.AtomicInteger()
        dev.glassworks.engine.vitro.ui.SvgPicture.drawTimeoutMs = 300
        dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = { if (renders.incrementAndGet() == 1) stuck.await(60, java.util.concurrent.TimeUnit.SECONDS) }
        try {
            val c = ctx()
            assertEquals(true to null, loadNow(c, "/local/plan.svg"))
            assertEquals(listOf("$base/local/plan.svg" to "a draw that took more than 300 ms"), svgFallbacks.toList())
            // The next SVG runs on the fresh thread with the normal budget, not the 300 ms watchdog trigger (#4558).
            dev.glassworks.engine.vitro.ui.SvgPicture.drawTimeoutMs = dev.glassworks.engine.vitro.ui.SvgPicture.DRAW_TIMEOUT_MS
            assertNotNull("the next drawn", loadNow(c, "/local/plan2.svg").second)
            assertEquals("no second draw of the stuck one", 2, renders.get())
            assertEquals("nothing else recorded", 1, svgFallbacks.size)
        } finally {
            stuck.countDown()
            dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = null
            dev.glassworks.engine.vitro.ui.SvgPicture.drawTimeoutMs = dev.glassworks.engine.vitro.ui.SvgPicture.DRAW_TIMEOUT_MS
        }
    }

    @Test fun twoDrawsLeftRunningTurnSvgDrawingOff() {
        // Two draws past their budget and still running: every SVG goes to HA's frontend for the session, the ones
        // already waiting too, never blank (#1811 reviews).
        val stuck = java.util.concurrent.CountDownLatch(1)
        val renders = java.util.concurrent.atomic.AtomicInteger()
        dev.glassworks.engine.vitro.ui.SvgPicture.drawTimeoutMs = 400
        dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = { if (renders.incrementAndGet() <= 2) stuck.await(60, java.util.concurrent.TimeUnit.SECONDS) }
        try {
            val c = ctx()
            val came = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
            for (u in listOf("/local/plan.svg", "/local/plan2.svg", "/local/plan3.svg")) c.loadImage(u) { came[u] = it != null }
            val deadline = System.nanoTime() + 10_000_000_000L
            while (came.size < 3 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
                Thread.sleep(5)
            }
            assertEquals("each came, none drawn: $came", mapOf("/local/plan.svg" to false, "/local/plan2.svg" to false, "/local/plan3.svg" to false), came.toMap())
            assertEquals("two draws, no third", 2, renders.get())
            // Which two were drawn first is the loader's threads' to say.
            assertEquals(setOf("$base/local/plan.svg", "$base/local/plan2.svg", "$base/local/plan3.svg"), svgFallbacks.map { it.first }.toSet())
            assertEquals(listOf("SVG drawing turned off after 2 draws that didn't finish", "a draw that took more than 400 ms", "a draw that took more than 400 ms"),
                svgFallbacks.map { it.second }.sorted())
            assertEquals("and one loaded later", true to null, loadNow(c, "/local/many/9.svg"))
        } finally {
            stuck.countDown()
            dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = null
            dev.glassworks.engine.vitro.ui.SvgPicture.drawTimeoutMs = dev.glassworks.engine.vitro.ui.SvgPicture.DRAW_TIMEOUT_MS
        }
    }

    @Test fun aDrawLeftRunningThatFinishesNoLongerCounts() {
        // Only draws still running count toward turning SVG drawing off: one that finished late, after the watchdog gave
        // up on it, leaves room for the next.
        val first = java.util.concurrent.CountDownLatch(1)
        val second = java.util.concurrent.CountDownLatch(1)
        val firstDone = java.util.concurrent.CountDownLatch(1)
        val renders = java.util.concurrent.atomic.AtomicInteger()
        dev.glassworks.engine.vitro.ui.SvgPicture.drawTimeoutMs = 300
        dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = {
            when (renders.incrementAndGet()) {
                1 -> try { first.await(60, java.util.concurrent.TimeUnit.SECONDS) } finally { firstDone.countDown() }
                2 -> second.await(60, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
        try {
            val c = ctx()
            assertEquals(true to null, loadNow(c, "/local/plan.svg"))
            first.countDown()
            assertTrue("the first draw finished, late", firstDone.await(10, java.util.concurrent.TimeUnit.SECONDS))
            awaitCondition("the late draw cleared from the abandoned count") { dev.glassworks.engine.vitro.ui.SvgPicture.abandonedCountForTests() == 0 }
            assertEquals(true to null, loadNow(c, "/local/plan2.svg"))
            dev.glassworks.engine.vitro.ui.SvgPicture.drawTimeoutMs = dev.glassworks.engine.vitro.ui.SvgPicture.DRAW_TIMEOUT_MS
            assertNotNull("one draw left running: still drawn here", loadNow(c, "/local/plan3.svg").second)
        } finally {
            first.countDown()
            second.countDown()
            dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = null
            dev.glassworks.engine.vitro.ui.SvgPicture.drawTimeoutMs = dev.glassworks.engine.vitro.ui.SvgPicture.DRAW_TIMEOUT_MS
        }
    }

    @Test fun aStackOverflowWhileDrawingIsTheFiles() {
        // AndroidSVG recursing with no end does so on every draw: recorded at once, not tried again (#1811 review).
        val renders = java.util.concurrent.atomic.AtomicInteger()
        dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = { renders.incrementAndGet(); throw StackOverflowError("test") }
        try {
            assertNull(load("/local/plan.svg"))
            assertEquals("drawn once", 1, renders.get())
            assertEquals(listOf("$base/local/plan.svg" to "a draw that overflowed AndroidSVG's stack"), svgFallbacks.toList())
        } finally {
            dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = null
        }
    }

    @Test fun runningOutOfMemoryOnceIsTriedAgainAndTwiceGoesToHa() {
        // Out of memory mid-draw may be the moment's: the picture is drawn once more a second later. Twice, its view goes
        // to HA's frontend rather than staying blank (#1811 reviews).
        val renders = java.util.concurrent.atomic.AtomicInteger()
        dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = { if (renders.incrementAndGet() == 1) throw OutOfMemoryError("test") }
        try {
            assertNotNull("drawn on the second try", load("/local/plan.svg"))
            assertTrue("nothing recorded", svgFallbacks.isEmpty() && dev.glassworks.engine.vitro.ui.SvgFallback.isEmpty)
            dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = { throw OutOfMemoryError("test") }
            assertNull(load("/local/plan2.svg"))
            assertEquals(listOf("$base/local/plan2.svg" to "a draw that failed twice"), svgFallbacks.toList())
        } finally {
            dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = null
        }
    }

    @Test fun aPictureTheSvgThreadNeverHasRoomForGoesToHa() {
        // One that waits out every turn goes to HA's frontend, never blank (#1811 review).
        val gate = java.util.concurrent.CountDownLatch(1)
        dev.glassworks.engine.vitro.ui.SvgPicture.queueRetries = 1
        dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = { gate.await(20, java.util.concurrent.TimeUnit.SECONDS) }
        try {
            val c = ctx()
            for (n in 0..dev.glassworks.engine.vitro.ui.SvgPicture.MAX_SVG_QUEUE + 1) c.loadImage("/local/many/$n.svg") {}
            awaitCondition("one past the queue's room", tick = { shadowOf(Looper.getMainLooper()).idle() }) { svgFallbacks.isNotEmpty() }
            assertEquals("one past the queue's room: ${svgFallbacks.toList()}", 1, svgFallbacks.size)
            assertTrue(svgFallbacks[0].first.startsWith("$base/local/many/"))
            assertEquals("an SVG thread too busy to draw it", svgFallbacks[0].second)
        } finally {
            gate.countDown()
            dev.glassworks.engine.vitro.ui.SvgPicture.beforeRenderForTests = null
        }
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
    }

    @Test fun anSvgPastItsCapOrOneItCantReadGoesToHaToo() {
        assertNull(load("/local/huge.svg"))
        assertNull(load("/local/broken.svg"))
        assertEquals(listOf("$base/local/huge.svg" to "more than 2 MB of markup", "$base/local/broken.svg" to "markup AndroidSVG can't read"), svgFallbacks.toList())
    }

    @Test fun anUpperCaseSchemeIsAnAbsoluteUrl() {
        // The browser reads a scheme in any case: `HTTP://host/a.png` is that host's, not a path on HA (#1805).
        assertNotNull(load("HTTP://127.0.0.1:${server.address.port}/local/banner.png"))
        assertEquals(listOf("/local/banner.png"), requests.toList())
    }

    @Test fun backslashesAreSlashesInAnHttpUrlsPathAsTheBrowserReadsThem() {
        // For http(s) the parser takes `\` as `/` before the query; in the query it stays. `^` is in the path set (#1805).
        assertEquals("/local/a/b.png?x=\\y", ImageBody.browserUrl("\\local\\a\\b.png?x=\\y"))
        assertEquals("http://192.0.2.10/local/a.png", ImageBody.browserUrl("http:\\\\192.0.2.10\\local\\a.png"))
        assertEquals("/local/a%5Eb.png?q=^", ImageBody.browserUrl("/local/a^b.png?q=^"))
    }

    @Test fun theReadThatCrossesTheCapIsSpooledToo() {
        // With a 1 KiB cap the first 64 KiB read already crosses it, so the whole picture (its header and pixels) is in
        // that read, which goes to the file after what was held in memory (none here), never dropped (#1805).
        val bmp = ImageBody.decode(java.io.ByteArrayInputStream(oversized), expected = -1L, cacheDir = activity.cacheDir, max = 1 shl 10, fullColor = false)
        assertNotNull("decoded from the spool", bmp)
        assertEquals(40, bmp!!.width)
        assertTrue(spooled().isEmpty())
    }

    @Test fun aSpoolThatCantHaveThePermitGivesItsThreadBack() {
        // One spool at a time (#1805): a second picture past the cap doesn't wait on its thread for the first (#1826), it
        // says so at once, and its load asks again once the spool is free.
        val release = ImageBody.holdSpoolForTests()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        try {
            val t0 = System.nanoTime()
            val thrown = runCatching {
                ImageBody.decode(java.io.ByteArrayInputStream(oversized), expected = -1L, cacheDir = activity.cacheDir, max = 1 shl 10, fullColor = false)
            }.exceptionOrNull()
            assertTrue("busy, not a picture: $thrown", thrown is ImageBody.SpoolBusy)
            assertTrue("at once", (System.nanoTime() - t0) / 1_000_000 < 5_000)
            ImageBody.whenSpoolFree(System.nanoTime() + 60_000_000_000L, giveUp = {}) { asked.incrementAndGet(); ImageBody.endTurn() }
            assertEquals("not while the spool is taken", 0, asked.get())
        } finally {
            release()
        }
        awaitCondition("asked again once it's free") { asked.get() == 1 }
        assertTrue(spooled().isEmpty())
    }

    /**
     * #1844 review: the loads waiting for the spool ask again one at a time, each when the last one's retry is over
     * (each retry of a body with no declared length reads its first 12 MiB again: not all of them at once, only to
     * lose the race to one), whatever came of it.
     */
    @Test fun spoolWaitersAskAgainOneAtATime() {
        val release = ImageBody.holdSpoolForTests()
        val ran = CopyOnWriteArrayList<Int>()
        val far = System.nanoTime() + 60_000_000_000L
        for (n in 1..3) ImageBody.whenSpoolFree(far, giveUp = { ran += -n }) { ran += n }
        assertEquals("none while the spool is taken", emptyList<Int>(), ran.toList())
        release()
        // Each retry runs on the waiters' thread: waited for, then given time to (wrongly) start the next one.
        fun turns(expected: List<Int>, why: String) {
            awaitCondition(why) { ran.size >= expected.size }
            Thread.sleep(100)
            assertEquals(why, expected, ran.toList())
        }
        turns(listOf(1), "the first one's turn")
        // That retry takes the spool and frees it, as one that spools does: still its turn until it ends.
        ImageBody.holdSpoolForTests()()
        turns(listOf(1), "not the next one's while that retry runs")
        ImageBody.endTurn()
        turns(listOf(1, 2), "the next one's once that retry is over")
        ImageBody.endTurn()
        turns(listOf(1, 2, 3), "the last one's")
        ImageBody.endTurn()
    }

    /**
     * #1846: a test that stops between a waiter's retry and its [ImageBody.endTurn] (a failed assertion) leaves a turn
     * running in this process; [ImageBody.resetSpoolForTests], before and after each test, ends it, so the next test's
     * waiters aren't stuck until their deadline.
     */
    @Test fun aTurnLeftRunningIsResetForTheNextTest() {
        val ran = CopyOnWriteArrayList<String>()
        val far = System.nanoTime() + 60_000_000_000L
        val release = ImageBody.holdSpoolForTests()
        ImageBody.whenSpoolFree(far, giveUp = {}) { ran += "stuck" } // never ends its turn
        release()
        awaitCondition("the stuck one's turn") { ran.isNotEmpty() }
        ImageBody.resetSpoolForTests()
        val next = ImageBody.holdSpoolForTests()
        ImageBody.whenSpoolFree(far, giveUp = {}) { ran += "next"; ImageBody.endTurn() }
        next()
        awaitCondition("the next test's waiter has its turn", timeoutMs = 5_000) { ran.size == 2 }
        assertEquals(listOf("stuck", "next"), ran.toList())
    }

    /**
     * #1844 review: a load still waiting at its deadline gives up (no picture, its count settled) rather than waiting
     * for as long as the spool's download drips in, and doesn't ask again after.
     */
    @Test fun aSpoolWaiterGivesUpAtItsDeadline() {
        val release = ImageBody.holdSpoolForTests()
        val gaveUp = java.util.concurrent.CountDownLatch(1)
        val retried = java.util.concurrent.atomic.AtomicBoolean()
        try {
            ImageBody.whenSpoolFree(System.nanoTime() + 200_000_000L, giveUp = { gaveUp.countDown() }) { retried.set(true); ImageBody.endTurn() }
            assertTrue("given up at its deadline, the spool still taken", gaveUp.await(5, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            release()
        }
        assertTrue("and not asked again after", !retried.get())
    }

    /** #1826: [ImageBody.resolve], each input against HA's page as the browser resolves an `img`'s `src`. */
    @Test fun anImageUrlIsResolvedAgainstHasPageAsTheBrowserResolvesIt() {
        val http = "http://192.0.2.10:8123"
        val https = "https://192.0.2.10"
        assertEquals("http://cdn.example/a.png", ImageBody.resolve("//cdn.example/a.png", http))
        assertEquals("https://cdn.example/a.png", ImageBody.resolve("//cdn.example/a.png", https))
        assertEquals("http://cdn.example/a.png", ImageBody.resolve("/\\cdn.example/a.png", http))
        assertEquals("http://cdn.example/a.png", ImageBody.resolve("///cdn.example/a.png", http))
        assertEquals("https://cdn.example/a.png", ImageBody.resolve("https:/cdn.example/a.png", http))
        assertEquals("https://cdn.example/a.png", ImageBody.resolve("https:cdn.example/a.png", http))
        assertEquals("https://192.0.2.10/local/a.png", ImageBody.resolve("https:/local/a.png", https))
        assertEquals("https://192.0.2.10/local/a.png", ImageBody.resolve("https:local/a.png", https))
        assertEquals("http://cdn.example/a.png", ImageBody.resolve("HTTP://cdn.example/a.png", https))
        assertEquals("http://192.0.2.10:8123/local/a.png", ImageBody.resolve(" /local/a.png ", "$http/"))
        assertEquals("http://192.0.2.10:8123/local/a.png", ImageBody.resolve("local/a.png", http))
        assertNull(ImageBody.resolve("ftp://cdn.example/a.png", http))
        assertNull(ImageBody.resolve(" 	 ", http))
    }

    /**
     * #1826: a scheme-relative URL (`//host/…`, and `/\host/…` as the browser reads it) is that host's, as the browser
     * loads it, not a path on HA; and it gets no HA token, which only HA's own origin does.
     */
    @Test fun aSchemeRelativeUrlIsItsHostsWithoutHasToken() {
        assertNotNull(load("//$cdnHost/cdn/a.png"))
        assertNotNull(load("/\\$cdnHost/cdn/b.png"))
        assertNotNull(load("///$cdnHost/cdn/c.png"))
        assertEquals(listOf("/cdn/a.png" to "", "/cdn/b.png" to "", "/cdn/c.png" to ""), cdnRequests.toList())
        assertEquals("nothing asked of HA", emptyList<String>(), requests.toList())
    }

    /**
     * #1826: `http:/host/…` (one slash) on a page of another scheme is that host's, as WHATWG's parser reads it; on a page
     * of the same scheme it's a path on HA's.
     */
    @Test fun anHttpUrlWithOneSlashIsReadAsTheBrowserReadsIt() {
        // HA's page on https (an address no test reaches): the picture is the CDN's, over http, with no token.
        assertNotNull(load("http:/$cdnHost/cdn/a.png", haBase = "https://192.0.2.10"))
        assertEquals(listOf("/cdn/a.png" to ""), cdnRequests.toList())
        // HA's page on http: a path on HA.
        assertNotNull(load("http:/local/banner.png"))
        assertEquals(listOf("/local/banner.png"), requests.toList())
    }

    /** #1826: a `data:` picture with whitespace before it is one, as the browser trims `src`: never a path on HA. */
    @Test fun aDataPictureWithLeadingWhitespaceIsDecodedInPlace() {
        val bmp = load(" \n data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(small))
        assertNotNull("drawn", bmp)
        assertEquals(40, bmp!!.width)
        assertEquals("nothing asked of HA", emptyList<String>(), requests.toList())
    }

    /** #1826: a scheme the browser loads no picture from here draws nothing and asks HA for nothing. */
    @Test fun anotherSchemeIsNoPictureAndNoRequest() {
        assertNull(load("ftp://$cdnHost/a.png"))
        assertNull(load("javascript:alert(1)"))
        assertEquals(emptyList<String>(), requests.toList())
        assertEquals(emptyList<Pair<String, String>>(), cdnRequests.toList())
    }

    /** Control: HA's own picture gets the panel's token, as HA's page's authenticated requests do. */
    @Test fun hasOwnPictureGetsTheToken() {
        assertNotNull(load("/local/banner.png"))
        assertEquals(listOf("/local/banner.png" to bearer), haAuth.toList())
    }

    /**
     * #1826: the token goes to HA's origin only: not to another port on the same host, another host name for the same
     * server, nor the same host and port on another scheme.
     */
    @Test fun noTokenForAnotherPortHostOrScheme() {
        assertNotNull("another port", load("http://$cdnHost/cdn/port.png"))
        assertEquals(listOf("/cdn/port.png" to ""), cdnRequests.toList())
        val port = server.address.port
        assertNotNull("another host name", load("http://127.0.0.1:$port/local/host.png", haBase = "http://localhost:$port"))
        assertNotNull("another scheme", load("http://127.0.0.1:$port/local/scheme.png", haBase = "https://127.0.0.1:$port"))
        assertEquals(listOf("/local/host.png" to "", "/local/scheme.png" to ""), haAuth.toList())
    }

    /**
     * #1826: HA redirecting a picture to another origin: the first request, HA's, has the token; the one the redirect
     * leads to has none, whether a 302 or a 307 (which keeps the request as it was), and the picture still loads.
     */
    @Test fun aRedirectToAnotherOriginCarriesNoToken() {
        assertNotNull(load("/local/to-cdn.png"))
        assertNotNull(load("/local/to-cdn-307.png"))
        assertEquals(listOf("/local/to-cdn.png" to bearer, "/local/to-cdn-307.png" to bearer), haAuth.toList())
        assertEquals(listOf("/cdn/to-cdn.png" to "", "/cdn/to-cdn-307.png" to ""), cdnRequests.toList())
    }

    /**
     * #1846: a chain that has left HA's origin never carries the token again, as the browser sends no credentials a
     * third-party host could aim at HA: a picture on another host that redirects to HA, and HA redirecting to another
     * host that sends it back to HA. HA's own first hop still has it.
     */
    @Test fun aRedirectBackToHaAfterAnotherOriginCarriesNoToken() {
        assertNotNull("foreign, then HA", load("http://$cdnHost/cdn/to-ha.png"))
        assertEquals(listOf("/local/banner.png" to ""), haAuth.toList())
        haAuth.clear()
        assertNotNull("HA, then foreign, then HA", load("/local/to-cdn-to-ha.png"))
        assertEquals(listOf("/local/to-cdn-to-ha.png" to bearer, "/local/banner.png" to ""), haAuth.toList())
        assertEquals(listOf("/cdn/to-ha.png" to "", "/cdn/to-cdn-to-ha.png" to ""), cdnRequests.toList())
    }

    /** #1826: a redirect within HA's origin (a relative `Location`) keeps the token for HA's own path. */
    @Test fun aRedirectWithinHaKeepsTheToken() {
        assertNotNull(load("/local/to-self.png"))
        assertEquals(listOf("/local/to-self.png" to bearer, "/local/banner.png" to bearer), haAuth.toList())
    }

    /** #1826: a redirect loop ends: no picture, a few requests, no hang. */
    @Test fun aRedirectLoopEndsWithNoPicture() {
        assertNull(load("/local/loop.png"))
        assertTrue("a bounded number of hops: ${requests.size}", requests.size in 2..21)
    }

    /** #1826: an SVG icon and a REST answer follow redirects the same way: no token past HA's origin. */
    @Test fun anSvgAndARestAnswerRedirectedElsewhereCarryNoToken() {
        var svgDone = false
        ctx().loadSvg("/local/icons/to-cdn.svg") { svgDone = true }
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertTrue(svgDone)
        var jsonDone = false
        ctx().fetchJson("/api/to-cdn.json") { jsonDone = true }
        awaitCondition("the REST answer", tick = { shadowOf(Looper.getMainLooper()).idle() }) { jsonDone }
        assertEquals(listOf("/local/icons/to-cdn.svg" to bearer, "/api/to-cdn.json" to bearer), haAuth.toList())
        assertEquals(listOf("/cdn/to-cdn.svg" to "", "/cdn/to-cdn.json" to ""), cdnRequests.toList())
    }

    private class Load {
        @Volatile var done = false
        @Volatile var bitmap: Bitmap? = null
    }

    private fun startLoad(c: VitroCardContext, url: String) = Load().also { l -> c.loadImage(url) { l.bitmap = it; l.done = true } }

    /**
     * #1826: pictures past the in-memory cap that find another one spooling hold none of the loader's three threads while
     * they wait (they held them for up to 30 s): a small picture behind them loads at once, and each of them loads once
     * the spool is free.
     */
    @Test fun picturesWaitingForTheSpoolLeaveTheLoaderItsThreads() {
        val c = ctx()
        val stalled = startLoad(c, "/local/plan.stall.png")
        awaitCondition("the stalled picture spooling") { spooled().isNotEmpty() }
        val waiting = listOf(startLoad(c, "/local/a.oversized.png"), startLoad(c, "/local/b.oversized.png"))
        awaitCondition("both waiting for the spool") { ImageBody.spoolWaiterCountForTests() == 2 }
        val behind = startLoad(c, "/local/banner.png")
        awaitCondition("the small picture loaded, the spool still taken", timeoutMs = 5_000,
            tick = { shadowOf(Looper.getMainLooper()).idle() }) { behind.done }
        assertNotNull(behind.bitmap)
        assertTrue("the spool still taken", !stalled.done && waiting.none { it.done })
        stallGate.countDown()
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertNotNull("the stalled one", stalled.bitmap)
        waiting.forEach { assertNotNull("each waiting one, once the spool was free", it.bitmap) }
        assertTrue(spooled().isEmpty())
    }

    /**
     * #1846: a spool waiter's turn starts when its retry runs, not when it's queued behind the loader's other work: with
     * every loader thread busy (pictures HA is slow to answer, more queued behind them), the waiters still ask again,
     * one after another, as soon as the spool is free, not once the pictures ahead of them are done (or their 30 s are).
     */
    @Test fun spoolWaitersAskAgainWhileTheLoaderIsBusy() {
        val c = ctx()
        val stalled = startLoad(c, "/local/plan.stall.png")
        awaitCondition("the stalled picture spooling") { spooled().isNotEmpty() }
        val waiting = listOf(startLoad(c, "/local/c.oversized.png"), startLoad(c, "/local/d.oversized.png"))
        awaitCondition("both waiting for the spool") { ImageBody.spoolWaiterCountForTests() == 2 }
        // Two on the loader's free threads, three queued behind them, until the end of the test.
        val slow = (1..5).map { startLoad(c, "/local/$it.slow.png") }
        awaitCondition("two slow pictures asked for") { requests.count { it.contains("slow") } >= 2 }
        stallGate.countDown()
        awaitCondition("both waiters loaded, the loader still busy", timeoutMs = 20_000,
            tick = { shadowOf(Looper.getMainLooper()).idle() }) { waiting.all { it.done } }
        waiting.forEach { assertNotNull("each waiter's picture", it.bitmap) }
        assertTrue("the loader still busy", slow.none { it.done })
        slowGate.countDown()
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertNotNull(stalled.bitmap)
        assertTrue(spooled().isEmpty())
    }

    /** Starts [n] `slow` pictures named [tag] (each its own, never a cached one) and waits until HA has each request. */
    private fun holdLoaderThreads(c: VitroCardContext, tag: String, n: Int): List<Load> {
        val loads = (1..n).map { startLoad(c, "/local/$tag-$it.slow.png") }
        awaitCondition("$n slow pictures asked for") { requests.count { it.startsWith("/local/$tag-") } >= n }
        return loads
    }

    /**
     * #1864 review: the image loader's three threads bound how many pictures are read and decoded at once, a spool
     * waiter's retry included. With all three held by slow pictures, a retry waits for one of them (it decoded beside
     * them on a thread of its own, a fourth picture's memory), and then runs on the loader's thread.
     */
    @Test fun aSpoolRetryWaitsForALoaderThreadInsteadOfDecodingBesideThem() {
        val slow = holdLoaderThreads(ctx(), "busy", 3)
        val ranOn = java.util.concurrent.atomic.AtomicReference<String>()
        val release = ImageBody.holdSpoolForTests()
        ImageBody.whenSpoolFree(System.nanoTime() + 60_000_000_000L, giveUp = {}) {
            ranOn.set(Thread.currentThread().name)
            ImageBody.endTurn()
        }
        release()
        Thread.sleep(500)
        assertNull("not beside the three loads", ranOn.get())
        assertTrue(slow.none { it.done })
        slowGate.countDown()
        awaitCondition("the retry once a thread is free") { ranOn.get() != null }
        assertEquals("on the loader's own thread", "vitro-img", ranOn.get())
    }

    /**
     * #1864 review: a waiter given its turn stays under its deadline until its retry starts. Here the turn before it
     * blocks its thread after [ImageBody.endTurn] (a callback that never returns), and the other two are held by slow
     * pictures: its retry can't start, and its deadline still gives it up.
     */
    @Test fun aWaiterWhoseTurnCantStartStillGivesUpAtItsDeadline() {
        holdLoaderThreads(ctx(), "held", 2)
        val blocked = java.util.concurrent.CountDownLatch(1)
        val gaveUp = java.util.concurrent.CountDownLatch(1)
        val retried = java.util.concurrent.atomic.AtomicBoolean()
        val release = ImageBody.holdSpoolForTests()
        try {
            ImageBody.whenSpoolFree(System.nanoTime() + 60_000_000_000L, giveUp = {}) {
                ImageBody.endTurn()
                blocked.await(30, java.util.concurrent.TimeUnit.SECONDS)
            }
            ImageBody.whenSpoolFree(System.nanoTime() + 1_000_000_000L, giveUp = { gaveUp.countDown() }) {
                retried.set(true)
                ImageBody.endTurn()
            }
            release()
            assertTrue("given up at its deadline", gaveUp.await(10, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("and its retry never ran", !retried.get())
        } finally {
            blocked.countDown()
        }
        // The threads free again: the turn it was given passes on, and a later waiter has its own.
        slowGate.countDown()
        val later = java.util.concurrent.CountDownLatch(1)
        ImageBody.whenSpoolFree(System.nanoTime() + 60_000_000_000L, giveUp = {}) { later.countDown(); ImageBody.endTurn() }
        assertTrue("a later waiter's turn", later.await(10, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(!retried.get())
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
        /** A real 40 x 20 PNG, and the same picture padded past the in-memory cap after its IEND (#4558). */
        val small: ByteArray = png(40, 20)
        val oversized: ByteArray by lazy { padded(small, ImageBody.MAX_IMAGE_BYTES + (1 shl 20)) }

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
         * [png] at [size] bytes: trailing zeros after IEND keep the body past [ImageBody.MAX_IMAGE_BYTES] so the loader
         * still spools the whole response to disk, while the PNG decoder stops at IEND instead of scanning 13 MB twice
         * on every decode (#4558).
         */
        fun padded(png: ByteArray, size: Int): ByteArray = png.copyOf(size)
    }
}
