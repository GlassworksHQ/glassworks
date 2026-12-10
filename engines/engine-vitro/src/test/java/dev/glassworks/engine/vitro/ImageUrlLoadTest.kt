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
    private val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path d="M0 0h24v24H0z"/></svg>""".toByteArray()
    private val oversized = padded(small, ImageBody.MAX_IMAGE_BYTES + (1 shl 20))

    /** A `stall` picture's body stops past the in-memory cap until this opens (its load holds the spool meanwhile). */
    private val stallGate = java.util.concurrent.CountDownLatch(1)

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
    private val base = "http://127.0.0.1:${server.address.port}"

    /** Each request HA's server had, and the `Authorization` it came with ("" for none). */
    private val haAuth = CopyOnWriteArrayList<Pair<String, String>>()
    private val bearer = "Bearer ${FakeHaServer.TOKEN}"

    /** Another host's pictures (a CDN's), and the `Authorization` each request came with ("" for none). */
    private val cdnRequests = CopyOnWriteArrayList<Pair<String, String>>()
    private val cdn = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            cdnRequests += ex.requestURI.path to (ex.requestHeaders.getFirst("Authorization") ?: "")
            val body = if (ex.requestURI.path.endsWith(".svg")) svg else small
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }
    private val cdnHost = "127.0.0.1:${cdn.address.port}"

    @After fun stop() {
        stallGate.countDown()
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        server.stop(0)
        cdn.stop(0)
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx(haBase: String = base) = VitroCardContext(
        context = activity, haBase = haBase, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, showToast = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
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
            ImageBody.whenSpoolFree { asked.incrementAndGet() }
            assertEquals("not while the spool is taken", 0, asked.get())
        } finally {
            release()
        }
        assertEquals("asked again once it's free", 1, asked.get())
        assertTrue(spooled().isEmpty())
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
        awaitCondition("both asked for") { requests.containsAll(listOf("/local/a.oversized.png", "/local/b.oversized.png")) }
        Thread.sleep(200) // their headers read: each is at the spool now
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
