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
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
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

/** A picture that can't be loaded: hui-image's `#brokenImage`, gray with a 36 px broken picture in the middle, in the picture's box. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class BrokenPictureTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { put("on") }
    private val pending = VitroCardContext.pendingImageLoads.get()
    private fun EntityStore.put(state: String) = putLocal(EntityState("light.a", state, mapOf("friendly_name" to "Lamp")))

    /** `/ok-WxH.png` is a red picture of that size; nothing else is there. */
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val size = Regex("""ok-(\d+)x(\d+)""").find(ex.requestURI.path)?.destructured
            if (size == null) ex.sendResponseHeaders(404, -1) else {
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

    private fun ctx(layout: String? = null) = VitroCardContext(
        context = activity, haBase = "http://127.0.0.1:${server.address.port}", store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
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
}
