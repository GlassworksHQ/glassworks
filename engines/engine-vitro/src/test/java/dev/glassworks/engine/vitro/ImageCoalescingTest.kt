/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.MdSvg
import dev.glassworks.engine.vitro.cards.coverLongEdge
import dev.glassworks.engine.vitro.cards.loadCover
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SnapshotFetch
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * One picture asked for by many cards at once (the same avatar or `/local/` image on a cold view) is fetched and
 * decoded once, and every caller gets it; live pictures are always fetched, and a sign-in change or a failure leaves
 * nothing behind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ImageCoalescingTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val requests = CopyOnWriteArrayList<String>()

    /** Held closed, a request waits on the server until the test opens it: the others arrive meanwhile. */
    @Volatile private var gate = CountDownLatch(0)
    private val png = android.util.Base64.decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==", 0,
    )
    private val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><path d="M0 0L10 10" stroke="#000"/></svg>""".toByteArray()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        createContext("/") { ex ->
            requests += ex.requestURI.toString()
            gate.await(10, TimeUnit.SECONDS)
            val body = if (ex.requestURI.path.endsWith(".svg")) svg else png
            if (ex.requestURI.path.contains("fail")) {
                ex.sendResponseHeaders(500, -1)
                ex.close()
            } else {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        start()
    }
    private val base get() = "http://127.0.0.1:${server.address.port}"

    /** A path no other test asked for: the picture cache is shared. */
    private val unique = "t${System.nanoTime()}"
    private var pendingBefore = 0

    @Before fun counters() {
        pendingBefore = VitroCardContext.pendingImageLoads.get()
    }

    @After fun stop() {
        gate.countDown()
        server.stop(0)
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = base, store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** Runs the main looper until every load is handed back (they run on their own threads), or a deadline passes. */
    private fun settle() {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (VitroCardContext.pendingImageLoads.get() == pendingBefore) break
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("every load handed back once", pendingBefore, VitroCardContext.pendingImageLoads.get())
    }

    /** Waits until [n] requests reached the server. */
    private fun awaitRequests(n: Int) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (requests.size < n && System.nanoTime() < deadline) Thread.sleep(5)
    }

    @Test
    fun tenCardsAskingForOnePictureFetchItOnce() {
        val c = ctx()
        gate = CountDownLatch(1)
        val got = ArrayList<Bitmap?>()
        repeat(10) { c.loadImage("/local/$unique/avatar.png") { got += it } }
        awaitRequests(1)
        assertEquals("one request on its way", 1, VitroCardContext.IMAGES_IN_FLIGHT.size)
        gate.countDown()
        settle()
        assertEquals("one fetch for ten cards", listOf("/local/$unique/avatar.png"), requests.toList())
        assertEquals("every card gets its delivery", 10, got.size)
        assertTrue("and the picture", got.all { it != null })
        assertEquals(1, got.toSet().size)
        assertEquals("nothing left in flight", 0, VitroCardContext.IMAGES_IN_FLIGHT.size)
        // Cached now: another card gets it without a request.
        c.loadImage("/local/$unique/avatar.png") { got += it }
        settle()
        assertEquals(1, requests.size)
        assertEquals(11, got.count { it != null })
    }

    /** A card's background is decoded for the card's size: cards of one size share it, another size is a picture of its own. */
    @Test
    fun aPictureIsDecodedOnceForEachSizeItIsDrawnAt() {
        val wide = java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(1000, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        server.createContext("/wide") { ex -> requests += ex.requestURI.toString(); ex.sendResponseHeaders(200, wide.size.toLong()); ex.responseBody.use { it.write(wide) } }
        val c = ctx()
        val path = "/wide/$unique.png"
        val got = ArrayList<Int?>()
        c.loadImage(path) { got += it?.width }
        settle()
        repeat(2) { c.loadImage(path, maxDim = 1000) { got += it?.width } }
        settle()
        assertEquals(listOf<Int?>(500, 1000, 1000), got)
        assertEquals(2, requests.size)
        // A card that changes its size asks for ever new sizes: the picture has only the two there can be.
        got.clear()
        for (size in 400..2000 step 100) { c.loadImage(path, maxDim = size) { got += it?.width }; settle() }
        assertEquals("250 px once, then those it has", 3, requests.size)
        assertEquals(setOf<Int?>(250, 500, 1000), got.toSet())
    }

    /** A wide photo fills a tall card at a larger size than the card's own: it's as sharp as it's drawn, and fetched twice only then. */
    @Test
    fun aCoverIsAsSharpAsItIsDrawn() {
        assertEquals("1920 x 1080 on 300 x 450", 800, coverLongEdge(1920, 1080, 300, 450))
        val photo = java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        server.createContext("/photo") { ex -> requests += ex.requestURI.toString(); ex.sendResponseHeaders(200, photo.size.toLong()); ex.responseBody.use { it.write(photo) } }
        val c = ctx()
        fun shown(w: Int, h: Int, name: String): List<Int?> {
            val got = ArrayList<Int?>()
            val view = android.view.View(activity).apply { layout(0, 0, w, h) }
            loadCover(c, view, "/photo/$unique-$name.png") { got += it?.width }
            repeat(2) { settle() }
            return got
        }
        assertEquals("half of it at first, then what 800 px needs", listOf<Int?>(480, 960), shown(300, 450, "tall"))
        assertEquals("a wide card needs one", listOf<Int?>(960), shown(774, 270, "wide"))
        assertEquals(3, requests.size)
    }

    @Test
    fun theTwoDepthsOfOnePictureAreTwoFetches() {
        val c = ctx()
        gate = CountDownLatch(1)
        val got = ArrayList<Bitmap?>()
        repeat(3) { c.loadImage("/local/$unique/cover.png") { got += it } }
        repeat(3) { c.loadImage("/local/$unique/cover.png", fullColor = true) { got += it } }
        awaitRequests(2)
        gate.countDown()
        settle()
        assertEquals(2, requests.size)
        assertEquals(6, got.count { it != null })
    }

    @Test
    fun aSignInChangeWhileAFetchIsOnItsWayDeliversNoPictureToAnyWaiter() {
        val c = ctx()
        gate = CountDownLatch(1)
        val got = ArrayList<Bitmap?>()
        repeat(4) { c.loadImage("/local/$unique/old.png") { got += it } }
        awaitRequests(1)
        VitroCardContext.clearImageCache()
        // Asked for again under the new sign-in: its own fetch, never the one started before the clear.
        val fresh = ArrayList<Bitmap?>()
        c.loadImage("/local/$unique/old.png") { fresh += it }
        awaitRequests(2)
        gate.countDown()
        settle()
        assertEquals("the old sign-in's picture reaches no card", listOf<Bitmap?>(null, null, null, null), got)
        assertEquals(2, requests.size)
        assertTrue("the new request gets its picture", fresh.single() != null)
        assertEquals(0, VitroCardContext.IMAGES_IN_FLIGHT.size)
    }

    @Test
    fun aFailedFetchGivesEveryWaiterNullAndLeavesNothingBehind() {
        val c = ctx()
        gate = CountDownLatch(1)
        val got = ArrayList<Bitmap?>()
        repeat(5) { c.loadImage("/local/$unique/fail.png") { got += it } }
        awaitRequests(1)
        gate.countDown()
        settle()
        assertEquals(listOf<Bitmap?>(null, null, null, null, null), got)
        assertEquals(1, requests.size)
        assertEquals("no entry left behind", 0, VitroCardContext.IMAGES_IN_FLIGHT.size)
        // Asked for again, it's fetched again.
        c.loadImage("/local/$unique/fail.png") { got += it }
        settle()
        assertEquals(2, requests.size)
    }

    /** A page of thumbnails that closes stops its own loads. A card that waited for one of them, at any size, loads its picture itself, at once. */
    @Test
    fun aStoppedThumbnailLeavesTheCardsThatWaitedForItTheirPicture() {
        val c = ctx()
        gate = CountDownLatch(1)
        val path = "/local/$unique/art.png"
        val box = PictureBox(40, 40, true, VitroCardContext.MAX_IMAGE_DIM, small = true)
        val page = SnapshotFetch()
        val sameMoment = SnapshotFetch()
        val gone = ArrayList<Bitmap?>()
        val got = ArrayList<Bitmap?>()
        c.loadThumbnail(path, public = false, box, page) { gone += it }
        awaitRequests(1)
        c.loadThumbnail(path, public = false, box, sameMoment) { gone += it }
        c.loadThumbnail(path, public = false, box, SnapshotFetch()) { got += it }
        c.loadImage(path, box = box) { got += it }
        c.loadImage(path, box = PictureBox(300, 200, true, VitroCardContext.MAX_IMAGE_DIM)) { got += it }
        c.loadImage(path, fullColor = true) { got += it }
        c.loadImage(path, android.view.View(activity), fullColor = true) { got += it }
        shadowOf(Looper.getMainLooper()).idle()
        val before = requests.size
        page.cancel()
        sameMoment.cancel()
        awaitCondition("a request of their own, while the server still holds the first", tick = { shadowOf(Looper.getMainLooper()).idle() }) { requests.size > before }
        gate.countDown()
        settle()
        assertEquals("the page that closed has none", listOf<Bitmap?>(null, null), gone)
        assertEquals(5, got.size)
        assertTrue("$got", got.all { it != null })
        assertEquals("nothing left in flight", 0, VitroCardContext.IMAGES_IN_FLIGHT.size)
    }

    @Test
    fun aLivePictureIsNeverCoalesced() {
        val c = ctx()
        // Held shut until all three reach the server: none waits for another.
        gate = CountDownLatch(1)
        val got = ArrayList<Bitmap?>()
        repeat(3) { c.loadImage("/api/camera_proxy/camera.$unique?token=x&t=1") { got += it } }
        awaitRequests(3)
        assertEquals("each live poll is its own request, all on their way at once", 3, requests.size)
        gate.countDown()
        settle()
        assertEquals(3, requests.size)
        assertEquals(3, got.count { it != null })
        assertEquals(0, VitroCardContext.IMAGES_IN_FLIGHT.size)
    }

    @Test
    fun anSvgIconAskedForByEveryForecastDayIsFetchedOnce() {
        val c = ctx()
        gate = CountDownLatch(1)
        val got = ArrayList<MdSvg?>()
        repeat(5) { c.loadSvg("/local/$unique/cloudy.svg") { got += it } }
        awaitRequests(1)
        gate.countDown()
        settle()
        assertEquals(1, requests.size)
        assertEquals(5, got.size)
        assertEquals(1, got.toSet().size)
        assertEquals(0, VitroCardContext.SVG_IN_FLIGHT.size)
    }
}
