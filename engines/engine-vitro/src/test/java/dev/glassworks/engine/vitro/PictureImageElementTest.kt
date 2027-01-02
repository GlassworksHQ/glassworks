/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.AnimatedWebp
import dev.glassworks.engine.vitro.ui.DashboardCamera
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * HA's picture-elements `image` element (`hui-image-element` + `hui-image`, #3333): static image, `state_image`,
 * `dark_mode_image`, `image_entity` / `image.*` entity, `camera_image`, `filter` / `dark_mode_filter` / `state_filter`,
 * default off `grayscale(100%)`, `aspect_ratio` center-crop vs `style.height` top-clip on `.clickable`, and actions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureImageElementTest {
    @get:Rule val pictures = PictureLoads(awaitPictures = true)

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp get() = activity.resources.displayMetrics.density

    private fun pngDataUri(w: Int, h: Int, color: Int): String {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun reason(element: String) = WebFallback.cardReason(LovelaceParser.parseCard(JSONObject(
        """{"type": "picture-elements", "image": "/x.png", "elements": [$element]}""")))

    private fun buildCard(
        elements: String,
        dark: Boolean = true,
        openMoreInfo: (String) -> Unit = {},
        haVersion: String = "2026.12.2",
        widthDp: Int = 400,
        callWs: (JSONObject, (Boolean, Any?, JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
        callService: (String, String, JSONObject?, JSONObject?) -> Unit = { _, _, _, _ -> },
        showToast: (dev.glassworks.engine.vitro.ui.HaToast) -> Unit = {},
        awaitLoads: Boolean = true,
    ): PictureElementsCardView {
        val bg = pngDataUri(widthDp, 200, Color.DKGRAY)
        val session = testSession(
            store = store,
            openMoreInfo = openMoreInfo,
            haConfig = { JSONObject().put("version", haVersion) },
            callWs = callWs,
            callService = callService,
            showToast = showToast,
        )
        val ctx = testContext(activity, store, theme = testTheme(dark), session = session)
        val card = PictureElementsCardView(
            ctx,
            LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "$bg", "elements": [$elements]}""")),
        )
        activity.setContentView(card)
        card.measure(
            View.MeasureSpec.makeMeasureSpec((widthDp * dp).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        if (awaitLoads) {
            val deadline = System.nanoTime() + 2_000_000_000L
            while (System.nanoTime() < deadline) {
                idleMainLooper()
                val pending = all(card).filterIsInstance<ImageView>().any { it.visibility == View.VISIBLE && it.drawable == null }
                if (!pending) break
                Thread.sleep(5)
            }
        }
        idleMainLooper()
        card.measure(
            View.MeasureSpec.makeMeasureSpec((widthDp * dp).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return card
    }

    @Test
    fun imageElementCompatClaimsSupportedOptionsAndRejectsUnsupportedOnes() {
        assertNull(reason("""{"type": "image", "image": "/local/a.png", "style": {"left": "50%", "top": "50%", "width": "100%"}}"""))
        assertNull(reason("""{"type": "image", "entity": "light.a", "image": "/local/off.png", "state_image": {"on": "/local/on.png"}, "dark_mode_image": "/local/dark.png", "filter": "sepia(80%) brightness(1.1)", "dark_mode_filter": "contrast(90%)", "state_filter": {"off": "none", "on": "saturate(1.2) hue-rotate(-30deg)"}, "aspect_ratio": "16:9", "title": "Kitchen", "tap_action": {"action": "toggle"}, "style": {"left": "25%", "top": "40%", "width": "80px", "height": "40px", "opacity": 0.9, "transform": "translate(-50%, -50%) rotate(15deg)"}}"""))
        assertNull(reason("""{"type": "image", "image_entity": "image.cam", "style": {"left": "50%", "top": "50%", "width": "50%"}}"""))
        assertNull(reason("""{"type": "image", "camera_image": "camera.porch", "camera_view": "live", "style": {"left": "50%", "top": "50%", "width": "50%"}}"""))
        assertNull(reason("""{"type": "image", "camera_image": "camera.porch", "camera_view": "live", "filter": "grayscale(100%) brightness(0.8)", "style": {"left": "50%", "top": "50%", "width": "50%"}}"""))
        assertNull(reason("""{"type": "image", "camera_image": "camera.porch", "camera_view": "auto", "filter": "brightness(2) brightness(0.5)", "style": {"left": "50%", "top": "50%", "width": "50%"}}"""))
        assertNull(reason("""{"type": "image", "image": "media-source://media_source/local/a.png"}"""))
        assertNull(reason("""{"type": "image", "image": "/local/a.png", "state_image": {"on": "media-source://media_source/local/b.png"}}"""))
        assertNull(reason("""{"type": "image", "image": "/local/a.png", "dark_mode_image": "media-source://media_source/local/d.png"}"""))
        // Unsupported CSS filters, clipping filters on live video, and unsupported image URLs must fall back.
        for (bad in listOf(
            """{"type": "image", "image": "/local/a.png", "filter": "blur(4px)"}""",
            """{"type": "image", "image": "/local/a.png", "dark_mode_filter": "drop-shadow(2px 2px 4px black)"}""",
            """{"type": "image", "image": "/local/a.png", "state_filter": {"on": "url(#f)"}}""",
            """{"type": "image", "camera_image": "camera.porch", "camera_view": "live", "filter": "brightness(2) brightness(0.5)"}""",
            """{"type": "image", "camera_image": "camera.porch", "camera_view": "live", "state_filter": {"idle": "sepia(80%)"}}""",
            """{"type": "image", "image": {}}""",
            """{"type": "image", "image": {"media_content_id": "data:image/bmp;base64,Qk0="}}""",
            """{"type": "image", "image_entity": "sensor.not_an_image"}""",
            """{"type": "image", "camera_image": "light.not_a_camera"}""",
            """{"type": "image", "camera_image": "camera.porch", "camera_view": "bogus"}""",
        )) assertNotNull(bad, reason(bad))
    }

    @Test
    fun staticImageSizesByWidthAspectRatioAndClipsFromTopOnlyWhenClickable() {
        val wide = pngDataUri(64, 32, Color.RED)
        val sq = pngDataUri(48, 48, Color.GREEN)
        val card = buildCard(
            """
            {"type": "image", "image": "$wide", "style": {"left": "25%", "top": "25%", "width": "25%"}},
            {"type": "image", "image": "$sq", "style": {"left": "60%", "top": "25%", "width": "64px", "height": "32px"}},
            {"type": "image", "image": "$sq", "tap_action": {"action": "none"}, "style": {"left": "80%", "top": "25%", "width": "64px", "height": "32px"}},
            {"type": "image", "image": "$sq", "aspect_ratio": "2:1", "style": {"left": "50%", "top": "75%", "width": "80px"}}
            """,
        )
        // Child 0 of FloorplanLayout is the floorplan background ImageView; overlays follow.
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        assertEquals(5, floor.childCount)

        val el0 = floor.getChildAt(1) as ViewGroup
        val img0 = all(el0).filterIsInstance<ImageView>().single()
        assertEquals("25% of 400px card = 100px", (100 * dp).toInt(), el0.width)
        assertEquals("64x32 natural aspect -> 50px tall", (50 * dp).toInt(), el0.height)
        assertEquals(ImageView.ScaleType.FIT_XY, img0.scaleType)

        // Clickable (default tap_action: more-info) clips at host height 32px while inner 48x48 stays 64x64 at top=0.
        val el1 = floor.getChildAt(2) as ViewGroup
        val img1 = all(el1).filterIsInstance<ImageView>().single()
        assertEquals((64 * dp).toInt(), el1.width)
        assertEquals((32 * dp).toInt(), el1.height)
        assertTrue("clickable host clips overflowing image", el1.clipChildren)
        assertEquals("inner image stays natural 64x64", (64 * dp).toInt(), img1.height)
        assertEquals("inner image is anchored at TOP (clips from top)", 0, img1.top)

        // tap_action: none has no .clickable -> overflow: visible (not clipped).
        val el2 = floor.getChildAt(3) as ViewGroup
        assertEquals((64 * dp).toInt(), el2.width)
        assertEquals((32 * dp).toInt(), el2.height)
        assertFalse("non-clickable host does not clip", el2.clipChildren)

        // aspect_ratio: 2:1 uses CENTER_CROP in an 80x40 box.
        val el3 = floor.getChildAt(4) as ViewGroup
        val img3 = all(el3).filterIsInstance<ImageView>().single()
        assertEquals((80 * dp).toInt(), el3.width)
        assertEquals((40 * dp).toInt(), el3.height)
        assertEquals((40 * dp).toInt(), img3.height)
        assertEquals(ImageView.ScaleType.CENTER_CROP, img3.scaleType)

        // Render onto a Canvas to verify actual pixel clipping: el1 (clickable) clips below its 32px height while
        // el2 (tap_action: none) overflows unclipped over the dark-gray floorplan background.
        val out = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(out))
        val insideY = el1.top + (16 * dp).toInt()
        val overflowY = el1.top + (48 * dp).toInt()
        assertEquals("clickable image paints inside host height", Color.GREEN, out.getPixel(el1.left + el1.width / 2, insideY))
        assertEquals("clickable image clips below host height", Color.DKGRAY, out.getPixel(el1.left + el1.width / 2, overflowY))
        assertEquals("non-clickable image paints inside host height", Color.GREEN, out.getPixel(el2.left + el2.width / 2, insideY))
        assertEquals("non-clickable image overflows below host height", Color.GREEN, out.getPixel(el2.left + el2.width / 2, overflowY))
    }

    @Test
    fun stateImageSwitchesWithStateAndAppliesDefaultGrayscaleOnlyOnFallback() {
        val red = pngDataUri(16, 16, Color.RED)
        val green = pngDataUri(16, 16, Color.GREEN)
        val blue = pngDataUri(16, 16, Color.BLUE)
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        store.putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "B")))
        val card = buildCard(
            """
            {"type": "image", "entity": "light.a", "image": "$red", "state_image": {"on": "$green"}, "style": {"left": "30%", "top": "50%", "width": "40px"}},
            {"type": "image", "entity": "light.b", "image": "$red", "state_image": {"on": "$green", "off": "$blue"}, "style": {"left": "70%", "top": "50%", "width": "40px"}}
            """,
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val imgA = all(floor.getChildAt(1)).filterIsInstance<ImageView>().single()
        val imgB = all(floor.getChildAt(2)).filterIsInstance<ImageView>().single()

        assertEquals("light.a on -> green state_image", Color.GREEN, (imgA.drawable as BitmapDrawable).bitmap.getPixel(0, 0))
        assertNull("light.a on -> no filter", imgA.colorFilter)
        assertEquals("light.b off -> blue state_image", Color.BLUE, (imgB.drawable as BitmapDrawable).bitmap.getPixel(0, 0))
        assertNull("light.b off with matched state_image -> no default grayscale", imgB.colorFilter)

        // Turning light.a off falls back to `image` (red) AND applies default grayscale(100%).
        store.putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "A")))
        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline) {
            idleMainLooper()
            if ((imgA.drawable as? BitmapDrawable)?.bitmap?.getPixel(0, 0) == Color.RED) break
            Thread.sleep(5)
        }
        assertEquals("light.a off -> fallback red image", Color.RED, (imgA.drawable as BitmapDrawable).bitmap.getPixel(0, 0))
        assertNotNull("light.a off on fallback -> default grayscale(100%)", imgA.colorFilter)
    }

    @Test
    fun darkModeImageAndFiltersFollowHuiImagePrecedence() {
        val lightPng = pngDataUri(16, 16, Color.YELLOW)
        val darkPng = pngDataUri(16, 16, Color.CYAN)
        store.putLocal(EntityState("light.off", "off", mapOf("friendly_name" to "Off")))
        val darkCard = buildCard(
            """
            {"type": "image", "image": "$lightPng", "dark_mode_image": "$darkPng", "dark_mode_filter": "brightness(0.8)", "style": {"left": "30%", "top": "50%", "width": "40px"}},
            {"type": "image", "entity": "light.off", "image": "$lightPng", "state_filter": {"off": "none"}, "style": {"left": "70%", "top": "50%", "width": "40px"}}
            """,
            dark = true,
        )
        val darkFloor = all(darkCard).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val darkImg = all(darkFloor.getChildAt(1)).filterIsInstance<ImageView>().single()
        val noneFilterImg = all(darkFloor.getChildAt(2)).filterIsInstance<ImageView>().single()
        assertEquals("dark mode uses dark_mode_image", Color.CYAN, (darkImg.drawable as BitmapDrawable).bitmap.getPixel(0, 0))
        assertNotNull("dark mode applies dark_mode_filter", darkImg.colorFilter)
        assertNull("state_filter: none cancels default off grayscale", noneFilterImg.colorFilter)

        val lightCard = buildCard(
            """{"type": "image", "image": "$lightPng", "dark_mode_image": "$darkPng", "dark_mode_filter": "brightness(0.8)", "style": {"left": "30%", "top": "50%", "width": "40px"}}""",
            dark = false,
        )
        val lightFloor = all(lightCard).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val lightImg = all(lightFloor.getChildAt(1)).filterIsInstance<ImageView>().single()
        assertEquals("light mode uses image", Color.YELLOW, (lightImg.drawable as BitmapDrawable).bitmap.getPixel(0, 0))
        assertNull("light mode ignores dark_mode_filter", lightImg.colorFilter)
    }

    @Test
    fun cameraImageShowsUnavailablePlaceholderAndTapPerformsAction() {
        val red = pngDataUri(16, 16, Color.RED)
        store.putLocal(EntityState("camera.porch", "unavailable", mapOf("friendly_name" to "Porch")))
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        val opened = mutableListOf<String>()
        val card = buildCard(
            """
            {"type": "image", "camera_image": "camera.porch", "style": {"left": "30%", "top": "50%", "width": "80px"}},
            {"type": "image", "entity": "light.a", "image": "$red", "style": {"left": "70%", "top": "50%", "width": "40px"}}
            """,
            openMoreInfo = { opened += it },
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val camEl = floor.getChildAt(1)
        val icon = all(camEl).filterIsInstance<MdiIconView>().singleOrNull { it.visibility == View.VISIBLE }
        assertNotNull("unavailable camera shows cameraPlaceholder icon", icon)

        val tapEl = floor.getChildAt(2)
        assertTrue(tapEl.performClick())
        assertEquals(listOf("light.a"), opened)
    }

    @Test
    fun cameraAndImageEntityFallbackActionsWorkForMoreInfoOnlyNotToggle() {
        store.putLocal(EntityState("camera.porch", "idle", mapOf("friendly_name" to "Porch")))
        store.putLocal(EntityState("image.front", "2026-01-01", mapOf("friendly_name" to "Front")))
        val opened = mutableListOf<String>()
        val services = mutableListOf<String>()
        val toasts = mutableListOf<String>()
        val card = buildCard(
            """
            {"type": "image", "camera_image": "camera.porch", "style": {"left": "15%", "top": "50%", "width": "60px"}},
            {"type": "image", "image_entity": "image.front", "style": {"left": "35%", "top": "50%", "width": "60px"}},
            {"type": "image", "camera_image": "camera.porch", "tap_action": {"action": "more-info", "entity": "light.tap_override"}, "hold_action": {"action": "more-info", "entity": "light.hold_override"}, "style": {"left": "55%", "top": "50%", "width": "60px"}},
            {"type": "image", "camera_image": "camera.porch", "tap_action": {"action": "toggle"}, "style": {"left": "75%", "top": "50%", "width": "60px"}},
            {"type": "image", "image_entity": "image.front", "tap_action": {"action": "toggle"}, "style": {"left": "90%", "top": "50%", "width": "60px"}}
            """,
            openMoreInfo = { opened += it },
            callService = { domain, service, _, _ -> services += "$domain.$service" },
            showToast = { toasts += it.message },
            awaitLoads = false,
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        floor.getChildAt(1).performClick()
        floor.getChildAt(1).performLongClick()
        floor.getChildAt(2).performClick()
        floor.getChildAt(2).performLongClick()
        floor.getChildAt(3).performClick()
        floor.getChildAt(3).performLongClick()
        assertEquals(
            listOf("camera.porch", "camera.porch", "image.front", "image.front", "light.tap_override", "light.hold_override"),
            opened,
        )
        // Toggle with only camera_image or image_entity must NOT fall back to them: show no-entity toast, zero service calls.
        floor.getChildAt(4).performClick()
        floor.getChildAt(5).performClick()
        assertEquals("toggle without entity makes no service call", emptyList<String>(), services)
        assertEquals("toggle without entity shows toast for both elements", 2, toasts.size)
    }

    @Test
    fun naturalSizeWithoutWidthUsesFileDimensionsForSvgAndLargeBitmaps() {
        val svg24 = "data:image/svg+xml;base64," + Base64.encodeToString(
            """<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24"><rect width="24" height="24" fill="#ffaa00"/></svg>""".toByteArray(),
            Base64.NO_WRAP,
        )
        val svgViewBoxOnly = "data:image/svg+xml;base64," + Base64.encodeToString(
            """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 20"><rect width="40" height="20" fill="#00aaff"/></svg>""".toByteArray(),
            Base64.NO_WRAP,
        )
        val largePng = pngDataUri(800, 400, Color.GREEN)
        val card = buildCard(
            """
            {"type": "image", "image": "$svg24", "style": {"left": "0%", "top": "10%", "transform": "none"}},
            {"type": "image", "image": "$largePng", "style": {"left": "0%", "top": "30%", "transform": "none"}},
            {"type": "image", "image": "$svgViewBoxOnly", "style": {"left": "0%", "top": "50%", "transform": "none"}}
            """,
            widthDp = 480,
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val elSvg24 = floor.getChildAt(1)
        val elLarge = floor.getChildAt(2)
        val elSvgVb = floor.getChildAt(3)
        assertEquals("24x24 SVG uses intrinsic 24px width, not 720px rasterized width", (24 * dp).toInt(), elSvg24.width)
        assertEquals("24x24 SVG uses intrinsic 24px height", (24 * dp).toInt(), elSvg24.height)
        assertEquals("800x400 PNG on 480px card fills floorplan (${floor.width}px), not halved 400px", floor.width, elLarge.width)
        assertEquals("viewBox-only 40x20 SVG uses CSS 300px default width", (300 * dp).toInt(), elSvgVb.width)
        assertEquals("viewBox-only 40x20 SVG uses 150px height", (150 * dp).toInt(), elSvgVb.height)
    }

    @Test
    fun aspectRatioWithoutWidthCollapsesToZero() {
        val sq = pngDataUri(48, 48, Color.RED)
        val card = buildCard(
            """{"type": "image", "image": "$sq", "aspect_ratio": "2:1", "style": {"left": "10px", "top": "10px", "transform": "none"}}""",
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val el = floor.getChildAt(1)
        assertEquals("aspect_ratio without width collapses to 0 width like HA", 0, el.width)
        assertEquals("aspect_ratio without width collapses to 0 height like HA", 0, el.height)
    }

    // Two 4x4 lossless WebP frames, opaque white and translucent gray.
    private val loop = "data:image/webp;base64,UklGRogAAABXRUJQVlA4WAoAAAASAAAAAwAAAwAAQU5JTQYAAAD/////AABBTk1GKgAAAAAAAAAAAAMAAAMAAH0AAAJWUDhMEQAAAC8DwAAAB9D//ve//4GI6H8AAEFOTUYqAAAAAAAAAAAAAwAAAwAAZAAAAlZQOEwRAAAALwPAABAHUMACFrCAgYjofwAA"

    @Test
    fun onlySmallAnimatedSourcesAreKeptWithTheirOwnFirstFrame() {
        val bytes = Base64.decode(loop.substringAfter(','), Base64.NO_WRAP)
        val image = ImageView(activity)
        val first = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val main = Handler(Looper.getMainLooper())
        fun playback() = AnimatedWebp.forImage(image, first, main)
        AnimatedWebp.remember(first, bytes, bytes.size, 257, 256)
        assertNull("the whole canvas must fit", playback())
        val large = bytes.copyOf(256 * 1024 + 1)
        AnimatedWebp.remember(first, large, large.size, 4, 4)
        assertNull("the encoded animation must fit", playback())
        AnimatedWebp.remember(first, bytes.clone().apply { this[20] = 0 }, bytes.size, 4, 4)
        assertNull("static WebP does not need a decoder", playback())
        AnimatedWebp.remember(first, bytes, bytes.size, 4, 4)
        assertNotNull(playback())
        assertNull(AnimatedWebp.forImage(image, first.copy(first.config!!, false), main))
        VitroImageCache.clear()
        assertNull("signing out forgets the source", playback())
    }

    private fun await(description: String, ready: () -> Boolean) {
        val deadline = System.nanoTime() + 3_000_000_000L
        while (!ready() && System.nanoTime() < deadline) {
            idleMainLooper()
            Thread.sleep(5)
        }
        assertTrue(description, ready())
    }

    @Test
    fun aFilterChainClampsAnimatedFramesAndRestoresTheFilteredStill() {
        val card = buildCard(
            """{"type":"image","image":"$loop","filter":"brightness(2) brightness(0.5)","style":{"left":"50%","top":"50%","width":"40px"}}""",
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val image = all(floor.getChildAt(1)).filterIsInstance<ImageView>().single()
        val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        fun red(): Int {
            bitmap.eraseColor(Color.TRANSPARENT)
            image.draw(Canvas(bitmap))
            return Color.red(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
        }
        try {
            await("animation uses the unfiltered source") { image.drawable is Animatable }
            assertTrue("white clamps to white before halving", red() in 126..129)
            card.setViewHidden(true)
            assertTrue(image.drawable is BitmapDrawable)
            assertTrue("the still uses the same chain exactly once", red() in 126..129)
            card.setViewHidden(false)
            await("a filtered image restarts") { image.drawable is Animatable }
        } finally {
            activity.setContentView(View(activity))
        }
    }

    @Test
    fun aFiniteWebpKeepsTheLastFrameAndFreesItsPlace() {
        val bytes = Base64.decode(loop.substringAfter(','), Base64.NO_WRAP)
        val first = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val other = first.copy(first.config!!, false)
        // The ANIM chunk's little-endian loop count is one for this player only.
        AnimatedWebp.remember(first, bytes.clone().apply { this[42] = 1 }, bytes.size, 4, 4)
        AnimatedWebp.remember(other, bytes, bytes.size, 4, 4)
        val main = Handler(Looper.getMainLooper())
        val image = ImageView(activity).apply { setImageBitmap(first) }
        val others = List(8) { ImageView(activity).apply { setImageBitmap(other) } }
        val player = AnimatedWebp.forImage(image, first, main)!!
        try {
            player.show(true)
            val players = others.map { AnimatedWebp.forImage(it, other, main)!! }
            for (another in players) another.show(true)
            await("finite animation starts") { image.drawable is Animatable }
            val drawable = image.drawable
            drawable.setBounds(0, 0, 4, 4)
            val canvas = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            fun frame(): Int {
                canvas.eraseColor(Color.TRANSPARENT)
                drawable.draw(Canvas(canvas))
                return canvas.getPixel(2, 2)
            }
            await("the last frame frees a place for the ninth player") {
                frame()
                others.last().drawable is Animatable
            }
            player.show(true)
            assertTrue("a layout pass keeps the completed drawable", image.drawable === drawable)
            assertFalse((drawable as Animatable).isRunning)
            assertTrue("the final translucent frame remains visible", Color.alpha(frame()) in 1..254)
            player.show(false)
            assertTrue("a hidden view lets go of its decoder", image.drawable is BitmapDrawable)
        } finally {
            VitroImageCache.clear()
        }
    }

    @Test
    fun aMotionChangeStopsAndResumesVisibleImagesAndBlocksALateDecode() {
        val bytes = Base64.decode(loop.substringAfter(','), Base64.NO_WRAP)
        val first = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        AnimatedWebp.remember(first, bytes, bytes.size, 4, 4)
        val image = ImageView(activity).apply { setImageBitmap(first) }
        val player = AnimatedWebp.forImage(image, first, Handler(Looper.getMainLooper()))!!
        val reader = AnimatorScale.reader
        var enabled = true
        var reads = 0
        fun notifySetting() = activity.contentResolver.notifyChange(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), null)
        try {
            AnimatorScale.reader = { reads++; if (enabled) 1f else 0f }
            player.show(true)
            enabled = false // The worker is still pending on the main looper. No setting notification yet.
            await("the decoder rechecks motion before installing its drawable") { reads >= 2 }
            assertTrue(image.drawable is BitmapDrawable)
            enabled = true
            notifySetting()
            await("enabling motion starts the visible image") { image.drawable is Animatable }
            enabled = false
            notifySetting()
            await("removing motion stops playback without a layout pass") { image.drawable is BitmapDrawable }
            enabled = true
            notifySetting()
            await("enabling motion resumes the image") { image.drawable is Animatable }
            enabled = false
            player.show(true)
            assertTrue("a visibility recheck also stops playback", image.drawable is BitmapDrawable)
            player.show(false)
            val before = reads
            enabled = true
            notifySetting()
            idleMainLooper()
            assertEquals("a hidden player stops observing motion", before, reads)
        } finally {
            AnimatorScale.reader = reader
            VitroImageCache.clear()
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun visibleWebpsShareDecodersAndLiftTheCardLayerOnlyWhileMoving() {
        val parent = VitroView(activity, store, Color.BLACK)
        parent.useTestSession()
        val card = FrameLayout(activity)
        parent.addView(card)
        val budget = LayerPool.CardLayerBudget(LayerPool.BIG_LAYER_BUDGET_BYTES)
        parent.layerPool.watch(card, budget) { _, _, _ -> View.LAYER_TYPE_HARDWARE }
        parent.layerPool.again(card)
        val first = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val bytes = Base64.decode(loop.substringAfter(','), Base64.NO_WRAP)
        AnimatedWebp.remember(first, bytes, bytes.size, 4, 4)
        val images = List(10) { ImageView(activity).apply { setImageBitmap(first); card.addView(this) } }
        val main = Handler(Looper.getMainLooper())
        val players = images.map { AnimatedWebp.forImage(it, first, main)!! }
        try {
            assertEquals(View.LAYER_TYPE_HARDWARE, card.layerType)
            for (player in players) player.show(true)
            await("eight visible images start") { images.take(8).all { it.drawable is Animatable } }
            assertEquals(View.LAYER_TYPE_NONE, card.layerType)
            assertTrue(images.drop(8).all { it.drawable is BitmapDrawable })
            players.last().show(false)
            players.first().show(false)
            await("the ninth starts without a scroll or layout") { images[8].drawable is Animatable }
            assertEquals(View.LAYER_TYPE_NONE, card.layerType)
            players[1].show(false)
            assertTrue("a hidden waiter stays still", images.last().drawable is BitmapDrawable)
            VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertTrue(images.all { (it.drawable as? BitmapDrawable)?.bitmap === first })
            assertEquals("the last decoder restores the card layer", View.LAYER_TYPE_HARDWARE, card.layerType)
        } finally {
            VitroImageCache.clear()
        }
    }

    @Test
    fun aRejectedAnimationReleasesItsPlaceAndLeavesTheFirstFrame() {
        val main = Handler(Looper.getMainLooper())
        val bytes = Base64.decode(loop.substringAfter(','), Base64.NO_WRAP)
        val first = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val other = first.copy(first.config!!, false)
        AnimatedWebp.remember(first, bytes, 30, 4, 4) // Valid header but truncated before the frames.
        AnimatedWebp.remember(other, bytes, bytes.size, 4, 4)
        val broken = List(8) { ImageView(activity).apply { setImageBitmap(first) } }
        val image = ImageView(activity).apply { setImageBitmap(other) }
        val players = broken.map { AnimatedWebp.forImage(it, first, main)!! }
        val next = AnimatedWebp.forImage(image, other, main)!!
        try {
            for (player in players) player.show(true)
            next.show(true)
            await("a failed decode frees a place") { image.drawable is Animatable }
            assertTrue(broken.all { (it.drawable as? BitmapDrawable)?.bitmap === first })
        } finally {
            VitroImageCache.clear()
        }
    }

    @Test
    fun animatedWebpFollowsTheImageElementVisibilityAndEntity() {
        val off = pngDataUri(12, 12, Color.BLUE)
        store.putLocal(EntityState("fan.den", "on", emptyMap()))
        val card = buildCard(
            """{"type":"image","entity":"fan.den","state_image":{"on":"$loop","off":"$off"},"style":{"left":"50%","top":"50%","width":"40px"}}""",
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val element = floor.getChildAt(1)
        val image = all(element).filterIsInstance<ImageView>().single()
        val scale = AnimatorScale.reader
        try {
            await("an animated WebP starts on screen") { image.drawable is Animatable }
            card.setViewHidden(true)
            assertTrue("a screensaver or hidden dashboard stops playback", image.drawable is BitmapDrawable)
            card.setViewHidden(false)
            await("dashboard shown again") { image.drawable is Animatable }
            (element as DashboardCamera).setCoveredBySheet(true)
            assertTrue("a sheet pauses the image underneath", image.drawable is BitmapDrawable)
            element.setCoveredBySheet(false)
            element.setCoveredBySheet(true)
            idleMainLooper()
            assertTrue("a late decode cannot reappear under the sheet", image.drawable is BitmapDrawable)
            element.setCoveredBySheet(false)
            await("uncovered again") { image.drawable is Animatable }
            element.visibility = View.INVISIBLE
            assertTrue("the hidden element releases its decoder", image.drawable is BitmapDrawable)
            AnimatorScale.reader = { 0f }
            element.visibility = View.VISIBLE
            idleMainLooper()
            assertTrue("reduced motion keeps the first frame", image.drawable is BitmapDrawable)
            AnimatorScale.reader = { 1f }
            element.visibility = View.INVISIBLE
            element.visibility = View.VISIBLE
            await("visible again") { image.drawable is Animatable }
            store.putLocal(EntityState("fan.den", "off", emptyMap()))
            await("the off state replaces the animation") { (image.drawable as? BitmapDrawable)?.bitmap?.width == 12 }
            store.putLocal(EntityState("fan.den", "on", emptyMap()))
            await("the same cached image animates again") { image.drawable is Animatable }
        } finally {
            AnimatorScale.reader = scale
            activity.setContentView(View(activity))
        }
        assertTrue("a detached element releases its decoder", image.drawable is BitmapDrawable)
    }

    @Test
    fun animatedWebpResumesAfterRunningLowMemoryTrim() {
        val card = buildCard(
            """{"type":"image","image":"$loop","style":{"left":"50%","top":"50%","width":"40px"}}""",
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val element = floor.getChildAt(1)
        val image = all(element).filterIsInstance<ImageView>().single()
        try {
            await("animated WebP starts") { image.drawable is Animatable }
            VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            idleMainLooper()
            assertTrue("low memory stops decoder and shows first frame", image.drawable is BitmapDrawable)

            // Re-showing the element reloads once and animates again instead of staying frozen on frame 1.
            card.setViewHidden(true)
            card.setViewHidden(false)
            await("existing element animates again after low memory") { image.drawable is Animatable }

            // A newly built card for the same URL after RUNNING_LOW also animates (not stuck on a sourceless cache hit).
            VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            idleMainLooper()
            val rebuilt = buildCard(
                """{"type":"image","image":"$loop","style":{"left":"50%","top":"50%","width":"40px"}}""",
            )
            val rebuiltImage = all(rebuilt).filterIsInstance<ImageView>().last()
            await("rebuilt element animates after low memory") { rebuiltImage.drawable is Animatable }
        } finally {
            VitroImageCache.clear()
        }
    }

    /** A floor plan on the wall that nobody scrolls, covers or leaves: nothing but the card itself can start it again. */
    @Test
    fun aVisibleAnimatedWebpPlaysAgainByItselfAfterLowMemory() {
        val card = buildCard("""{"type":"image","image":"$loop","style":{"left":"50%","top":"50%","width":"40px"}}""")
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val image = all(floor.getChildAt(1)).filterIsInstance<ImageView>().single()
        try {
            await("animated WebP starts") { image.drawable is Animatable }
            VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            idleMainLooper()
            assertTrue("its decoder is let go of", image.drawable is BitmapDrawable)
            org.robolectric.shadows.ShadowLooper.idleMainLooper(AnimatedWebp.RELOAD_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            await("it plays again") { image.drawable is Animatable }
        } finally {
            VitroImageCache.clear()
        }
    }

    private fun pushOutOfTheStore() {
        val bytes = Base64.decode(loop.substringAfter(','), Base64.NO_WRAP)
        repeat(5) { AnimatedWebp.remember(Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888), bytes, bytes.size, 4, 4) }
    }

    /** Its first frame is in the cache for longer than the small store has its bytes: alone it would be a still picture for good. */
    @Test
    fun aFirstFrameWithoutItsAnimationIsNoCacheHit() {
        val bytes = Base64.decode(loop.substringAfter(','), Base64.NO_WRAP)
        val key = VitroImageCache.accessKey("http://homeassistant.local/local/fan.webp", false)
        val first = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        try {
            AnimatedWebp.remember(first, bytes, bytes.size, 4, 4)
            VitroImageCache.putBitmap(key, first, VitroImageCache.generation)
            assertEquals(first, VitroImageCache.forRequest(key, key, key, null))
            pushOutOfTheStore()
            assertNull(VitroImageCache.forRequest(key, key, key, null))
            VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertNull("nor after low memory", VitroImageCache.forRequest(key, key, key, null))
            val still = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            VitroImageCache.putBitmap(key, still, VitroImageCache.generation)
            assertEquals("any other picture is", still, VitroImageCache.forRequest(key, key, key, null))
        } finally {
            VitroImageCache.clear()
        }
    }

    @Test
    fun anAnimatedWebpOutlivesItsPlaceInTheStore() {
        store.putLocal(EntityState("fan.den", "on", mapOf("percentage" to 30)))
        val card = buildCard("""{"type":"image","entity":"fan.den","image":"$loop","style":{"left":"50%","top":"50%","width":"40px"}}""")
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val image = all(floor.getChildAt(1)).filterIsInstance<ImageView>().single()
        try {
            await("plays") { image.drawable is Animatable }
            val playing = image.drawable
            pushOutOfTheStore()
            store.putLocal(EntityState("fan.den", "on", mapOf("percentage" to 60)))
            idleMainLooper()
            assertTrue("it goes on undisturbed", image.drawable === playing)
            card.setViewHidden(true)
            card.setViewHidden(false)
            await("plays again after a pause") { image.drawable is Animatable }
            pushOutOfTheStore()
            VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            org.robolectric.shadows.ShadowLooper.idleMainLooper(AnimatedWebp.RELOAD_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            await("and after low memory") { image.drawable is Animatable }
        } finally {
            VitroImageCache.clear()
        }
    }

    /** Its entity goes off, which grays it out, and on again while its bytes are gone. */
    private fun turnedOffAndOnWithoutItsBytes(lose: () -> Unit) {
        store.putLocal(EntityState("fan.den", "on", emptyMap()))
        val card = buildCard("""{"type":"image","entity":"fan.den","image":"$loop","style":{"left":"50%","top":"50%","width":"40px"}}""")
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val image = all(floor.getChildAt(1)).filterIsInstance<ImageView>().single()
        try {
            await("plays") { image.drawable is Animatable }
            lose()
            store.putLocal(EntityState("fan.den", "off", emptyMap()))
            idleMainLooper()
            assertNotNull("gray", image.colorFilter)
            store.putLocal(EntityState("fan.den", "on", emptyMap()))
            idleMainLooper()
            assertNull(image.colorFilter)
            await("plays again by itself") { image.drawable is Animatable }
            store.putLocal(EntityState("fan.den", "off", emptyMap()))
            await("and in gray") { image.drawable is Animatable && image.colorFilter != null }
        } finally {
            VitroImageCache.clear()
        }
    }

    @Test fun anAnimatedWebpPlaysOnWhenItsEntityTurnsOffAndOnAfterItsBytesAreGone() = turnedOffAndOnWithoutItsBytes { pushOutOfTheStore() }
    @Test fun anAnimatedWebpPlaysOnWhenItsEntityTurnsOffAndOnAfterLowMemory() =
        turnedOffAndOnWithoutItsBytes { VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) }

    /** Home Assistant is away as the bytes are asked for again: the picture stands still, and plays once it can be had. */
    @Test
    fun anAnimatedWebpThatCantBeLoadedAgainStaysInPlace() {
        val bytes = Base64.decode(loop.substringAfter(','), Base64.NO_WRAP)
        val there = java.util.concurrent.atomic.AtomicBoolean(true)
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/fan.webp") { call ->
                asked.incrementAndGet()
                if (there.get()) {
                    call.responseHeaders.add("Content-Type", "image/webp")
                    call.sendResponseHeaders(200, bytes.size.toLong())
                    call.responseBody.use { it.write(bytes) }
                } else call.sendResponseHeaders(503, -1)
                call.close()
            }
            start()
        }
        try {
            val url = "http://127.0.0.1:${server.address.port}/fan.webp"
            val card = buildCard("""{"type":"image","image":"$url","style":{"left":"50%","top":"50%","width":"40px"}}""")
            val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
            val image = all(floor.getChildAt(1)).filterIsInstance<ImageView>().first()
            await("plays") { image.drawable is Animatable }
            there.set(false)
            val before = asked.get()
            VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            org.robolectric.shadows.ShadowLooper.idleMainLooper(AnimatedWebp.RELOAD_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            await("asked for") { asked.get() > before }
            repeat(40) { idleMainLooper(); Thread.sleep(5) }
            assertTrue("it stands still: ${image.drawable}", image.drawable is BitmapDrawable && image.isShown)
            there.set(true)
            card.setViewHidden(true)
            card.setViewHidden(false)
            await("plays again") { image.drawable is Animatable }
        } finally {
            server.stop(0)
            VitroImageCache.clear()
        }
    }

    /**
     * More animated pictures on screen than play at a time, and the memory runs low or another person signs in: [VitroImageCache]
     * holds its lock then, and the loader's own comes before it. A load begun in there waits for ever for a download that's ending.
     */
    @Test
    fun noPictureIsLoadedWhileTheCacheLetsGoOfThem() {
        val bytes = Base64.decode(loop.substringAfter(','), Base64.NO_WRAP)
        val main = Handler(Looper.getMainLooper())
        for ((again, letGo) in listOf<Pair<Boolean, () -> Unit>>(
            true to { VitroImageCache.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) }, false to { VitroImageCache.clear() },
        )) {
            var inside = false
            var inLock = 0
            var loaded = 0
            val players = List(20) {
                val first = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
                AnimatedWebp.remember(first, bytes, bytes.size, 4, 4)
                AnimatedWebp.forImage(ImageView(activity).apply { setImageBitmap(first) }, first, main) { if (inside) inLock++ else loaded++ }!!
            }
            try {
                players.forEach { it.show(true) }
                inside = true
                letGo()
                inside = false
                assertEquals("begun under the cache's lock", 0, inLock)
                idleMainLooper()
                assertEquals("not right after it either", 0, loaded)
                org.robolectric.shadows.ShadowLooper.idleMainLooper(AnimatedWebp.RELOAD_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                assertEquals("each one once, if it's to come back", if (again) 20 else 0, loaded)
                // Shown again without its bytes, it asks by itself: after the call, and no second time.
                inside = true
                players.forEach { it.show(true) }
                inside = false
                assertEquals(0, inLock)
                idleMainLooper()
                assertEquals(20, loaded)
            } finally {
                players.forEach { it.show(false) }
                VitroImageCache.clear()
            }
        }
    }

    @Test
    fun failedStateImageLoadClearsPreviousPicture() {
        val green = pngDataUri(16, 16, Color.GREEN)
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        val card = buildCard(
            """{"type": "image", "entity": "light.a", "state_image": {"on": "$green", "off": "data:image/png;base64,NOT_VALID_PNG"}, "style": {"left": "50%", "top": "50%", "width": "40px"}}""",
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val img = all(floor.getChildAt(1)).filterIsInstance<ImageView>().single()
        assertNotNull("on state loaded green image", img.drawable)

        store.putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "A")))
        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline) {
            idleMainLooper()
            if (img.drawable == null) break
            Thread.sleep(5)
        }
        assertNull("failed off state_image must clear previous on picture", img.drawable)
    }

    @Test
    fun doubleTapWorksWhenTapAndHoldAreNoneAndMissingEntityDoesNotBlockImageActions() {
        val red = pngDataUri(16, 16, Color.RED)
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        store.markSnapshot(emptySet())
        assertTrue("light.gone is marked missing", store.isMissing("light.gone"))
        val opened = mutableListOf<String>()
        val card = buildCard(
            """
            {"type": "image", "entity": "light.a", "image": "$red", "tap_action": {"action": "none"}, "hold_action": {"action": "none"}, "double_tap_action": {"action": "more-info"}, "style": {"left": "60px", "top": "60px", "width": "40px"}},
            {"type": "image", "entity": "light.gone", "image": "$red", "style": {"left": "160px", "top": "60px", "width": "40px"}},
            {"type": "image", "entity": "light.a", "image": "$red", "tap_action": {"action": "none"}, "hold_action": {"action": "none"}, "style": {"left": "260px", "top": "60px", "width": "40px"}}
            """,
            openMoreInfo = { opened += it },
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val dblEl = floor.getChildAt(1)
        val at = IntArray(2).also { dblEl.getLocationInWindow(it) }
        val cx = at[0] + dblEl.width / 2f
        val cy = at[1] + dblEl.height / 2f
        val t0 = android.os.SystemClock.uptimeMillis()
        for (offset in listOf(0L, 60L)) {
            val down = android.view.MotionEvent.obtain(t0 + offset, t0 + offset, android.view.MotionEvent.ACTION_DOWN, cx, cy, 0)
            val up = android.view.MotionEvent.obtain(t0 + offset, t0 + offset + 20, android.view.MotionEvent.ACTION_UP, cx, cy, 0)
            card.rootView.dispatchTouchEvent(down)
            card.rootView.dispatchTouchEvent(up)
            down.recycle()
            up.recycle()
        }
        idleMainLooper()
        assertEquals("double_tap_action fires even with tap+hold none", listOf("light.a"), opened)

        opened.clear()
        val missingEl = floor.getChildAt(2)
        missingEl.performClick()
        missingEl.performLongClick()
        assertEquals("image element with missing entity still runs actions", listOf("light.gone", "light.gone"), opened)

        val passEl = floor.getChildAt(3)
        assertFalse("image with tap+hold+double_tap none is not clickable", passEl.isClickable)
        assertFalse("image with tap+hold+double_tap none is not long-clickable", passEl.isLongClickable)

        // Hold-only (tap_action: none, hold_action: more-info, no double_tap_action) still fires hold.
        opened.clear()
        val holdCard = buildCard(
            """{"type": "image", "entity": "light.a", "image": "$red", "tap_action": {"action": "none"}, "hold_action": {"action": "more-info"}, "style": {"left": "60px", "top": "60px", "width": "40px"}}""",
            openMoreInfo = { opened += it },
        )
        val holdFloor = all(holdCard).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val holdEl = holdFloor.getChildAt(1)
        assertFalse("hold-only image is not clickable", holdEl.isClickable)
        assertTrue("hold-only image is long-clickable", holdEl.isLongClickable)
        assertTrue(holdEl.performLongClick())
        assertEquals(listOf("light.a"), opened)
    }

    @Test
    fun chainedCssFiltersClampAfterEachStepAndSkipRedrawOnUnrelatedStateUpdate() {
        val gray = pngDataUri(24, 24, Color.rgb(200, 200, 200))
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A", "brightness" to 100)))
        val card = buildCard(
            """{"type": "image", "entity": "light.a", "image": "$gray", "filter": "brightness(2) brightness(0.5)", "style": {"left": "50%", "top": "50%", "width": "40px"}}""",
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val el = floor.getChildAt(1)
        val img = all(el).filterIsInstance<ImageView>().single()
        val firstBmp = (img.drawable as BitmapDrawable).bitmap
        val out = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(out))
        val px = out.getPixel(el.left + el.width / 2, el.top + el.height / 2)
        val r = Color.red(px)
        assertTrue("brightness(2) clamps 200->255, then brightness(0.5) -> ~128, got $r", r in 122..134)

        // Updating an unrelated attribute on light.a (same state, same filter) must not reallocate or redraw the bitmap.
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A", "brightness" to 200)))
        idleMainLooper()
        assertTrue("unchanged filter/source keeps exact same bitmap", (img.drawable as BitmapDrawable).bitmap === firstBmp)
    }

    @Test
    fun cameraCallbacksAreGuardedByCardSurface() {
        var armed = false
        val bg = pngDataUri(400, 200, Color.DKGRAY)
        val session = testSession(
            store = store,
            callWs = { _, done ->
                if (armed) throw IllegalStateException("camera ws boom")
                done(false, null, null)
            },
        )
        val ctx = testContext(activity, store, session = session)
        val card = PictureElementsCardView(
            ctx,
            LovelaceParser.parseCard(JSONObject(
                """{"type": "picture-elements", "image": "$bg", "elements": [{"type": "image", "camera_image": "camera.porch", "camera_view": "live", "style": {"left": "50%", "top": "50%", "width": "80px"}}]}""",
            )),
        )
        // Add camera after construction so prefetchCapabilities skipped it and attach -> followShown -> f.start() triggers callWs.
        store.putLocal(EntityState(
            "camera.porch",
            "idle",
            mapOf("friendly_name" to "Porch", "entity_picture" to "/api/camera_proxy/camera.porch", "supported_features" to 2),
        ))
        armed = true
        activity.setContentView(card)
        idleMainLooper()
        assertNotNull("CardSurface caught and recorded camera callback failure", card.failure)
    }

    @Test
    fun unavailableAndMissingCameraPlaceholderMatchesHaForSnapshotLiveAndUnloadedStore() {
        store.putLocal(EntityState("camera.porch", "unavailable", mapOf("friendly_name" to "Porch")))
        val oldCard = buildCard(
            """{"type": "image", "camera_image": "camera.porch", "style": {"left": "50%", "top": "50%", "width": "80px"}}""",
            haVersion = "2026.11.0",
            awaitLoads = false,
        )
        val oldFloor = all(oldCard).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val oldImg = all(oldFloor.getChildAt(1)).filterIsInstance<ImageView>().single()
        assertEquals("before 2026.12 without placeholder, imageView stays VISIBLE", View.VISIBLE, oldImg.visibility)

        // Store not loaded yet (!isMissing): neither snapshot nor live flashes the camera-off placeholder.
        fun placeholderOf(v: View) = all(v).filterIsInstance<MdiIconView>()
            .singleOrNull { it.visibility == View.VISIBLE && (it.parent as? View)?.visibility == View.VISIBLE }
        val card = buildCard(
            """
            {"type": "image", "camera_image": "camera.nonexistent", "style": {"left": "25%", "top": "50%", "width": "80px"}},
            {"type": "image", "camera_image": "camera.nonexistent", "camera_view": "live", "style": {"left": "50%", "top": "50%", "width": "80px"}},
            {"type": "image", "camera_image": "camera.porch", "camera_view": "live", "style": {"left": "75%", "top": "50%", "width": "80px"}}
            """,
            haVersion = "2026.12.2",
            awaitLoads = false,
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        assertNull("unloaded store does not flash placeholder on snapshot camera", placeholderOf(floor.getChildAt(1)))
        assertNull("unloaded store does not flash placeholder on live camera", placeholderOf(floor.getChildAt(2)))
        assertNotNull("unavailable live camera shows placeholder", placeholderOf(floor.getChildAt(3)))

        // Once HA's snapshot lands and confirms camera.nonexistent is missing: snapshot shows placeholder, live does not.
        store.markSnapshot(emptySet())
        idleMainLooper()
        assertNotNull("missing snapshot camera shows placeholder", placeholderOf(floor.getChildAt(1)))
        assertNull("missing live camera keeps ha-camera-stream without placeholder", placeholderOf(floor.getChildAt(2)))
    }

    @Test
    fun svgPictureHeightOnlyAndWidthOnlyRecordIntrinsicDimensions() {
        val heightOnly = """<svg xmlns="http://www.w3.org/2000/svg" height="40" viewBox="0 0 80 40"><rect width="80" height="40" fill="#ff0000"/></svg>""".toByteArray()
        val bmpH = dev.glassworks.engine.vitro.ui.SvgPicture.render(heightOnly, heightOnly.size, 720)
        assertNotNull(bmpH)
        assertEquals(80 to 40, dev.glassworks.engine.vitro.ui.VitroImageCache.naturalSize(bmpH!!))

        val widthOnly = """<svg xmlns="http://www.w3.org/2000/svg" width="60" viewBox="0 0 80 40"><rect width="80" height="40" fill="#00ff00"/></svg>""".toByteArray()
        val bmpW = dev.glassworks.engine.vitro.ui.SvgPicture.render(widthOnly, widthOnly.size, 720)
        assertNotNull(bmpW)
        assertEquals(60 to 30, dev.glassworks.engine.vitro.ui.VitroImageCache.naturalSize(bmpW!!))
    }

    @Test
    fun detachingHiddenImageBeforeFirstShowClearsLoadingUrlAndLoadsWhenShown() {
        val cyan = pngDataUri(16, 16, Color.CYAN)
        val bg = pngDataUri(400, 200, Color.DKGRAY)
        val ctx = testContext(activity, store)
        val card = PictureElementsCardView(
            ctx,
            LovelaceParser.parseCard(JSONObject(
                """{"type": "picture-elements", "image": "$bg", "elements": [{"type": "image", "image": "$cyan", "style": {"left": "50%", "top": "50%", "width": "40px"}}]}""",
            )),
        )
        val container = android.widget.FrameLayout(activity)
        card.visibility = View.GONE
        container.addView(card)
        activity.setContentView(container)
        idleMainLooper()
        // Detach before the image element was ever shown, then re-attach visible.
        container.removeView(card)
        idleMainLooper()
        card.visibility = View.VISIBLE
        container.addView(card)
        card.measure(
            View.MeasureSpec.makeMeasureSpec((400 * dp).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val img = all(floor.getChildAt(1)).filterIsInstance<ImageView>().single()
        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline) {
            idleMainLooper()
            if (img.drawable != null) break
            Thread.sleep(5)
        }
        assertNotNull("re-attached image loads after earlier hidden detach", img.drawable)
    }

    @Test
    fun opacityBelowOneDoesNotClipOverflowingElement() {
        val redSq = pngDataUri(48, 48, Color.RED)
        val card = buildCard(
            """{"type": "image", "image": "$redSq", "tap_action": {"action": "none"}, "style": {"left": "40px", "top": "20px", "width": "64px", "height": "32px", "transform": "none", "opacity": 0.5}}""",
        )
        val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
        val el = floor.getChildAt(1)
        val out = Bitmap.createBitmap(floor.width, floor.height, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.BLACK)
        floor.draw(Canvas(out))
        val cx = el.left + el.width / 2
        val insidePx = out.getPixel(cx, el.top + (16 * dp).toInt())
        val overflowPx = out.getPixel(cx, el.top + (48 * dp).toInt())
        // Over Color.DKGRAY floorplan (68,68,68), 50% red (255,0,0) blends red to ~161; clipped to DKGRAY would be 68.
        assertTrue("inside host blends 50% red (red=${Color.red(insidePx)})", Color.red(insidePx) in 140..185)
        assertTrue("opacity < 1 must not clip overflowing image below 32px height (red=${Color.red(overflowPx)})", Color.red(overflowPx) in 140..185)
    }
}
