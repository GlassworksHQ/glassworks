/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A picture Vitro can't draw: an SVG by URL (HA's state-badge, tile and area card draw it whole) isn't fetched, and the
 * card shows what it shows with no picture (the row's and the tile's icon, the area card's look without one); a row
 * whose picture doesn't load shows its icon too. Vitro draws an SVG picture by URL in 1.1.1 (#1811).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureFallbackTest {
    private val pendingBefore = VitroCardContext.pendingImageLoads.get()
    private val requests = CopyOnWriteArrayList<String>()
    private val store = EntityStore()

    /** A real 40 x 20 PNG, as HA serves a person's picture. */
    private val png: ByteArray by lazy {
        java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            requests += path
            if (path.startsWith("/local/flaky")) {
                // The first request's body is cut short (a connection reset mid-picture), the next ones are whole.
                val first = requests.count { it == path } == 1
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, png.size.toLong())
                ex.responseBody.use { it.write(if (first) png.copyOf(png.size / 3) else png) }
                return@createContext
            }
            val (type, body) = if (path.endsWith(".svg")) {
                "image/svg+xml" to """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><circle cx="12" cy="12" r="10"/></svg>""".toByteArray()
            } else {
                "image/png" to "not a picture".toByteArray()
            }
            ex.responseHeaders.add("Content-Type", type)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"

    @After fun stop() {
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        server.stop(0)
        HaDisplay.reset()
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = base, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, showToast = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Whether a row's badge with [url] hides its icon once the picture's load has ended. */
    private fun rowHidesItsIcon(url: String): Boolean {
        val owner = View(activity)
        activity.setContentView(owner)
        val badge = EntityRowSupport.RowBadgePicture(owner)
        badge.bind(ctx(), url, isSquare = false)
        settle()
        return badge.draw(Canvas(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)), 0, 0, 40)
    }

    @Test fun aRowWithAnSvgEntityPictureShowsItsIcon() {
        // `entity_picture: /local/icons/boiler.svg` (customize): HA's state-badge draws it; Vitro shows the row's icon.
        assertFalse("the row's icon shows", rowHidesItsIcon("/local/icons/boiler.svg"))
        assertEquals("never fetched", emptyList<String>(), requests.toList())
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test fun anEntitiesCardsRowsWithAnSvgPictureDrawTheirIcons() {
        // A plain row draws as one view (EntityRowView); one with secondary info lays out its own icon (EntityRowLayout).
        store.putLocal(EntityState("sensor.boiler", "21.5", mapOf("friendly_name" to "Boiler", "unit_of_measurement" to "°C",
            "device_class" to "temperature", "entity_picture" to "/local/icons/boiler.svg")))
        val card = dev.glassworks.engine.vitro.cards.EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "entities", "entities": ["sensor.boiler", {"entity": "sensor.boiler", "secondary_info": "last-changed"}]}""")))
        activity.setContentView(card)
        settle()
        val flat = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.EntityRowView>().single()
        assertEquals("the flat row's icon", "mdi:thermometer", flat.icon)
        assertTrue("drawn in a color, not left transparent", flat.iconColor != 0)
        val layout = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.EntityRowLayout>().single()
        val icon = layout.getChildAt(0) as dev.glassworks.engine.vitro.ui.MdiIconView
        assertEquals("the laid-out row's icon shows", View.VISIBLE, icon.visibility)
        assertEquals("mdi:thermometer", icon.icon)
        assertEquals("never fetched", emptyList<String>(), requests.toList())
    }

    @Test fun aRowWhosePictureDoesntLoadShowsItsIcon() {
        assertFalse("the row's icon shows", rowHidesItsIcon("/local/icons/boiler.png"))
    }

    @Test fun aRowWhosePictureWasCutShortLoadsItOnTheNextBuild() {
        // A transient failure isn't remembered: the icon shows for now, and the next build fetches the picture again.
        val owner = View(activity)
        activity.setContentView(owner)
        val badge = EntityRowSupport.RowBadgePicture(owner)
        val canvas = Canvas(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888))
        badge.bind(ctx(), "/local/flaky/person.png", isSquare = false)
        settle()
        assertFalse("the icon, while the picture is cut short", badge.draw(canvas, 0, 0, 40))
        badge.bind(ctx(), "/local/flaky/person.png", isSquare = false)
        settle()
        assertEquals("fetched again", 2, requests.count { it == "/local/flaky/person.png" })
        assertTrue("the picture, once it came whole", badge.draw(canvas, 0, 0, 40))
    }

    @Test fun aTileWhosePictureWasCutShortFetchesItAgain() {
        fun state(v: String) = EntityState("person.robin", v, mapOf("friendly_name" to "Robin", "entity_picture" to "/local/flaky/robin.png"))
        store.putLocal(state("home"))
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "person.robin", "show_entity_picture": true}""")))
        activity.setContentView(tile)
        settle()
        store.putLocal(state("not_home"))
        settle()
        assertEquals("fetched again", 2, requests.count { it == "/local/flaky/robin.png" })
    }

    @Test fun aTileDoesntFetchAnSvgPicture() {
        store.putLocal(EntityState("sensor.boiler", "21", mapOf("friendly_name" to "Boiler", "entity_picture" to "/local/icons/boiler.svg")))
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "sensor.boiler", "show_entity_picture": true}""")))
        activity.setContentView(tile)
        settle()
        // More renders of the same picture, as the boiler's state changes.
        for (v in listOf("22", "23", "24")) {
            store.putLocal(EntityState("sensor.boiler", v, mapOf("friendly_name" to "Boiler", "entity_picture" to "/local/icons/boiler.svg")))
            settle()
        }
        assertEquals("never fetched", emptyList<String>(), requests.toList())
    }

    @Test fun anAreaCardDoesntFetchAnSvgPicture() {
        HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", "kitchen").put("name", "Kitchen")
            .put("icon", "mdi:stove").put("picture", "/local/rooms/kitchen.svg")))
        val area = AreaCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "area", "area": "kitchen"}""")))
        activity.setContentView(area)
        settle()
        assertEquals("never fetched", emptyList<String>(), requests.toList())
    }
}
