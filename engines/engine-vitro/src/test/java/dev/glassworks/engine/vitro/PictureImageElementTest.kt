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
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    ): PictureElementsCardView {
        val bg = pngDataUri(400, 200, Color.DKGRAY)
        val session = testSession(
            store = store,
            openMoreInfo = openMoreInfo,
            haConfig = { JSONObject().put("version", haVersion) },
        )
        val ctx = testContext(activity, store, theme = testTheme(dark), session = session)
        val card = PictureElementsCardView(
            ctx,
            LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "$bg", "elements": [$elements]}""")),
        )
        activity.setContentView(card)
        card.measure(
            View.MeasureSpec.makeMeasureSpec((400 * dp).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val deadline = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < deadline) {
            idleMainLooper()
            val pending = all(card).filterIsInstance<ImageView>().any { it.visibility == View.VISIBLE && it.drawable == null }
            if (!pending) break
            Thread.sleep(5)
        }
        idleMainLooper()
        card.measure(
            View.MeasureSpec.makeMeasureSpec((400 * dp).toInt(), View.MeasureSpec.EXACTLY),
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
        // Unsupported CSS filters and image URLs must fall back.
        for (bad in listOf(
            """{"type": "image", "image": "/local/a.png", "filter": "blur(4px)"}""",
            """{"type": "image", "image": "/local/a.png", "dark_mode_filter": "drop-shadow(2px 2px 4px black)"}""",
            """{"type": "image", "image": "/local/a.png", "state_filter": {"on": "url(#f)"}}""",
            """{"type": "image", "image": "media-source://media_source/local/a.png"}""",
            """{"type": "image", "image": "/local/a.png", "state_image": {"on": "media-source://media_source/local/b.png"}}""",
            """{"type": "image", "image": "/local/a.png", "dark_mode_image": "media-source://media_source/local/d.png"}""",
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
}
