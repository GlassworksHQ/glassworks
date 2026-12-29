/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Looper
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.ButtonCardPicture
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.HaRipple
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardPictureDrawable
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A picture behind a button-card (#4014), as CSS draws `background-image`. The card is 200 x 100 px at mdpi. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ButtonCardPictureTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val pending = VitroCardContext.pendingImageLoads.get()
    private val theme = ThemeResolver.resolve(ThemeCatalog(), true)

    /** A 20 x 20 picture: red and green over blue and yellow. */
    private val quarters = png(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)

    /** The same at 200 x 200, whose edges stay sharp on the card. */
    private val large = png(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW, side = 200)

    private fun png(vararg c: Int, side: Int = 20): String {
        val b = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        for (y in 0 until side) for (x in 0 until side) b.setPixel(x, y, c[(if (y < side / 2) 0 else 2) + (if (x < side / 2) 0 else 1)])
        return url(b)
    }

    private fun url(b: Bitmap): String {
        b.setHasAlpha(false) // As a photo: one with an alpha channel is always decoded in full color.
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.PNG, 100, out)
        return "url(\"data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP) + "\")"
    }

    private fun styles(d: List<Pair<String, String>>) = JSONObject().put("card", JSONArray(d.map { JSONObject().put(it.first, it.second) }))

    /** The card's listeners for the connection, and whether the server has the pictures now. */
    private val connection = ArrayList<(Boolean) -> Unit>()
    private var up = true

    private fun card(vararg d: Pair<String, String>, state: JSONArray? = null, loaded: Boolean = true, entity: String? = "light.a") = card(d.toList(), state, loaded, entity)

    private fun card(d: List<Pair<String, String>>, state: JSONArray? = null, loaded: Boolean = true, entity: String? = "light.a", css: String = ""): CustomButtonCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            watchConnection = { heard -> connection += heard; { connection -= heard } },
        )
        val json = JSONObject().put("type", "custom:button-card").putOpt("entity", entity).put("show_icon", false).put("show_name", false)
            .put("styles", styles(listOf("height" to "100px") + (if (css.isEmpty()) listOf("border" to "none", "border-radius" to "0px") else emptyList()) + d))
        if (state != null) json.put("state", state)
        if (css.isNotEmpty()) json.put("card_mod", JSONObject().put("style", css))
        val config = LovelaceParser.parseCard(json)
        val v = CustomButtonCardView(ctx, config)
        if (css.isNotEmpty()) (v.getChildAt(0) as CardSurface).applyCardMod(config)
        activity.setContentView(v, ViewGroup.LayoutParams(200, ViewGroup.LayoutParams.WRAP_CONTENT))
        layout(v) // A picture is asked for at the size it's drawn at, once that's known.
        if (loaded) settle()
        layout(v)
        return v
    }

    private fun settle() {
        val main = shadowOf(Looper.getMainLooper())
        val until = System.nanoTime() + 10_000_000_000L
        do {
            main.idle()
            Thread.sleep(5)
        } while (VitroCardContext.pendingImageLoads.get() > pending && System.nanoTime() < until)
        main.idle()
    }

    private fun layout(v: View, width: Int = 200) {
        // The window lays it out by this while the test waits for a picture.
        if (v.layoutParams.width != width) v.layoutParams = v.layoutParams.apply { this.width = width }
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, width, v.measuredHeight)
        assertEquals(100, v.height)
    }

    @Test
    fun thePictureAndItsBorderHaveTheSameAlternatingCorners() {
        val picture = listOf("background" to quarters, "background-size" to "100% 100%", "border-radius" to "40px 0 / 35% 0")
        val spots = listOf(3 to 3, 196 to 3, 3 to 96, 196 to 96)
        assertEquals(listOf("none", "green", "blue", "none"), shot(card(picture)).at(spots))
        assertEquals(listOf("none", "red", "red", "none"), shot(card(picture + ("border" to "6px solid red"))).at(spots))
    }

    @Test fun aLoadedPictureFollowsItsSurfaceThroughAnUnevenRestyleAndBack() {
        store.putLocal(EntityState("light.a", "off", emptyMap()))
        val on = JSONArray().put(JSONObject().put("value", "on").put("styles", styles(listOf("border-radius" to "0 40px"))))
        val v = card("background" to quarters, "background-size" to "100% 100%", "border-radius" to "40px 0",
            "box-shadow" to "0 0 0 5px red", state = on)
        val surface = v.getChildAt(0) as CardSurface
        for (state in listOf("off", "on", "off")) {
            store.putLocal(EntityState("light.a", state, emptyMap()))
            settle()
            layout(v)
            val around = Bitmap.createBitmap(220, 120, Bitmap.Config.ARGB_8888)
            surface.draw(Canvas(around).apply { translate(10f, 10f) })
            val first = state == "off"
            assertEquals(state, if (first) listOf("none", "green", "blue", "none") else listOf("red", "none", "none", "yellow"),
                around.at(13 to 13, 206 to 13, 13 to 106, 206 to 106))
            assertEquals(state, if (first) listOf("none", "red") else listOf("red", "none"), around.at(13 to 7, 206 to 7))
        }
    }

    @Test @Config(sdk = [27])
    fun theBorderlessPicturesElevationFollowsItsUnevenCorners() {
        val v = card("background" to quarters, "border-radius" to "40px 0 / 35% 0")
        val surface = v.getChildAt(0) as CardSurface
        shot(v)
        val outline = Outline()
        surface.background.getOutline(outline)
        assertTrue(!outline.isEmpty && outline.radius < 0f)
    }

    @Test
    fun theRippleAndShadowKeepThePicturesCorners() {
        val v = card("background" to quarters, "border-radius" to "20% 0 / 40px 0", "box-shadow" to "0 0 0 5px red")
        val surface = v.getChildAt(0) as CardSurface
        val ripple = (surface.foreground as HaRipple).ripple() as RippleDrawable
        val mask = ripple.findDrawableByLayerId(android.R.id.mask)
        val pixels = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        mask.setBounds(0, 0, 200, 100)
        mask.draw(Canvas(pixels))
        assertEquals(listOf(0, 255, 255, 0), listOf(3 to 3, 196 to 3, 3 to 96, 196 to 96).map { (x, y) -> Color.alpha(pixels.getPixel(x, y)) })
        val around = Bitmap.createBitmap(220, 120, Bitmap.Config.ARGB_8888)
        surface.draw(Canvas(around).apply { translate(10f, 10f) })
        assertEquals(listOf("none", "red", "red", "none"), around.at(13 to 7, 206 to 7, 13 to 112, 206 to 112))
    }

    /** An `inset` shadow lies over the picture, in the border or without one; an em is the card's 16.8 px, or its own font size. */
    @Test
    fun anInsetShadowLiesOverThePicture() {
        val picture = listOf("background" to quarters, "background-size" to "100% 100%", "border-radius" to "0")
        fun row(vararg more: Pair<String, String>) = shot(card(picture + more)).at(2 to 25, 8 to 25, 18 to 25)
        assertEquals(listOf("blue", "red", "red"), row("border" to "none", "box-shadow" to "inset 0 0 0 5px blue"))
        assertEquals(listOf("green", "blue", "red"), row("border" to "5px solid lime", "box-shadow" to "inset 0 0 0 5px blue"))
        assertEquals(listOf("blue", "blue", "red"), row("border" to "none", "box-shadow" to "inset 0 0 0 1em blue"))
        assertEquals(listOf("blue", "red", "red"), row("border" to "none", "font-size" to "5px", "box-shadow" to "inset 0 0 0 1em blue"))
    }

    private fun shot(v: View): Bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    /** The pixels at [at], as names. */
    private fun Bitmap.at(vararg at: Pair<Int, Int>) = at(at.toList())
    private fun Bitmap.at(at: List<Pair<Int, Int>>): List<String> = at.map { (x, y) -> name(getPixel(x, y)) }

    private fun name(c: Int): String {
        fun near(want: Int) = listOf(24, 16, 8, 0).all { kotlin.math.abs((c ushr it and 0xFF) - (want ushr it and 0xFF)) <= 12 }
        return when {
            Color.alpha(c) <= 12 -> "none"
            near(Color.RED) -> "red"
            near(Color.GREEN) -> "green"
            near(Color.BLUE) -> "blue"
            near(Color.YELLOW) -> "yellow"
            near(theme.cardBackgroundColor) -> "card"
            else -> "#" + Integer.toHexString(c)
        }
    }

    private val corners = listOf(40 to 20, 160 to 20, 40 to 80, 160 to 80)
    private val all = listOf("red", "green", "blue", "yellow")

    @Test fun aPictureFillsTheCard() {
        assertEquals(all, shot(card("background" to quarters, "background-size" to "100% 100%", "background-repeat" to "no-repeat")).at(corners))
    }

    @Test fun itIsCutToTheCardsCorners() {
        val b = shot(card("background" to quarters, "background-size" to "100% 100%", "background-repeat" to "no-repeat", "border-radius" to "40px"))
        assertEquals(all, b.at(corners))
        assertEquals(listOf("none", "none", "none", "none"), b.at(3 to 3, 196 to 3, 3 to 96, 196 to 96))
        assertEquals(listOf("red", "yellow"), b.at(42 to 1, 157 to 98))
    }

    /** CSS places the picture in the padding box and paints it, repeated, under the border too. */
    @Test fun aRepeatedPictureGoesOnUnderTheBorder() {
        val size = "background-size" to "100% 100%"
        val border = "border" to "4px solid rgba(0, 0, 0, 0)"
        val spots = listOf(1 to 20, 198 to 20, 40 to 1, 160 to 98)
        assertEquals(listOf("green", "red", "blue", "green"), shot(card("background" to large, size, border)).at(spots))
        assertEquals(List(4) { "none" }, shot(card("background" to large, size, border, "background-repeat" to "no-repeat")).at(spots))
        assertEquals(listOf("green", "red", "none", "none"), shot(card("background" to large, size, border, "background-repeat" to "repeat-x")).at(spots))
        val solid = shot(card("background" to large, size, "border" to "4px solid blue"))
        assertEquals(listOf("blue", "blue", "blue", "blue", "red"), solid.at(spots + (6 to 6)))
    }

    @Test fun sizesAreCsss() {
        fun size(v: String?, repeat: String = "no-repeat") =
            shot(card(listOfNotNull("background" to quarters, v?.let { "background-size" to it }, "background-repeat" to repeat)))
        assertEquals("its own size", listOf("red", "green", "blue", "none"), size(null).at(5 to 5, 15 to 5, 5 to 15, 25 to 5))
        assertEquals("its own size, repeated", listOf("red", "green", "red", "yellow"), size("auto", "repeat").at(5 to 5, 15 to 5, 185 to 45, 195 to 95))
        assertEquals("contain", listOf("red", "green", "blue", "none"), size("contain").at(20 to 20, 80 to 20, 20 to 80, 120 to 20))
        assertEquals("cover, from the top", listOf("red", "green", "red", "green"), size("cover").at(20 to 20, 180 to 20, 20 to 90, 180 to 90))
        assertEquals("one length", listOf("red", "yellow", "none"), size("40px").at(10 to 10, 30 to 30, 50 to 10))
        assertEquals("a share and auto", listOf("red", "yellow", "none"), size("25% auto").at(10 to 10, 40 to 40, 60 to 10))
        assertEquals("two", listOf("red", "yellow", "none"), size("50% 20px").at(10 to 5, 90 to 15, 10 to 25))
    }

    /** `background` sets everything it stands for: no fill of the theme's, and the size and the repeat before it are gone. */
    @Test fun theShorthandResetsWhatCameBefore() {
        val after = shot(card("background-size" to "100% 100%", "background-repeat" to "no-repeat", "background-color" to "blue", "background" to quarters))
        assertEquals(listOf("red", "green", "red"), after.at(5 to 5, 15 to 5, 25 to 5))
        val small = "background-size" to "20px"
        val once = "background-repeat" to "no-repeat"
        assertEquals("the shorthand's fill is none", listOf("red", "none"), shot(card("background" to quarters, small, once)).at(5 to 5, 60 to 50))
        assertEquals("the theme's fill stays under a picture alone", listOf("red", "card"), shot(card("background-image" to quarters, small, once)).at(5 to 5, 60 to 50))
        assertEquals("a fill after it", listOf("red", "green"), shot(card("background" to quarters, "background-color" to "#0f0", small, once)).at(5 to 5, 60 to 50))
        assertEquals("important", listOf("red", "none"), shot(card("background-size" to "20px !important", "background" to quarters, once)).at(5 to 5, 60 to 50))
    }

    @Test fun nothingShowsBeforeItLoadsOrWhenItCant() {
        val at = 100 to 50
        up = false
        assertEquals(listOf("none"), shot(card("background" to photo("missing"))).at(at))
        assertEquals(listOf("card"), shot(card("background-image" to photo("missing"))).at(at))
        up = true
        assertEquals(listOf("none"), shot(card("background" to quarters, loaded = false)).at(at))
        settle()
    }

    @Test fun cssPictureSizesAtPanelDensities() {
        for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            fun box(css: String) = requireNotNull(ButtonCardPicture.backgroundBox(
                requireNotNull(ButtonCardPicture.size(css)), 1024, 360, dp, 1280,
            ))
            assertEquals("cover at $dp", 1024, box("cover").longSide(1920, 1080))
            assertEquals("contain at $dp", 640, box("contain").longSide(1920, 1080))
            assertEquals("percent at $dp", 768, box("75% auto").longSide(1920, 1080))
            assertEquals("height at $dp", 960, box("auto 150%").longSide(1920, 1080))
            assertEquals("pixels at $dp", kotlin.math.ceil(80 * dp).toInt(), box("80px").width)
            assertEquals("a small contain at $dp", 8, requireNotNull(ButtonCardPicture.box(300, 72, false, 1280)).part(1920, 1080))
        }
    }

    @Test fun oldPictureStaysWhileAStateChangesTheUrlAndSize() {
        val on = JSONArray().put(JSONObject().put("value", "on").put("styles",
            styles(listOf("background" to photo("on"), "background-size" to "cover"))))
        store.putLocal(EntityState("light.a", "off", emptyMap()))
        val v = card("background" to photo("off"), "background-size" to "50px", state = on)
        val before = requireNotNull(held(v))
        try {
            store.putLocal(EntityState("light.a", "on", emptyMap()))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("replacement requested", started.await(5, TimeUnit.SECONDS))
            assertSame(before, held(v))
            repeat(20) { layout(v, 200 + it) }
        } finally {
            release.countDown()
        }
        settle()
        assertEquals(320, held(v)?.width)
        assertEquals("one request per address", 2, asked)
    }

    @Test fun aStateBringsItsOwn() {
        val blue = png(Color.BLUE, Color.BLUE, Color.BLUE, Color.BLUE)
        val on = JSONArray().put(JSONObject().put("value", "on").put("styles", styles(listOf("background" to blue))))
            .put(JSONObject().put("value", "unavailable").put("styles", styles(listOf("background" to "red"))))
        store.putLocal(EntityState("light.a", "off", emptyMap()))
        val v = card("background" to quarters, "background-size" to "100% 100%", state = on)
        assertEquals(listOf("red"), shot(v).at(40 to 20))
        for ((state, want) in listOf("on" to "blue", "unavailable" to "red", "off" to "red", "on" to "blue")) {
            store.putLocal(EntityState("light.a", state, emptyMap()))
            settle()
            layout(v)
            assertEquals(state, listOf(want), shot(v).at(40 to 20))
        }
        store.putLocal(EntityState("light.a", "off", emptyMap()))
        settle()
        layout(v)
        assertEquals("the whole picture is back", all, shot(v).at(corners))
    }

    /** Device parity run, `x-census-button-card-picture-background`: a sky in 5 and 6 bits a channel showed bands. */
    @Test fun itKeepsEveryColor() {
        val c = Color.rgb(35, 29, 91)
        assertEquals(Integer.toHexString(c), Integer.toHexString(shot(card("background" to png(c, c, c, c), "background-size" to "100% 100%")).getPixel(100, 50)))
    }

    /** Device parity run, `button-card-picture-tiled`: a PNG shrunk to a quarter had ragged edges, as the decoder skips pixels. */
    @Test fun aPictureShrunkALotIsAveraged() {
        // Stripes of 1 px: every pixel the decoder keeps at a half, a quarter, … has the same color.
        val stripes = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        for (y in 0 until 200) for (x in 0 until 200) stripes.setPixel(x, y, if (x % 2 == 0) Color.BLACK else Color.WHITE)
        val b = shot(card("background" to url(stripes), "background-size" to "50px 50px"))
        for (x in 5..45) assertEquals("the pixel at $x", 128f, Color.red(b.getPixel(x, 10)).toFloat(), 40f)
    }

    /** The bitmap a card holds. */
    private fun held(v: CustomButtonCardView): Bitmap? = (v.getChildAt(0).background.let { (it as? LayerDrawable)?.getDrawable(0) ?: it } as? CardPictureDrawable)?.bitmap

    private val started = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private var asked = 0
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            asked++
            if (ex.requestURI.path == "/on.png") {
                started.countDown()
                release.await(30, TimeUnit.SECONDS)
            }
            if (!up) {
                ex.sendResponseHeaders(503, -1)
                return@createContext ex.close()
            }
            val out = ByteArrayOutputStream()
            Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED); setHasAlpha(false) }.compress(Bitmap.CompressFormat.PNG, 100, out)
            ex.sendResponseHeaders(200, out.size().toLong())
            ex.responseBody.use { it.write(out.toByteArray()) }
        }
        start()
    }

    @get:Rule val pictures = PictureLoads(awaitPictures = true, close = { server.stop(0) })

    private fun photo(name: String) = "url(http://127.0.0.1:${server.address.port}/$name.png)"

    /** #4081: a card holds its picture at no more than twice the size it draws, and cards with the same one share it. */
    @Test fun aCardHoldsNoMoreThanItDraws() {
        val fill = "background-size" to "100% 100%"
        val v = card("background" to photo("a"), fill)
        assertEquals(320 to 320, held(v)?.let { it.width to it.height })
        assertEquals("red", shot(v).at(100 to 50).single())
        val other = card("background" to photo("a"), fill)
        assertSame("the same address and size", held(v), held(other))
        assertEquals("a tile", 40, held(card("background" to photo("b"), "background-size" to "20px"))?.width)
        assertEquals("each picture is fetched once", 2, asked)
    }

    /** A card with nothing that renders it again: no entity, so only its picture brings it to ask. */
    private fun still(name: String): CustomButtonCardView = card("background" to photo(name), "background-size" to "cover", loaded = false, entity = null)

    @Test fun aCardWhoseViewIsDroppedWhileItLoadsGetsItsPictureWhenItsBack() {
        val v = still("d")
        settle()
        val view = v.parent as ViewGroup
        val page = view.parent as ViewGroup
        view.visibility = View.GONE
        layout(v, 600) // It asks for a larger one, which waits until the card shows.
        shadowOf(Looper.getMainLooper()).idle()
        page.removeView(view)
        settle()
        assertEquals("the wait ended with the view", 320, held(v)?.width)
        view.visibility = View.VISIBLE
        page.addView(view)
        settle()
        assertEquals("the same size, and the card was laid out before", 600, v.width)
        assertEquals(640, held(v)?.width)
    }

    @Test fun aHiddenCardGetsItsPictureWhenItsShown() {
        val v = still("e")
        val parent = v.parent as ViewGroup
        parent.visibility = View.GONE
        settle()
        parent.visibility = View.VISIBLE
        settle()
        assertEquals(320, held(v)?.width)
    }

    @Test fun aCardThatGrowsWithoutAConnectionLoadsItLargerLater() {
        val v = still("f")
        settle()
        assertEquals(320, held(v)?.width)
        up = false
        repeat(6) { // Layouts while it's away use up no tries for later.
            layout(v, 600 + it)
            settle()
        }
        assertEquals("the smaller one stays", 320, held(v)?.width)
        assertEquals("red", shot(v).at(300 to 50).single())
        up = true
        connection.toList().forEach { it(true) }
        settle()
        assertEquals(640, held(v)?.width)
    }

    @Test fun aCardThatGrowsLoadsItLarger() {
        val v = card("background" to photo("c"), "background-size" to "cover")
        assertEquals(320, held(v)?.width)
        layout(v, 600)
        assertEquals("the smaller one shows meanwhile", 320, held(v)?.width)
        assertEquals("red", shot(v).at(300 to 50).single())
        settle()
        assertEquals(640, held(v)?.width)
        layout(v, 100)
        settle()
        assertEquals("and lets the large one go when it shrinks", 160, held(v)?.width)
    }

    /** stack-in-card takes the card's surface: `background: transparent` on its `ha-card`. */
    @Test fun aSeamlessStackTakesItOff() {
        val v = card("background" to quarters, "background-size" to "100% 100%")
        val surface = (0 until v.childCount).map(v::getChildAt).filterIsInstance<CardSurface>().single()
        surface.makeSeamless()
        assertEquals(listOf("none"), shot(v).at(40 to 20))
        val square = card("background" to quarters, "background-size" to "100% 100%", "border-radius" to "40px")
        (square.getChildAt(0) as CardSurface).makeSeamless(keepBackground = true)
        assertEquals("kept, with square corners, and no color from the far side", listOf("red"), shot(square).at(0 to 0))
        assertTrue(all == shot(square).at(corners))
    }

    /** The card's own `--ha-card-…` variables (#3992) reach what is under a picture and round it. */
    @Test fun aCardsOwnVariablesReachItsPicture() {
        val small = listOf("background-image" to quarters, "background-size" to "20px", "background-repeat" to "no-repeat")
        fun styled(css: String) = card(small, css = "ha-card { $css }")
        val own = shot(styled("--ha-card-background: #0f0; --ha-card-border-width: 10px; --ha-card-border-color: #00f; --ha-card-border-radius: 0px"))
        assertEquals("the border and its square corner, then the fill", listOf("blue", "blue", "green"), own.at(0 to 0, 5 to 50, 60 to 50))
        assertEquals("the picture starts inside the border", "red", own.at(12 to 12).single())
        val gradient = styled("--ha-card-background: linear-gradient(#0f0, #0f0)")
        assertEquals("a picture takes the place of a gradient", "none", shot(gradient).at(60 to 50).single())
    }

    /**
     * An update whose style is the same restyles nothing ([CardSurface.applyStyleCss]), but what changed the surface meanwhile
     * holds: the picture stays on, and a stack that took the surface, or its border, keeps it.
     */
    @Test fun anUpdateWithTheSameStyleKeepsWhatTheSurfaceBecame() {
        store.putLocal(EntityState("light.a", "off", emptyMap()))
        fun update(v: CustomButtonCardView, state: String) { store.putLocal(EntityState("light.a", state, emptyMap())); settle(); layout(v) }
        val full = listOf("background" to quarters, "background-size" to "100% 100%")
        val plain = card(full)
        for (state in listOf("on", "off")) { update(plain, state); assertEquals(state, all, shot(plain).at(corners)) }

        // A fill of its own round a small picture: taking the picture off puts that fill back.
        val seamless = card(listOf("background" to quarters, "background-color" to "#0f0", "background-size" to "20px", "background-repeat" to "no-repeat"))
        assertEquals("green", shot(seamless).at(40 to 20).single())
        (seamless.getChildAt(0) as CardSurface).makeSeamless()
        for (state in listOf("on", "off")) { update(seamless, state); assertEquals("in stack-in-card, $state", listOf("none"), shot(seamless).at(40 to 20)) }

        val bordered = card(full + ("border" to "10px solid #00f"))
        assertEquals("blue", shot(bordered).at(3 to 50).single())
        (bordered.getChildAt(0) as CardSurface).makeBorderless()
        for (state in listOf("on", "off")) { update(bordered, state); assertEquals("in vertical-stack-in-card, $state", listOf("red"), shot(bordered).at(3 to 20)) }
    }
}
