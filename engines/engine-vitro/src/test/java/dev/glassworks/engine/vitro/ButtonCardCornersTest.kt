/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.ButtonCardPicture
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.File
import kotlin.math.roundToInt

/**
 * Multi-corner and percentage `border-radius` on `custom:button-card`'s `styles.entity_picture` and `styles.img_cell`
 * (#5522), verified by drawn pixels across all five panel densities with zero `clipPath`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ButtonCardCornersTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun reasons(json: String) = LinkedHashSet<String>().also { ButtonCardCompat.check(JSONObject(json), it, LinkedHashSet()) }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun picture(root: View) = all(root).filterIsInstance<ButtonCardPicture.Entity>().single()
    private fun icon(root: View) = all(root).filterIsInstance<MdiIconView>().single()

    private fun buildCard(
        hostActivity: Activity,
        options: String,
        cardWidthPx: Int = 200,
        native: Boolean = true,
        bitmap: Bitmap? = null,
    ): CustomButtonCardView {
        val json = """{"type": "custom:button-card", $options}"""
        if (native) assertEquals("drawn natively", emptySet<String>(), reasons(json))
        val v = CustomButtonCardView(testContext(hostActivity, store), LovelaceParser.parseCard(JSONObject(json)))
        val page = FrameLayout(hostActivity).apply { clipChildren = false; clipToPadding = false }
        page.addView(v, FrameLayout.LayoutParams(cardWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        hostActivity.setContentView(page)
        idleMainLooper()
        if (bitmap != null) {
            picture(v).setImageBitmap(bitmap)
            // Update aspect for non-square test bitmaps by measuring through layout.
        }
        relayout(page, cardWidthPx)
        return v
    }

    private fun relayout(page: View, widthPx: Int) {
        page.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST))
        page.layout(0, 0, widthPx, page.measuredHeight)
    }

    private fun drawView(v: View): Bitmap {
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return bmp
    }

    private fun solidBitmap(w: Int, h: Int, color: Int): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    // --- styles.entity_picture ---

    @Test
    fun entityPictureWithFourCornerRadiiRoundsTopAndKeepsBottomSquare() {
        val card = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "100px"}, {"border-radius": "24px 24px 0 0"}]}""",
            bitmap = solidBitmap(100, 100, Color.RED),
        )
        val pic = picture(card)
        val bmp = drawView(pic)
        assertEquals("top-left rounded", 0, Color.alpha(bmp.getPixel(2, 2)))
        assertEquals("top-right rounded", 0, Color.alpha(bmp.getPixel(bmp.width - 3, 2)))
        assertEquals("bottom-left square", Color.RED, bmp.getPixel(2, bmp.height - 3))
        assertEquals("bottom-right square", Color.RED, bmp.getPixel(bmp.width - 3, bmp.height - 3))
        assertEquals("center filled", Color.RED, bmp.getPixel(bmp.width / 2, bmp.height / 2))
        assertFalse("unpadded picture without cell clip skips Path.op", pic.lastDrawIntersected)
    }

    @Test
    fun entityPictureWithDiagonalPercentRadiiRoundsOppositeCorners() {
        val card = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "100px"}, {"border-radius": "50% 0 50% 0"}]}""",
            bitmap = solidBitmap(100, 100, Color.BLUE),
        )
        val bmp = drawView(picture(card))
        assertEquals("top-left rounded", 0, Color.alpha(bmp.getPixel(4, 4)))
        assertEquals("top-right square", Color.BLUE, bmp.getPixel(bmp.width - 3, 2))
        assertEquals("bottom-right rounded", 0, Color.alpha(bmp.getPixel(bmp.width - 5, bmp.height - 5)))
        assertEquals("bottom-left square", Color.BLUE, bmp.getPixel(2, bmp.height - 3))
    }

    @Test
    fun entityPictureWithFiftyPercentOnNonSquareDrawsEllipseNotPill() {
        val card = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "img_cell": [{"height": "60px"}],
                "entity_picture": [{"width": "120px"}, {"border-radius": "50%"}]}""",
            bitmap = solidBitmap(120, 60, Color.RED),
        )
        val bmp = drawView(picture(card))
        assertEquals("picture is 120x60", 120 to 60, bmp.width to bmp.height)
        // At (24, 3): inside a 30px-radius pill, but outside a 60x30 ellipse.
        assertEquals("50% on 120x60 picture is an ellipse", 0, Color.alpha(bmp.getPixel(24, 3)))
        assertEquals("ellipse top center filled", Color.RED, bmp.getPixel(60, 2))
    }

    @Test
    fun entityPictureWithOverlapScalingUsesCssCornersScaling() {
        // 100px + 100px > 80px wide: CssCorners scales both top corners down to 40px.
        val card = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "80px"}, {"border-radius": "100px 100px 0 0"}]}""",
            bitmap = solidBitmap(80, 80, Color.RED),
        )
        val bmp = drawView(picture(card))
        // At (8, 8): distance from (40, 40) is ~45.3 > 40 -> outside scaled arc.
        assertEquals("top-left scaled arc", 0, Color.alpha(bmp.getPixel(8, 8)))
        assertEquals("bottom-left square", Color.RED, bmp.getPixel(2, bmp.height - 3))
        assertEquals("center filled", Color.RED, bmp.getPixel(40, 50))
    }

    @Test
    fun entityPictureWithPaddingUsesContentEdgeRadiusMatchingGecko() {
        // Padding 20px > border-radius 12px: content-edge radius shrinks to 0 (square), no Path.op or shader.
        val padded = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "60px"}, {"padding": "20px"}, {"border-radius": "12px 12px 0 0"}]}""",
            bitmap = solidBitmap(60, 60, Color.RED),
        )
        val paddedPic = picture(padded)
        val paddedBmp = drawView(paddedPic)
        assertEquals("content top-left stays square", Color.RED, paddedBmp.getPixel(21, 21))
        assertFalse("Path.op skipped when padding absorbs radius", paddedPic.lastDrawIntersected)

        // Uniform padding 10px, border-radius 30px (measured in Firefox/Gecko: content-edge radius is 30-10 = 20px).
        // At (10+3, 10+3): distance from (10+20, 10+20) is ~24.0 > 20 -> transparent! (Outer r=30 intersected with
        // content box would wrongly leave (13, 13) red because distance from (30, 30) is ~24.0 < 30.)
        val uniform = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "100px"}, {"padding": "10px"}, {"border-radius": "30px"}]}""",
            bitmap = solidBitmap(100, 100, Color.RED),
        )
        val uniPic = picture(uniform)
        val uniBmp = drawView(uniPic)
        assertEquals("10px pad + 30px radius cuts at 20px content curve", 0, Color.alpha(uniBmp.getPixel(13, 13)))
        assertEquals("inside 20px content curve is red", Color.RED, uniBmp.getPixel(17, 17))
        assertFalse("content-box round rect needs no Path.op", uniPic.lastDrawIntersected)

        // Asymmetric padding (10 25 5 0) + 4-corner border-radius (30 20 40 10), verified in Firefox/Gecko:
        // TL=(30,20), TR=(0,0) square (20-25 <= 0), BR=(15,35), BL=(10,5).
        val asym = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "100px"}, {"padding": "10px 25px 5px 0"}, {"border-radius": "30px 20px 40px 10px"}]}""",
            bitmap = solidBitmap(100, 100, Color.RED),
        )
        val asymBmp = drawView(picture(asym))
        // Content box is [0..100, 10..110].
        // At (10, 12): inside outer (30, 30) curve (0.80 < 1), outside content (30, 20) curve (1.25 > 1).
        assertEquals("TL (30,20) cuts between outer and content curves", 0, Color.alpha(asymBmp.getPixel(10, 12)))
        assertEquals("TL (30,20) filled inside content curve", Color.RED, asymBmp.getPixel(15, 16))
        assertEquals("TR (0,0) squared when right padding exceeds radius", Color.RED, asymBmp.getPixel(99, 10))
        assertEquals("BR (15,35) rounded", 0, Color.alpha(asymBmp.getPixel(97, 104)))
        assertEquals("BL (10,5) rounded at very corner", 0, Color.alpha(asymBmp.getPixel(1, 109)))
        assertEquals("BL (10,5) filled past 5px vertical radius", Color.RED, asymBmp.getPixel(2, 102))
    }

    @Test
    fun entityPictureHandlesRecycledBitmapAndNonBitmapDrawableSafely() {
        val recycled = solidBitmap(80, 80, Color.RED)
        val card = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "80px"}, {"border-radius": "20px 20px 0 0"}]}""",
            bitmap = recycled,
        )
        val pic = picture(card)
        recycled.recycle()
        val emptyBmp = drawView(pic)
        assertEquals("recycled bitmap draws nothing", 0, Color.alpha(emptyBmp.getPixel(40, 40)))

        // Non-bitmap drawable falls back to ImageView drawing without crashing.
        pic.setImageDrawable(ColorDrawable(Color.GREEN))
        val fallbackBmp = drawView(pic)
        assertEquals("non-bitmap drawable still renders", Color.GREEN, fallbackBmp.getPixel(40, 40))
    }

    // --- styles.img_cell ---

    @Test
    fun imgCellBackgroundDrawsMultiCornerAndEllipticalPercentRadii() {
        val asym = buildCard(
            activity,
            """"icon": "mdi:home", "show_name": false, "show_icon": true,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "icon": [{"width": "24px"}],
                "img_cell": [{"width": "100px"}, {"height": "80px"}, {"background-color": "#ff0000"}, {"border-radius": "24px 24px 0 0"}]}""",
        )
        val cell = icon(asym).parent as View
        val bmp = drawView(cell)
        assertEquals("top-left transparent", 0, Color.alpha(bmp.getPixel(2, 2)))
        assertEquals("top-right transparent", 0, Color.alpha(bmp.getPixel(bmp.width - 3, 2)))
        assertEquals("bottom-left square", Color.RED, bmp.getPixel(2, bmp.height - 3))
        assertEquals("bottom-right square", Color.RED, bmp.getPixel(bmp.width - 3, bmp.height - 3))

        // 50% on a 120x60 cell is an ellipse (rx=60, ry=30), not a 30px-radius pill.
        val ellipse = buildCard(
            activity,
            """"icon": "mdi:home", "show_name": false, "show_icon": true,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "icon": [{"width": "16px"}],
                "img_cell": [{"width": "120px"}, {"height": "60px"}, {"background-color": "#0000ff"}, {"border-radius": "50%"}]}""",
        )
        val eb = drawView(icon(ellipse).parent as View)
        assertEquals("cell is 120x60", 120 to 60, eb.width to eb.height)
        // At (24, 3): inside a 30px-radius pill (left cap ends at x=30, at x=24 top cap y = 30 - sqrt(30^2 - 6^2) = 0.61),
        // but outside a 60x30 ellipse ((24-60)^2/60^2 + (3-30)^2/30^2 = 0.36 + 0.81 = 1.17 > 1).
        assertEquals("50% on 120x60 cell is an ellipse, not a pill", 0, Color.alpha(eb.getPixel(24, 3)))
        assertEquals("ellipse top center filled", Color.BLUE, eb.getPixel(60, 2))
    }

    @Test
    fun imgCellClipsEntityPictureEvenWithoutBackgroundAndRespectsOverflowVisible() {
        val clipped = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "100px"}],
                "img_cell": [{"width": "100px"}, {"height": "100px"}, {"border-radius": "24px 24px 0 0"}]}""",
            bitmap = solidBitmap(100, 100, Color.RED),
        )
        val cell = picture(clipped).parent as View
        val bmp = drawView(cell)
        assertEquals("picture top-left clipped by img_cell", 0, Color.alpha(bmp.getPixel(2, 2)))
        assertEquals("picture top-right clipped by img_cell", 0, Color.alpha(bmp.getPixel(bmp.width - 3, 2)))
        assertEquals("picture bottom-left square", Color.RED, bmp.getPixel(2, bmp.height - 3))
        assertEquals("picture bottom-right square", Color.RED, bmp.getPixel(bmp.width - 3, bmp.height - 3))

        // overflow: visible disables clipping.
        val visible = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "100px"}],
                "img_cell": [{"width": "100px"}, {"height": "100px"}, {"border-radius": "24px 24px 0 0"}, {"overflow": "visible"}]}""",
            bitmap = solidBitmap(100, 100, Color.RED),
        )
        val visBmp = drawView(picture(visible).parent as View)
        assertEquals("overflow visible keeps picture top-left unclipped", Color.RED, visBmp.getPixel(2, 2))
    }

    @Test
    fun entityPictureCombinesOwnCornersWithImgCellCornersAndCssVariables() {
        val card = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}, {"--top-r": "24px 24px 0 0"}],
                "entity_picture": [{"width": "100px"}, {"border-radius": "0 0 24px 24px"}],
                "img_cell": [{"width": "100px"}, {"height": "100px"}, {"border-radius": "var(--top-r)"}]}""",
            bitmap = solidBitmap(100, 100, Color.RED),
        )
        val bmp = drawView(picture(card).parent as View)
        assertEquals("top-left rounded by img_cell var", 0, Color.alpha(bmp.getPixel(2, 2)))
        assertEquals("top-right rounded by img_cell var", 0, Color.alpha(bmp.getPixel(bmp.width - 3, 2)))
        assertEquals("bottom-left rounded by entity_picture", 0, Color.alpha(bmp.getPixel(2, bmp.height - 3)))
        assertEquals("bottom-right rounded by entity_picture", 0, Color.alpha(bmp.getPixel(bmp.width - 3, bmp.height - 3)))
        assertEquals("center filled", Color.RED, bmp.getPixel(50, 50))
    }

    @Test
    fun stateTransitionBetweenRoundedAndSquareUpdatesPictureAndCellCorners() {
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        val card = buildCard(
            activity,
            """"entity": "light.a", "show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "100px"}, {"border-radius": "24px 24px 0 0"}],
                "img_cell": [{"width": "100px"}, {"height": "100px"}, {"border-radius": "24px 24px 0 0"}]},
                "state": [{"value": "off", "styles": {"entity_picture": [{"border-radius": "0"}], "img_cell": [{"border-radius": "0"}]}}]""",
            bitmap = solidBitmap(100, 100, Color.RED),
        )
        val cell = picture(card).parent as View
        val onBmp = drawView(cell)
        assertEquals("on state rounds top-left", 0, Color.alpha(onBmp.getPixel(2, 2)))
        assertEquals("on state keeps bottom-left square", Color.RED, onBmp.getPixel(2, onBmp.height - 3))

        store.putLocal(EntityState("light.a", "off", emptyMap()))
        idleMainLooper()
        relayout(card.parent as View, 200)
        val offBmp = drawView(cell)
        assertEquals("off state restores square top-left", Color.RED, offBmp.getPixel(2, 2))
    }

    @Test
    fun mdiIconViewAllocatesNoClipHolderWithoutRoundedCellAndDropsItWhenCleared() {
        val plain = buildCard(activity, """"icon": "mdi:home", "show_name": false""")
        assertFalse("plain icon allocates no cell-clip holder", icon(plain).hasCellClipHolder)

        store.putLocal(EntityState("light.a", "on", emptyMap()))
        val card = buildCard(
            activity,
            """"entity": "light.a", "icon": "mdi:home", "show_name": false,
                "styles": {"img_cell": [{"width": "80px"}, {"height": "80px"}, {"border-radius": "20px 20px 0 0"}]},
                "state": [{"value": "off", "styles": {"img_cell": [{"border-radius": "0"}]}}]""",
        )
        val ic = icon(card)
        assertTrue("rounded cell allocates holder", ic.hasCellClipHolder)
        store.putLocal(EntityState("light.a", "off", emptyMap()))
        idleMainLooper()
        relayout(card.parent as View, 200)
        assertFalse("clearing corners drops holder", ic.hasCellClipHolder)
    }

    @Test
    fun imgCellOverflowClipsOversizedIconUnlessOverflowIsVisible() {
        fun oversized(cellExtra: String): Bitmap {
            val card = buildCard(
                activity,
                """"icon": "mdi:stop", "show_name": false,
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}, {"background-color": "transparent"}],
                    "icon": [{"color": "#00ff00"}, {"width": "120px"}, {"height": "120px"}, {"max-height": "none"}],
                    "img_cell": [{"width": "40px"}, {"height": "40px"}$cellExtra]}""",
                cardWidthPx = 120,
            )
            return drawView(card)
        }
        // Cell is centered at [40..80, 40..80]; icon's filled square spans roughly [25..95, 25..95].
        val squareNoBg = oversized("")
        assertEquals("square cell (no bg) keeps inside visible", Color.GREEN, squareNoBg.getPixel(60, 60))
        assertEquals("square cell (no bg) clips outside", 0, Color.alpha(squareNoBg.getPixel(32, 60)))

        val squareWithBg = oversized(""", {"background-color": "#244669"}""")
        assertEquals("square cell (with bg) clips outside", 0, Color.alpha(squareWithBg.getPixel(32, 60)))

        val explicitHidden = oversized(""", {"overflow": "hidden"}""")
        assertEquals("overflow: hidden clips outside", 0, Color.alpha(explicitHidden.getPixel(32, 60)))

        val explicitVisible = oversized(""", {"overflow": "visible"}""")
        assertEquals("overflow: visible lets bigger icon out of the cell", Color.GREEN, explicitVisible.getPixel(32, 60))
        assertEquals("overflow: visible lets bigger icon out top too", Color.GREEN, explicitVisible.getPixel(60, 32))

        val inherited = oversized(""", {"overflow": "inherit"}""")
        assertEquals("overflow: inherit lets bigger icon out", Color.GREEN, inherited.getPixel(32, 60))

        val reverted = oversized(""", {"overflow": "revert"}""")
        assertEquals("overflow: revert lets bigger icon out", Color.GREEN, reverted.getPixel(32, 60))

        fun withVar(varVal: String): Bitmap {
            val card = buildCard(
                activity,
                """"icon": "mdi:stop", "show_name": false,
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}, {"background-color": "transparent"}, {"--cell-ov": "$varVal"}],
                    "icon": [{"color": "#00ff00"}, {"width": "120px"}, {"height": "120px"}, {"max-height": "none"}],
                    "img_cell": [{"width": "40px"}, {"height": "40px"}, {"overflow": "var(--cell-ov)"}]}""",
                cardWidthPx = 120,
            )
            return drawView(card)
        }
        assertEquals("var() resolving to visible lets icon out", Color.GREEN, withVar("visible").getPixel(32, 60))
        assertEquals("var() resolving to hidden clips icon", 0, Color.alpha(withVar("hidden").getPixel(32, 60)))
    }

    @Test
    fun multiCornerViewportUnitsRoundEntityPictureAndImgCell() {
        RuntimeEnvironment.setQualifiers("w1000dp-h500dp-160dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val a = controller.get()
            val picCard = buildCard(
                a,
                """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                    "entity_picture": [{"width": "100px"}, {"border-radius": "2vw 2vw 0 0"}]}""",
                bitmap = solidBitmap(100, 100, Color.RED),
            )
            val picBmp = drawView(picture(picCard))
            // 2vw on 1000dp viewport = 20px top radius -> (4, 4) is outside the 20px arc.
            assertEquals("2vw top-left rounded", 0, Color.alpha(picBmp.getPixel(4, 4)))
            assertEquals("2vw top-right rounded", 0, Color.alpha(picBmp.getPixel(picBmp.width - 5, 4)))
            assertEquals("2vw bottom-left square", Color.RED, picBmp.getPixel(2, picBmp.height - 3))
            assertEquals("2vw bottom-right square", Color.RED, picBmp.getPixel(picBmp.width - 3, picBmp.height - 3))

            val cellCard = buildCard(
                a,
                """"icon": "mdi:home", "show_name": false,
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                    "icon": [{"width": "24px"}],
                    "img_cell": [{"width": "100px"}, {"height": "100px"}, {"background-color": "#0000ff"}, {"border-radius": "4vh 4vh 0 0"}]}""",
            )
            val cellBmp = drawView(icon(cellCard).parent as View)
            // 4vh on 500dp viewport = 20px top radius.
            assertEquals("4vh cell top-left rounded", 0, Color.alpha(cellBmp.getPixel(4, 4)))
            assertEquals("4vh cell bottom-left square", Color.BLUE, cellBmp.getPixel(2, cellBmp.height - 3))
        }
    }

    @Test
    fun identicalStateRerenderReusesCachedCornersWithoutRebuildingPaths() {
        store.putLocal(EntityState("light.a", "on", mapOf("brightness" to 100)))
        val iconCard = buildCard(
            activity,
            """"entity": "light.a", "icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "icon": [{"color": "#00ff00"}, {"width": "200px"}, {"height": "200px"}],
                "img_cell": [{"width": "100px"}, {"height": "100px"}, {"border-radius": "30px 30px 0 0"}]}""",
        )
        val ic = icon(iconCard)
        drawView(ic.parent as View)
        assertTrue("first draw runs Path.op", ic.lastDrawIntersected)
        assertEquals("first draw builds clipped glyph once", 1, ic.clipRebuildCount)

        // Entity update that keeps the same corners triggers render() + fresh CssCorners.parse(): must not rebuild.
        store.putLocal(EntityState("light.a", "on", mapOf("brightness" to 200)))
        idleMainLooper()
        relayout(iconCard.parent as View, 200)
        drawView(ic.parent as View)
        assertEquals("identical second render skips icon clip rebuild", 1, ic.clipRebuildCount)

        val picCard = buildCard(
            activity,
            """"entity": "light.a", "show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "entity_picture": [{"width": "100px"}, {"border-radius": "24px 24px 0 0"}],
                "img_cell": [{"width": "100px"}, {"height": "100px"}, {"border-radius": "0 0 24px 24px"}]}""",
            bitmap = solidBitmap(100, 100, Color.RED),
        )
        val pic = picture(picCard)
        drawView(pic.parent as View)
        assertTrue("first picture draw runs Path.op", pic.lastDrawIntersected)
        assertEquals("first picture draw builds path once", 1, pic.cornerRebuildCount)

        store.putLocal(EntityState("light.a", "on", mapOf("brightness" to 250)))
        idleMainLooper()
        relayout(picCard.parent as View, 200)
        drawView(pic.parent as View)
        assertEquals("identical second render skips picture path rebuild", 1, pic.cornerRebuildCount)
    }

    @Test
    fun imgCellClipsLargeIconAtRoundedCornersAndSkipsPathOpWhenGlyphFitsInside() {
        // Large solid square icon ("mdi:stop") overlapping the rounded cell's top corners.
        val clipped = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "100px"}, {"background-color": "transparent"}],
                "icon": [{"color": "#00ff00"}, {"width": "200px"}, {"height": "200px"}, {"max-height": "none"}],
                "img_cell": [{"width": "100px"}, {"height": "100px"}, {"border-radius": "30px 30px 0 0"}]}""",
        )
        val bigIcon = icon(clipped)
        val bmp = drawView(bigIcon.parent as View)
        assertEquals("top-left icon corner clipped", 0, Color.alpha(bmp.getPixel(2, 2)))
        assertEquals("top-right icon corner clipped", 0, Color.alpha(bmp.getPixel(bmp.width - 3, 2)))
        assertEquals("bottom-left icon corner kept", Color.GREEN, bmp.getPixel(2, bmp.height - 3))
        assertEquals("bottom-right icon corner kept", Color.GREEN, bmp.getPixel(bmp.width - 3, bmp.height - 3))
        assertTrue("Path.op used when glyph reaches rounded corners", bigIcon.lastDrawIntersected)

        // Small centered icon strictly inside the same rounded cell: Path.op must be skipped!
        val inside = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                "icon": [{"color": "#00ff00"}, {"width": "40px"}, {"height": "40px"}],
                "img_cell": [{"width": "100px"}, {"height": "100px"}, {"border-radius": "20px 20px 0 0"}]}""",
        )
        val smallIcon = icon(inside)
        val insideBmp = drawView(smallIcon.parent as View)
        assertEquals("small icon drawn at center", Color.GREEN, insideBmp.getPixel(50, 50))
        assertFalse("Path.op skipped when glyph sits strictly inside cell corners", smallIcon.lastDrawIntersected)
    }

    @Test
    fun rotatingIconInUniformCellKeepsClipStationaryAt45Degrees() {
        val card = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false, "rotate": true,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "100px"}, {"background-color": "transparent"}],
                "icon": [{"color": "#00ff00"}, {"width": "300px"}, {"height": "300px"}, {"max-height": "none"}],
                "img_cell": [{"width": "100px"}, {"height": "100px"}, {"border-radius": "16px"}]}""",
        )
        val ic = icon(card)
        val cell = ic.parent as View
        assertTrue("uniform rotating cell clips on stationary cell outline", cell.clipToOutline)
        assertFalse("rotating child carries no child-local cell clip", ic.hasCellClipHolder)

        // Turn the icon 45 degrees: the cell's outline stays axis-aligned with radius 16px, and the rotated icon
        // still fills inside the cell's top-left corner at (12, 12) instead of getting cut by a 45-degree-rotated clip.
        ic.rotation = 45f
        val outline = android.graphics.Outline()
        cell.outlineProvider.getOutline(cell, outline)
        assertEquals("stationary cell outline keeps 16px radius", 16f, outline.radius, 0.01f)
        val bmp = drawView(cell)
        assertEquals("45-degree icon still fills inside cell's unrotated corner at (12, 12)", Color.GREEN, bmp.getPixel(12, 12))
        assertFalse("rotating child never runs Path.op", ic.lastDrawIntersected)
    }

    @Test
    fun cornersScaleCorrectlyAcrossAllFiveDensities() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val a = controller.get()
                val dp = a.resources.displayMetrics.density
                val wPx = (200 * dp).roundToInt()
                val picPx = (100 * dp).roundToInt()
                val card = buildCard(
                    a,
                    """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"background-color": "transparent"}],
                        "entity_picture": [{"width": "100px"}, {"border-radius": "32px 32px 0 0"}]}""",
                    cardWidthPx = wPx,
                    bitmap = solidBitmap(picPx, picPx, Color.RED),
                )
                val bmp = drawView(picture(card))
                // 32px radius scaled by dp has diagonal cutout 9.37*dp:
                // (8*dp, 8*dp) is strictly outside the scaled arc AND strictly inside an unscaled 32px arc for dp > 1;
                // (11*dp, 11*dp) is strictly inside the scaled arc (catches over-scaling).
                val outside = (8f * dp).roundToInt()
                val inside = (11f * dp).roundToInt()
                val sqInset = (2f * dp).roundToInt().coerceAtLeast(1)
                assertEquals("${dpi}dpi top-left outside scaled arc", 0, Color.alpha(bmp.getPixel(outside, outside)))
                assertEquals("${dpi}dpi top-left inside scaled arc", Color.RED, bmp.getPixel(inside, inside))
                assertEquals("${dpi}dpi top-right outside scaled arc", 0, Color.alpha(bmp.getPixel(bmp.width - 1 - outside, outside)))
                assertEquals("${dpi}dpi bottom-left square", Color.RED, bmp.getPixel(sqInset, bmp.height - 1 - sqInset))
                assertEquals("${dpi}dpi bottom-right square", Color.RED, bmp.getPixel(bmp.width - 1 - sqInset, bmp.height - 1 - sqInset))
            }
        }
    }

    @Test
    fun renderPreviewPicturesWhenRequested() {
        val dir = System.getProperty("vitro.mockupDir")?.let(::File) ?: return
        dir.mkdirs()
        RuntimeEnvironment.setQualifiers("w480dp-h800dp-320dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val a = controller.get()
            val dp = a.resources.displayMetrics.density
            fun sampleBmp(): Bitmap {
                val s = (120 * dp).roundToInt()
                return Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888).apply {
                    val c = Canvas(this)
                    c.drawColor(Color.rgb(36, 99, 166))
                    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    p.color = Color.rgb(245, 180, 65)
                    c.drawCircle(s * 0.65f, s * 0.35f, s * 0.22f, p)
                    p.color = Color.rgb(46, 152, 108)
                    c.drawRect(0f, s * 0.62f, s.toFloat(), s.toFloat(), p)
                }
            }
            val cases = listOf(
                "entity_picture: 20px 20px 0 0" to """"name": "Pic 20 20 0 0", "show_entity_picture": true, "entity_picture": "/local/a.png",
                    "styles": {"card": [{"padding": "12px"}], "entity_picture": [{"width": "100px"}, {"border-radius": "20px 20px 0 0"}]}""",
                "entity_picture: 50% 0 50% 0" to """"name": "Pic 50% 0 50% 0", "show_entity_picture": true, "entity_picture": "/local/a.png",
                    "styles": {"card": [{"padding": "12px"}], "entity_picture": [{"width": "100px"}, {"border-radius": "50% 0 50% 0"}]}""",
                "img_cell: bg + pic 20px 20px 0 0" to """"name": "Cell Pic 20 20 0 0", "show_entity_picture": true, "entity_picture": "/local/a.png",
                    "styles": {"card": [{"padding": "12px"}], "entity_picture": [{"width": "100px"}],
                    "img_cell": [{"width": "100px"}, {"height": "100px"}, {"background-color": "#244669"}, {"border-radius": "20px 20px 0 0"}]}""",
                "img_cell: icon clipped 28px 28px 0 0" to """"name": "Cell Icon Clip", "icon": "mdi:stop",
                    "styles": {"card": [{"padding": "12px"}], "icon": [{"color": "#58c0de"}, {"width": "200px"}, {"height": "200px"}],
                    "img_cell": [{"width": "100px"}, {"height": "100px"}, {"background-color": "#244669"}, {"border-radius": "28px 28px 0 0"}]}""",
                "img_cell: 50% ellipse 140x70" to """"name": "Cell 50% Ellipse", "icon": "mdi:home",
                    "styles": {"card": [{"padding": "12px"}], "icon": [{"color": "#ffffff"}, {"width": "32px"}],
                    "img_cell": [{"width": "140px"}, {"height": "70px"}, {"background-color": "#426842"}, {"border-radius": "50%"}]}""",
                "entity_picture: pad 10px + r 30px" to """"name": "Pad 10 r 30", "show_entity_picture": true, "entity_picture": "/local/a.png",
                    "styles": {"card": [{"padding": "12px"}], "entity_picture": [{"width": "80px"}, {"padding": "10px"}, {"border-radius": "30px"}]}""",
            )
            val overflowCases = listOf(
                "Square (no bg)" to """"name": "No bg", "icon": "mdi:stop",
                    "styles": {"card": [{"padding": "12px"}, {"height": "136px"}], "icon": [{"color": "#58c0de"}, {"width": "120px"}, {"height": "120px"}],
                    "img_cell": [{"width": "48px"}, {"height": "48px"}]}""",
                "Square (with bg)" to """"name": "With bg", "icon": "mdi:stop",
                    "styles": {"card": [{"padding": "12px"}, {"height": "136px"}], "icon": [{"color": "#58c0de"}, {"width": "120px"}, {"height": "120px"}],
                    "img_cell": [{"width": "48px"}, {"height": "48px"}, {"background-color": "#244669"}]}""",
                "overflow: hidden" to """"name": "Hidden", "icon": "mdi:stop",
                    "styles": {"card": [{"padding": "12px"}, {"height": "136px"}], "icon": [{"color": "#58c0de"}, {"width": "120px"}, {"height": "120px"}],
                    "img_cell": [{"width": "48px"}, {"height": "48px"}, {"background-color": "#244669"}, {"overflow": "hidden"}]}""",
                "overflow: visible" to """"name": "Visible", "icon": "mdi:stop",
                    "styles": {"card": [{"padding": "12px"}, {"height": "136px"}], "icon": [{"color": "#58c0de"}, {"width": "120px"}, {"height": "120px"}],
                    "img_cell": [{"width": "48px"}, {"height": "48px"}, {"background-color": "#244669"}, {"overflow": "visible"}]}""",
            )
            val cardW = (180 * dp).roundToInt()
            val gap = (12 * dp).roundToInt()
            fun renderStrip(items: List<Pair<String, String>>, namePrefix: String) {
                for (dark in listOf(true, false)) {
                    val theme = testTheme(dark = dark)
                    val row = LinearLayout(a).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(gap, gap, gap, gap)
                        setBackgroundColor(if (dark) Color.rgb(20, 22, 26) else Color.rgb(242, 244, 248))
                    }
                    for ((_, opts) in items) {
                        val json = """{"type": "custom:button-card", $opts}"""
                        val card = CustomButtonCardView(testContext(a, store, theme = theme), LovelaceParser.parseCard(JSONObject(json)))
                        if ("show_entity_picture" in opts) picture(card).setImageBitmap(sampleBmp())
                        val lp = LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = gap }
                        row.addView(card, lp)
                    }
                    a.setContentView(row)
                    idleMainLooper()
                    val totalW = gap + items.size * (cardW + gap)
                    row.measure(View.MeasureSpec.makeMeasureSpec(totalW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
                    row.layout(0, 0, totalW, row.measuredHeight)
                    val out = drawView(row)
                    val suffix = if (dark) "dark" else "light"
                    File(dir, "$namePrefix-$suffix.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            renderStrip(cases, "button-card-corners-5522")
            renderStrip(overflowCases, "button-card-overflow-5522")
        }
    }
}
