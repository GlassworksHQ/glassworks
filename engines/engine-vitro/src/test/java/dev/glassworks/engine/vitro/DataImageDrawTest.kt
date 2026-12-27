/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.vitro.cards.MdSvg
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.DataImageLoader
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SvgFallback
import dev.glassworks.engine.vitro.ui.SvgPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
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
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * `data:` pictures drawn to real pixels (#1603): HA's generated person initials as the browser paints that SVG (its
 * root's background over the whole picture, Roboto at 1.3em, centered on 50% and moved down .3em, black with the
 * theme's stroke), and pictures loaded through [VitroCardContext.loadImage] as the picture cards load them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DataImageDrawTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private val initials = "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50' width='50' height='50' " +
        "style='background-color:%23a7d8f6'%3E%3Cg%3E%3Ctext font-family='roboto' x='50%25' y='50%25' text-anchor='middle' " +
        "stroke='%23d32f2f' font-size='1.3em' dy='.3em'%3EHI%3C/text%3E%3C/g%3E%3C/svg%3E"

    private class Ink(val left: Int, val top: Int, val right: Int, val bottom: Int, val black: Int, val stroke: Int)

    /** Where [bmp] isn't its background: the ink's bounds, and how many of its pixels are black or the stroke's red. */
    private fun ink(bmp: Bitmap, background: Int): Ink {
        var l = bmp.width; var t = bmp.height; var r = -1; var b = -1; var black = 0; var red = 0
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            val p = bmp.getPixel(x, y)
            if (p == background) continue
            l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x); b = maxOf(b, y)
            if (Color.red(p) < 40 && Color.green(p) < 40 && Color.blue(p) < 40) black++
            if (Color.red(p) > 180 && Color.green(p) < 90 && Color.blue(p) < 90) red++
        }
        return Ink(l, t, r, b, black, red)
    }

    @Test
    fun haInitialsAreDrawnAsTheBrowserDrawsThem() {
        val svg = MdSvg.fromDataUri(initials)
        assertNotNull(svg)
        val bmp = dev.glassworks.engine.vitro.ui.DataImageLoader.rasterize(svg!!, activity)!!
        assertEquals("a square picture, 720 px on a side", 720 to 720, bmp.width to bmp.height)
        val bg = Color.rgb(0xa7, 0xd8, 0xf6)
        assertEquals("the root's background-color fills the picture", bg, bmp.getPixel(2, 2))
        assertEquals(bg, bmp.getPixel(717, 717))
        val ink = ink(bmp, bg)
        val unit = 720f / 50f
        // 1.3em of the image's 16 px: 20.8 user units. The baseline sits at 50% + .3em = 25 + 6.24.
        val baseline = (25f + 0.3f * 20.8f) * unit
        val halfStroke = 0.5f * unit
        assertTrue("the initials sit on the baseline (ink ends at ${ink.bottom}, baseline $baseline)", kotlin.math.abs(ink.bottom - (baseline + halfStroke)) < 0.03f * 720)
        // Roboto's capitals stand 0.711em above it.
        val capTop = baseline - 0.711f * 20.8f * unit - halfStroke
        assertTrue("capitals 1.3em tall (ink starts at ${ink.top}, expected $capTop)", kotlin.math.abs(ink.top - capTop) < 0.03f * 720)
        val center = (ink.left + ink.right) / 2f
        assertTrue("centered on 50% (ink ${ink.left}..${ink.right})", kotlin.math.abs(center - 360f) < 0.02f * 720)
        assertTrue("filled black, the SVG's default fill (${ink.black})", ink.black > 1000)
        assertTrue("stroked in the theme's color (${ink.stroke})", ink.stroke > 300)
    }

    @Test
    fun anEmFontSizeIsOfTheSizeItInherits() {
        // A group at 2em of 16 px and text at .5em of that: 16 px, the same as text at 16 px.
        fun height(body: String): Int {
            val bmp = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(Color.WHITE)
            MdSvg.parse("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 200 100'>$body</svg>")!!.draw(Canvas(bmp), 200f, 100f, activity)
            val ink = ink(bmp, Color.WHITE)
            return ink.bottom - ink.top
        }
        val nested = height("<g font-size='2em'><text font-family='roboto' font-size='.5em' x='10' y='50'>H</text></g>")
        val plain = height("<text font-family='roboto' font-size='16' x='10' y='50'>H</text>")
        assertEquals(plain.toFloat(), nested.toFloat(), 1f)
    }

    private fun drawn(body: String, w: Int = 100, h: Int = 50): Ink {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.WHITE)
        MdSvg.parse("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 $w $h'>$body</svg>")!!.draw(Canvas(bmp), w.toFloat(), h.toFloat(), activity)
        return ink(bmp, Color.WHITE)
    }

    @Test
    fun paddedValuesDrawAsTheBrowserReadsThem() {
        // The rule takes `text-anchor=' middle '`; the browser trims it, and so does MdSvg.
        val padded = drawn("<text font-family='roboto' font-size='20' x='50' y='30' text-anchor=' middle '>HI</text>")
        val plain = drawn("<text font-family='roboto' font-size='20' x='50' y='30' text-anchor='middle'>HI</text>")
        assertEquals("centered on x", plain.left to plain.right, padded.left to padded.right)
        val bold = drawn("<text font-family='roboto' font-size='20' x='10' y='30' font-weight=' bold '>HI</text>")
        val boldPlain = drawn("<text font-family='roboto' font-size='20' x='10' y='30' font-weight='bold'>HI</text>")
        assertEquals("bold", boldPlain.black, bold.black)
        val round = drawn("<line x1='20' y1='25' x2='80' y2='25' stroke='#000' stroke-width='10' stroke-linecap=' round '/>")
        assertTrue("a round cap reaches past the line's end (${round.left})", round.left < 18)
    }

    @Test
    fun aZeroWidthStrokeIsNotDrawn() {
        // SVG paints nothing for stroke-width 0; Android's 0 is a 1 px hairline.
        assertEquals("a shape's", -1, drawn("<rect x='10' y='10' width='50' height='30' fill='none' stroke='#000' stroke-width='0'/>").right)
        assertEquals("a text's", -1, drawn("<text font-family='roboto' font-size='20' x='10' y='30' fill='none' stroke='#000' stroke-width='0'>HI</text>").right)
        assertTrue("a thin one still is", drawn("<rect x='10' y='10' width='50' height='30' fill='none' stroke='#000' stroke-width='1'/>").right >= 0)
    }

    @Test
    fun everyElementTheRuleAcceptsIsOneMdSvgDraws() {
        // Holds native-options.json's svg list to MdSvg: a new element there needs a drawing here.
        val samples = mapOf(
            "svg" to "",
            "g" to "<g fill='#000'><rect width='10' height='10'/></g>",
            "path" to "<path d='M0 0H10V10H0Z'/>",
            "circle" to "<circle cx='5' cy='5' r='5'/>",
            "ellipse" to "<ellipse cx='5' cy='5' rx='5' ry='3'/>",
            "rect" to "<rect width='10' height='10'/>",
            "line" to "<line x1='0' y1='0' x2='10' y2='10' stroke='#000'/>",
            "polyline" to "<polyline points='0 0 10 0 10 10'/>",
            "polygon" to "<polygon points='0 0 10 0 10 10'/>",
            "text" to "<text font-family='roboto' font-size='8' y='8'>H</text>",
            "title" to "<title>Not drawn</title>",
            "desc" to "<desc>Not drawn</desc>",
        )
        val listed = NativeOptions.schema.getJSONObject("defs").getJSONObject("imageUrl").getJSONObject("dataImage")
            .getJSONObject("svg").getJSONObject("elements").keys().asSequence().toSet()
        assertEquals(samples.keys, listed)
        for ((name, body) in samples) {
            val bmp = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(Color.WHITE)
            MdSvg.parse("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 10 10'>$body</svg>")!!.draw(Canvas(bmp), 10f, 10f, activity)
            val drawn = ink(bmp, Color.WHITE).right >= 0
            assertEquals(name, name !in setOf("svg", "title", "desc"), drawn)
        }
    }

    private fun ctx(fallback: (String, String) -> Unit = { _, _ -> }) = VitroCardContext(
        svgNeedsFrontend = fallback,
        context = activity, haBase = "http://192.0.2.1:8123", store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun load(c: VitroCardContext, uri: String, refused: () -> Unit = {}): Bitmap? {
        val before = VitroCardContext.pendingImageLoads.get()
        var got: Bitmap? = null
        var done = false
        c.loadImage(uri, refused = refused) { got = it; done = true }
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!done && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(5)
        }
        assertTrue("delivered", done)
        assertEquals("handed back", before, VitroCardContext.pendingImageLoads.get())
        return got
    }

    @Test
    fun inlineSvgWaitsForTheSvgWorkerAndReturnsOnMain() {
        val release = CountDownLatch(1)
        val main = Looper.getMainLooper()
        val handler = Handler(main)
        val natural = IntArray(2)
        val replies = mutableListOf<Bitmap?>()
        // Queue the draw behind another SVG. Run decoding inline so only the SVG worker can still be waiting.
        SvgPicture.draw("/first.svg", { release.await(10, TimeUnit.SECONDS); null }, {}) { _, _ -> }
        try {
            DataImageLoader.load(initials, true, { it.run() }, handler, activity, naturalSizeOut = natural,
                box = PictureBox(101, 0, fills = true, most = 720), needsFrontend = { _, why -> error(why) }) {
                assertEquals(main, Looper.myLooper())
                replies.add(it)
            }
            shadowOf(main).idle()
            assertTrue("the SVG worker is still busy", replies.isEmpty())
        } finally {
            release.countDown()
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (replies.isEmpty() && System.nanoTime() < deadline) {
            shadowOf(main).idle()
            Thread.sleep(5)
        }
        val bitmap = requireNotNull(replies.single())
        assertEquals(listOf(50, 50), natural.toList())
        val expected = DataImageLoader.rasterize(requireNotNull(MdSvg.fromDataUri(initials)), activity, 101)
        assertTrue("same text, strokes and background as a direct draw", bitmap.sameAs(requireNotNull(expected)))
    }

    @Test
    fun anInlineSvgGoesToHaWhenTheWorkerIsOff() {
        SvgPicture.resetForTests(turnedOff = true)
        try {
            assertInlineFallback(SvgPicture.TURNED_OFF)
        } finally {
            SvgPicture.resetForTests()
            SvgFallback.clear()
        }
    }

    @Test
    fun anInlineSvgThatTakesTooLongGoesToHa() {
        val release = CountDownLatch(1)
        SvgPicture.drawTimeoutMs = 300
        SvgPicture.beforeRenderForTests = { release.await(30, TimeUnit.SECONDS) }
        try {
            assertInlineFallback("a draw that took more than 300 ms")
        } finally {
            release.countDown()
            SvgPicture.beforeRenderForTests = null
            SvgPicture.drawTimeoutMs = SvgPicture.DRAW_TIMEOUT_MS
            SvgFallback.clear()
        }
    }

    private fun assertInlineFallback(expected: String) {
        val replies = mutableListOf<Pair<String, String>>()
        var onFrontend = false
        val base = ctx { key, why ->
            assertEquals(Looper.getMainLooper(), Looper.myLooper())
            replies.add(key to why)
            Handler(Looper.getMainLooper()).post { onFrontend = true }
        }
        val c = VitroCardContext(base.session, base.scope.copy(build = base.scope.build.copy(onFrontend = { onFrontend })))
        assertNull(load(c, initials) { error("a handoff must not show a broken image") })
        val (key, reason) = replies.single()
        assertEquals(expected, reason)
        assertTrue("a short key without the data URI", key.length < 80 && !key.contains("data:"))
        assertNull(SvgFallback.reason(initials))
        fun card(uri: String) = LovelaceParser.parseCard(JSONObject().put("type", "picture").put("image", uri))
        assertTrue(SvgFallback.cardReason(card(" $initials "), c.haBase)?.contains(expected) == true)
        assertNull(SvgFallback.cardReason(card(initials.replace("HI", "BY")), c.haBase))
        assertNull(load(c, initials) { error("a known handoff must not show a broken image") })
        assertEquals("reported once", 1, replies.size)
    }

    @Test
    fun thePictureCardsLoadDataImages() {
        val c = ctx()
        val png = load(c, "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg==")
        assertNotNull("a base64 png, without a request", png)
        assertEquals(1 to 1, png!!.width to png.height)
        val svg = load(c, initials)
        assertNotNull("an SVG", svg)
        assertEquals(Color.rgb(0xa7, 0xd8, 0xf6), svg!!.getPixel(0, 0))
        assertNull("base64 that doesn't decode", load(c, "data:image/png;base64,iVBOR*w0K"))
        assertNull("bytes that aren't a picture", load(c, "data:image/png;base64,aGVsbG8="))
    }
}
