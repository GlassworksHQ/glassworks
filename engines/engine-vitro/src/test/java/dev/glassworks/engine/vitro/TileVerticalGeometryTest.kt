/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.ShortcutCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileLabelColumn
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.cards.tileLinePx
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.OutlineClip
import dev.glassworks.engine.vitro.ui.TileLineSpec
import dev.glassworks.engine.vitro.ui.TileRowMetrics
import dev.glassworks.engine.vitro.ui.TileVerticalInput
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.tileVerticalGeometry
import kotlin.math.abs
import kotlin.math.floor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TileVerticalGeometryTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density

    @After fun forgetRegistries() = HaDisplay.reset()

    private fun rhu(x: Double) = floor(x + 0.5).toInt()

    private fun lineSpec(tv: TextView, linePx: Float): TileLineSpec {
        val visible = tv.visibility == View.VISIBLE
        val gone = tv.visibility == View.GONE
        val fm = tv.paint.fontMetrics
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, linePx, tv.typeface)
        return TileLineSpec(if (gone) 0.0 else linePx.toDouble(), above.toDouble(), visible)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun fixedInfoHideStateAndPlayingClipMatchAstraAndQuickAt160Dpi() {
        // Astra: 160 dpi, 120 px vertical sections tile with hide_state reserves [55, 103) for .info.
        val fixedHide = tileVerticalGeometry(TileVerticalInput(
            cardFractionY = 0f, contentTopPx = 0.0, allocatedRowHeightPx = 120.0,
            vertical = true, fixedInfo = true,
            primary = TileLineSpec(22.4, 17.0, visible = true),
            secondary = TileLineSpec(0.0, 0.0, visible = false),
            svgInsetPx = 6.0, dp = 1f,
        ))
        assertEquals(55, fixedHide.infoClipTop)
        assertEquals(103, fixedHide.infoClipBottom)

        // Primary line-height 0.5 with fixedInfo still reserves [55, 103) so the name is never cut.
        val tightPrimary = tileVerticalGeometry(TileVerticalInput(
            cardFractionY = 0f, contentTopPx = 0.0, allocatedRowHeightPx = 120.0,
            vertical = true, fixedInfo = true,
            primary = TileLineSpec(7.0, 10.0, visible = true),
            secondary = TileLineSpec(14.4, 11.0, visible = true),
            svgInsetPx = 6.0, dp = 1f,
        ))
        assertEquals(55, tightPrimary.infoClipTop)
        assertEquals(103, tightPrimary.infoClipBottom)

        // Quick 160 dpi: horizontal 56 px tile -> .info [9.6, 46.4) -> [10, 46), 36 px clip (clips bottom row of Playing).
        val horiz56 = tileVerticalGeometry(TileVerticalInput(
            cardFractionY = 0f, contentTopPx = 0.0, allocatedRowHeightPx = Double.NaN,
            vertical = false, fixedInfo = false,
            primary = TileLineSpec(22.4, 17.0, visible = true),
            secondary = TileLineSpec(14.4, 11.0, visible = true),
            svgInsetPx = 6.0, dp = 1f,
        ))
        assertEquals(10, horiz56.infoClipTop)
        assertEquals(46, horiz56.infoClipBottom)

        // Quick 160 dpi: 81.4 px cell horizontal -> .info [22.3, 59.1) -> [22, 59), 37 px clip (keeps row 58).
        val cell814 = tileVerticalGeometry(TileVerticalInput(
            cardFractionY = 0f, contentTopPx = 0.0, allocatedRowHeightPx = 81.4,
            vertical = false, fixedInfo = false,
            primary = TileLineSpec(22.4, 17.0, visible = true),
            secondary = TileLineSpec(14.4, 11.0, visible = true),
            svgInsetPx = 6.0, dp = 1f,
        ))
        assertEquals(22, cell814.infoClipTop)
        assertEquals(59, cell814.infoClipBottom)

        // Quick 160 dpi: vertical 102.8 px natural -> .info [56.0, 92.8) -> [56, 93), 37 px clip (keeps descender).
        val vertNat = tileVerticalGeometry(TileVerticalInput(
            cardFractionY = 0f, contentTopPx = 0.0, allocatedRowHeightPx = Double.NaN,
            vertical = true, fixedInfo = false,
            primary = TileLineSpec(22.4, 17.0, visible = true),
            secondary = TileLineSpec(14.4, 11.0, visible = true),
            svgInsetPx = 6.0, dp = 1f,
        ))
        assertEquals(56, vertNat.infoClipTop)
        assertEquals(93, vertNat.infoClipBottom)
    }

    @Test
    fun astra520DpiUnscaledSlotAndBadgeOption1() {
        // Astra: 520 dpi (dp = 3.25), 184 CSS px slot, 0 border, 598 px row -> labels [239, 359).
        val dp520 = 3.25f
        val slot520 = tileVerticalGeometry(TileVerticalInput(
            cardFractionY = 0f, contentTopPx = 0.0, allocatedRowHeightPx = 184.0 * dp520,
            vertical = false, fixedInfo = false,
            primary = TileLineSpec(22.4 * dp520, 17.0 * dp520, visible = true),
            secondary = TileLineSpec(14.4 * dp520, 11.0 * dp520, visible = true),
            svgInsetPx = 19.5, dp = dp520,
        ))
        assertEquals(239, slot520.infoClipTop)
        assertEquals(359, slot520.infoClipBottom)

        // #4772 badge Option 1 at 1.5x (content-sized vs 1-row grid vs 2-row vertical grid vs card_mod 4px border):
        val dp150 = 1.5f
        fun badgeTop(contentTop: Double, alloc: Double, vertical: Boolean, fixedInfo: Boolean, primaryCss: Double = 22.4, secCss: Double = 14.4): Int {
            val g = tileVerticalGeometry(TileVerticalInput(
                cardFractionY = 0f, contentTopPx = contentTop, allocatedRowHeightPx = alloc,
                vertical = vertical, fixedInfo = fixedInfo,
                primary = TileLineSpec(primaryCss * dp150, 0.0, visible = true),
                secondary = TileLineSpec(secCss * dp150, 0.0, visible = secCss > 0.0),
                svgInsetPx = 9.125, dp = dp150,
            ))
            return ExactOrigin.snap(0f, g.iconBoxTopPx + 3.0 * dp150)
        }
        assertEquals("1.5x content-sized horizontal", 10, badgeTop(-0.5, Double.NaN, false, false))
        assertEquals("1.5x 1-row grid horizontal", 11, badgeTop(-0.5, 85.0, false, false))
        assertEquals("1.5x 1-row grid card_mod border 4px", 15, badgeTop(4.5, 75.0, false, false))
        assertEquals("1.5x 1-row grid large 28px primary", 12, badgeTop(-0.5, 85.0, false, false, primaryCss = 44.8))
        assertEquals("1.5x 2-row vertical grid", 21, badgeTop(-0.5, 181.0, true, true, secCss = 14.4))

        // Opus (b) note: 1-row 56 px tile whose text (24px*1.6=38.4 + 18px*1.4=25.2 = 63.6 CSS px = 95.4 px at 1.5x)
        // overflows the 85 px .content slot: BOTH icon shape and text lines center in the grown 95.4 px content.
        val overflow = tileVerticalGeometry(TileVerticalInput(
            cardFractionY = 0f, contentTopPx = -0.5, allocatedRowHeightPx = 85.0,
            vertical = false, fixedInfo = false,
            primary = TileLineSpec(38.4 * dp150, 29.0 * dp150, visible = true),
            secondary = TileLineSpec(25.2 * dp150, 19.0 * dp150, visible = true),
            svgInsetPx = 11.375, dp = dp150,
        ))
        assertEquals("shape centers in grown 95.4 px", -0.5 + (95.4 - 54.0) / 2.0, overflow.shapeTopPx, 1e-6)
        assertEquals("info clip starts at content top (-0.5 -> 0)", 0, overflow.infoClipTop)
        assertEquals("info clip spans full 95.4 px (-0.5 + 95.4 = 94.9 -> 95)", 95, overflow.infoClipBottom)
        assertEquals("primary baseline centers in grown content", rhu(-0.5 + 29.0 * dp150), overflow.primaryBaseline)
        assertEquals("secondary baseline sits below primary in grown content", rhu(-0.5 + 38.4 * dp150 + 19.0 * dp150), overflow.secondaryBaseline)
    }

    private class Above(context: android.content.Context, var exact: Float) : View(context), ExactHeight {
        override val exactHeightPx get() = exact
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), Math.round(exact))
    }

    private fun field(t: TileCardView, name: String): View =
        TileCardView::class.java.getDeclaredField(name).apply { isAccessible = true }.get(t) as View

    private fun topIn(v: View, ancestor: View): Int = if (v === ancestor) 0 else v.top + topIn(v.parent as View, ancestor)

    private fun makeCtx(
        border: Int = 1,
        extraVars: Map<String, String> = emptyMap(),
        store: EntityStore? = null,
        haVersion: String = "2026.12.0",
    ): VitroCardContext {
        val vars = buildMap {
            if (border != 1) put("ha-card-border-width", "${border}px")
            putAll(extraVars)
        }
        val cat = if (vars.isEmpty()) ThemeCatalog() else ThemeCatalog(themes = mapOf("T" to ThemeCatalog.ThemeDefinition(vars)))
        val theme = if (vars.isEmpty()) ThemeResolver.resolve(cat, true) else ThemeResolver.resolve(cat, true, "T")
        val s = store ?: EntityStore().apply {
            putLocal(EntityState("light.sofa", "on", mapOf("friendly_name" to "Sofa", "supported_color_modes" to listOf("brightness"), "brightness" to 180)))
        }
        return VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, haConfig = { JSONObject().put("version", haVersion) },
            store = s, theme = theme, resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun inkRows(v: View, draw: (Canvas) -> Unit): IntRange {
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1) + 8, Bitmap.Config.ARGB_8888)
        draw(Canvas(bmp))
        var first = -1
        var last = -1
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                if (Color.alpha(bmp.getPixel(x, y)) != 0) {
                    if (first < 0) first = y
                    last = y
                    break
                }
            }
        }
        bmp.recycle()
        assertTrue("expected non-empty ink in ${v.width}x${v.height}", first >= 0)
        return first..last
    }

    /**
     * Verifies wired [TileCardView] vertical geometry matches [tileVerticalGeometry] to 0 px across borders,
     * modes, and fractional tops, locks 0 regressions against GeckoView at exact densities (160/240/320/480 dpi),
     * and locks the 213 dpi table (`|Δcenter| <= 1 px`, `|Δ(-svg)| <= 1 px`, 0 px on `fix1-h` text).
     */
    private fun verifyWiredDensity(label: String, exactDensity: Boolean = false, lock213: Boolean = false) {
        val per = GeckoSnap.perPx(dp)
        val gdpr = 60.0 / per
        val gScale = (gdpr / dp).toFloat()
        for (border in listOf(0, 1, 4)) {
            val c = makeCtx(border)
            val gLaidB = if (border == 0) 0.0 else floor(border * gdpr)
            val gOver = gLaidB - border * gdpr
            val insetPx = ExactOrigin.tileSvgInsetAu(c).toDouble() / per

            for (mode in listOf("nat-h", "nat-v", "fix1-h", "fix2-v", "fix2-v-fi", "fix3-h")) {
                val vertical = mode.contains("-v")
                val fixed = mode.startsWith("fix")
                val rows = when {
                    mode.startsWith("fix1") -> 1
                    mode.startsWith("fix2") -> 2
                    mode.startsWith("fix3") -> 3
                    else -> 0
                }
                val fixedInfo = mode.endsWith("-fi")
                val ctxUse = if (fixedInfo) c.apply { cardLayout = "grid" } else c.apply { cardLayout = null }
                val json = JSONObject().put("type", "tile").put("entity", "light.sofa").put("vertical", vertical).apply {
                    if (fixed) put("grid_options", JSONObject().put("rows", rows))
                }
                val tile = TileCardView(ctxUse, LovelaceParser.parseCard(json))
                val above = Above(activity, 86f)
                val host: ViewGroup = if (fixed) {
                    val slotCss = 56f * rows + 8f * (rows - 1)
                    HaGridLayout(activity, 1, 0, 0, stretch = true).apply {
                        addView(above, HaGridLayout.LayoutParams(1))
                        addView(tile, HaGridLayout.LayoutParams.slot(1, slotCss, dp, rows))
                    }
                } else {
                    ExactStackColumn(activity).apply {
                        addView(above, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                        addView(tile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    }
                }

                for (top in listOf(86f, 86.2f, 86.4f, 85.6f)) {
                    above.exact = top
                    above.requestLayout()
                    ShadowLooper.idleMainLooper()
                    host.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                    host.layout(0, 0, host.measuredWidth, host.measuredHeight)

                    val f = ExactOrigin.ofY(tile)
                    val title = tile.titleView
                    val state = tile.stateView
                    val col = title.parent as TileLabelColumn
                    val colTop = topIn(col, tile)
                    val actualSvg = topIn(field(tile, "iconBadge"), tile)
                    val actualTitle = topIn(title, tile) + title.drawnBaseline + Math.round(title.translationY)
                    val actualState = topIn(state, tile) + state.drawnBaseline + Math.round(state.translationY)

                    val (pLine, sLine) = tileLinePx(ctxUse, tile.infoStyle)
                    val over = tile.containerMarginPx.toDouble()
                    val slotCss = if (fixed) 56.0 * rows + 8.0 * (rows - 1) else if (vertical) 102.8 else 56.0
                    val alloc = if (fixed) slotCss * dp - 2.0 * over else Double.NaN
                    val expected = tileVerticalGeometry(TileVerticalInput(
                        cardFractionY = f, contentTopPx = over, allocatedRowHeightPx = alloc,
                        vertical = vertical, fixedInfo = fixedInfo,
                        primary = lineSpec(title, pLine), secondary = lineSpec(state, sLine),
                        svgInsetPx = insetPx, dp = dp,
                    ))
                    val id = "$label b=$border $mode top=$top"
                    assertEquals("$id svg", expected.svgTop, actualSvg)
                    assertEquals("$id title", expected.primaryBaseline, actualTitle)
                    assertEquals("$id state", expected.secondaryBaseline, actualState)
                    assertEquals("$id clipTop", expected.infoClipTop, colTop + col.clipTopPx)
                    assertEquals("$id clipBottom", expected.infoClipBottom, colTop + col.clipBottomPx)

                    if (exactDensity || lock213) {
                        val gAlloc = if (fixed) slotCss * gdpr - 2.0 * gOver else Double.NaN
                        fun gLineSpec(tv: TextView, linePx: Float): TileLineSpec {
                            val fm = tv.paint.fontMetrics
                            val aboveG = CssLineBoxSpan.geckoAbove(-fm.ascent * gScale, fm.descent * gScale, tv.textSize * gScale, linePx * gScale, tv.typeface)
                            return TileLineSpec(linePx.toDouble() * gScale, aboveG.toDouble(), tv.visibility == View.VISIBLE)
                        }
                        val gv = tileVerticalGeometry(TileVerticalInput(
                            cardFractionY = f, contentTopPx = gOver, allocatedRowHeightPx = gAlloc,
                            vertical = vertical, fixedInfo = fixedInfo,
                            primary = gLineSpec(title, pLine), secondary = gLineSpec(state, sLine),
                            svgInsetPx = insetPx, dp = gdpr.toFloat(),
                        ))
                        if (exactDensity) {
                            assertEquals("$id gv svg", gv.svgTop, actualSvg)
                            assertEquals("$id gv title", gv.primaryBaseline, actualTitle)
                            assertEquals("$id gv state", gv.secondaryBaseline, actualState)
                        } else {
                            // 213 dpi lock: within 1 px on both Δcenter and Δ(-svg) everywhere, 0 px on fix1-h text.
                            val hv = slotCss * dp
                            val hg = slotCss * gdpr
                            assertTrue("$id 213 Δctr title", abs((actualTitle - hv / 2) - (gv.primaryBaseline - hg / 2)) <= 1.0)
                            assertTrue("$id 213 Δctr state", abs((actualState - hv / 2) - (gv.secondaryBaseline - hg / 2)) <= 1.0)
                            assertTrue("$id 213 Δ(-svg) title", abs((actualTitle - actualSvg) - (gv.primaryBaseline - gv.svgTop)) <= 1)
                            assertTrue("$id 213 Δ(-svg) state", abs((actualState - actualSvg) - (gv.secondaryBaseline - gv.svgTop)) <= 1)
                            if (mode == "fix1-h") {
                                assertEquals("$id 213 fix1-h title", gv.primaryBaseline, actualTitle)
                                assertEquals("$id 213 fix1-h state", gv.secondaryBaseline, actualState)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi") fun wired160MatchesGeckoView() = verifyWiredDensity("160dpi(1x)", exactDensity = true)
    @Test @Config(qualifiers = "w960dp-h480dp-land-213dpi") fun wired213LocksTable() = verifyWiredDensity("213dpi(1.33x)", lock213 = true)
    @Test fun wired240MatchesGeckoView() = verifyWiredDensity("240dpi(1.5x)", exactDensity = true)
    @Test @Config(qualifiers = "w960dp-h480dp-land-280dpi") fun wired280MatchesFunction() = verifyWiredDensity("280dpi(1.75x)")
    @Test @Config(qualifiers = "w960dp-h480dp-land-xhdpi") fun wired320MatchesGeckoView() = verifyWiredDensity("320dpi(2x)", exactDensity = true)
    @Test @Config(qualifiers = "w960dp-h480dp-land-360dpi") fun wired360MatchesFunction() = verifyWiredDensity("360dpi(2.25x)")
    @Test @Config(qualifiers = "w960dp-h480dp-land-420dpi") fun wired420MatchesFunction() = verifyWiredDensity("420dpi(2.625x)")
    @Test @Config(qualifiers = "w960dp-h480dp-land-xxhdpi") fun wired480MatchesGeckoView() = verifyWiredDensity("480dpi(3x)", exactDensity = true)
    @Test @Config(qualifiers = "w960dp-h480dp-land-520dpi") fun wired520MatchesFunction() = verifyWiredDensity("520dpi(3.25x)")
    @Test @Config(qualifiers = "w960dp-h480dp-land-560dpi") fun wired560MatchesFunction() = verifyWiredDensity("560dpi(3.5x)")

    @Test
    fun wiredOneRowOverflowingTextCentersBothIconAndLabels() {
        // Opus review case: 24px/1.6 primary + 18px/1.4 secondary in a 1-row (56 px = 84 px) slot at 1.5x.
        // Content grows to 95.4 px; both icon and text must center in the grown 95.4 px, not leave text in 84 px.
        val ctx = makeCtx(extraVars = mapOf(
            "ha-font-size-m" to "24px",
            "ha-line-height-normal" to "1.6",
            "ha-font-size-s" to "18px",
            "ha-line-height-condensed" to "1.4",
        ))
        val json = JSONObject().put("type", "tile").put("entity", "light.sofa")
            .put("grid_options", JSONObject().put("rows", 1))
        val tile = TileCardView(ctx, LovelaceParser.parseCard(json))
        val host = HaGridLayout(activity, 1, 0, 0, stretch = true).apply {
            addView(tile, HaGridLayout.LayoutParams.slot(1, 56f, dp, 1))
        }
        ShadowLooper.idleMainLooper()
        host.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        host.layout(0, 0, host.measuredWidth, host.measuredHeight)

        val (pLine, sLine) = tileLinePx(ctx, tile.infoStyle)
        val expected = tileVerticalGeometry(TileVerticalInput(
            cardFractionY = ExactOrigin.ofY(tile),
            contentTopPx = tile.containerMarginPx.toDouble(),
            allocatedRowHeightPx = Double.NaN,
            vertical = false, fixedInfo = false,
            primary = lineSpec(tile.titleView, pLine),
            secondary = lineSpec(tile.stateView, sLine),
            svgInsetPx = ExactOrigin.tileSvgInsetAu(ctx).toDouble() / GeckoSnap.perPx(dp),
            dp = dp,
        ))
        val actualSvg = topIn(field(tile, "iconBadge"), tile)
        val actualTitle = topIn(tile.titleView, tile) + tile.titleView.drawnBaseline + Math.round(tile.titleView.translationY)
        val actualState = topIn(tile.stateView, tile) + tile.stateView.drawnBaseline + Math.round(tile.stateView.translationY)
        assertEquals("overflow svg", expected.svgTop, actualSvg)
        assertEquals("overflow title", expected.primaryBaseline, actualTitle)
        assertEquals("overflow state", expected.secondaryBaseline, actualState)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun horizontalClipFollowsFractionalStartInBothDirections() {
        val ctx = makeCtx()
        val column = TileLabelColumn(activity).apply {
            clipChildren = false
            addView(object : View(activity) {
                override fun onDraw(canvas: Canvas) = canvas.drawColor(Color.WHITE)
            }, 20, 10)
        }
        val card = CardSurface(ctx)
        card.addView(column, 20, 10)
        card.measure(MeasureSpec.makeMeasureSpec(30, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(20, MeasureSpec.EXACTLY))
        card.layout(0, 0, 30, 20)
        for (rtl in listOf(false, true)) {
            val left = if (rtl) 0 else 10
            column.layout(left, 5, left + 20, 15)
            column.startOffsetPx = 0f
            assertEquals("unshifted rtl=$rtl", null, OutlineClip.contentReachesCorners(card, 0f))
            column.startOffsetPx = if (rtl) -0.75f else 0.75f
            val image = Bitmap.createBitmap(30, 10, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.translate(5f, 0f)
            column.draw(canvas)
            val first = if (rtl) 4 else 6
            for (x in 0 until image.width) {
                assertEquals("rtl=$rtl x=$x", x in first until first + 20, image.getPixel(x, 5) != 0)
            }
            image.recycle()
            assertTrue("shifted outline rtl=$rtl", OutlineClip.contentReachesCorners(card, 0f) != null)
        }
    }

    private fun checkPlayingDescenders(exactHeight: Float?, vertical: Boolean, expectClippedBottom: Boolean) {
        val store = EntityStore().apply {
            putLocal(EntityState("media_player.speaker", "playing", mapOf("friendly_name" to "Living room")))
        }
        val ctx = makeCtx(store = store)
        val json = JSONObject().put("type", "tile").put("entity", "media_player.speaker")
            .put("name", "Living room").put("icon", "mdi:speaker").put("vertical", vertical)
        val card = TileCardView(ctx, LovelaceParser.parseCard(json))
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        if (exactHeight != null) {
            card.layoutParams = object : FrameLayout.LayoutParams(ctx.px(300f), exactHeight.toInt()), ExactOrigin.CarrierY {
                override var originFractionY = 0f
                override val exactHeightPx: Float = exactHeight
            }
            card.measure(MeasureSpec.makeMeasureSpec(ctx.px(300f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(exactHeight.toInt(), MeasureSpec.EXACTLY))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        } else {
            card.measure(MeasureSpec.makeMeasureSpec(ctx.px(300f), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        }
        card.titleView.visibility = View.INVISIBLE
        val state = card.stateView
        assertEquals("Playing", state.text.toString())
        val group = state.parent as TileLabelColumn
        val actual = inkRows(group) { group.draw(it) }
        val unclipped = inkRows(group) {
            val y = state.top + state.translationY + state.drawnBaseline
            it.translate(state.left.toFloat(), y - state.layout.getLineBaseline(0))
            state.layout.draw(it)
        }
        val label = "dp=$dp exact=$exactHeight vertical=$vertical clip=${group.clipTopPx}..${group.clipBottomPx}"
        if (expectClippedBottom) {
            assertEquals(label, group.clipBottomPx - 1, actual.last)
            assertTrue(label, unclipped.last >= group.clipBottomPx)
        } else {
            assertEquals(label, unclipped.last, actual.last)
        }
        assertEquals("$label outline", null, OutlineClip.needsClip(card))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-mdpi")
    fun playingDescendersClipAt160DpiAndOutlineChecksVerticalClip() {
        checkPlayingDescenders(null, vertical = false, expectClippedBottom = true)
        checkPlayingDescenders(81.4f, vertical = false, expectClippedBottom = false)
        checkPlayingDescenders(null, vertical = true, expectClippedBottom = false)
        val store = EntityStore().apply {
            putLocal(EntityState("media_player.speaker", "playing", mapOf("friendly_name" to "Living room")))
        }
        val ctx = makeCtx(store = store)
        val card = TileCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "tile").put("entity", "media_player.speaker")))
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        card.measure(MeasureSpec.makeMeasureSpec(ctx.px(300f), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        (card.stateView.parent as TileLabelColumn).setVerticalClip(0, card.height)
        assertEquals("column TileLabelColumn", OutlineClip.needsClip(card))
    }

    @Test
    fun playingDescendersSurviveAt240Dpi() {
        checkPlayingDescenders(null, vertical = false, expectClippedBottom = false)
        checkPlayingDescenders(101.45f, vertical = false, expectClippedBottom = false)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-xhdpi")
    fun playingDescendersSurviveAt320Dpi() {
        checkPlayingDescenders(null, vertical = false, expectClippedBottom = false)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-213dpi")
    fun wiredTileWithBottomFeatureCentersAboveFeatureAt213Dpi() {
        val ctx = makeCtx()
        val json = JSONObject().put("type", "tile").put("entity", "light.sofa")
            .put("grid_options", JSONObject().put("rows", 2))
            .put("features", JSONArray().put(JSONObject().put("type", "light-brightness")))
        val tile = TileCardView(ctx, LovelaceParser.parseCard(json))
        val host = HaGridLayout(activity, 1, 0, 0, stretch = true).apply {
            addView(tile, HaGridLayout.LayoutParams.slot(1, 120f, dp, 2))
        }
        ShadowLooper.idleMainLooper()
        host.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        host.layout(0, 0, host.measuredWidth, host.measuredHeight)

        val (pLine, sLine) = tileLinePx(ctx, tile.infoStyle)
        val over = tile.containerMarginPx.toDouble()
        // 2-row slot 120 CSS px minus 42 px feature + 12 px bottom padding = 66 CSS px info row above feature
        val expectedAlloc = (120.0 - 42.0 - 12.0) * dp - 2.0 * over
        val expected = tileVerticalGeometry(TileVerticalInput(
            cardFractionY = ExactOrigin.ofY(tile),
            contentTopPx = over,
            allocatedRowHeightPx = expectedAlloc,
            vertical = false, fixedInfo = false,
            primary = lineSpec(tile.titleView, pLine),
            secondary = lineSpec(tile.stateView, sLine),
            svgInsetPx = ExactOrigin.tileSvgInsetAu(ctx).toDouble() / GeckoSnap.perPx(dp),
            dp = dp,
        ))
        assertEquals("feature svg", expected.svgTop, topIn(field(tile, "iconBadge"), tile))
        assertEquals("feature title", expected.primaryBaseline, topIn(tile.titleView, tile) + tile.titleView.drawnBaseline + Math.round(tile.titleView.translationY))
        assertEquals("feature state", expected.secondaryBaseline, topIn(tile.stateView, tile) + tile.stateView.drawnBaseline + Math.round(tile.stateView.translationY))
    }

    /** Where the icon, name and state sit in a tile [style]d by card_mod, alone or in a [slotCss] tall sections row. */
    private fun styledTops(style: String, vertical: Boolean, slotCss: Float? = null): List<Int> {
        val ctx = makeCtx()
        val json = JSONObject().put("type", "tile").put("entity", "light.sofa").put("vertical", vertical)
            .put("card_mod", JSONObject().put("style", "ha-card { $style }"))
        val config = LovelaceParser.parseCard(json)
        val tile = TileCardView(ctx, config).apply { applyCardMod(config) }
        val host: ViewGroup = if (slotCss == null) {
            LinearLayout(activity).apply { addView(tile, LinearLayout.LayoutParams(ctx.px(300f), ViewGroup.LayoutParams.WRAP_CONTENT)) }
        } else {
            HaGridLayout(activity, 1, 0, 0, stretch = true).apply { addView(tile, HaGridLayout.LayoutParams.slot(1, slotCss, dp, 1)) }
        }
        activity.setContentView(host)
        ShadowLooper.idleMainLooper()
        host.measure(MeasureSpec.makeMeasureSpec(ctx.px(300f), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        host.layout(0, 0, host.measuredWidth, host.measuredHeight)
        return listOf(tile.height, topIn(field(tile, "iconBadge"), tile)) + listOf(tile.titleView, tile.stateView).map {
            topIn(it, tile) + it.drawnBaseline + Math.round(it.translationY)
        }
    }

    private fun checkCardModHeights() {
        for (vertical in listOf(false, true)) {
            assertEquals(
                "dp=$dp vertical=$vertical: a height that min-height outgrows moves nothing",
                styledTops("min-height: 300px;", vertical), styledTops("height: 200px; min-height: 300px;", vertical),
            )
            val alone = styledTops("height: 120px;", vertical)
            assertEquals("dp=$dp vertical=$vertical: the height applies", rhu(120.0 * dp), alone[0])
            for (slot in listOf(119.5f, 119.8f, 120.2f, 120.5f)) {
                assertEquals("dp=$dp vertical=$vertical slot=$slot: its own height counts", alone, styledTops("height: 120px;", vertical, slot))
            }
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi") fun cardModHeightsAt160Dpi() = checkCardModHeights()
    @Test @Config(qualifiers = "w960dp-h480dp-land-213dpi") fun cardModHeightsAt213Dpi() = checkCardModHeights()
    @Test fun cardModHeightsAt240Dpi() = checkCardModHeights()
    @Test @Config(qualifiers = "w960dp-h480dp-land-xhdpi") fun cardModHeightsAt320Dpi() = checkCardModHeights()
    @Test @Config(qualifiers = "w960dp-h480dp-land-420dpi") fun cardModHeightsAt420Dpi() = checkCardModHeights()

    /**
     * `ha-tile-container` `.content` sets `min-height: var(--row-height, 56px)` (`ha-tile-container.ts:139`), which
     * `hui-grid-section` defines as `var(--ha-section-grid-row-height, 56px)` (`hui-grid-section.ts:229`).
     * Verifies 1-row 48 px tiles, multi-row 48 px tiles (with and without features), `rows: auto` at 48/64 px,
     * masonry fallback to 56 px, and sibling `ha-tile-container` cards (compact Area, Shortcut).
     */
    private fun checkSectionRowHeightGeometry() {
        fun sectionCtx(rowH: Int, inGrid: Boolean = true): VitroCardContext {
            val base = makeCtx(extraVars = mapOf("ha-section-grid-row-height" to "${rowH}px", "ha-section-grid-row-gap" to "8px"))
            return if (inGrid) VitroCardContext(base.session, base.scope.inGridSection()) else base
        }
        fun layoutTile(ctx: VitroCardContext, json: JSONObject, slotCss: Float?, rows: Int = 1): TileCardView {
            val tile = TileCardView(ctx, LovelaceParser.parseCard(json))
            val host: ViewGroup = if (slotCss != null) {
                HaGridLayout(activity, 1, 0, 0, stretch = true).apply {
                    addView(tile, HaGridLayout.LayoutParams.slot(1, slotCss, dp, rows))
                }
            } else {
                LinearLayout(activity).apply { addView(tile, LinearLayout.LayoutParams(ctx.px(300f), ViewGroup.LayoutParams.WRAP_CONTENT)) }
            }
            activity.setContentView(host)
            ShadowLooper.idleMainLooper()
            host.measure(MeasureSpec.makeMeasureSpec(ctx.px(300f), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            host.layout(0, 0, host.measuredWidth, host.measuredHeight)
            return tile
        }
        fun assertAligned(label: String, ctx: VitroCardContext, tile: TileCardView, expectedAlloc: Double, minRowDp: Float) {
            val (pLine, sLine) = tileLinePx(ctx, tile.infoStyle)
            val over = tile.containerMarginPx.toDouble()
            val expected = tileVerticalGeometry(TileVerticalInput(
                cardFractionY = ExactOrigin.ofY(tile),
                contentTopPx = over,
                allocatedRowHeightPx = expectedAlloc,
                vertical = false, fixedInfo = false,
                primary = lineSpec(tile.titleView, pLine),
                secondary = lineSpec(tile.stateView, sLine),
                svgInsetPx = ExactOrigin.tileSvgInsetAu(ctx).toDouble() / GeckoSnap.perPx(dp),
                dp = dp,
                metrics = TileRowMetrics.ha(dp, vertical = false, fixedInfo = false).copy(minRowHeightPx = minRowDp * dp.toDouble()),
            ))
            assertEquals("dp=$dp $label svg", expected.svgTop, topIn(field(tile, "iconBadge"), tile))
            assertEquals("dp=$dp $label title", expected.primaryBaseline, topIn(tile.titleView, tile) + tile.titleView.drawnBaseline + Math.round(tile.titleView.translationY))
            assertEquals("dp=$dp $label state", expected.secondaryBaseline, topIn(tile.stateView, tile) + tile.stateView.drawnBaseline + Math.round(tile.stateView.translationY))
        }

        val ctx48 = sectionCtx(48)
        // 1. 1-row tile in a 48 px section: content centers in 48 dp, not pushed down by 56 dp min-height.
        val oneRow = layoutTile(ctx48, JSONObject().put("type", "tile").put("entity", "light.sofa"), slotCss = 48f, rows = 1)
        assertEquals("dp=$dp 48px 1-row height", rhu(48.0 * dp), oneRow.height)
        assertAligned("48px 1-row", ctx48, oneRow, 48.0 * dp - 2.0 * oneRow.containerMarginPx, 48f)

        // 2. Multi-row tile (rows: 2 -> 104 px) in a 48 px section, plain and with 1 bottom feature (50 px info room).
        val twoPlain = layoutTile(ctx48, JSONObject().put("type", "tile").put("entity", "light.sofa").put("grid_options", JSONObject().put("rows", 2)), slotCss = 104f, rows = 2)
        assertEquals("dp=$dp 48px 2-row plain height", rhu(104.0 * dp), twoPlain.height)
        assertAligned("48px 2-row plain", ctx48, twoPlain, 104.0 * dp - 2.0 * twoPlain.containerMarginPx, 48f)

        val twoFeat = layoutTile(
            ctx48,
            JSONObject().put("type", "tile").put("entity", "light.sofa")
                .put("grid_options", JSONObject().put("rows", 2))
                .put("features", JSONArray().put(JSONObject().put("type", "light-brightness"))),
            slotCss = 104f, rows = 2,
        )
        assertEquals("dp=$dp 48px 2-row feature height", rhu(104.0 * dp), twoFeat.height)
        assertAligned("48px 2-row feature (50 px info)", ctx48, twoFeat, (104.0 - 42.0 - 12.0) * dp - 2.0 * twoFeat.containerMarginPx, 48f)

        // 3. Content-sized (rows: auto) tile in 48 px and 64 px sections uses --row-height as min-height.
        val auto48 = layoutTile(ctx48, JSONObject().put("type", "tile").put("entity", "light.sofa").put("grid_options", JSONObject().put("rows", "auto")), slotCss = null)
        assertEquals("dp=$dp 48px auto exactHeightPx", 48f * dp + 2f * auto48.containerMarginPx, auto48.exactHeightPx, 0.05f)
        assertAligned("48px auto", ctx48, auto48, Double.NaN, 48f)

        val ctx64 = sectionCtx(64)
        val auto64 = layoutTile(ctx64, JSONObject().put("type", "tile").put("entity", "light.sofa").put("grid_options", JSONObject().put("rows", "auto")), slotCss = null)
        assertEquals("dp=$dp 64px auto exactHeightPx", 64f * dp + 2f * auto64.containerMarginPx, auto64.exactHeightPx, 0.05f)
        assertAligned("64px auto", ctx64, auto64, Double.NaN, 64f)

        // 4. Masonry (not in hui-grid-section) ignores ha-section-grid-row-height and stays at 56 px.
        val ctxMasonry = sectionCtx(48, inGrid = false)
        val masonryTile = layoutTile(ctxMasonry, JSONObject().put("type", "tile").put("entity", "light.sofa"), slotCss = null)
        assertEquals("dp=$dp masonry keeps 56px exactHeightPx", 56f * dp + 2f * masonryTile.containerMarginPx, masonryTile.exactHeightPx, 0.05f)

        // 5. Other ha-tile-container cards (compact Area, Shortcut) follow --row-height in sections and 56 px in masonry.
        fun measureNatural(view: View): Int {
            view.measure(MeasureSpec.makeMeasureSpec(ctx48.px(300f), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            return view.measuredHeight
        }
        HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", "living").put("name", "Living room")))
        val areaJson = JSONObject().put("type", "area").put("area", "living").put("display_type", "compact")
        val area48 = measureNatural(AreaCardView(ctx48, LovelaceParser.parseCard(areaJson)))
        val areaMasonry = measureNatural(AreaCardView(ctxMasonry, LovelaceParser.parseCard(areaJson)))
        assertTrue("dp=$dp compact area shrinks in 48px section ($area48 < $areaMasonry)", area48 < areaMasonry)

        val shortcutJson = JSONObject().put("type", "shortcut").put("label", "Home").put("navigation_path", "/home")
        val sc48 = ShortcutCardView(ctx48, LovelaceParser.parseCard(shortcutJson)).also { measureNatural(it) }
        val scMasonry = ShortcutCardView(ctxMasonry, LovelaceParser.parseCard(shortcutJson)).also { measureNatural(it) }
        assertTrue("dp=$dp shortcut shrinks in 48px section (${sc48.measuredHeight} < ${scMasonry.measuredHeight})", sc48.measuredHeight < scMasonry.measuredHeight)
        assertEquals("dp=$dp shortcut 48px exactHeightPx", 48f * dp + 2f * auto48.containerMarginPx, sc48.exactHeightPx, 0.05f)
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi") fun sectionRowHeightGeometryAt160Dpi() = checkSectionRowHeightGeometry()
    @Test @Config(qualifiers = "w960dp-h480dp-land-213dpi") fun sectionRowHeightGeometryAt213Dpi() = checkSectionRowHeightGeometry()
    @Test fun sectionRowHeightGeometryAt240Dpi() = checkSectionRowHeightGeometry()
    @Test @Config(qualifiers = "w960dp-h480dp-land-xhdpi") fun sectionRowHeightGeometryAt320Dpi() = checkSectionRowHeightGeometry()
    @Test @Config(qualifiers = "w960dp-h480dp-land-420dpi") fun sectionRowHeightGeometryAt420Dpi() = checkSectionRowHeightGeometry()
}
