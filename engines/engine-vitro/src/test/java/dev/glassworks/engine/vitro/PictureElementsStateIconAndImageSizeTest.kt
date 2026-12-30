/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ImageView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.StateBadgeImage
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.PictureFallback
import dev.glassworks.engine.vitro.cards.PictureImageElement
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ImagePool
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.PhotoView
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Tests for picture-elements `state-icon` entity pictures (#4517) and `PictureImageElement` sized loading
 * (`state_image`, `image` with `entity`, `transform: scale`, state ordering, and `PhotoView`, #4500).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureElementsStateIconAndImageSizeTest {
    private val asked = CopyOnWriteArrayList<String>()
    private val files = ConcurrentHashMap<String, ByteArray>()
    private val held = ConcurrentHashMap<String, CountDownLatch>()
    private lateinit var server: HttpServer

    @Before
    fun setUp() {
        VitroImageCache.clear()
        PictureFallback.forgetForTests()
        asked.clear()
        files.clear()
        held.clear()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool()
            createContext("/") { ex ->
                val raw = ex.requestURI.rawPath + (ex.requestURI.rawQuery?.let { "?$it" } ?: "")
                asked += raw
                held[ex.requestURI.rawPath]?.await(10, TimeUnit.SECONDS)
                val body = files[raw] ?: files[ex.requestURI.rawPath]
                if (body == null) {
                    ex.sendResponseHeaders(404, -1)
                } else {
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                ex.close()
            }
            start()
        }
    }

    @After
    fun tearDown() {
        held.values.forEach { it.countDown() }
        server.stop(0)
    }

    private fun solidPng(w: Int, h: Int, color: Int): ByteArray =
        ByteArrayOutputStream().also {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(color)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()

    private fun solidJpg(w: Int, h: Int, color: Int): ByteArray =
        ByteArrayOutputStream().also {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(color)
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, it)
        }.toByteArray()

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun waitUntil(timeoutMs: Long = 10_000L, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond() && System.currentTimeMillis() < end) {
            idleMainLooper()
            Thread.sleep(10)
        }
        idleMainLooper()
        assertTrue("condition timed out after ${timeoutMs}ms", cond())
    }

    /** Waits until the loads that are running have ended and given their pictures to the main thread. */
    private fun finishRunningLoads() {
        // Each of the pool's threads takes one of these, and only once it's done with what it was loading.
        val free = CountDownLatch(ImagePool.THREADS)
        repeat(ImagePool.THREADS) {
            ImagePool.executor.execute { free.countDown(); free.await(10, TimeUnit.SECONDS) }
        }
        waitUntil { free.count == 0L }
    }

    private fun session(store: EntityStore, haVersion: String = "2026.12.2") = VitroSession(
        haBase = "http://127.0.0.1:${server.address.port}",
        store = store,
        accessToken = { "test-token" },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, done -> done(emptyMap()) },
        subscribeTemplate = { _, _ -> {} },
        haConfig = { JSONObject().put("version", haVersion) },
        callWs = { msg, done ->
            if (msg.optString("type") == "media_source/resolve_media") {
                done(true, JSONObject().put("url", "/" + msg.getString("media_content_id").substringAfterLast('/')), null)
            } else {
                done(false, null, null)
            }
        },
    )

    private fun mount(
        activity: Activity,
        store: EntityStore,
        cardJson: String,
        widthPx: Int = 1200,
        haVersion: String = "2026.12.2",
        dark: Boolean = true,
        themeVars: Map<String, String> = emptyMap(),
        theme: dev.glassworks.engine.vitro.theme.ResolvedTheme? = null,
    ): PictureElementsCardView {
        val resolved = theme ?: testTheme(dark = dark).let { it.copy(vars = it.vars + themeVars) }
        val card = PictureElementsCardView(
            testContext(activity, store, theme = resolved, session = session(store, haVersion)),
            LovelaceParser.parseCard(JSONObject(cardJson)),
        )
        activity.setContentView(card)
        card.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        idleMainLooper()
        return card
    }

    private fun drawBadge(v: View): Bitmap {
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.BLACK)
        v.draw(Canvas(bmp))
        return bmp
    }

    @Test
    fun badgePicturesFollowTheReleaseAndTheDomainThemeVariables() {
        val store = EntityStore()
        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            fun corners(version: String, vars: Map<String, String> = emptyMap()): List<Float> {
                val theme = testTheme(dark = true).let { it.copy(vars = it.vars + vars) }
                val ctx = testContext(a.get(), store, theme = theme, session = session(store, version))
                return listOf("camera.porch", "person.alex", "media_player.tv", "update.core").map {
                    StateBadgeImage.badgeCorners(ctx, it)
                }
            }
            assertEquals(listOf(3.2f, 20f, 3.2f, 0f), corners("2026.10.3"))
            assertEquals(listOf(12f, 12f, 3.2f, 0f), corners("2026.11.0"))
            val vars = mapOf(
                "state-badge-with-media-image-border-radius" to "15%",
                "ha-picture-border-radius" to "9px",
                "ha-border-radius-square" to "1px",
            )
            assertEquals(listOf(6f, 20f, 6f, 1f), corners("2026.10.3", vars))
            assertEquals(listOf(9f, 9f, 6f, 1f), corners("2026.11.0", vars))
            val override = vars + ("state-badge-with-image-border-radius" to "25%")
            assertEquals(listOf(6f, 10f, 6f, 1f), corners("2026.10.3", override))
            assertEquals(listOf(10f, 10f, 6f, 1f), corners("2026.12.2", override))
        }
    }

    @Test
    fun stateIconDrawsEntityPictureWithDomainCornersOverrideCameraAndUnavailable() {
        files["/bg.png"] = solidPng(40, 20, Color.DKGRAY)
        files["/person.png"] = solidPng(80, 80, Color.GREEN)
        files["/media.png"] = solidPng(80, 80, Color.BLUE)
        files["/api/brands/integration/demo/dark_icon.png"] = solidPng(80, 80, Color.MAGENTA)
        files["/api/camera_proxy/camera.porch?token=t1&width=80&height=80"] = solidPng(80, 80, Color.CYAN)
        files["/unavail.png"] = solidPng(80, 80, Color.YELLOW)

        val store = EntityStore().apply {
            putLocal(EntityState("person.alex", "home", mapOf("entity_picture" to "/person.png", "friendly_name" to "Alex")))
            putLocal(EntityState("media_player.tv", "playing", mapOf("entity_picture" to "/media.png", "friendly_name" to "TV")))
            putLocal(EntityState("update.core", "on", mapOf("entity_picture" to "/api/brands/integration/demo/icon.png", "friendly_name" to "Core")))
            putLocal(EntityState("camera.porch", "idle", mapOf("entity_picture" to "/api/camera_proxy/camera.porch?token=t1", "friendly_name" to "Porch")))
            putLocal(EntityState("person.away", "unavailable", mapOf("entity_picture_local" to "/unavail.png", "friendly_name" to "Away")))
            putLocal(EntityState("person.no_pic", "unavailable", mapOf("friendly_name" to "NoPic")))
        }

        val cardJson = """{
            "type": "picture-elements",
            "image": "/bg.png",
            "aspect_ratio": "2:1",
            "elements": [
                {"type": "state-icon", "entity": "person.alex", "style": {"left": "12%", "top": "50%"}},
                {"type": "state-icon", "entity": "media_player.tv", "style": {"left": "28%", "top": "50%"}},
                {"type": "state-icon", "entity": "update.core", "style": {"left": "44%", "top": "50%"}},
                {"type": "state-icon", "entity": "person.alex", "icon": "mdi:account", "style": {"left": "60%", "top": "50%"}},
                {"type": "state-icon", "entity": "camera.porch", "style": {"left": "76%", "top": "50%"}},
                {"type": "state-icon", "entity": "person.away", "style": {"left": "88%", "top": "50%"}},
                {"type": "state-icon", "entity": "person.no_pic", "style": {"left": "95%", "top": "50%"}}
            ]
        }"""

        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            val card = mount(a.get(), store, cardJson, widthPx = 800, haVersion = "2026.12.2", dark = true)
            val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
            val badges = (1..7).map { floor.getChildAt(it) as ViewGroup }
            val icons = badges.map { all(it).filterIsInstance<MdiIconView>().single() }

            waitUntil {
                icons[0].visibility == View.INVISIBLE &&
                    icons[1].visibility == View.INVISIBLE &&
                    icons[2].visibility == View.INVISIBLE &&
                    icons[4].visibility == View.INVISIBLE &&
                    icons[5].visibility == View.INVISIBLE
            }

            // Override icon never hides its icon and never switches to picture.
            assertEquals("icon override keeps icon visible", View.VISIBLE, icons[3].visibility)
            // Unavailable without entity_picture keeps icon visible.
            assertEquals("unavailable entity without picture keeps icon visible", View.VISIBLE, icons[6].visibility)
            // Camera appends &width=80&height=80 (state-badge.ts cameraUrlWithWidthHeight).
            assertTrue("camera requests 80x80 thumbnail: $asked", asked.any { it == "/api/camera_proxy/camera.porch?token=t1&width=80&height=80" })
            // Update uses darkBrandUrl in dark mode.
            assertTrue("update brand uses dark variant in dark mode: $asked", asked.any { it == "/api/brands/integration/demo/dark_icon.png" })

            // Picture badge is an empty `inline-flex` in hui-state-icon-element's 14 px / 1.6 strut -> taller than 40 px
            // (so translate(-50%, -50%) places the 40x40 picture ~3.3 CSS px higher), while icon override stays 40x40.
            card.measure(MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            assertTrue("picture state-icon host includes 14px/1.6 strut descent (height=${badges[0].height} > 40)", badges[0].height > 40)
            assertEquals("icon override state-icon host stays 40px tall", 40, badges[3].height)

            // Verify corner shapes on 40x40 badges (mdpi -> 1px = 1dp):
            // person (2026.12 -> 12 px radius): corner (1,1) is outside radius (black), (4,4) is inside (green) -> wait:
            // circle centered at (12,12) r=12: distance from (3,3) is sqrt(81+81)=12.7 > 12 (outside!), (5,5) is sqrt(49+49)=9.9 < 12 (inside!).
            val personBmp = drawBadge(badges[0])
            assertEquals("person badge draws green center", Color.GREEN, personBmp.getPixel(20, 20))
            assertEquals("person badge (12 px radius) clips corner (2,2)", Color.BLACK, personBmp.getPixel(2, 2))
            assertEquals("person badge (12 px radius) fills (5,5)", Color.GREEN, personBmp.getPixel(5, 5))

            // media_player (8% -> 3.2 px radius): corner (0,0) is clipped (only faint AA blue < 32), (2,2) is solid blue.
            val mediaBmp = drawBadge(badges[1])
            assertEquals("media_player badge draws blue center", Color.BLUE, mediaBmp.getPixel(20, 20))
            assertTrue("media_player badge (3.2 px radius) clips (0,0)", Color.blue(mediaBmp.getPixel(0, 0)) < 32)
            assertEquals("media_player badge (3.2 px radius) fills (2,2)", Color.BLUE, mediaBmp.getPixel(2, 2))

            // update (0 px square): even corner (0,0) is filled!
            val updateBmp = drawBadge(badges[2])
            assertEquals("update badge draws magenta center", Color.MAGENTA, updateBmp.getPixel(20, 20))
            assertEquals("update badge is square (0,0 filled)", Color.MAGENTA, updateBmp.getPixel(0, 0))

            assertEquals("camera uses picture corners from 2026.11", Color.BLACK, drawBadge(badges[4]).getPixel(2, 2))

            // unavailable with entity_picture_local still shows yellow picture.
            assertEquals("unavailable entity with entity_picture_local still shows picture", Color.YELLOW, drawBadge(badges[5]).getPixel(20, 20))

            // Clearing entity_picture restores the icon immediately.
            store.putLocal(EntityState("media_player.tv", "idle", mapOf("friendly_name" to "TV")))
            waitUntil { icons[1].visibility == View.VISIBLE }
            assertEquals("clearing entity_picture removes drawn picture", Color.BLACK, drawBadge(badges[1]).getPixel(20, 20))

            // Removing entity shows missing warning icon and clears previous picture.
            store.applyCompressedEvent(JSONObject().put("r", org.json.JSONArray().put("person.alex")))
            waitUntil { icons[0].visibility == View.VISIBLE }
        }

        // Pre-2026.11 (HA 2026.10): person picture badge uses 50% circle (20 px radius -> (5,5) is outside circle: dist to (20,20) = 21.2 > 20).
        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            store.putLocal(EntityState("person.alex", "home", mapOf("entity_picture" to "/person.png", "friendly_name" to "Alex")))
            val card = mount(a.get(), store, cardJson, widthPx = 800, haVersion = "2026.10.3")
            val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
            val badge = floor.getChildAt(1) as ViewGroup
            val camera = floor.getChildAt(5) as ViewGroup
            val icons = listOf(badge, camera).map { all(it).filterIsInstance<MdiIconView>().single() }
            waitUntil { icons.all { it.visibility == View.INVISIBLE } }
            assertEquals("camera has 8% media corners in 2026.10", Color.CYAN, drawBadge(camera).getPixel(2, 2))
            val circleBmp = drawBadge(badge)
            assertEquals("HA 2026.10 person badge is circular (center green)", Color.GREEN, circleBmp.getPixel(20, 20))
            assertEquals("HA 2026.10 person badge clips (4,4) outside 20px circle", Color.BLACK, circleBmp.getPixel(4, 4))
            assertTrue("HA 2026.10 person badge clips (5,5) outside 20px circle (unlike 2026.12 12px squircle)", Color.green(circleBmp.getPixel(5, 5)) < 32)
        }
    }

    @Test
    fun imageElementStateImageLoadsSharpByWidthOrdersStatesAndCountsTransformScale() {
        files["/bg.png"] = solidPng(40, 20, Color.DKGRAY)
        files["/wide.jpg"] = solidJpg(1920, 1080, Color.RED)
        files["/tall.jpg"] = solidJpg(1080, 1920, Color.BLUE)
        files["/scaled.jpg"] = solidJpg(1920, 1080, Color.GREEN)

        val store = EntityStore().apply {
            putLocal(EntityState("light.room", "tall", mapOf("friendly_name" to "Room")))
        }

        val cardJson = """{
            "type": "picture-elements",
            "image": "/bg.png",
            "aspect_ratio": "2:1",
            "elements": [
                {
                    "type": "image",
                    "entity": "light.room",
                    "state_image": {"tall": "/tall.jpg", "wide": "/wide.jpg", "missing": "/gone.jpg"},
                    "style": {"left": "50%", "top": "50%", "width": "1000px"}
                },
                {
                    "type": "image",
                    "image": "/scaled.jpg",
                    "style": {"left": "50%", "top": "50%", "width": "450px", "transform": "translate(-50%, -50%) scale(2)"}
                }
            ]
        }"""

        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            val card = mount(a.get(), store, cardJson, widthPx = 1200)
            val imgs = all(card).filterIsInstance<PictureImageElement>()
            assertEquals(2, imgs.size)
            val stateEl = imgs[0]
            val scaledEl = imgs[1]
            val stateIv = all(stateEl).filterIsInstance<ImageView>().first()
            val scaledIv = all(scaledEl).filterIsInstance<ImageView>().first()
            assertTrue("PictureImageElement uses PhotoView", stateIv is PhotoView)
            assertTrue("scaled PictureImageElement uses PhotoView", scaledIv is PhotoView)

            fun shownBmp(iv: ImageView): Bitmap? = (iv.drawable as? BitmapDrawable)?.bitmap

            // 1. Tall photo (1080x1920) at width 1000 px: height=0 -> scale = 1000/1080, longSide = 1920 * 1000/1080 = 1778 -> capped at displayLongerPx (1440).
            // 2. Scaled photo (1920x1080) at width 450 px * scale(2) = 900 px -> longSide = 960 px (sharp > 720, not blurry 512!).
            waitUntil {
                val b0 = shownBmp(stateIv)
                val b1 = shownBmp(scaledIv)
                b0 != null && maxOf(b0.width, b0.height) > 720 && b1 != null && maxOf(b1.width, b1.height) >= 900
            }
            val scaledBmp = shownBmp(scaledIv)!!
            assertEquals("transform: scale(2) counts into PictureBox (450*2=900 -> step 960)", 960, maxOf(scaledBmp.width, scaledBmp.height))

            // 3. Switch from tall -> wide: without aspect_ratio, PictureBox passes height=0 so wide (1920x1080) is read by
            // width (1000 -> step 1024), NOT inflated to 1440 from the previous tall image's height!
            val wideHold = CountDownLatch(1)
            held["/wide.jpg"] = wideHold
            fun isBlue(bmp: Bitmap?) = bmp != null && Color.blue(bmp.getPixel(0, 0)) > 200 && Color.red(bmp.getPixel(0, 0)) < 50
            fun isRed(bmp: Bitmap?) = bmp != null && Color.red(bmp.getPixel(0, 0)) > 200 && Color.blue(bmp.getPixel(0, 0)) < 50
            store.putLocal(EntityState("light.room", "wide", mapOf("friendly_name" to "Room")))
            waitUntil { "/wide.jpg" in asked }
            // By its color: a flat picture's 16-bit copy, of the same size, can take its bitmap's place at any moment.
            assertTrue("previous tall picture stays on screen until wide loads", isBlue(shownBmp(stateIv)))

            // 4. Switch tall -> wide -> tall BEFORE wide arrives: must cancel wide and keep/resume tall!
            store.putLocal(EntityState("light.room", "tall", mapOf("friendly_name" to "Room")))
            wideHold.countDown()
            held.remove("/wide.jpg")
            waitUntil { isBlue(shownBmp(stateIv)) }
            // Even after wide finishes downloading, its late result must NOT replace tall.
            finishRunningLoads()
            assertTrue("late wide picture does not overwrite restored tall state", isBlue(shownBmp(stateIv)))

            // Now actually switch to wide and verify its decoded size is by width (1024), not inflated by tall's old height!
            store.putLocal(EntityState("light.room", "wide", mapOf("friendly_name" to "Room")))
            waitUntil { isRed(shownBmp(stateIv)) }
            val wideBmp = shownBmp(stateIv)!!
            assertEquals("wide state_image after tall is read by width (1000 -> 1024), not old tall height", 1024, maxOf(wideBmp.width, wideBmp.height))

            // 5. Missing/refused state_image shows broken box, and switching back to wide recovers cleanly.
            store.putLocal(EntityState("light.room", "missing", mapOf("friendly_name" to "Room")))
            waitUntil { shownBmp(stateIv) == null }
            store.putLocal(EntityState("light.room", "wide", mapOf("friendly_name" to "Room")))
            waitUntil { isRed(shownBmp(stateIv)) }

            // 6. State with no image clears shown bitmap cleanly.
            store.putLocal(EntityState("light.room", "unlisted", mapOf("friendly_name" to "Room")))
            waitUntil { shownBmp(stateIv) == null }
        }

        // Also check `image` with `entity` (media-source:// + aspect_ratio CENTER_CROP box) reads sharp at displayed size.
        files["/cover.jpg"] = solidJpg(1920, 1080, Color.GREEN)
        val mediaStore = EntityStore().apply {
            putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp")))
        }
        val mediaJson = """{
            "type": "picture-elements",
            "image": "/bg.png",
            "aspect_ratio": "2:1",
            "elements": [
                {
                    "type": "image",
                    "entity": "light.lamp",
                    "image": "media-source://media_source/local/cover.jpg",
                    "aspect_ratio": "1:1",
                    "style": {"left": "50%", "top": "50%", "width": "600px"}
                }
            ]
        }"""
        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            val card = mount(a.get(), mediaStore, mediaJson, widthPx = 1200)
            val el = all(card).filterIsInstance<PictureImageElement>().single()
            val iv = all(el).filterIsInstance<ImageView>().first()
            waitUntil {
                val b = (iv.drawable as? BitmapDrawable)?.bitmap
                b != null && maxOf(b.width, b.height) > 720
            }
            val b = (iv.drawable as BitmapDrawable).bitmap
            // 1920x1080 covering a 600x600 square: scale = 600/1080 = 0.5556 -> longSide = 1920 * 0.5556 = 1067 -> step 1088.
            assertEquals("aspect_ratio CENTER_CROP cover box reads sharp (1088), not width-only 640", 1088, maxOf(b.width, b.height))
        }
    }

    @Test
    fun pictureElementsClipsFloorplanInsideBorderAtRoundedCorners() {
        // #4570: `ha-card` has `overflow: hidden`, so the border runs all the way around rounded corners instead of
        // being covered by the opaque floorplan image. Use the issue's Outline theme (20px radius, 1px bright border).
        files["/dark.png"] = solidPng(200, 100, Color.rgb(0, 0, 0))
        val catalog = dev.glassworks.engine.vitro.theme.ThemeCatalog.parse(
            JSONObject(
                """{"default_theme":"Outline","themes":{"Outline":{
                    "ha-card-background":"#101010",
                    "ha-card-border-width":"1px",
                    "ha-card-border-color":"#ffffff",
                    "ha-card-border-radius":"20px"
                }}}""",
            ),
        )
        val outlineTheme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(catalog, dark = true, "Outline")
        val store = EntityStore()
        fun checkCard(tag: String, titleJson: String, fixedHeightPx: Int? = null, expectFloorBottomSquare: Boolean = false, style: String? = null) {
            Robolectric.buildActivity(Activity::class.java).setup().use { a ->
                val card = PictureElementsCardView(
                    testContext(a.get(), store, theme = outlineTheme, session = session(store)),
                    LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements",$titleJson"image":"/dark.png","aspect_ratio":"2:1","elements":[]}""")),
                )
                if (style != null) {
                    card.applyStyleCss("ha-card { $style }")
                    assertEquals("padding starts inside the border", 3, card.paddingTop)
                    assertEquals(if ("border-left" in style) 5 else 3, card.paddingLeft)
                }
                a.get().setContentView(card, ViewGroup.LayoutParams(200, fixedHeightPx ?: ViewGroup.LayoutParams.WRAP_CONTENT))
                val hSpec = if (fixedHeightPx != null) {
                    MeasureSpec.makeMeasureSpec(fixedHeightPx, MeasureSpec.EXACTLY)
                } else {
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                }
                fun layoutCardNow() {
                    card.measure(MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY), hSpec)
                    card.layout(0, 0, card.measuredWidth, card.measuredHeight)
                }
                layoutCardNow()
                val bgIv = all(card).filterIsInstance<ImageView>().first()
                waitUntil { bgIv.drawable is BitmapDrawable }
                layoutCardNow()
                val bmp = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.rgb(0, 0, 0))
                card.draw(Canvas(bmp))
                // Top-left 20px corner at 45°: outer arc passes through (20 - 20/sqrt(2), 20 - 20/sqrt(2)) ≈ (5.86, 5.86).
                // Bottom-left 20px corner at 45°: (5.86, h - 5.86). With the inner clip, the white 1px border ring stays
                // bright (> 120) on BOTH top and bottom corners instead of being overwritten by black /dark.png!
                fun maxLumaAround(cx: Int, cy: Int): Int {
                    var best = 0
                    for (dy in -1..1) for (dx in -1..1) {
                        val c = bmp.getPixel(cx + dx, cy + dy)
                        best = maxOf(best, Color.red(c))
                    }
                    return best
                }
                assertTrue("$tag top-left rounded corner keeps bright border", maxLumaAround(6, 6) > 120)
                assertTrue("$tag bottom-left rounded corner keeps bright border", maxLumaAround(6, card.height - 7) > 120)
                // And inside the floorplan body, the black picture itself is drawn (not white).
                val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" }
                val floorTopInCard = card.paddingTop + if (titleJson.isNotEmpty()) floor.top else 0
                val midColor = bmp.getPixel(card.width / 2, floorTopInCard + minOf(floor.height, card.height - floorTopInCard - 2) / 2)
                assertEquals("$tag floorplan interior draws dark picture", Color.rgb(0, 0, 0), midColor)
                if (expectFloorBottomSquare) {
                    // When the card is taller than the floorplan, the image's bottom corners in the middle of the card
                    // must stay square (black picture, not rounded away to show the #101010 card background).
                    assertEquals("$tag tall card keeps floorplan bottom-left square", Color.rgb(0, 0, 0), bmp.getPixel(2, floorTopInCard + floor.height - 2))
                }
            }
        }
        checkCard("untitled", "")
        checkCard("padding", "", style = "padding: 2px;")
        checkCard("uneven", "", style = "padding: 2px; border-left: 3px solid #fff;")
        checkCard("titled", """"title": "Outline", """)
        checkCard("short-fixed", "", fixedHeightPx = 70)
        checkCard("tall-fixed", "", fixedHeightPx = 160, expectFloorBottomSquare = true)
    }
}
