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
 * A card's picture by URL (an entities row's state-badge, a tile's, an area card's): one Vitro draws shows; one it
 * doesn't (an SVG its check sends away, a failed load) leaves the card showing what it shows with no picture (the row's
 * and the tile's icon, the area card's look without one), never a blank badge, and no view leaves for HA's frontend
 * over it. A picture that fails is tried again, at most once a minute ([PictureFallback]). SVGs are drawn by #1811.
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

    /** One twice as wide as it is tall, red on its left half and blue on its right. */
    private val wide: ByteArray by lazy {
        val b = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(Color.BLUE); clipRect(0, 0, 40, 40); drawColor(Color.RED) }
        java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            requests += path
            val (type, body) = when {
                // An SVG with a filter: one Vitro's SVG check sends to HA's frontend.
                path.endsWith("shadow.svg") -> "image/svg+xml" to """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><defs><filter id="s"><feGaussianBlur stdDeviation="2"/></filter></defs><circle cx="12" cy="12" r="10" filter="url(#s)"/></svg>""".toByteArray()
                path.endsWith(".svg") -> "image/svg+xml" to """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><circle cx="12" cy="12" r="10" fill="#e8710a"/></svg>""".toByteArray()
                // The first request's body is cut short (a connection reset mid-picture), the next ones are whole.
                path.startsWith("/local/flaky") && requests.count { it == path } == 1 -> {
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, png.size.toLong())
                    ex.responseBody.use { it.write(png.copyOf(png.size / 3)) }
                    return@createContext
                }
                path == "/local/wide.png" -> "image/png" to wide
                path.startsWith("/api/brands/") -> "image/png" to png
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

    @Before fun forget() {
        PictureFallback.forgetForTests()
        dev.glassworks.engine.vitro.ui.SvgFallback.clear()
        dev.glassworks.engine.vitro.ui.SvgPicture.resetForTests()
    }

    @After fun stop() {
        PictureFallback.sleptForTests(0)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        server.stop(0)
        HaDisplay.reset()
        PictureFallback.forgetForTests()
        dev.glassworks.engine.vitro.ui.SvgFallback.clear()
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

    @Test fun aRowWithAnSvgEntityPictureDrawsItOrShowsItsIcon() {
        // `entity_picture: /local/icons/boiler.svg` (customize): HA's state-badge draws it, and so does Vitro (#1811).
        val badge = badge()
        badge.bind(ctx(), "/local/icons/boiler.svg", corners = 12f)
        settle()
        assertTrue("the SVG is drawn", badge.draw(canvas, 0, 0, 40))
        // One its check sends away shows the row's icon, and isn't asked for again within the minute.
        val other = badge()
        repeat(3) {
            other.bind(ctx(), "/local/icons/shadow.svg", corners = 12f)
            settle()
        }
        assertFalse("the row's icon shows", other.draw(canvas, 0, 0, 40))
        assertEquals("fetched once", 1, requests.count { it == "/local/icons/shadow.svg" })
    }

    @Test fun aWidePictureShowsItsLeftSide() {
        // state-badge's `background-size: cover` names no position: the picture starts at the top left.
        val badge = badge()
        badge.bind(ctx(), "/local/wide.png", corners = 0f)
        settle()
        val drawn = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        assertTrue(badge.draw(Canvas(drawn), 0, 0, 40))
        assertEquals(listOf(Color.RED, Color.RED), listOf(drawn.getPixel(4, 20), drawn.getPixel(35, 20)))
    }

    @Test fun aBrandsPictureIsItsDarkOneOnADarkTheme() {
        badge().bind(ctx(), "/api/brands/integration/hue/icon.png?token=a", corners = 0f)
        settle()
        assertEquals(listOf("/api/brands/integration/hue/dark_icon.png"), requests.toList())
        assertEquals("https://brands.home-assistant.io/_/hue/dark_logo@2x.png", EntityRowSupport.darkBrandUrl("https://brands.home-assistant.io/_/hue/logo@2x.png"))
        for (same in listOf("/local/icon.png", "/api/brands/integration/hue/dark_icon.png", "https://example.com/hue/icon.png")) assertEquals(same, EntityRowSupport.darkBrandUrl(same))
    }

    @Test fun aRowWhosePictureDoesntLoadShowsItsIcon() {
        val badge = badge()
        badge.bind(ctx(), "/local/icons/boiler.png", corners = 12f)
        settle()
        assertFalse("the row's icon shows", badge.draw(canvas, 0, 0, 40))
    }

    @Test fun aRowShowsItsIconUntilItsPictureHasCome() {
        // No blank badge while the picture loads, or while a failed one is tried again (up to a timeout's 13 s).
        val badge = badge()
        badge.bind(ctx(), "/local/flaky/person.png", corners = 12f)
        assertFalse("the icon while the picture loads", badge.draw(canvas, 0, 0, 40))
        settle()
        assertFalse("the icon, the picture cut short", badge.draw(canvas, 0, 0, 40))
        aMinuteLater()
        badge.bind(ctx(), "/local/flaky/person.png", corners = 12f)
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
            badge.bind(ctx(), "/local/icons/boiler.png", corners = 12f)
            settle()
        }
        assertEquals("once within the minute", 1, requests.count { it == "/local/icons/boiler.png" })
        aMinuteLater()
        badge.bind(ctx(), "/local/icons/boiler.png", corners = 12f)
        settle()
        assertEquals("again after it", 2, requests.count { it == "/local/icons/boiler.png" })
    }

    @Test fun anEntitiesCardsRowsWithAnSvgPictureTheCheckRejectsDrawTheirIconsInTheirStateColor() {
        // A plain row draws as one view (EntityRowView); one with secondary info lays out its own icon (EntityRowLayout).
        fun boiler(id: String, picture: String?) = store.putLocal(EntityState(id, "21.5", mapOf("friendly_name" to "Boiler",
            "unit_of_measurement" to "°C", "device_class" to "temperature") + (picture?.let { mapOf("entity_picture" to it) } ?: emptyMap())))
        boiler("sensor.boiler", "/local/icons/shadow.svg")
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
        assertEquals("fetched once", 1, requests.count { it == "/local/icons/shadow.svg" })
        // The picture isn't the card's (no `image`): its view stays Vitro's, never sent to HA's frontend over it.
        assertEquals(null, dev.glassworks.engine.vitro.ui.SvgFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["sensor.boiler"]}""")), base))
    }

    @Test fun anEntitiesCardsRowWithAnSvgPictureItDrawsShowsThePicture() {
        store.putLocal(EntityState("sensor.boiler", "21.5", mapOf("friendly_name" to "Boiler", "entity_picture" to "/local/icons/boiler.svg")))
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "entities", "entities": [{"entity": "sensor.boiler", "secondary_info": "last-changed"}]}""")))
        activity.setContentView(card)
        settle()
        val icon = all(card).filterIsInstance<EntityRowLayout>().single().getChildAt(0)
        assertEquals("the SVG shows, not the icon", View.INVISIBLE, icon.visibility)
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

    /** A Mushroom template card whose `picture` is [url], a literal: delivered once, never again (#1845). */
    private fun templateCard(url: String) = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(
        """{"type": "custom:mushroom-template-card", "primary": "Robin", "icon": "mdi:account", "picture": "$url"}""")))

    @Test fun aTemplateCardsLiteralPictureThatFailedIsAskedForAgainAfterTheBackoff() {
        val card = templateCard("/local/flaky/robin.png")
        activity.setContentView(card)
        settle()
        assertFalse("the icon, after the cut-short picture", showsPicture(card))
        assertEquals(1, requests.count { it == "/local/flaky/robin.png" })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PictureFallback.BACKOFF_MS - 1_000))
        settle()
        assertEquals("not within the backoff", 1, requests.count { it == "/local/flaky/robin.png" })
        aMinuteLater()
        settle()
        assertEquals("asked for again, with no new delivery", 2, requests.count { it == "/local/flaky/robin.png" })
        assertTrue("the picture, once it came whole", showsPicture(card))
    }

    @Test fun aTemplateCardsLiteralPictureSkippedForAnotherCardsFailureLoadsAfterTheBackoff() {
        // It failed on another card a moment ago: this one shows its icon, and asks once the backoff runs out.
        PictureFallback.failed("/local/real/robin.png")
        val card = templateCard("/local/real/robin.png")
        activity.setContentView(card)
        settle()
        assertFalse("the icon while skipped", showsPicture(card))
        assertEquals("skipped", 0, requests.count { it == "/local/real/robin.png" })
        aMinuteLater()
        settle()
        assertEquals("asked for after the backoff", 1, requests.count { it == "/local/real/robin.png" })
        assertTrue("the picture", showsPicture(card))
    }

    @Test fun aDetachedTemplateCardDoesntAskAgainUntilItsBack() {
        PictureFallback.failed("/local/real/robin.png")
        val card = templateCard("/local/real/robin.png")
        activity.setContentView(card)
        settle()
        activity.setContentView(View(activity))
        aMinuteLater()
        settle()
        assertEquals("nothing while off screen", 0, requests.count { it == "/local/real/robin.png" })
        activity.setContentView(card)
        settle()
        assertEquals("asked for on its return", 1, requests.count { it == "/local/real/robin.png" })
        assertTrue("the picture", showsPicture(card))
    }

    @Test fun aTemplateCardsPendingRetryRunsAtOnceAfterASignInChange() {
        // #1857 review: a failure from before a sign-in change is asked for again at once (#1838), even with a retry
        // already planned for the old backoff.
        PictureFallback.failed("/local/real/robin.png")
        val card = templateCard("/local/real/robin.png")
        activity.setContentView(card)
        settle()
        assertEquals("skipped", 0, requests.count { it == "/local/real/robin.png" })
        dev.glassworks.engine.vitro.ui.VitroImageCache.clear()
        settle()
        assertEquals("asked for at once, not after the backoff", 1, requests.count { it == "/local/real/robin.png" })
        assertTrue("the picture", showsPicture(card))
    }

    @Test fun aTemplateCardsRetryAfterTheScreenWasOffTakesTheTimeItSlept() {
        // #1857 review: the backoff is elapsed realtime, which runs through deep sleep; a posted delay runs on uptime,
        // which doesn't. Screen off, a minute asleep (elapsed realtime only), screen on: asked for as the card resumes.
        PictureFallback.failed("/local/real/robin.png")
        val card = templateCard("/local/real/robin.png")
        activity.setContentView(card)
        settle()
        card.setViewHidden(true)
        PictureFallback.sleptForTests(PictureFallback.BACKOFF_MS + 1_000)
        card.setViewHidden(false)
        settle()
        assertEquals("asked for on screen-on", 1, requests.count { it == "/local/real/robin.png" })
        assertTrue("the picture", showsPicture(card))
    }

    @Test fun aTemplateCardsRequestDroppedWhileHiddenIsAskedForAgainWhenItsBackAndShown() {
        // #1857 review: the retry fires while the card is attached but hidden (its request waits to be shown), then the
        // card leaves before it shows, which drops that wait. Back and shown, it asks again.
        PictureFallback.failed("/local/real/robin.png")
        val card = templateCard("/local/real/robin.png")
        activity.setContentView(card)
        settle()
        card.visibility = View.GONE
        aMinuteLater()
        settle()
        assertEquals("nothing while hidden", 0, requests.count { it == "/local/real/robin.png" })
        activity.setContentView(View(activity))
        settle()
        card.visibility = View.VISIBLE
        activity.setContentView(card)
        settle()
        assertEquals("asked for once it's back and shown", 1, requests.count { it == "/local/real/robin.png" })
        assertTrue("the picture", showsPicture(card))
    }

    @Test fun aTemplateCardsLoadedPictureIsntAskedForAgainOnItsReturn() {
        // A live picture (`t=`, never cached): back on screen, the one it shows stays, with no second request.
        val card = templateCard("/local/real/robin.png?t=1")
        activity.setContentView(card)
        settle()
        assertTrue("the picture", showsPicture(card))
        activity.setContentView(View(activity))
        settle()
        activity.setContentView(card)
        settle()
        assertEquals("asked for once", 1, requests.count { it == "/local/real/robin.png" })
        assertTrue("still the picture", showsPicture(card))
    }

    /** Whether [v] shows a picture: an image view with a drawable on it, on screen. */
    private fun showsPicture(v: View) = all(v).filterIsInstance<android.widget.ImageView>()
        .any { it.visibility == View.VISIBLE && it.drawable != null }

    @Test fun aTileDrawsAnSvgPictureOrShowsItsIcon() {
        fun tile(id: String, picture: String): TileCardView {
            store.putLocal(EntityState(id, "21", mapOf("friendly_name" to "Boiler", "entity_picture" to picture)))
            return TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "$id", "show_entity_picture": true}""")))
        }
        val drawn = tile("sensor.boiler", "/local/icons/boiler.svg")
        activity.setContentView(drawn)
        settle()
        assertTrue("the SVG shows", showsPicture(drawn))
        val sent = tile("sensor.shadow", "/local/icons/shadow.svg")
        activity.setContentView(sent)
        settle()
        for (v in listOf("22", "23", "24")) {
            store.putLocal(EntityState("sensor.shadow", v, mapOf("friendly_name" to "Boiler", "entity_picture" to "/local/icons/shadow.svg")))
            settle()
        }
        assertFalse("the icon, no picture", showsPicture(sent))
        assertEquals("fetched once within the minute", 1, requests.count { it == "/local/icons/shadow.svg" })
    }

    @Test fun anAreaCardDrawsAnSvgPictureOrItsLookWithoutOne() {
        HaDisplay.applyAreas(JSONArray()
            .put(JSONObject().put("area_id", "kitchen").put("name", "Kitchen").put("icon", "mdi:stove").put("picture", "/local/rooms/kitchen.svg"))
            .put(JSONObject().put("area_id", "porch").put("name", "Porch").put("icon", "mdi:door").put("picture", "/local/rooms/shadow.svg")))
        val drawn = AreaCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "area", "area": "kitchen"}""")))
        activity.setContentView(drawn)
        settle()
        assertTrue("the SVG shows", showsPicture(drawn))
        val sent = AreaCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "area", "area": "porch"}""")))
        activity.setContentView(sent)
        settle()
        assertFalse("the look without a picture", showsPicture(sent))
        assertEquals("fetched once", 1, requests.count { it == "/local/rooms/shadow.svg" })
    }
}
