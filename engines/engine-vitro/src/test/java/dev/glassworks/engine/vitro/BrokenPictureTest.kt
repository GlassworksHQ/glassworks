/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.ImageView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.PictureImageElement
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.SvgFallback
import dev.glassworks.engine.vitro.ui.SvgPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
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
import java.util.concurrent.atomic.AtomicInteger

/** A picture that can't be loaded: hui-image's `#brokenImage`, gray with a 36 px broken picture in the middle, in the picture's box. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class BrokenPictureTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { put("on") }
    private val pending = VitroCardContext.pendingImageLoads.get()
    private fun EntityStore.put(state: String) = putLocal(EntityState("light.a", state, mapOf("friendly_name" to "Lamp")))

    /** What the server says for a picture it has: 200, 0 for a connection it cuts, else the status; and what it waits for first. */
    @Volatile private var answer = 200
    @Volatile private var hold: CountDownLatch? = null
    private val asked = AtomicInteger()

    /** Home Assistant's connection, and who listens to it. */
    private var up = true
    private var epoch = 1L
    private val connection = ArrayList<(Boolean) -> Unit>()

    /** `/ok-WxH.png` is a red picture of that size; nothing else is there. */
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            asked.incrementAndGet()
            hold?.await(5, TimeUnit.SECONDS)
            val size = Regex("""ok-(\d+)x(\d+)""").find(ex.requestURI.path)?.destructured
            if ("expired" in ex.requestURI.path) ex.sendResponseHeaders(401, -1) else if (size == null) ex.sendResponseHeaders(404, -1) else if (answer != 200) { if (answer != 0) ex.sendResponseHeaders(answer, -1) } else {
                val (w, h) = size
                val png = ByteArrayOutputStream().also { Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                ex.sendResponseHeaders(200, png.size.toLong())
                ex.responseBody.write(png)
            }
            ex.close()
        }
        start()
    }

    /** The app has it from its icon catalog, which a unit test doesn't load. */
    @Before fun icon() = MdiIcons.register("image-broken", "M19,3A2,2 0 0,1 21,5V11H19V13H19L17,13V15H15V17H13V19H11V21H5C3.89,21 3,20.1 3,19V5A2,2 0 0,1 5,3H19M21,15V19A2,2 0 0,1 19,21H19L15,21V19H17V17H19V15H21M19,8.5A0.5,0.5 0 0,0 18.5,8H5.5A0.5,0.5 0 0,0 5,8.5V15.5A0.5,0.5 0 0,0 5.5,16H11V15H13V13H15V11H17V9H19V8.5Z")

    @After fun stopServer() = server.stop(0)

    private val grey = 0xFF808080.toInt()

    /** What `media_source/resolve_media` answers next. */
    private var media: () -> String = { error("no media") }
    private fun VitroCardContext.withMedia(url: () -> String) = also { media = url }

    private fun ctx(layout: String? = null, moreInfo: (String) -> Unit = {}) = VitroCardContext(
        context = activity, haBase = "http://127.0.0.1:${server.address.port}", store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = moreInfo,
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, haConnectionEpoch = { epoch }, haConnected = { up },
        callWs = { msg, done -> if (msg.optString("type") == "media_source/resolve_media") done(true, JSONObject().put("url", media()), null) else done(false, null, null) },
        watchConnection = { heard -> connection += heard; { connection -= heard } },
    ).also { it.cardLayout = layout }

    private fun settle(v: View, height: Int?) {
        val main = shadowOf(Looper.getMainLooper())
        val until = System.nanoTime() + 5_000_000_000L
        do {
            main.idle()
            Thread.sleep(5)
        } while (VitroCardContext.pendingImageLoads.get() > pending && System.nanoTime() < until)
        main.idle()
        v.measure(MeasureSpec.makeMeasureSpec(320, MeasureSpec.EXACTLY), if (height == null) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        v.layout(0, 0, 320, v.measuredHeight)
    }

    private fun card(config: String, height: Int? = null, layout: String? = null): PictureCardView {
        val card = PictureCardView(ctx(layout), LovelaceParser.parseCard(JSONObject(config)))
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(320, height ?: FrameLayout.LayoutParams.WRAP_CONTENT)) })
        settle(card, height)
        return card
    }

    private fun picture(card: View) = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); card.draw(Canvas(it)) }

    @Test fun aRefusedInlineEntityPictureShowsTheBrokenImageWhenItsViewStaysNative() {
        val uri = "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 50 50'%3E%3Ctext y='25'%3EHI%3C/text%3E%3C/svg%3E"
        store.putLocal(EntityState("person.a", "home", mapOf("entity_picture" to uri)))
        store.putLocal(EntityState("camera.a", "idle", mapOf("entity_picture" to uri)))
        SvgPicture.resetForTests(turnedOff = true)
        try {
            for (type in listOf("picture-entity", "picture-glance")) {
                val card = card("""{"type":"$type","entity":"person.a","entities":[],"show_entity_picture":true}""")
                assertTrue(type, card.brokenShownForTests)
            }
            val config = """{"type":"picture-elements","camera_image":"camera.a","elements":[]}"""
            val plan = PictureElementsCardView(ctx(), LovelaceParser.parseCard(JSONObject(config)))
            activity.setContentView(FrameLayout(activity).apply { addView(plan, FrameLayout.LayoutParams(320, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            settle(plan, null)
            assertEquals("the camera's broken picture", grey, picture(plan).getPixel(40, 40))
        } finally {
            SvgPicture.resetForTests()
            SvgFallback.clear()
        }
    }

    @Test fun aGrayBoxWithABrokenPicture() {
        for (type in listOf("picture-entity", "picture-glance")) {
            val card = card("""{"type":"$type","entity":"light.a","entities":[],"image":"/local/gone.png","show_name":false,"show_state":false}""")
            assertTrue(type, card.brokenShownForTests)
            val inner = 320 - card.paddingLeft - card.paddingRight
            assertEquals("$type: 16:9", inner * 9 / 16.0 + 2 * card.paddingTop, card.height.toDouble(), 1.0)
            val bmp = picture(card)
            assertEquals("$type: gray", grey, bmp.getPixel(60, 40))
            val icon = (0 until card.height).flatMap { y -> (0 until 320).filter { x -> x in 100..220 && y in 40..140 && bmp.getPixel(x, y) == 0xFF505050.toInt() }.map { it to y } }
            assertTrue("$type: its picture, ${icon.size} px", icon.size > 200)
            assertEquals("$type: in the middle", 160.0, (icon.minOf { it.first } + icon.maxOf { it.first } + 1) / 2.0, 1.5)
            assertEquals("$type: in the middle", card.height / 2.0, (icon.minOf { it.second } + icon.maxOf { it.second } + 1) / 2.0, 1.5)
            assertTrue("$type: 36 px, most of it", icon.maxOf { it.first } - icon.minOf { it.first } in 24..30)
        }
        assertFalse("hui-picture-card has a plain <img>", card("""{"type":"picture","image":"/local/gone.png"}""").brokenShownForTests)
        assertFalse("one that's there", card("""{"type":"picture-entity","entity":"light.a","image":"/local/ok-20x10.png"}""").brokenShownForTests)
    }

    /** The bar is over it, and `aspect_ratio` shapes it. */
    @Test fun underTheBarAndInItsShape() {
        val card = card("""{"type":"picture-entity","entity":"light.a","image":"/local/gone.png","aspect_ratio":"1:1"}""")
        assertEquals(320, card.height)
        val bmp = picture(card)
        assertEquals(grey, bmp.getPixel(20, 200))
        assertNotEquals("its bar", grey, bmp.getPixel(20, card.height - 10))
    }

    /** In a section's slot of a fixed height it keeps 16:9 from the top, as hui-image's `.ratio` does before a picture has loaded. */
    @Test fun inATallerSlotItKeepsItsShape() {
        val card = card("""{"type":"picture-entity","entity":"light.a","image":"/local/gone.png","show_name":false,"show_state":false,"grid_options":{"rows":5}}""", height = 312, layout = "grid")
        val bmp = picture(card)
        assertEquals(grey, bmp.getPixel(60, 170))
        assertNotEquals("the card's own below it", grey, bmp.getPixel(60, 190))
    }

    /** `state_image`: broken in the box of the picture before it, and gone when the next one loads. */
    @Test fun theNextPictureTakesItsPlace() {
        val card = card("""{"type":"picture-entity","entity":"light.a","show_name":false,"show_state":false,"state_image":{"on":"/local/ok-100x100.png","off":"/local/gone.png"}}""")
        val height = card.height
        assertFalse(card.brokenShownForTests)
        store.put("off")
        settle(card, null)
        assertTrue(card.brokenShownForTests)
        assertEquals("the box of the one before", height, card.height)
        assertEquals("over it all", grey, picture(card).getPixel(60, height - 20))
        store.put("on")
        settle(card, null)
        assertFalse("back", card.brokenShownForTests)
        assertEquals(Color.RED, picture(card).getPixel(60, height - 20))
    }

    /** No answer is no broken picture: a panel that wakes before its connection shows no gray box, and the picture comes by itself. */
    @Test fun oneThatGotNoAnswerWaitsForTheConnection() {
        for (status in listOf(0, 401, 502, 503)) {
            answer = status
            up = false
            val card = card("""{"type":"picture-entity","entity":"light.a","image":"/local/ok-20x10.png?$status"}""")
            assertFalse("$status: no box", card.brokenShownForTests)
            answer = 200
            up = true
            epoch++
            connection.toList().forEach { it(true) }
            settle(card, null)
            assertFalse("$status", card.brokenShownForTests)
            assertEquals("$status: the picture came", Color.RED, picture(card).getPixel(60, 40))
        }
    }

    /** It can still turn out not to be there: then the box shows. */
    @Test fun oneThatIsntThereWhenTheConnectionIsBack() {
        answer = 503
        up = false
        val card = card("""{"type":"picture-entity","entity":"light.a","image":"/local/ok-21x10.png"}""")
        assertFalse(card.brokenShownForTests)
        answer = 404
        up = true
        epoch++
        connection.toList().forEach { it(true) }
        settle(card, null)
        assertTrue(card.brokenShownForTests)
    }

    /** A load that a new sign-in cuts off, or of a card nobody has seen yet, says nothing about its picture. */
    @Test fun aLoadGivenUpShowsNoBox() {
        hold = CountDownLatch(1)
        answer = 404
        val card = PictureCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"light.a","image":"/local/ok-22x10.png"}""")))
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(320, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        val until = System.nanoTime() + 5_000_000_000L
        while (asked.get() == 0 && System.nanoTime() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertEquals("on its way", 1, asked.get())
        VitroImageCache.clear()
        hold!!.countDown()
        settle(card, null)
        assertFalse("another sign-in", card.brokenShownForTests)

        hold = null
        val hidden = PictureCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"light.a","image":"/local/gone-hidden.png"}""")))
        activity.setContentView(FrameLayout(activity).apply { visibility = View.GONE; addView(hidden) })
        settle(hidden, null)
        assertEquals("not asked for", 1, asked.get())
        assertFalse("not seen yet", hidden.brokenShownForTests)
    }

    /** A large photo is read at its card's size (#4153): refused it shows the box, and one that got no answer comes sharp, not as the small copy. */
    @Test @Config(qualifiers = "w1600dp-h1000dp-mdpi") fun aLargePhotoRefusedOrLate() {
        fun card(image: String): PictureCardView {
            val card = PictureCardView(ctx().also { it.session.big = BigPictures(32L * 1024 * 1024) }, LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"light.a","image":"/local/$image","show_name":false,"show_state":false}""")))
            activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(1500, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            return card
        }
        fun wait(done: () -> Boolean) {
            val until = System.nanoTime() + 5_000_000_000L
            while (!done() && System.nanoTime() < until) { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); Thread.sleep(5) }
        }
        fun width(card: PictureCardView) = (0 until card.childCount).map(card::getChildAt).filterIsInstance<ImageView>().first().drawable?.intrinsicWidth ?: 0

        val there = card("ok-1920x1081.png")
        wait { width(there) > 720 }
        assertTrue("one that's there: ${width(there)} px", width(there) >= 1500)

        val gone = card("gone-1920x1080.png")
        wait { gone.brokenShownForTests }
        assertTrue("the box", gone.brokenShownForTests)

        answer = 0
        up = false
        val late = card("ok-1920x1080.png")
        val before = asked.get()
        wait { asked.get() > before }
        wait { VitroCardContext.pendingImageLoads.get() <= pending }
        assertFalse("no box", late.brokenShownForTests)
        assertEquals("and no picture", 0, width(late))
        answer = 200
        up = true
        epoch++
        connection.toList().forEach { it(true) }
        wait { width(late) > 720 }
        assertTrue("sharp: ${width(late)} px", width(late) >= 1500)
        assertFalse(late.brokenShownForTests)
    }

    /** picture-elements' picture and its image elements are hui-images too. */
    @Test fun inPictureElements() {
        val config = """{"type":"picture-elements","image":"/local/gone.png","elements":[{"type":"image","entity":"light.a","image":"/local/ok-20x20.png","style":{"left":"50%","top":"50%","width":"20%"}}]}"""
        fun card(config: String): Bitmap {
            val card = PictureElementsCardView(ctx(), LovelaceParser.parseCard(JSONObject(config)))
            activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(320, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            settle(card, null)
            return picture(card)
        }
        val base = card(config)
        assertEquals("16:9", 180.0, base.height.toDouble(), 2.0)
        assertEquals("the picture's box", grey, base.getPixel(40, 40))
        assertEquals("an element over it", Color.RED, base.getPixel(160, base.height / 2 + 8))
        val element = card(config.replace("ok-20x20", "gone-too").replace("gone.png", "ok-160x90.png"))
        assertEquals("the picture", Color.RED, element.getPixel(40, 40))
        assertEquals("the element's box, 16:9 in its width", grey, element.getPixel(160 - 28, element.height / 2))
        assertEquals("and no more", Color.RED, element.getPixel(160 - 28, element.height / 2 + 24))
    }

    /** The box is one source's: another one, or none, takes it away, whatever becomes of the new load. */
    @Test fun theBoxGoesWithItsSource() {
        answer = 503
        for (next in listOf(""", "opening": "/local/ok-20x10.png"""", "")) {
            store.put("on")
            val entity = card("""{"type":"picture-entity","entity":"light.a","show_name":false,"show_state":false,"state_image":{"on":"/local/gone.png"$next}}""")
            assertTrue(entity.brokenShownForTests)
            store.put("opening")
            settle(entity, null)
            assertFalse("state_image, then ${next.ifEmpty { "none" }}", entity.brokenShownForTests)
        }
        fun image(token: String?) = store.putLocal(EntityState("image.a", "x", if (token == null) emptyMap() else mapOf("access_token" to token, "entity_picture" to "/api/image_proxy/image.a?token=$token")))
        image("gone")
        val own = card("""{"type":"picture-entity","entity":"image.a","show_name":false,"show_state":false}""")
        assertTrue("an image entity's", own.brokenShownForTests)
        image("next")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the same one's next address, while it's on its way: no blink", own.brokenShownForTests)
        settle(own, null)
        assertTrue("and it's still missing", own.brokenShownForTests)
        image(null)
        settle(own, null)
        assertFalse("which has no picture any more", own.brokenShownForTests)

        store.put("on")
        fun elements(images: String): Bitmap {
            val card = PictureElementsCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/local/ok-160x90.png","elements":[{"type":"image","entity":"light.a","state_image":{$images},"style":{"left":"50%","top":"50%","width":"40%"}}]}""")))
            activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(320, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            settle(card, null)
            assertEquals("the element's box", grey, picture(card).getPixel(110, card.height / 2))
            store.put("opening")
            settle(card, null)
            return picture(card)
        }
        answer = 200
        assertNotEquals("an element with none", grey, elements(""""on":"/local/gone.png"""").getPixel(110, 90))
    }

    /** hui-image keeps the last picture's height (`_lastImageHeight`): the box after a square one is as tall as it was. */
    @Test fun anElementKeepsItsHeight() {
        val card = PictureElementsCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/local/ok-160x90.png","elements":[{"type":"image","entity":"light.a","state_image":{"on":"/local/ok-30x30.png","off":"/local/gone.png"},"style":{"left":"50%","top":"50%","width":"40%"}}]}""")))
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(320, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        settle(card, null)
        fun element() = ParityViews.all(card).filterIsInstance<PictureImageElement>().single()
        val height = element().height
        assertEquals("a square one", element().width, height)
        store.put("off")
        settle(card, null)
        assertEquals(grey, picture(card).getPixel(110, card.height / 2 + height / 2 - 6))
        assertEquals(height, element().height)
    }

    /** The box under the elements takes no touch: a tap beside an icon still finds it, as with a picture there. */
    @Test fun aTapBesideAnIconFindsItOverTheBox() {
        for (image in listOf("ok-160x90.png", "gone.png")) {
            var opened = 0
            val card = PictureElementsCardView(ctx { opened++ }, LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/local/$image","elements":[{"type":"state-icon","entity":"light.a","style":{"left":"50%","top":"50%"}}]}""")))
            activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(320, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            settle(card, null)
            val (x, y) = card.width / 2f + 22 to card.height / 2f
            for ((action, at) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 40L)) MotionEvent.obtain(0, at, action, x, y, 0).let { card.dispatchTouchEvent(it); it.recycle() }
            shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
            assertEquals(image, 1, opened)
        }
    }

    /** A 401 says that Home Assistant's sign-in is being renewed; another host's is its answer, and nothing to ask for again. */
    @Test fun anotherHostsRefusalIsOne() {
        answer = 401
        val other = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { it.sendResponseHeaders(401, -1); it.close() }; start() }
        try {
            assertTrue(card("""{"type":"picture-entity","entity":"light.a","image":"http://127.0.0.1:${other.address.port}/a.png"}""").brokenShownForTests)
        } finally {
            other.stop(0)
        }
        assertFalse("Home Assistant's own", card("""{"type":"picture-entity","entity":"light.a","image":"/local/ok-23x10.png"}""").brokenShownForTests)
    }

    /** A signed address that ran out is resolved anew (401, then the next one): what that one says is what counts. */
    @Test fun theLastAnswerCounts() {
        for ((last, box) in listOf("gone" to true, "ok-24x10" to false)) {
            var resolved = 0
            val card = PictureCardView(ctx { }.withMedia { if (resolved++ == 0) "/local/expired-$last.png" else "/local/$last.png" },
                LovelaceParser.parseCard(JSONObject("""{"type":"picture-entity","entity":"light.a","image":"media-source://media_source/local/$last.png"}""")))
            activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(320, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            settle(card, null)
            assertEquals("resolved twice", 2, resolved)
            assertEquals(last, box, card.brokenShownForTests)
        }
    }
}
