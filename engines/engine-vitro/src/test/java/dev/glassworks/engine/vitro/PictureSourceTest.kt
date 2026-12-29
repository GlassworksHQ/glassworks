/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.GlanceBar
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.GeneratedDashboards
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.OriginalStatesStrategy
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress

/**
 * What hui-picture-entity-card and hui-picture-glance-card hand to hui-image, and what it draws of it (frontend
 * 20261125.5): which camera (#3636), an image entity's own picture (#3637) and `state_filter` (#3638).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureSourceTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun png(color: Int): String {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun put(id: String, state: String, attrs: Map<String, Any?> = emptyMap()) = store.putLocal(EntityState(id, state, attrs))

    // The two proxy tests inspect the URL. Let those requests finish with a local 404.
    private val proxy = lazy { HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() } }

    @get:Rule val pictures = PictureLoads(awaitPictures = true) {
        if (proxy.isInitialized()) proxy.value.stop(0)
    }

    private fun card(json: String, imageProxy: Boolean = false, version: String = "2026.12.0"): PictureCardView {
        val base = if (imageProxy) "http://127.0.0.1:${proxy.value.address.port}" else FakeHaServer.BASE
        val ctx = testContext(activity, store, session = testSession(store, haBase = base, haConfig = { JSONObject().put("version", version) }))
        return PictureCardView(ctx, LovelaceParser.parseCard(JSONObject(json))).also { activity.setContentView(it) }
    }

    private fun image(card: PictureCardView) = (0 until card.childCount).map { card.getChildAt(it) }.filterIsInstance<ImageView>().first()

    /** The picture's color once it has loaded (its own filter applied, a view's color filter not). */
    private fun awaitColor(card: PictureCardView): Int {
        val end = System.nanoTime() + 3_000_000_000L
        while (System.nanoTime() < end && image(card).drawable == null) {
            idleMainLooper()
            Thread.sleep(5)
        }
        return (image(card).drawable as BitmapDrawable).bitmap.getPixel(4, 4)
    }

    private fun reason(json: String) = WebFallback.cardReason(LovelaceParser.parseCard(JSONObject(json)))

    @Test @Config(qualifiers = "night")
    fun originalOverviewInitialsTakeThePageColorsEvenWithAutoAndADifferentViewTheme() {
        val states = JSONArray()
        for (id in listOf("person.sky", "person.river")) {
            put(id, "home")
            states.put(JSONObject().put("entity_id", id).put("attributes", JSONObject().put("friendly_name", "Sky")))
        }
        val inputs = GeneratedDashboards.inputsOf(states, null, null, null, null, ui = { _, _ -> "" })
        val raw = OriginalStatesStrategy.generateView(JSONObject(), inputs).getJSONArray("cards")
        val grid = (0 until raw.length()).map { raw.getJSONObject(it) }.single { it.optString("type") == "grid" }
        // Through the parser as on a panel: the grid, then its cards.
        val config = LovelaceParser.parseCard(JSONObject(grid.toString())).childCards.first()
        val page = VitroView(activity, store, Color.BLACK)
        page.useTestSession()
        page.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Sky":{"modes":{
            "dark":{"sky":"#123456","light-primary-color":"var(--sky)","text-light-primary-color":"#00ff00"},
            "light":{"light-primary-color":"#abcdef","text-light-primary-color":"var(--missing)","primary-text-color":"#ff0000"}
        }},"Plain":{"card-background-color":"#445566"}}}""")))
        fun check(dark: Boolean?, background: Int, stroke: Int, theme: String = "Sky") {
            page.setUserTheme(theme, dark)
            val ctx = page.cardContext(testTheme(), 0)!!
            val picture = PictureCardView(ctx, config)
            activity.setContentView(picture)
            assertEquals(background, awaitColor(picture))
            val bitmap = (image(picture).drawable as BitmapDrawable).bitmap
            assertTrue("initials stroke", (0 until bitmap.height).any { y -> (0 until bitmap.width).any { x -> bitmap.getPixel(x, y) == stroke } })
        }
        check(null, Color.rgb(18, 52, 86), Color.GREEN)
        check(false, Color.rgb(171, 205, 239), Color.RED)
        // A theme that sets neither keeps Home Assistant's own on the page, #b3e5fc and #212121.
        for (dark in listOf(null, false)) check(dark, Color.rgb(179, 229, 252), Color.rgb(33, 33, 33), "Plain")
    }

    // ---- the camera (#3636)

    @Test
    fun aPictureEntityOfACameraIgnoresCameraImage() {
        put("camera.front", "idle")
        put("camera.back", "idle")
        val card = card("""{"type": "picture-entity", "entity": "camera.front", "camera_image": "camera.back"}""")
        assertEquals("camera.front", card.cameraForTests)
    }

    @Test
    fun aPictureEntityOfAnythingElseShowsItsCameraImage() {
        put("light.porch", "on")
        put("camera.back", "idle")
        assertEquals("camera.back", card("""{"type": "picture-entity", "entity": "light.porch", "image": "${png(Color.RED)}", "camera_image": "camera.back"}""").cameraForTests)
    }

    @Test
    fun aPictureGlancesCameraIsItsCameraImageOnly() {
        put("camera.front", "idle")
        put("camera.back", "idle")
        val plain = card("""{"type": "picture-glance", "entity": "camera.front", "image": "${png(Color.RED)}", "entities": []}""")
        assertNull(plain.cameraForTests)
        assertNull("no camera, no feed", plain.feedForTests)
        assertEquals("its image", Color.RED, awaitColor(plain))
        assertEquals("camera.back", card("""{"type": "picture-glance", "entity": "camera.front", "camera_image": "camera.back", "entities": []}""").cameraForTests)
    }

    @Test
    fun liveViewStreamsCamerasOnly() {
        put("person.sam", "home")
        val card = card("""{"type": "picture-entity", "entity": "person.sam", "image": "${png(Color.RED)}", "camera_view": "live"}""")
        assertNull(card.feedForTests)
        assertEquals(Color.RED, awaitColor(card))
    }

    @Test
    fun anUnavailableCameraEntityShowsHasPlaceholder() {
        put("camera.front", "unavailable")
        for (view in listOf("auto", "live")) {
            val card = card("""{"type": "picture-entity", "entity": "camera.front", "camera_view": "$view"}""")
            idleMainLooper()
            assertTrue(view, card.placeholderShownForTests)
        }
    }

    // ---- an image entity (#3637)

    private fun icons(v: View): List<MdiIconView> = when (v) {
        is MdiIconView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { icons(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test
    fun januaryShowsImageOffUntilAnImageHasAUrlAndAgainIfItLosesIt() {
        put("image.door", "unavailable")
        val config = """{"type":"picture","image_entity":"image.door"}"""
        assertTrue(!card(config, imageProxy = true).placeholderShownForTests)
        val card = card(config, imageProxy = true, version = "2027.1.0")
        assertTrue(card.placeholderShownForTests)
        assertEquals("mdi:image-off-outline", icons(card).single().icon)
        put("image.door", "new", mapOf("access_token" to "t1"))
        idleMainLooper()
        assertTrue(!card.placeholderShownForTests)
        assertEquals("/api/image_proxy/image.door?token=t1&state=new", card.pictureForTests)
        put("image.door", "unavailable")
        idleMainLooper()
        assertTrue(card.placeholderShownForTests)
        assertNull(card.pictureForTests)
    }

    @Test
    fun januaryGlanceReplacesTheMissingEntityWarningWhenTheEntityArrives() {
        store.markSnapshot(emptySet())
        val config = JSONObject().put("type", "picture-glance").put("image_entity", "image.door").put("entities", org.json.JSONArray())
        val missing = card(config.toString(), imageProxy = true, version = "2027.1.0")
        assertEquals(View.GONE, image(missing).visibility)
        put("image.door", "unavailable")
        idleMainLooper()
        assertEquals(View.VISIBLE, image(missing).visibility)
    }

    @Test
    fun januaryGlanceUsesItsFallbackUntilTheImageHasAUrl() {
        store.markSnapshot(emptySet())
        val config = JSONObject().put("type", "picture-glance").put("image_entity", "image.door").put("entities", org.json.JSONArray())
        val fallback = card(config.put("image", png(Color.RED)).toString(), imageProxy = true, version = "2027.1.0")
        assertEquals(Color.RED, awaitColor(fallback))
        put("image.door", "unavailable")
        idleMainLooper()
        assertEquals(Color.RED, awaitColor(fallback))
        put("image.door", "new", mapOf("access_token" to "t1"))
        idleMainLooper()
        assertEquals("/api/image_proxy/image.door?token=t1&state=new", fallback.pictureForTests)
    }

    @Test
    fun januaryKeepsTheGlanceIconColorWhenTapIsDisabled() {
        put("light.desk", "on")
        put("light.wall", "on")
        val card = card("""{"type":"picture-glance","image":"${png(Color.BLACK)}","entities":[
            {"entity":"light.desk","tap_action":{"action":"none"}},
            {"entity":"light.wall","tap_action":{"action":"none"},"hold_action":{"action":"none"}}]}""", version = "2027.1.0")
        dev.glassworks.engine.vitro.ui.VitroAccess.install(card)
        dev.glassworks.engine.vitro.ui.VitroAccess.applyDefaults(card)
        val (deskIcon, wallIcon) = icons(card)
        assertEquals(Color.WHITE, deskIcon.tintColor)
        assertEquals(Color.WHITE, wallIcon.tintColor)
        val deskButton = deskIcon.parent as View
        val wallButton = wallIcon.parent as View
        // Default hold_action (more-info) keeps the icon reachable for TalkBack/remote; no actions at all leaves it inert.
        assertTrue(!deskButton.isClickable && deskButton.isLongClickable && deskButton.isFocusable)
        assertTrue(!wallButton.isClickable && !wallButton.isLongClickable && !wallButton.isFocusable)
        put("light.desk", "off")
        put("light.wall", "off")
        idleMainLooper()
        assertEquals(0xffa9a9a9.toInt(), deskIcon.tintColor)
        assertEquals(0xffa9a9a9.toInt(), wallIcon.tintColor)
    }

    @Test
    fun anImageEntityShowsItsOwnPictureNotTheCardsImage() {
        for (type in listOf("picture-entity", "picture-glance")) {
            put("image.door", "2026-12-22T00:00:00+00:00", mapOf("access_token" to "t1"))
            val card = card("""{"type": "$type", "entity": "image.door", "image": "${png(Color.RED)}", "entities": []}""", imageProxy = true)
            idleMainLooper()
            assertEquals(type, "/api/image_proxy/image.door?token=t1&state=2026-12-22T00:00:00+00:00", card.pictureForTests)
            // A new picture keeps the token: its new state is what asks for it.
            put("image.door", "2026-12-22T01:00:00+00:00", mapOf("access_token" to "t1"))
            idleMainLooper()
            assertEquals(type, "/api/image_proxy/image.door?token=t1&state=2026-12-22T01:00:00+00:00", card.pictureForTests)
        }
    }

    @Test
    fun aCameraImageComesBeforeAnImageEntity() {
        put("image.door", "2026-12-22T00:00:00+00:00", mapOf("access_token" to "t1"))
        put("camera.back", "idle")
        val card = card("""{"type": "picture-glance", "entity": "image.door", "camera_image": "camera.back", "entities": []}""")
        assertEquals("camera.back", card.cameraForTests)
        assertNotNull(card.feedForTests)
    }

    @Test
    fun aGlanceOfAnImageEntityHaDoesntHaveShowsTheCardsImage() {
        // hui-image: `stateObj && computeDomain(...) === "image"`, else the image it was given.
        store.markSnapshot(emptySet())
        val card = card("""{"type": "picture-glance", "entity": "image.gone", "image": "${png(Color.RED)}", "entities": []}""", imageProxy = true)
        assertEquals(Color.RED, awaitColor(card))
        put("image.gone", "2026-12-22T00:00:00+00:00", mapOf("access_token" to "t1"))
        idleMainLooper()
        assertEquals("its own once HA has it", "/api/image_proxy/image.gone?token=t1&state=2026-12-22T00:00:00+00:00", card.pictureForTests)
    }

    @Test
    fun aPersonsPictureComesAfterTheCardsImage() {
        put("person.sam", "home", mapOf("entity_picture" to png(Color.GREEN)))
        assertEquals(Color.RED, awaitColor(card("""{"type": "picture-entity", "entity": "person.sam", "image": "${png(Color.RED)}"}""")))
        assertEquals(Color.GREEN, awaitColor(card("""{"type": "picture-entity", "entity": "person.sam"}""")))
    }

    // ---- state_filter (#3638)

    @Test
    fun filtersVitroCantDrawGoToTheWebCard() {
        for ((type, extra) in listOf("picture-entity" to "", "picture-glance" to ", \"entities\": []")) {
            fun with(filter: String, more: String = "") =
                reason("""{"type": "$type", "entity": "light.a", "image": "/local/a.png", "state_filter": $filter$more$extra}""")
            assertNull(with("""{"on": "brightness(110%) saturate(0.0)", "off": "none"}"""))
            assertNull(with("[]"))
            for (bad in listOf("blur(5px)", "brightness(110%) blur(5px)", "drop-shadow(2px 2px 4px black)", "url(#f)")) {
                assertNotNull("$type $bad", with("""{"on": "$bad"}"""))
            }
            // Live video is drawn through one color matrix, with no clamp between the steps.
            assertNull(with("""{"on": "grayscale(50%) brightness(80%)"}""", ", \"camera_view\": \"live\", \"camera_image\": \"camera.a\""))
            assertNotNull(with("""{"on": "brightness(200%) contrast(50%)"}""", ", \"camera_view\": \"live\", \"camera_image\": \"camera.a\""))
        }
    }

    @Test
    fun aChainOfFiltersClampsAfterEachStep() {
        put("light.a", "on")
        val card = card("""{"type": "picture-entity", "entity": "light.a", "image": "${png(Color.rgb(200, 100, 0))}", "state_filter": {"on": "brightness(200%) brightness(50%)"}}""")
        val c = awaitColor(card)
        // 200 doubles to 400, held at 255, then halves; one matrix would give 200 back.
        assertEquals(128f, Color.red(c).toFloat(), 2f)
        assertEquals(100f, Color.green(c).toFloat(), 2f)
        assertNull("the picture carries the filter, not its view", image(card).colorFilter)
    }

    @Test
    fun aFilterFollowsTheStateAndABlankOneLeavesHasGray() {
        put("light.a", "off")
        val card = card("""{"type": "picture-entity", "entity": "light.a", "image": "${png(Color.RED)}", "state_filter": {"on": "sepia(100%)", "off": null}}""")
        awaitColor(card)
        assertNotNull("off with no filter: gray", image(card).colorFilter)
        put("light.a", "idle")
        idleMainLooper()
        assertNull(image(card).colorFilter)
    }

    @Test
    fun aGlanceWithNoEntityIsFilteredAsUnavailable() {
        // hui-image reads the state of `entity` alone: a camera's own state filters nothing, and without an entity
        // the state is "unavailable", with no gray of its own.
        put("camera.back", "idle")
        val camera = card("""{"type": "picture-glance", "camera_image": "camera.back", "entities": [], "state_filter": {"idle": "sepia(100%)"}}""")
        idleMainLooper()
        assertNull(image(camera).colorFilter)
        val image = card("""{"type": "picture-glance", "image": "${png(Color.RED)}", "entities": [], "state_filter": {"unavailable": "sepia(100%)"}}""")
        awaitColor(image)
        assertNotNull(image(image).colorFilter)
    }

    // ---- the bar (#3707)

    @Test
    fun aGlancesBarIsAsTallAsWhatIsInIt() {
        put("light.a", "on")
        val dp = activity.resources.displayMetrics.density
        fun bar(more: String): Float {
            val card = card("""{"type": "picture-glance", "image": "${png(Color.RED)}", "aspect_ratio": "16:9"$more}""")
            idleMainLooper()
            card.measure(View.MeasureSpec.makeMeasureSpec((400 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            return (0 until card.childCount).map { card.getChildAt(it) }.filterIsInstance<GlanceBar>().single().measuredHeight / dp
        }
        assertEquals("a title: its 32 px line", 40f, bar(""", "title": "Front", "entities": []"""), 0.5f)
        assertEquals("icons", 48f, bar(""", "entities": ["light.a"]"""), 0.5f)
        assertEquals("both", 48f, bar(""", "title": "Front", "entities": ["light.a"]"""), 0.5f)
        assertEquals("neither: its padding", 8f, bar(""", "entities": []"""), 0.5f)
        assertEquals("a title of spaces has no line (#4293)", 8f, bar(""", "title": " ", "entities": []"""), 0.5f)
    }
}
