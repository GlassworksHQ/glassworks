/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.util.LruCache
import android.view.View
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Perf follow-ups from #1549: hardware layer on [VitroView.backdrop] only for picture backdrops, bounded
 * [VitroFonts.builtInCache], and trimming Vitro's image/SVG caches on Android memory pressure.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroPerfFollowupsTest {
    private lateinit var activity: Activity
    private val realFetch = HaFrontend.fetch

    @Before fun setUp() {
        HaFrontend.fetch = { null }
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After fun tearDown() {
        HaFrontend.fetch = realFetch
        VitroCardContext.clearImageCache()
    }

    @Test fun backdropOnlyUsesHardwareLayerForPictureBackdrops() {
        val view = VitroView(activity, EntityStore(), Color.BLACK)
        // Before any theme (or on a solid-color theme): no full-screen hardware layer allocated.
        assertEquals("fresh view allocates no hardware layer", View.LAYER_TYPE_NONE, view.backdrop.layerType)
        assertEquals("fresh backdrop stays hidden", View.GONE, view.backdrop.visibility)

        val catalog = ThemeCatalog.parse(JSONObject("""{"themes": {
            "flat": {"lovelace-background": "#101820"},
            "grad": {"lovelace-background": "linear-gradient(180deg, #101820, #203040)"}
        }}"""))
        view.setThemes(catalog)
        view.setUserTheme("flat", true)
        view.showThemeBackdrop()
        assertEquals("solid color backdrop uses no hardware layer", View.LAYER_TYPE_NONE, view.backdrop.layerType)
        assertEquals("solid color backdrop stays hidden", View.GONE, view.backdrop.visibility)
        assertNull(view.backdrop.background)

        view.setUserTheme("grad", true)
        assertEquals("gradient backdrop uses hardware layer", View.LAYER_TYPE_HARDWARE, view.backdrop.layerType)
        assertEquals("gradient backdrop is visible", View.VISIBLE, view.backdrop.visibility)
        assertNotNull(view.backdrop.background)

        // Switching back to a flat color releases the hardware layer.
        view.setUserTheme("flat", true)
        assertEquals("returning to solid releases hardware layer", View.LAYER_TYPE_NONE, view.backdrop.layerType)
        assertEquals("returning to solid hides backdrop", View.GONE, view.backdrop.visibility)

        // Resetting for another server also releases the hardware layer.
        view.setUserTheme("grad", true)
        assertEquals(View.LAYER_TYPE_HARDWARE, view.backdrop.layerType)
        view.resetForServer()
        assertEquals("resetForServer releases hardware layer", View.LAYER_TYPE_NONE, view.backdrop.layerType)
        assertEquals("resetForServer hides backdrop", View.GONE, view.backdrop.visibility)
    }

    @Test fun builtInFontCacheIsBoundedAndBucketsSystemItalicWeights() {
        val field = VitroFonts::class.java.getDeclaredField("builtInCache").apply { isAccessible = true }
        val cache = field.get(VitroFonts)
        assertTrue("builtInCache should be a bounded LruCache, not a plain HashMap", cache is LruCache<*, *>)
        val lru = cache as LruCache<*, *>
        lru.evictAll()

        // Many arbitrary Roboto italic weights collapse to the small set of weight/bold buckets (<= 7).
        for (w in 100..900 step 5) {
            VitroFonts.typeface(activity, w, 16f, italic = true, fontFamily = "Roboto, sans-serif")
        }
        assertTrue("system italic weights should bucket (got ${lru.size()})", lru.size() <= 7)

        // Arbitrary Inter italic (weight, sizeSp) combinations never grow past the LruCache cap.
        for (w in 100..900 step 5) {
            for (sz in listOf(14f, 18f, 24f, 32f)) {
                VitroFonts.typeface(activity, w, sz, italic = true, fontFamily = "Inter, sans-serif")
            }
        }
        assertTrue("builtInCache stays bounded at maxSize (${lru.size()} <= ${lru.maxSize()})", lru.size() <= lru.maxSize())
        assertTrue("builtInCache actually cached entries", lru.size() > 0)
    }

    /**
     * Pumps the main looper until [delivered] flips true (bounded by [timeoutMs]). Waits on the test's own
     * callback rather than the process-wide [VitroCardContext.pendingImageLoads] counter, which an earlier
     * Robolectric test in the same CI fork can leave non-zero when Robolectric drops queued main-looper
     * messages on teardown (see `ParityRender.kt`).
     */
    private fun awaitDelivery(delivered: AtomicBoolean, timeoutMs: Long = 10_000L) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!delivered.get() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (!delivered.get()) Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("image load callback did not complete within ${timeoutMs} ms", delivered.get())
    }

    @Suppress("DEPRECATION")
    @Test fun applicationMemoryTrimEvictsVitroImageCache() {
        val png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==", 0,
        )
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><path d="M0 0L10 10" stroke="#000"/></svg>""".toByteArray()
        val requests = CopyOnWriteArrayList<String>()
        val gate = AtomicReference(CountDownLatch(0))
        val serverExecutor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = serverExecutor
            createContext("/") { ex ->
                requests += ex.requestURI.toString()
                gate.get().await(10, TimeUnit.SECONDS)
                val body = if (ex.requestURI.path.endsWith(".svg")) svg else png
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            start()
        }
        val base = "http://127.0.0.1:${server.address.port}"
        val fakeHa = FakeHaServer()
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { EngineSettings(emptyList(), 1f, false, "${FakeHaServer.BASE}/wall-test/living") },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = fakeHa::connect,
        )
        var page: Any? = null
        var disposed = false
        try {
            page = engine.open(activity, RecordingHost(), Color.BLACK)
            val c = VitroCardContext(
                context = activity, haBase = base, store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
                resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
                openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            )
            val unique = "trim${System.nanoTime()}"
            fun loadPng(): Bitmap? {
                var got: Bitmap? = null
                val delivered = AtomicBoolean(false)
                c.loadImage("/local/$unique/a.png") { got = it; delivered.set(true) }
                awaitDelivery(delivered)
                return got
            }
            fun loadSvg(): Any? {
                var got: Any? = null
                val delivered = AtomicBoolean(false)
                c.loadSvg("/local/$unique/b.svg") { got = it; delivered.set(true) }
                awaitDelivery(delivered)
                return got
            }

            assertNotNull(loadPng())
            assertNotNull(loadSvg())
            assertEquals(2, requests.size)

            // RUNNING_MODERATE and UI_HIDDEN (screen off / Settings visit) leave the caches warm (#1773).
            activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
            activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertNotNull(loadPng())
            assertNotNull(loadSvg())
            assertEquals("moderate and UI_HIDDEN trims keep cached images", 2, requests.size)

            // RUNNING_LOW trims the bitmap cache down to at most half its capacity.
            val gen = VitroImageCache.generation
            // Fill past half of the 12 MiB cap with 1 MiB bitmaps (512x512 ARGB_8888 = 1024 KB each).
            repeat(8) { i -> VitroImageCache.putBitmap("big/$unique/$i", Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888), gen) }
            assertTrue("cache is over half full before RUNNING_LOW", VitroImageCache.bitmapSizeKb() > VitroImageCache.bitmapMaxKb() / 2)
            activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertTrue(
                "RUNNING_LOW trims bitmap cache to half (${VitroImageCache.bitmapSizeKb()} <= ${VitroImageCache.bitmapMaxKb() / 2})",
                VitroImageCache.bitmapSizeKb() <= VitroImageCache.bitmapMaxKb() / 2,
            )
            assertTrue("RUNNING_LOW keeps newer entries rather than evicting all", VitroImageCache.bitmapSizeKb() > 0)

            // RUNNING_CRITICAL evicts both bitmap and SVG caches.
            activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertEquals("critical trim empties bitmap cache", 0, VitroImageCache.bitmapSizeKb())
            assertNotNull(loadPng())
            assertNotNull(loadSvg())
            assertEquals("critical trim evicts cached images and SVGs", 4, requests.size)

            // onLowMemory also evicts.
            activity.application.onLowMemory()
            assertNotNull(loadPng())
            assertEquals("onLowMemory evicts cached images", 5, requests.size)

            // A critical trim while a fetch is in flight still delivers the bitmap to the waiting card,
            // but does not repopulate the cache with pre-trim data (Codacy #1773).
            gate.set(CountDownLatch(1))
            var inFlightResult: Bitmap? = null
            val inFlightDelivered = AtomicBoolean(false)
            val beforeInFlight = requests.size
            c.loadImage("/local/$unique/inflight.png") { inFlightResult = it; inFlightDelivered.set(true) }
            val deadline = System.nanoTime() + 10_000_000_000L
            while (requests.size <= beforeInFlight && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue("in-flight request should reach server before trim", requests.size > beforeInFlight)
            activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            gate.get().countDown()
            awaitDelivery(inFlightDelivered)
            assertNotNull("in-flight load still delivers to waiting card", inFlightResult)
            assertEquals("pre-trim load does not repopulate cache", 0, VitroImageCache.bitmapSizeKb())

            // Disposing the page unregisters its ComponentCallbacks2 so later trims don't touch the cache through it.
            assertNotNull(loadPng())
            val reqsBeforeDispose = requests.size
            page.javaClass.getMethod("dispose").invoke(page)
            disposed = true
            activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertNotNull(loadPng())
            assertEquals("disposed page no longer trims cache", reqsBeforeDispose, requests.size)
        } finally {
            gate.get().countDown()
            if (!disposed) runCatching { page?.javaClass?.getMethod("dispose")?.invoke(page) }
            runCatching { engine.islandServer.stop() }
            fakeHa.shutdown()
            server.stop(0)
            serverExecutor.shutdownNow()
        }
    }

    @Test fun awaitDeliveryIgnoresLeakedPendingImageCountFromPriorTests() {
        val png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==", 0,
        )
        val serverExecutor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = serverExecutor
            createContext("/") { ex ->
                ex.sendResponseHeaders(200, png.size.toLong())
                ex.responseBody.use { it.write(png) }
            }
            start()
        }
        VitroCardContext.pendingImageLoads.incrementAndGet()
        try {
            val c = VitroCardContext(
                context = activity, haBase = "http://127.0.0.1:${server.address.port}", store = EntityStore(),
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
                openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            )
            var got: Bitmap? = null
            val delivered = AtomicBoolean(false)
            c.loadImage("/local/stale-pending-${System.nanoTime()}.png") { got = it; delivered.set(true) }
            awaitDelivery(delivered, timeoutMs = 2_000L)
            assertNotNull("load completes even when an earlier test left pendingImageLoads > 0", got)
        } finally {
            VitroCardContext.pendingImageLoads.decrementAndGet()
            server.stop(0)
            serverExecutor.shutdownNow()
        }
    }
}
