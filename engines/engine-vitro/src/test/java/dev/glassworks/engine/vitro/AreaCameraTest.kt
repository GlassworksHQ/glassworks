/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStreamChoice
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.cards.AreaCamera
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.CameraFit
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PictureImageElement
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardColumn
import dev.glassworks.engine.vitro.ui.ImagePool
import dev.glassworks.engine.vitro.ui.SnapshotFetch
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.json.JSONArray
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
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AreaCameraTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val main = shadowOf(Looper.getMainLooper())
    private val store = EntityStore()
    private val targets = CopyOnWriteArrayList<String>()
    private val requests = CopyOnWriteArrayList<String>()
    private val streams = mutableListOf<LiveCameraFeedTest.FakeStream>()
    private var pendingCapabilities = false
    private val releaseLatePicture = CountDownLatch(1)
    private val releaseNextPicture = CountDownLatch(1)
    private val workers = Executors.newFixedThreadPool(ImagePool.THREADS + 1)
    private val server = HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
        executor = workers
        val png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==", 0,
        )
        createContext("/") { ex ->
            targets += ex.requestURI.toString()
            requests += ex.requestURI.path
            if (ex.requestURI.path.endsWith(".held") && targets.size == 1) {
                releaseNextPicture.await(10, TimeUnit.SECONDS)
            }
            if (ex.requestURI.path == "/drip") {
                // Keep each read under the socket timeout while the body outlives the refresh interval.
                ex.sendResponseHeaders(200, 0)
                ex.responseBody.use { body ->
                    repeat(200) {
                        body.write(0)
                        body.flush()
                        if (releaseLatePicture.await(50, TimeUnit.MILLISECONDS)) return@createContext
                    }
                }
                return@createContext
            }
            if (ex.requestURI.path.startsWith("/late")) releaseLatePicture.await(10, TimeUnit.SECONDS)
            if (ex.requestURI.path == "/next-held") releaseNextPicture.await(10, TimeUnit.SECONDS)
            val body = when {
                ex.requestURI.path.endsWith(".wide") -> photo(960, 512)
                ex.requestURI.path.endsWith(".portrait") -> photo(480, 1200)
                ex.requestURI.path.endsWith(".landscape") -> photo(400, 300)
                else -> png
            }
            val failOnce = ex.requestURI.path.endsWith(".retry") && targets.size == 1
            ex.sendResponseHeaders(if (failOnce || ex.requestURI.path.endsWith("broken")) 404 else 200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }
    private val pending = VitroCardContext.pendingImageLoads.get()

    private fun photo(width: Int, height: Int) = ByteArrayOutputStream().apply {
        ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", this)
    }.toByteArray()

    @After
    fun close() {
        activity.setContentView(View(activity))
        releaseLatePicture.countDown()
        releaseNextPicture.countDown()
        server.stop(0)
        workers.shutdownNow()
        HaDisplay.reset()
        settle()
    }

    private fun camera(state: String, path: String? = "/porch") {
        store.putLocal(EntityState("camera.porch", state, path?.let { mapOf("entity_picture" to it) }.orEmpty()))
        main.idle()
    }

    private fun show(options: String, layout: String? = null, state: String = "idle", path: String? = "/porch"): AreaCardView {
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"garden","name":"Garden","icon":"mdi:flower"}]"""))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"camera.porch","ai":"garden"}]}"""))
        camera(state, path)
        val ctx = cameraContext()
        ctx.cardLayout = layout
        val card = AreaCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"area","area":"garden",$options}""")))
        activity.setContentView(card, FrameLayout.LayoutParams(300, 250))
        showWindow(activity.window.decorView)
        main.idle()
        settle()
        return card
    }

    private fun cameraContext(): VitroCardContext {
        val factory = object : CameraStreamFactory {
            override fun create(entityId: String, kind: CameraStreamKind) =
                LiveCameraFeedTest.FakeStream(kind, activity).also { streams += it }
        }
        return VitroCardContext(
            context = activity, haBase = "http://localhost:${server.address.port}", store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            callWs = { msg, done ->
                if (msg.optString("type") == "camera/capabilities") pendingCapabilities = true
                else done(false, null, null)
            },
            cameraPlayers = CameraPlayers(mapOf(CameraStreamKind.MJPEG to factory)),
        )
    }

    private fun settle() {
        awaitCondition("camera snapshots delivered", tick = { main.idle() }) {
            VitroCardContext.pendingImageLoads.get() == pending
        }
    }

    private fun advance(ms: Long) {
        main.idleFor(Duration.ofMillis(ms))
        settle()
    }

    /** The header's tint belongs to the icon: none beside a camera's placeholder, and it's back with the icon (#4466). */
    @Test fun aCameraHasNoTintBehindIt() {
        val card = show(""""display_type":"camera"""", state = "unavailable")
        val header = AreaCardView::class.java.getDeclaredField("header").apply { isAccessible = true }.get(card) as View
        assertNull(header.background)
        HaDisplay.applyRegistry(JSONObject("""{"entities":[]}"""))
        store.renotifyAll()
        settle()
        assertNotNull("the icon's", header.background)
    }

    @Test
    fun cameraProxyUsesPhysicalPixelsOnlyOnceSizedAndWhileShown() {
        val image = ImageView(activity)
        val path = "/api/camera_proxy/camera.porch?authSig=a%2Fb%3D&arg=a%2Fb&width=1&height=2"
        val feed = LiveCameraFeed(cameraContext(), "camera.porch", { path }, stream = false, still = image) {}
        try {
            feed.start()
            settle()
            assertTrue(targets.isEmpty())
            image.layout(0, 0, 300, 170)
            settle()
            assertEquals("/api/camera_proxy/camera.porch?authSig=a%2Fb%3D&arg=a%2Fb&width=300&height=170", targets.single().substringBefore("&t="))
            image.layout(0, 0, 321, 181)
            settle()
            assertEquals(1, targets.size)
            feed.setActive(false)
            image.layout(0, 0, 900, 480)
            advance(20_000)
            assertEquals(1, targets.size)
            feed.setActive(true)
            settle()
            assertTrue(targets.last().contains("&width=900&height=480&t="))
        } finally {
            feed.stop()
        }
    }

    @Test
    fun largerPosterReplacesAnInFlightSmallRequestWithoutWaitingForThePoll() {
        val image = ImageView(activity).apply { layout(0, 0, 300, 160) }
        var delivered = 0
        val feed = LiveCameraFeed(cameraContext(), "camera.held", { "/api/camera_proxy/camera.held" }, stream = false, still = image) {
            delivered++
        }
        try {
            feed.start()
            awaitCondition("first poster requested") { targets.isNotEmpty() }
            image.layout(0, 0, 600, 320)
            awaitCondition("new poster delivered", tick = { main.idle() }) { delivered == 1 }
            val sizes = targets.map { it.substringAfter('?').substringBefore("&t=") }
            assertEquals(listOf("width=300&height=160", "width=600&height=320"), sizes)
            releaseNextPicture.countDown()
            settle()
            assertEquals(1, delivered)
        } finally {
            releaseNextPicture.countDown()
            feed.stop()
        }
    }

    @Test
    @Config(qualifiers = "w600dp-h900dp-xhdpi")
    fun wideStillIsNeitherMultipliedByDensityAgainNorHalvedAtDecode() {
        val image = ImageView(activity).apply { layout(0, 0, 960, 512) }
        var decodedWidth = 0
        val feed = LiveCameraFeed(cameraContext(), "camera.wide", { "/api/camera_proxy/camera.wide" }, stream = false, still = image) {
            decodedWidth = it.width
        }
        try {
            feed.start()
            settle()
            assertTrue(targets.single().contains("?width=960&height=512&t="))
            assertEquals(960, decodedWidth)
        } finally {
            feed.stop()
        }
    }

    @Test
    fun movingACameraCardWithUnchangedBoundsKeepsRefreshingItsStill() {
        camera("idle", "/api/camera_proxy/camera.porch")
        val config = JSONObject("""{"type":"picture-entity","entity":"camera.porch","aspect_ratio":"16:9"}""")
        val card = PictureCardView(cameraContext(), LovelaceParser.parseCard(config))
        val page = FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(300, 169)) }
        activity.setContentView(page)
        showWindow(activity.window.decorView)
        main.idle()
        settle()
        val image = card.getChildAt(0)
        assertTrue(image.width > 0)
        assertEquals(1, targets.size)
        // Keep the measured child exactly as it is, as a grid reusing the same card can do.
        page.suppressLayout(true)
        try {
            page.removeView(card)
            page.addView(card)
            assertTrue(image.width > 0 && !image.isLaidOut)
            settle()
            assertEquals(2, targets.size)
            advance(10_000)
            assertEquals(3, targets.size)
            assertEquals(1, targets.map { it.substringBefore("&t=") }.distinct().size)
        } finally {
            page.suppressLayout(false)
        }
    }

    @Test
    @Config(qualifiers = "w600dp-h900dp-xhdpi")
    fun firstContainedPortraitUsesItsOwnHeightWhenDecoded() {
        val image = ImageView(activity).apply { layout(0, 0, 300, 169) }
        var decodedHeight = 0
        val feed = LiveCameraFeed(
            cameraContext(), "camera.portrait", { "/api/camera_proxy/camera.portrait" },
            stream = false, still = image, initialAspect = null, fit = CameraFit("contain"),
        ) { decodedHeight = it.height }
        try {
            feed.start()
            settle()
            assertTrue(targets.single().contains("?width=600&height=338&t="))
            assertEquals(1200, decodedHeight)
        } finally {
            feed.stop()
        }
    }

    @Test
    fun liveElementWithoutWidthRetriesAFailedPosterUntilItCanOpen() {
        camera("idle", "/api/camera_proxy/camera.retry")
        val config = JSONObject("""{"camera_image":"camera.porch","camera_view":"live"}""")
        val element = PictureImageElement(cameraContext(), config, { id, listen -> listen(store[id]) }) {}
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        activity.setContentView(element, FrameLayout.LayoutParams(wrap, wrap))
        showWindow(activity.window.decorView)
        main.idle()
        settle()
        assertEquals(0, element.width)
        assertEquals(1, targets.size)
        advance(LiveCameraFeed.POLL_MS)
        main.idle()
        assertEquals(2, targets.size)
        assertTrue(element.width > 0)
        advance(LiveCameraFeed.POLL_MS)
        assertEquals(2, targets.size)
    }

    @Test
    fun preparedPictureGlanceWaitsUntilItsPageShowsAndStopsWhenHidden() {
        camera("idle", "/api/camera_proxy/camera.porch")
        val config = JSONObject("""{"type":"picture-glance","camera_image":"camera.porch","aspect_ratio":"16:9","entities":[]}""")
        val card = PictureCardView(cameraContext(), LovelaceParser.parseCard(config))
        val page = FrameLayout(activity).apply { visibility = View.GONE }
        page.addView(card, FrameLayout.LayoutParams(320, 180))
        activity.setContentView(page)
        showWindow(activity.window.decorView)
        main.idle()
        settle()
        assertTrue(targets.isEmpty())
        page.visibility = View.VISIBLE
        main.idle()
        settle()
        val image = card.getChildAt(0) as ImageView
        assertEquals("/api/camera_proxy/camera.porch?width=${image.width}&height=${image.height}", targets.single().substringBefore("&t="))
        page.visibility = View.GONE
        advance(20_000)
        assertEquals(1, targets.size)
    }

    @Test
    @Config(qualifiers = "xhdpi")
    fun intrinsicCameraElementWithoutWidthBootstrapsFromTheFallback() = intrinsicElement(null, "2560&height=1440")

    @Test
    @Config(qualifiers = "xhdpi")
    fun ratioCameraElementWithoutWidthAsksEvenWhenItsBoxStaysEmpty() = intrinsicElement("16:9", "1280&height=720")

    @Test
    @Config(qualifiers = "xhdpi")
    fun liveCameraElementWithoutWidthGetsAPosterBeforeOpeningAPlayer() = intrinsicElement(null, "2560&height=1440", live = true)

    private fun intrinsicElement(ratio: String?, size: String, live: Boolean = false) {
        camera("idle", "/api/camera_proxy/camera.porch")
        val config = JSONObject().put("camera_image", "camera.porch").put("aspect_ratio", ratio)
        if (live) config.put("camera_view", "live")
        val element = PictureImageElement(cameraContext(), config, { id, listen -> listen(store[id]) }) {}
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        activity.setContentView(element, FrameLayout.LayoutParams(wrap, wrap))
        showWindow(activity.window.decorView)
        main.idle()
        settle()
        main.idle()
        settle()
        assertEquals("/api/camera_proxy/camera.porch?width=$size", targets.singleOrNull()?.substringBefore("&t="))
        if (ratio == null) assertTrue(element.width > 0)
    }

    @Test
    fun hiddenBeforeItsFirstPosterAnIntrinsicLiveElementCanStillAcquireAWidth() {
        camera("idle", "/api/camera_proxy/camera.held")
        val config = JSONObject("""{"camera_image":"camera.porch","camera_view":"live"}""")
        val element = PictureImageElement(cameraContext(), config, { id, listen -> listen(store[id]) }) {}
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val page = FrameLayout(activity).apply { addView(element, FrameLayout.LayoutParams(wrap, wrap)) }
        activity.setContentView(page)
        showWindow(activity.window.decorView)
        main.idle()
        awaitCondition("intrinsic poster in flight") { targets.isNotEmpty() }
        page.visibility = View.GONE
        releaseNextPicture.countDown()
        settle()
        assertEquals(0, element.width)
        page.visibility = View.VISIBLE
        main.idle()
        settle()
        main.idle()
        assertEquals(2, targets.size)
        assertTrue(element.width > 0)
    }

    @Test
    @Config(qualifiers = "w550dp-h800dp-mdpi")
    fun naturalCameraAsksOnceThenUsesItsActualShapeOnRefresh() {
        camera("idle", "/api/camera_proxy/camera.landscape")
        val config = JSONObject("""{"type":"picture-entity","entity":"camera.porch"}""")
        val card = PictureCardView(cameraContext(), LovelaceParser.parseCard(config))
        activity.setContentView(card, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
        showWindow(activity.window.decorView)
        main.idle()
        settle()
        main.idle()
        settle()
        val image = card.getChildAt(0) as ImageView
        val width = image.width
        assertTrue(width > 350)
        assertEquals((width * 0.75f).roundToInt(), image.height)
        val initialHeight = kotlin.math.ceil(width * 2 * 9.0 / 16).toInt()
        assertEquals("/api/camera_proxy/camera.landscape?width=${width * 2}&height=$initialHeight", targets.single().substringBefore("&t="))
        advance(10_000)
        assertEquals(2, targets.size)
        assertTrue(targets.last().contains("?width=$width&height=${image.height}&t="))
    }

    @Test
    fun otherCameraUrlsKeepTheirOwnQueryAndOnlyGetTheUsualTimestamp() {
        val path = "/api/camera_proxy_stream/camera.porch?width=41&arg=a%2Fb"
        val image = ImageView(activity).apply { layout(0, 0, 300, 170) }
        val feed = LiveCameraFeed(cameraContext(), "camera.porch", { path }, stream = false, still = image) {}
        try {
            feed.start()
            settle()
            assertEquals(path, targets.single().substringBefore("&t="))
        } finally {
            feed.stop()
        }
    }

    @Test
    fun snapshotsEveryTenSecondsReadTheCurrentPictureWithoutOpeningAStream() {
        show(""""display_type":"camera","camera_view":"auto"""")
        assertEquals(listOf("/porch"), requests.toList())
        // Initial layout consumes part of the first interval. Resume on a known looper tick.
        hideWindow(activity.window.decorView)
        requests.clear()
        showWindow(activity.window.decorView)
        settle()
        advance(9_999)
        assertEquals(1, requests.size)
        advance(1)
        assertEquals(listOf("/porch", "/porch"), requests.toList())
        camera("idle", "/replacement")
        advance(10_000)
        assertEquals("/replacement", requests.last())
        assertTrue(streams.isEmpty())
    }

    @Test
    fun legacyCameraPausesOffScreenAndWhileThePanelIsHidden() {
        val card = show(""""show_camera":true""")
        assertEquals(1, requests.size)
        card.setViewHidden(true)
        advance(20_000)
        assertEquals(1, requests.size)
        card.setViewHidden(false)
        settle()
        assertEquals(2, requests.size)
        card.translationY = -1000f
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(card.viewTreeObserver, "dispatchOnScrollChanged")
        advance(20_000)
        assertEquals(2, requests.size)
        card.translationY = 0f
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(card.viewTreeObserver, "dispatchOnScrollChanged")
        settle()
        assertEquals(3, requests.size)
        activity.setContentView(View(activity))
        advance(20_000)
        assertEquals(3, requests.size)
    }

    @Test
    fun anUnavailableCameraResumesWithItsNewPicture() {
        show(""""display_type":"camera"""")
        camera("unavailable")
        advance(20_000)
        assertEquals(1, requests.size)
        camera("idle", "/back")
        settle()
        assertEquals(listOf("/porch", "/back"), requests.toList())
    }

    @Test
    fun liveUsesTheCameraPlayerAndReleasesItOnDetach() {
        show(""""show_camera":true,"camera_view":"live"""")
        val stream = streams.single()
        assertTrue("start" in stream.calls)
        hideWindow(activity.window.decorView)
        assertTrue("active false" in stream.calls)
        activity.setContentView(View(activity))
        assertTrue(stream.closed)
    }

    private fun cameraView(root: View): AreaCamera? {
        if (root is AreaCamera) return root
        if (root is ViewGroup) for (index in 0 until root.childCount) {
            cameraView(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun stalledArea(): AreaCamera {
        val header = requireNotNull(cameraView(show(""""display_type":"camera"""", path = null)))
        camera("idle", "/late")
        awaitCondition("first snapshot in flight") { "/late" in requests }
        return header
    }

    @Test
    fun cancellationAfterDequeueDisconnectsTheNextHopBeforeItCanRead() {
        val request = SnapshotFetch()
        val dequeued = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val result = java.util.concurrent.CompletableFuture<Throwable?>()
        val conn = object : HttpURLConnection(URL("https://homeassistant.local/picture")) {
            var disconnected = false
            override fun disconnect() { disconnected = true }
            override fun connect() = error("cancelled")
            override fun usingProxy() = false
        }
        request.enqueue(onDrop = { error("already dequeued") }) {
            dequeued.countDown()
            result.complete(runCatching {
                check(resume.await(5, TimeUnit.SECONDS))
                request.track(conn)
            }.exceptionOrNull())
        }
        try {
            assertTrue(dequeued.await(5, TimeUnit.SECONDS))
            request.cancel()
        } finally {
            resume.countDown()
        }
        assertTrue(result.get(5, TimeUnit.SECONDS) is InterruptedIOException)
        assertTrue("the cancelled hop must be disconnected", conn.disconnected)
    }

    @Test
    fun aBlockedImagePoolHoldsOnlyTheLatestQueuedSnapshot() {
        val busy = CountDownLatch(ImagePool.THREADS)
        val resume = CountDownLatch(1)
        val feed = LiveCameraFeed(cameraContext(), "camera.porch", { "/fresh" }, stream = false) {}
        try {
            repeat(ImagePool.THREADS) {
                ImagePool.executor.execute {
                    busy.countDown()
                    resume.await(10, TimeUnit.SECONDS)
                }
            }
            assertTrue(busy.await(5, TimeUnit.SECONDS))
            feed.start()
            repeat(4) {
                main.idleFor(Duration.ofMillis(LiveCameraFeed.SNAPSHOT_MS))
                main.idle()
                assertEquals(pending + 1, VitroCardContext.pendingImageLoads.get())
            }
            resume.countDown()
            settle()
            assertEquals(listOf("/fresh"), requests.toList())
        } finally {
            feed.stop()
            resume.countDown()
        }
    }

    @Test
    fun expiredDrippingResponsesFreeAllImageWorkersForTheNextRefresh() = checkReplacement("/drip")

    @Test
    fun disconnectFreesSilentRequestsBeforeTheSocketReadTimeout() = checkReplacement("/late")

    private fun checkReplacement(path: String) {
        val ctx = cameraContext()
        var url = path
        var delivered = 0
        val feeds = List(ImagePool.THREADS) { index ->
            LiveCameraFeed(ctx, "camera.test$index", { url }, stream = false) { delivered++ }
        }
        try {
            feeds.forEach { it.start() }
            awaitCondition("all image workers occupied") { requests.count { it == path } == feeds.size }
            url = "/fresh"
            main.idleFor(Duration.ofMillis(LiveCameraFeed.SNAPSHOT_MS))
            awaitCondition("all replacements delivered before releasing the old bodies", timeoutMs = 5_000, tick = { main.idle() }) {
                delivered == feeds.size && VitroCardContext.pendingImageLoads.get() == pending
            }
            assertEquals(feeds.size, requests.count { it == "/fresh" })
        } finally {
            feeds.forEach { it.stop() }
            releaseLatePicture.countDown()
        }
    }

    @Test
    fun hidingALiveFeedCancelsItsDrippingPoster() {
        val feed = LiveCameraFeed(cameraContext(), "camera.porch", { "/drip" }, stream = true) {
            throw AssertionError("a hidden poster was delivered")
        }
        try {
            feed.start()
            awaitCondition("live poster in flight") { "/drip" in requests }
            feed.setActive(false)
            awaitCondition("poster worker freed while the camera still drips", timeoutMs = 5_000, tick = { main.idle() }) {
                VitroCardContext.pendingImageLoads.get() == pending
            }
        } finally {
            releaseLatePicture.countDown()
            feed.stop()
        }
    }

    @Test
    fun aChangedPictureOnTheSameCameraCannotShowThePreviousUrl() {
        val header = stalledArea()
        val still = header.getChildAt(0) as ImageView
        camera("idle", "/next-held")
        releaseLatePicture.countDown()
        awaitCondition("first response handled", tick = { main.idle() }) {
            still.drawable != null || "/next-held" in requests
        }
        assertNull(still.drawable)
        releaseNextPicture.countDown()
        settle()
        assertNotNull(still.drawable)
        assertEquals(listOf("/late", "/next-held"), requests.toList())
    }

    private fun snapshotJustBeforePoll(): AreaCamera {
        val header = requireNotNull(cameraView(show(""""display_type":"camera"""", path = null)))
        hideWindow(activity.window.decorView)
        showWindow(activity.window.decorView)
        main.idleFor(Duration.ofMillis(9_900))
        camera("idle", "/late")
        awaitCondition("late-starting GET reaches the camera") { "/late" in requests }
        return header
    }

    @Test
    fun aPictureArrivingJustBeforeThePollCanStillFinishAfterIt() {
        val header = snapshotJustBeforePoll()
        main.idleFor(Duration.ofMillis(200))
        assertEquals(View.GONE, header.getChildAt(2).visibility)
        releaseLatePicture.countDown()
        settle()
        assertEquals(listOf("/late"), requests.toList())
        assertNotNull((header.getChildAt(0) as ImageView).drawable)
    }

    @Test
    fun aMidIntervalSnapshotGetsExactlyTenSecondsBeforeReplacement() {
        val header = snapshotJustBeforePoll()
        // Updating the entity can also advance Robolectric to the next layout frame.
        val deadline = SystemClock.uptimeMillis() + LiveCameraFeed.SNAPSHOT_MS
        camera("idle", "/next-held")
        main.idleFor(Duration.ofMillis(deadline - SystemClock.uptimeMillis() - 1))
        assertEquals(pending + 1, VitroCardContext.pendingImageLoads.get())
        assertEquals(View.GONE, header.getChildAt(2).visibility)
        main.idleFor(Duration.ofMillis(1))
        assertTrue(header.getChildAt(2).isShown)
        awaitCondition("replacement starts at the request deadline") { "/next-held" in requests }
        releaseNextPicture.countDown()
        releaseLatePicture.countDown()
        settle()
    }

    private fun expireSnapshot() {
        camera("idle", "/next-held")
        main.idleFor(Duration.ofSeconds(10))
        awaitCondition("second GET reaches the camera") { "/next-held" in requests }
    }

    @Test
    fun aStalledSnapshotShowsAnErrorAndItsLateBytesCannotReplaceTheFreshFrame() {
        val header = stalledArea()
        val still = header.getChildAt(0) as ImageView
        expireSnapshot()
        assertTrue(header.getChildAt(2).isShown)
        releaseNextPicture.countDown()
        awaitCondition("replacement displayed", tick = { main.idle() }) { still.drawable != null }
        assertEquals(View.GONE, header.getChildAt(2).visibility)
        val fresh = (still.drawable as BitmapDrawable).bitmap
        releaseLatePicture.countDown()
        settle()
        assertSame(fresh, (still.drawable as BitmapDrawable).bitmap)
    }

    @Test
    fun anExpiredCallbackCannotClearThePendingReplacement() {
        val header = stalledArea()
        expireSnapshot()
        releaseLatePicture.countDown()
        awaitCondition("expired GET delivered", tick = { main.idle() }) {
            VitroCardContext.pendingImageLoads.get() == pending + 1
        }
        assertNull((header.getChildAt(0) as ImageView).drawable)
        camera("idle", null)
        camera("idle", "/next-held")
        assertEquals("pictureAvailable must coalesce", pending + 1, VitroCardContext.pendingImageLoads.get())
        releaseNextPicture.countDown()
        settle()
        assertEquals(listOf("/late", "/next-held"), requests.toList())
        assertEquals(View.GONE, header.getChildAt(2).visibility)
    }

    @Test
    fun hidingInvalidatesThePendingStillAndResumingRequestsTheCurrentOne() {
        val header = stalledArea()
        hideWindow(activity.window.decorView)
        camera("idle", "/next-held")
        main.idleFor(Duration.ofSeconds(20))
        assertEquals(listOf("/late"), requests.toList())
        showWindow(activity.window.decorView)
        awaitCondition("resuming starts the new GET before releasing the old one") { "/next-held" in requests }
        releaseNextPicture.countDown()
        releaseLatePicture.countDown()
        settle()
        assertEquals(listOf("/late", "/next-held"), requests.toList())
        assertNotNull((header.getChildAt(0) as ImageView).drawable)
    }

    @Test
    fun aClearedSessionsOutstandingGetDoesNotReportATimeout() {
        val header = stalledArea()
        VitroImageCache.clear()
        expireSnapshot()
        assertEquals(View.GONE, header.getChildAt(2).visibility)
        releaseNextPicture.countDown()
        releaseLatePicture.countDown()
        settle()
        assertNotNull((header.getChildAt(0) as ImageView).drawable)
    }

    @Test
    fun aDetachedCameraIgnoresItsPendingStill() {
        val header = stalledArea()
        activity.setContentView(View(activity))
        releaseLatePicture.countDown()
        advance(20_000)
        assertNull((header.getChildAt(0) as ImageView).drawable)
        assertEquals(listOf("/late"), requests.toList())
    }

    @Test
    fun aPictureGlanceClearsTheTimeoutPlaceholderWhenTheReplacementArrives() {
        checkPictureRefresh("""{"type":"picture-glance","camera_image":"camera.porch","entities":[]}""")
    }

    @Test
    fun aPictureEntityCanUseTheCameraItselfAsTheSource() {
        checkPictureRefresh("""{"type":"picture-entity","entity":"camera.porch"}""")
    }

    private fun checkPictureRefresh(config: String) {
        camera("idle", "/late")
        val card = PictureCardView(cameraContext(), LovelaceParser.parseCard(JSONObject(config)))
        activity.setContentView(card)
        showWindow(activity.window.decorView)
        main.idle()
        awaitCondition("picture snapshot in flight") { "/late" in requests }
        expireSnapshot()
        assertTrue(card.placeholderShownForTests)
        releaseNextPicture.countDown()
        awaitCondition("replacement displayed", tick = { main.idle() }) { !card.placeholderShownForTests }
        val still = card.getChildAt(0) as ImageView
        val fresh = (still.drawable as BitmapDrawable).bitmap
        releaseLatePicture.countDown()
        settle()
        assertSame(fresh, (still.drawable as BitmapDrawable).bitmap)
    }

    @Test
    fun delayedSnapshotCannotPaintOverAnotherCamera() {
        val header = requireNotNull(cameraView(show(""""display_type":"camera"""")))
        val still = header.getChildAt(0) as ImageView
        assertNotNull(still.drawable)
        camera("idle", "/late")
        main.idleFor(Duration.ofSeconds(10))
        awaitCondition("second snapshot in flight") { "/late" in requests }
        // The replacement has no snapshot yet. Deliver the first camera's bytes after rebinding.
        header.bind("camera.replacement")
        releaseLatePicture.countDown()
        settle()
        assertNull(still.drawable)
    }

    @Test
    fun gridAndPanelIgnoreConfiguredRatioForTheInitialUnavailableImage() {
        for (layout in listOf("grid", "panel")) {
            val card = show(""""display_type":"camera","aspect_ratio":"1:1"""", layout, "unavailable")
            val header = requireNotNull(cameraView(card))
            val placeholder = header.getChildAt(header.childCount - 1)
            assertTrue(placeholder.isShown && header.width > 0)
            assertEquals(layout, (header.width * 9f / 16f).roundToInt(), placeholder.height)
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun firstPictureLoadsWithoutWaitingForTheNextTick() {
        show(""""display_type":"camera"""", path = null)
        assertTrue(requests.isEmpty())
        camera("idle", "/first")
        settle()
        assertEquals(listOf("/first"), requests.toList())
    }

    @Test
    fun failedSnapshotShowsVideoOffUntilTheNextGoodPicture() {
        val header = requireNotNull(cameraView(show(""""display_type":"camera"""", path = "/broken")))
        val placeholder = header.getChildAt(2)
        assertTrue("image load failed", placeholder.isShown)
        camera("idle", "/fixed")
        advance(10_000)
        assertEquals(View.GONE, placeholder.visibility)
        assertNotNull((header.getChildAt(0) as ImageView).drawable)
    }

    @Test
    fun errorTileReleasesTheLivePlayerAndStopsRefreshes() {
        val card = show(""""display_type":"camera","camera_view":"live"""")
        val stream = streams.single()
        card.showErrorTile()
        assertTrue(stream.closed)
        val count = requests.size
        advance(20_000)
        assertEquals(count, requests.size)
    }

    @Test
    fun reattachingAfterRegistryChangeStartsOnlyTheNewCamera() {
        val card = show(""""display_type":"camera"""")
        activity.setContentView(View(activity))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"camera.gate","ai":"garden"}]}"""))
        store.putLocal(EntityState("camera.gate", "idle", mapOf("entity_picture" to "/gate")))
        activity.setContentView(card, FrameLayout.LayoutParams(300, 250))
        main.idle()
        settle()
        assertEquals(listOf("/porch", "/gate"), requests.toList())
    }

    @Test
    fun liveHeaderKeepsItsDrawSlotEvenBeforeItsSurfaceArrives() {
        val card = show(""""display_type":"camera","camera_view":"live"""", state = "unavailable")
        activity.setContentView(View(activity))
        val column = CardColumn(activity, 0, 0)
        column.addView(View(activity), 300, 700)
        column.addView(card, 300, 250)
        val scroll = ScrollView(activity).apply { addView(column) }
        activity.setContentView(scroll, FrameLayout.LayoutParams(300, 250))
        main.idle()
        assertTrue(scroll.height > 0 && card.top > 2 * scroll.height)
        val cull = ViewportCull(scroll)
        cull.update()
        assertTrue("live header was culled", !cull.skips(card))
        val header = requireNotNull(cameraView(card))
        header.bind(null)
        cull.update()
        assertTrue("empty header stays pinned", cull.skips(card))
        header.bind("camera.porch")
        assertTrue("late camera should rejoin the draw tree", !cull.skips(card))
        cull.release()
    }

    @Test
    fun liveVideoReplacesAFailedPosterAndFailedStreamFallback() {
        val card = show(""""display_type":"camera","camera_view":"live"""", path = "/broken")
        val header = requireNotNull(cameraView(card))
        val placeholder = header.getChildAt(2)
        streams.single().fail()
        advance(2_000)
        assertTrue("failed stream and poster", placeholder.isShown)
        advance(10_000)
        val retry = streams.last()
        assertTrue("retried MJPEG", !retry.closed)
        retry.frame()
        main.idle()
        assertEquals("first frame replaces placeholder", View.GONE, placeholder.visibility)
        camera("streaming", "/broken")
        assertEquals(View.GONE, placeholder.visibility)
    }

    @Test
    fun clearingTheImageCacheDoesNotTurnAValidSnapshotIntoAnError() {
        val header = requireNotNull(cameraView(show(""""display_type":"camera"""")))
        val still = header.getChildAt(0) as ImageView
        val original = requireNotNull(still.drawable)
        camera("idle", "/late")
        main.idleFor(Duration.ofSeconds(10))
        awaitCondition("snapshot in flight") { "/late" in requests }
        VitroImageCache.clear()
        releaseLatePicture.countDown()
        settle()
        assertEquals(View.GONE, header.getChildAt(2).visibility)
        assertTrue("the cleared fetch should not paint", original === still.drawable)
        camera("idle", "/next")
        advance(10_000)
        assertEquals("/next", requests.last())
    }

    private fun liveHeader(path: String?) =
        requireNotNull(cameraView(show(""""display_type":"camera","camera_view":"live"""", path = path)))

    @Test
    fun firstFrameClearsVideoOffWhileReconnectWaitsForCapabilities() {
        val placeholder = liveHeader("/broken").getChildAt(2)
        assertTrue(placeholder.isShown)
        store.putLocal(EntityState("camera.porch", "idle", mapOf(
            "entity_picture" to "/broken", "supported_features" to CameraStreamChoice.FEATURE_STREAM,
        )))
        main.idle()
        LiveCameraFeed.connectionRestored(store)
        assertTrue("capabilities answer still pending", pendingCapabilities)
        streams.single().frame()
        main.idle()
        assertEquals(View.GONE, placeholder.visibility)
    }

    @Test
    fun rebindAfterFirstFrameDoesNotBringBackTheFailedPoster() {
        val header = liveHeader("/broken")
        val placeholder = header.getChildAt(2)
        assertTrue(placeholder.isShown)
        streams.single().frame()
        header.bind("camera.porch")
        assertEquals(View.GONE, placeholder.visibility)
    }

    @Test
    fun aLiveCameraWithoutAPosterShowsVideoOffUntilItsFirstFrame() {
        val placeholder = liveHeader(null).getChildAt(2)
        assertTrue(placeholder.isShown)
        assertTrue(requests.isEmpty())
        streams.single().frame()
        assertEquals(View.GONE, placeholder.visibility)
    }

    private fun failAfterFirstFrame(path: String?, expectPlaceholder: Boolean) {
        val header = liveHeader(path)
        val placeholder = header.getChildAt(2)
        val stream = streams.single()
        stream.frame()
        assertEquals(View.GONE, placeholder.visibility)
        stream.fail()
        main.idle()
        assertEquals("before the next snapshot poll", expectPlaceholder, placeholder.isShown)
        header.bind("camera.porch")
        assertEquals("after rebind", expectPlaceholder, placeholder.isShown)
    }

    @Test fun losingLiveVideoWithoutAPosterImmediatelyShowsVideoOff() =
        failAfterFirstFrame(null, true)

    @Test fun losingLiveVideoAfterAPosterErrorImmediatelyShowsVideoOff() =
        failAfterFirstFrame("/broken", true)

    @Test fun losingLiveVideoFallsBackToAValidPoster() =
        failAfterFirstFrame("/porch", false)

    @Test
    fun aLatePosterErrorCannotCoverTheRetriedMjpegStream() {
        val placeholder = liveHeader("/porch").getChildAt(2)
        streams.single().fail()
        camera("idle", "/late-broken")
        main.idleFor(Duration.ofMillis(LiveCameraFeed.RETRY_MS))
        awaitCondition("poster still pending") { "/late-broken" in requests }
        assertEquals(2, streams.size)
        streams.last().frame()
        main.idle()
        releaseLatePicture.countDown()
        settle()
        assertEquals(View.GONE, placeholder.visibility)
    }
}
