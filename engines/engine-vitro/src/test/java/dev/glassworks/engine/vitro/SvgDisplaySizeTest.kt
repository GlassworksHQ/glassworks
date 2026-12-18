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
import android.widget.FrameLayout
import android.widget.ImageView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.SvgFallback
import dev.glassworks.engine.vitro.ui.SvgPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A picture card's SVG drawn at the width the card shows it, as GeckoView draws the img's vectors at its device size
 * (#2207): not a 720 px bitmap stretched to the card (w672's floor plans, 720 drawn at about 984 px). The display's long
 * edge here is 1600 px (mdpi), its cap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1600dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SvgDisplaySizeTest {
    private val pendingBefore = VitroCardContext.pendingImageLoads.get()
    private val requests = CopyOnWriteArrayList<String>()
    private val renders = AtomicInteger()
    private val frontend = CopyOnWriteArrayList<Pair<String, String>>()

    /** A 2:1 plan, a 1:3 tower, and a PNG. */
    private val bodies = mapOf(
        "/local/plan.svg" to ("image/svg+xml" to """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 100"><rect width="200" height="100" fill="#a3be8c"/></svg>""".toByteArray()),
        "/local/tower.svg" to ("image/svg+xml" to """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 300"><rect width="100" height="300" fill="#5e81ac"/></svg>""".toByteArray()),
        "/local/photo.png" to ("image/png" to png(40, 20)),
    )

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            requests += ex.requestURI.path
            val (type, body) = bodies[ex.requestURI.path] ?: ("text/plain" to ByteArray(0))
            ex.responseHeaders.add("Content-Type", type)
            ex.sendResponseHeaders(if (body.isEmpty()) 404 else 200, body.size.toLong().takeIf { it > 0 } ?: -1)
            ex.responseBody.use { it.write(body) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = base, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, showToast = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            svgNeedsFrontend = { url, why -> frontend += url to why },
        )
    }

    @Before fun fresh() {
        SvgFallback.clear()
        SvgPicture.resetForTests()
        VitroImageCache.clear()
        SvgPicture.beforeRenderForTests = { renders.incrementAndGet() }
    }

    @After fun stop() {
        SvgPicture.beforeRenderForTests = null
        SvgPicture.drawTimeoutMs = SvgPicture.DRAW_TIMEOUT_MS
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        SvgPicture.resetForTests()
        VitroImageCache.clear()
        server.stop(0)
    }

    private fun card(image: String): PictureCardView {
        val card = PictureCardView(ctx, CardConfig(type = "picture", raw = JSONObject().put("type", "picture").put("image", image)))
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun PictureCardView.img(): ImageView = (0 until childCount).map { getChildAt(it) }.filterIsInstance<ImageView>().first()

    /**
     * Gives [card] a width with its picture [inner] px wide (inside the card's border) and lays it out, as its parent
     * would and as the window's own layout passes then keep it; then runs what the layout posted and lets its loads end.
     */
    private fun resize(card: PictureCardView, inner: Int) {
        val w = inner + card.paddingLeft + card.paddingRight
        card.layoutParams = FrameLayout.LayoutParams(w, FrameLayout.LayoutParams.WRAP_CONTENT)
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun layOut(card: PictureCardView, inner: Int) {
        resize(card, inner)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals("the picture's width", inner, card.img().width)
    }

    private fun shown(card: PictureCardView): Bitmap {
        val d = card.img().drawable
        assertNotNull("a picture shows", d)
        return (d as BitmapDrawable).bitmap
    }

    @Test fun aPictureCardsSvgIsDrawnAtTheWidthTheCardShowsIt() {
        // w672's floor plans: the picture about 984 px wide, its SVG drawn at 720 and stretched before.
        val c = card("/local/plan.svg")
        layOut(c, 984)
        val bmp = shown(c)
        assertEquals(984, bmp.width)
        assertEquals(492, bmp.height)
        assertEquals(1, renders.get())
    }

    @Test fun aCallerThatGivesNoWidthStillGets720() {
        // Every other picture (23 callers): as before, 720 on the long edge, even with the card's 984 in the cache.
        layOut(card("/local/plan.svg"), 984)
        var got: Bitmap? = null
        ctx.loadImage("/local/plan.svg") { got = it }
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals(VitroCardContext.MAX_IMAGE_DIM, got!!.width)
        assertEquals(VitroCardContext.MAX_IMAGE_DIM / 2, got!!.height)
    }

    @Test fun theLongEdgeIsCappedAtTheDisplays() {
        // A 1:3 tower 984 px wide would be 2952 tall: its long edge is the display's, 1600, its shape kept.
        val c = card("/local/tower.svg")
        layOut(c, 984)
        val bmp = shown(c)
        assertEquals(1600, bmp.height)
        assertEquals(533, bmp.width)
    }

    @Test fun aResizeRedrawsAtTheNewWidthAndTheOldBitmapLeavesTheCache() {
        val c = card("/local/plan.svg")
        layOut(c, 984)
        layOut(c, 600)
        assertEquals(600, shown(c).width)
        assertEquals(2, renders.get())
        // Only the 600 px picture is kept: 600 x 300 ARGB.
        assertEquals(600 * 300 * 4 / 1024, VitroImageCache.bitmapSizeKb())
        // The same width again draws nothing.
        layOut(c, 600)
        assertEquals(2, renders.get())
    }

    @Test fun resizesWhileADrawRunsAreOneLoadAtTheLatestWidth() {
        val gate = CountDownLatch(1)
        SvgPicture.beforeRenderForTests = { renders.incrementAndGet(); gate.await(10, TimeUnit.SECONDS) }
        val c = card("/local/plan.svg")
        // 984, its draw held; then 700 and 650 while it runs.
        resize(c, 984)
        for (inner in listOf(700, 650)) resize(c, inner)
        gate.countDown()
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals(650, shown(c).width)
        assertEquals("984, then only the latest (650)", 2, renders.get())
    }

    @Test fun aBitmapPictureIsntFetchedAgainOnAResize() {
        val c = card("/local/photo.png")
        layOut(c, 984)
        layOut(c, 600)
        assertEquals(40, shown(c).width)
        assertEquals(1, requests.count { it == "/local/photo.png" })
    }

    @Test fun aNewPictureDoesntWaitForAStalledOne() {
        // An image entity's picture that changes while the last one is still drawing: the new one shows at once, and the
        // old one, when it ends, doesn't land (#2969 review).
        val gate = CountDownLatch(1)
        SvgPicture.beforeRenderForTests = { renders.incrementAndGet(); gate.await(10, TimeUnit.SECONDS) }
        val img = ImageView(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(img, FrameLayout.LayoutParams(984, 492)) })
        var shown: Bitmap? = null
        val picture = dev.glassworks.engine.vitro.ui.SizedPicture(ctx, img) { shown = it }
        img.measure(View.MeasureSpec.makeMeasureSpec(984, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(492, View.MeasureSpec.EXACTLY))
        img.layout(0, 0, 984, 492)
        picture.load("/local/plan.svg")
        shadowOf(Looper.getMainLooper()).idle()
        picture.load("/local/photo.png")
        val deadline = System.nanoTime() + 10_000_000_000L
        while (shown == null && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        try {
            assertEquals("the new picture, while the old one still draws", 40, shown?.width)
        } finally {
            gate.countDown()
        }
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals("the old one never lands", 40, shown!!.width)
    }

    @Test fun aFailedRedrawKeepsTheShownBitmapAndItsCacheEntry() {
        // A redraw at a new width that fails: the picture on screen stays, and so does its cache entry (#2969 review).
        val c = card("/local/plan.svg")
        layOut(c, 984)
        val before = shown(c)
        SvgPicture.beforeRenderForTests = { renders.incrementAndGet(); throw IllegalStateException("draw failed") }
        resize(c, 600)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals(before, shown(c))
        assertEquals("the 984 px picture's entry kept", 984 * 492 * 4 / 1024, VitroImageCache.bitmapSizeKb())
        assertEquals("not drawn again at 720: a picture of it shows", 2, renders.get())
        assertEquals("nothing to HA's frontend", emptyList<Pair<String, String>>(), frontend.toList())
    }

    @Test fun aCacheClearForgetsWhichUrlsWereSvgs() {
        // Which URLs were SVGs is the cache's to forget, as a sign-in change clears it (#2969 review).
        layOut(card("/local/plan.svg"), 984)
        assertEquals(true, SvgPicture.isSvg("$base/local/plan.svg"))
        VitroImageCache.clear()
        assertEquals(false, SvgPicture.isSvg("$base/local/plan.svg"))
    }

    /** [url] loaded as every other caller loads it (no width): 720 px wide when drawn. */
    private fun plain(url: String): Bitmap? {
        var got: Bitmap? = null
        ctx.loadImage(url) { got = it }
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        return got
    }

    /** A sized draw that fails refuses nothing: no verdict on the URL, and its 720 px picture still draws (#2969 review). */
    private fun checkNoVerdict(what: String) {
        assertEquals("$what: nothing sent to HA's frontend", emptyList<Pair<String, String>>(), frontend.toList())
        assertEquals("$what: no verdict on the URL", null, SvgFallback.reason("$base/local/plan.svg"))
        SvgPicture.beforeRenderForTests = null
        assertEquals("$what: the 720 px picture still draws", VitroCardContext.MAX_IMAGE_DIM, plain("/local/plan.svg")?.width)
    }

    @Test fun aSizedDrawThatFailsRefusesNothing() {
        // The draw at the card's width fails; the picture, shown nowhere yet, is drawn once more at 720, which works.
        SvgPicture.beforeRenderForTests = { if (renders.incrementAndGet() == 1) throw IllegalStateException("draw failed") }
        val c = card("/local/plan.svg")
        resize(c, 984)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals("the 720 px picture shows", VitroCardContext.MAX_IMAGE_DIM, shown(c).width)
        checkNoVerdict("an exception")
    }

    @Test fun aSizedDrawThatFailsTwiceRefusesNothing() {
        // An Error (out of memory, mostly) is tried once more, then given up on.
        SvgPicture.beforeRenderForTests = { if (renders.incrementAndGet() <= 2) throw OutOfMemoryError("draw failed") }
        resize(card("/local/plan.svg"), 984)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals("tried twice at the width, then once at 720", 3, renders.get())
        checkNoVerdict("twice an error")
    }

    @Test fun aSizedDrawPastItsDeadlineRefusesNothing() {
        val gate = CountDownLatch(1)
        SvgPicture.drawTimeoutMs = 300
        SvgPicture.beforeRenderForTests = { if (renders.incrementAndGet() == 1) gate.await(10, TimeUnit.SECONDS) }
        try {
            resize(card("/local/plan.svg"), 984)
            awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        } finally {
            gate.countDown()
        }
        SvgPicture.drawTimeoutMs = SvgPicture.DRAW_TIMEOUT_MS
        checkNoVerdict("the deadline")
    }

    @Test fun anSvgNoSizeCanDrawGoesToHasFrontendAsOnMain() {
        // Named .svg, so drawn at the card's width at once, and a draw that fails at every size (markup that passes
        // SvgCheck and that AndroidSVG can't draw; malformed XML is refused before any draw, whatever the size): the
        // 720 px try refuses the URL and the card's view goes to HA's frontend, as before #2207 (#2969 review).
        SvgPicture.beforeRenderForTests = { renders.incrementAndGet(); throw IllegalStateException("can't draw") }
        resize(card("/local/plan.svg"), 984)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals("at the width, then once at 720", 2, renders.get())
        assertEquals(listOf("$base/local/plan.svg" to "markup AndroidSVG can't read"), frontend.toList())
        assertEquals("markup AndroidSVG can't read", SvgFallback.reason("$base/local/plan.svg"))
    }

    @Test fun aCriticalTrimForgetsWhichUrlsWereSvgs() {
        layOut(card("/local/plan.svg"), 984)
        assertEquals(true, SvgPicture.isSvg("$base/local/plan.svg"))
        VitroImageCache.trim(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(false, SvgPicture.isSvg("$base/local/plan.svg"))
    }

    @Test fun aUrlThatEndsLikeASizedPicturesKeyIsItsOwnPicture() {
        // The plan drawn at 984 for a card, then a URL whose fragment spells that width: a picture of its own, 720 wide.
        layOut(card("/local/plan.svg"), 984)
        assertEquals(VitroCardContext.MAX_IMAGE_DIM, plain("/local/plan.svg#svg984")?.width)
    }

    private fun png(w: Int, h: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF88C0D0.toInt()) }
        return java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
}
