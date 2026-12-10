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
import android.view.ViewGroup
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowLayout
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.PictureFallback
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A picture Vitro can't draw: an SVG by URL (HA's state-badge, tile and area card draw it whole) isn't fetched, and the
 * card shows what it shows with no picture (the row's and the tile's icon, the area card's look without one). A row
 * shows its icon until a picture has come, never a blank badge; a picture that fails is tried again, at most once a
 * minute ([PictureFallback]). Vitro draws an SVG picture by URL in 1.1.1 (#1811).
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
            val (type, body) = when {
                path.endsWith(".svg") -> "image/svg+xml" to """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><circle cx="12" cy="12" r="10"/></svg>""".toByteArray()
                // The first request's body is cut short (a connection reset mid-picture), the next ones are whole.
                path.startsWith("/local/flaky") && requests.count { it == path } == 1 -> {
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, png.size.toLong())
                    ex.responseBody.use { it.write(png.copyOf(png.size / 3)) }
                    return@createContext
                }
                path.startsWith("/local/flaky") || path.startsWith("/local/real") -> "image/png" to png
                else -> "image/png" to "not a picture".toByteArray()
            }
            ex.responseHeaders.add("Content-Type", type)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"

    @Before fun forget() = PictureFallback.forgetForTests()

    @After fun stop() {
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        server.stop(0)
        HaDisplay.reset()
        PictureFallback.forgetForTests()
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

    /** Past the backoff of a picture that failed ([PictureFallback.BACKOFF_MS]). */
    private fun aMinuteLater() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PictureFallback.BACKOFF_MS + 1_000))

    private val canvas = Canvas(Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888))

    private fun badge(): EntityRowSupport.RowBadgePicture {
        val owner = View(activity)
        activity.setContentView(owner)
        return EntityRowSupport.RowBadgePicture(owner)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test fun aRowWithAnSvgEntityPictureShowsItsIcon() {
        // `entity_picture: /local/icons/boiler.svg` (customize): HA's state-badge draws it; Vitro shows the row's icon.
        val badge = badge()
        badge.bind(ctx(), "/local/icons/boiler.svg", isSquare = false)
        settle()
        assertFalse("the row's icon shows", badge.draw(canvas, 0, 0, 40))
        assertEquals("never fetched", emptyList<String>(), requests.toList())
    }

    @Test fun aRowWhosePictureDoesntLoadShowsItsIcon() {
        val badge = badge()
        badge.bind(ctx(), "/local/icons/boiler.png", isSquare = false)
        settle()
        assertFalse("the row's icon shows", badge.draw(canvas, 0, 0, 40))
    }

    @Test fun aRowShowsItsIconUntilItsPictureHasCome() {
        // No blank badge while the picture loads, or while a failed one is tried again (up to a timeout's 13 s).
        val badge = badge()
        badge.bind(ctx(), "/local/flaky/person.png", isSquare = false)
        assertFalse("the icon while the picture loads", badge.draw(canvas, 0, 0, 40))
        settle()
        assertFalse("the icon, the picture cut short", badge.draw(canvas, 0, 0, 40))
        aMinuteLater()
        badge.bind(ctx(), "/local/flaky/person.png", isSquare = false)
        assertFalse("the icon while it's tried again", badge.draw(canvas, 0, 0, 40))
        settle()
        assertEquals("tried again", 2, requests.count { it == "/local/flaky/person.png" })
        assertTrue("the picture, once it came whole", badge.draw(canvas, 0, 0, 40))
    }

    @Test fun aPictureThatFailedIsntAskedForAgainWithinAMinute() {
        // A fast sensor's row (or tile) rebuilds on every update: a picture that keeps failing (a 404, a captive portal's
        // page) is asked for at most once a minute.
        val badge = badge()
        repeat(4) {
            badge.bind(ctx(), "/local/icons/boiler.png", isSquare = false)
            settle()
        }
        assertEquals("once within the minute", 1, requests.count { it == "/local/icons/boiler.png" })
        aMinuteLater()
        badge.bind(ctx(), "/local/icons/boiler.png", isSquare = false)
        settle()
        assertEquals("again after it", 2, requests.count { it == "/local/icons/boiler.png" })
    }

    @Test fun anEntitiesCardsRowsWithAnSvgPictureDrawTheirIconsInTheirStateColor() {
        // A plain row draws as one view (EntityRowView); one with secondary info lays out its own icon (EntityRowLayout).
        fun boiler(id: String, picture: String?) = store.putLocal(EntityState(id, "21.5", mapOf("friendly_name" to "Boiler",
            "unit_of_measurement" to "°C", "device_class" to "temperature") + (picture?.let { mapOf("entity_picture" to it) } ?: emptyMap())))
        boiler("sensor.boiler", "/local/icons/boiler.svg")
        boiler("sensor.plain", null)
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [
            "sensor.boiler", "sensor.plain",
            {"entity": "sensor.boiler", "secondary_info": "last-changed"}, {"entity": "sensor.plain", "secondary_info": "last-changed"}]}""")))
        activity.setContentView(card)
        settle()
        val (flat, plainFlat) = all(card).filterIsInstance<EntityRowView>()
        assertEquals("the flat row's icon", plainFlat.icon, flat.icon)
        assertEquals("in its state color", plainFlat.iconColor, flat.iconColor)
        assertTrue("a color, not transparent", flat.iconColor != 0)
        val (laid, plainLaid) = all(card).filterIsInstance<EntityRowLayout>().map { it.getChildAt(0) as MdiIconView }
        assertEquals("the laid-out row's icon shows", View.VISIBLE, laid.visibility)
        assertEquals(plainLaid.icon, laid.icon)
        assertEquals("in its state color", plainLaid.tintColor, laid.tintColor)
        assertEquals("never fetched", emptyList<String>(), requests.toList())
    }

    @Test fun aLaidOutRowsIconGivesWayToAPictureThatCame() {
        store.putLocal(EntityState("person.robin", "home", mapOf("friendly_name" to "Robin", "entity_picture" to "/local/real/robin.png")))
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "entities", "entities": [{"entity": "person.robin", "secondary_info": "last-changed"}]}""")))
        activity.setContentView(card)
        settle()
        val icon = all(card).filterIsInstance<EntityRowLayout>().single().getChildAt(0)
        assertEquals("the picture shows, not the icon", View.INVISIBLE, icon.visibility)
    }

    @Test fun aTileWhosePictureWasCutShortFetchesItAgainAfterAMinute() {
        fun state(v: String) = EntityState("person.robin", v, mapOf("friendly_name" to "Robin", "entity_picture" to "/local/flaky/robin.png"))
        store.putLocal(state("home"))
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "person.robin", "show_entity_picture": true}""")))
        activity.setContentView(tile)
        settle()
        store.putLocal(state("not_home"))
        settle()
        assertEquals("not within the minute", 1, requests.count { it == "/local/flaky/robin.png" })
        aMinuteLater()
        store.putLocal(state("home"))
        settle()
        assertEquals("fetched again after it", 2, requests.count { it == "/local/flaky/robin.png" })
    }

    @Test fun aTileDoesntFetchAnSvgPicture() {
        store.putLocal(EntityState("sensor.boiler", "21", mapOf("friendly_name" to "Boiler", "entity_picture" to "/local/icons/boiler.svg")))
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "sensor.boiler", "show_entity_picture": true}""")))
        activity.setContentView(tile)
        settle()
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
