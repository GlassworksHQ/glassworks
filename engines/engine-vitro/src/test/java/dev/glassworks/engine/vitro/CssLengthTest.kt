/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.MushroomTitleCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** CSS length units (`px`, `em`, `rem`, `%`, `0`, negatives) for button `icon_height`, layout-card and card-mod (#3374). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CssLengthTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen")))
    }

    private fun ctx(fontScale: Float = 1f): VitroCardContext {
        val vars = if (fontScale == 1f) emptyMap() else mapOf("vitro-font-scale" to fontScale.toString())
        val theme = ThemeResolver.resolve(ThemeCatalog(defaultTheme = "t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(vars))), dark = true)
        return VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme,
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun iconOf(v: ViewGroup): MdiIconView {
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c is MdiIconView) return c
            if (c is ViewGroup) runCatching { return iconOf(c) }
        }
        error("no MdiIconView found")
    }

    @Test
    fun cssLengthParsesUnitsAndRejectsInvalidValues() {
        assertEquals(CssLength.Value(12f, "px"), CssLength.parse("12px"))
        assertEquals(CssLength.Value(4f, "em"), CssLength.parse(" 4EM "))
        assertEquals(CssLength.Value(0.5f, "rem"), CssLength.parse(".5rem"))
        assertEquals(CssLength.Value(50f, "%"), CssLength.parse("50%"))
        assertEquals(CssLength.Value(0f, "px"), CssLength.parse("0"))
        assertEquals(CssLength.Value(0f, "px"), CssLength.parse("0.0"))
        assertEquals(CssLength.Value(-4f, "px"), CssLength.parse("-4px", allowNegative = true))

        // CSS rejects non-zero unitless numbers, trailing dots, negative lengths when disallowed, and % when disallowed.
        assertNull(CssLength.parse("8"))
        assertNull(CssLength.parse("4.px"))
        assertNull(CssLength.parse("-4px", allowNegative = false))
        assertNull(CssLength.parse("50%", allowPercent = false))
        assertNull(CssLength.parse("4vh"))
        assertNull(CssLength.parse("calc(10px + 2px)"))

        // HA root font is 14 px, not 16 px.
        assertEquals(28f, CssLength.parse("2rem")!!.toDp(), 0.01f)
        assertEquals(21f, CssLength.parse("1.5em")!!.toDp(emFontDp = 14f), 0.01f)
        assertEquals(30f, CssLength.parse("1.5em")!!.toDp(emFontDp = 20f), 0.01f)
        assertEquals(40f, CssLength.parse("20%")!!.toDp(percentBasisDp = 200f), 0.01f)
    }

    @Test
    fun paddingDpUsesHa14PxRootAndRejectsNonZeroUnitlessAndNegatives() {
        assertArrayEquals(floatArrayOf(14f, 28f, 14f, 28f), MushroomTitleCardView.paddingDp("1em 2rem"), 0.01f)
        assertArrayEquals(floatArrayOf(0f, 8f, 0f, 8f), MushroomTitleCardView.paddingDp("0 8px"), 0.01f)
        assertNull(MushroomTitleCardView.paddingDp("8"))
        assertNull(MushroomTitleCardView.paddingDp("-4px 8px"))
        assertNull(MushroomTitleCardView.paddingDp("10% 2px"))
    }

    @Test
    fun cardModEdgeInsetsUse14PxRootAndCardFontSizeForEm() {
        val def = ThemeResolver.parseCardMod("ha-card { padding: 1em 2rem; }")
        assertNotNull(def.paddingInsets)
        assertEquals(14f, def.paddingInsets!!.top, 0.01f)
        assertEquals(28f, def.paddingInsets!!.right, 0.01f)

        val customFont = ThemeResolver.parseCardMod("ha-card { font-size: 20px; padding: 1em 1rem; }")
        assertEquals(20f, customFont.paddingInsets!!.top, 0.01f)
        assertEquals(14f, customFont.paddingInsets!!.right, 0.01f)

        // Non-zero unitless padding is invalid CSS and must be dropped.
        assertNull(ThemeResolver.parseCardMod("ha-card { padding: 8; }").paddingInsets)
    }

    @Test
    fun buttonIconHeightResolvesEmRemPercentAndZero() {
        fun measureButton(iconHeight: String, heightPx: Int?, widthPx: Int = 200, fontScale: Float = 1f): Int {
            val v = ButtonCardView(
                ctx(fontScale),
                LovelaceParser.parseCard(JSONObject("""{"type":"button","entity":"light.kitchen","icon_height":"$iconHeight"}""")),
            )
            activity.setContentView(v, ViewGroup.LayoutParams(widthPx, heightPx ?: ViewGroup.LayoutParams.WRAP_CONTENT))
            shadowOf(Looper.getMainLooper()).idle()
            val wSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
            val hSpec = if (heightPx != null) {
                View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
            } else {
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            }
            v.measure(wSpec, hSpec)
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            return iconOf(v).measuredHeight
        }

        // ha-card font-size is --ha-font-size-l (16 px * fontScale): 4em = 64 px (at scale 1), 80 px (at scale 1.25).
        assertEquals(64, measureButton("4em", heightPx = null, widthPx = 300, fontScale = 1f))
        assertEquals(80, measureButton("4em", heightPx = null, widthPx = 300, fontScale = 1.25f))

        // rem uses HA's 14 px root regardless of fontScale: 3rem = 42 px.
        assertEquals(42, measureButton("3rem", heightPx = null, widthPx = 300, fontScale = 1f))
        assertEquals(42, measureButton("3rem", heightPx = null, widthPx = 300, fontScale = 1.25f))

        // Unitless 0 sets 0 px icon height.
        assertEquals(0, measureButton("0", heightPx = null, widthPx = 300))

        // Percentage in a definite box: width=200 (border=1 each side -> col width=198, pad=4%*200=8 each side),
        // height=120 -> contentHeight=118 -> content=118-16=102; 50% = 51 px, 90% clamped by max-height 80% = 82 px (and iconWidth=79.2 -> 79 px).
        assertEquals(51, measureButton("50%", heightPx = 120, widthPx = 200))
        // Without a definite height (masonry), % computes to auto (40% of col width = 79 px).
        val autoIcon = measureButton("", heightPx = null, widthPx = 200)
        assertEquals(autoIcon, measureButton("50%", heightPx = null, widthPx = 200))
    }

    @Test
    fun layoutCardResolvesEmRemPercentAndNegativeMargins() {
        val c = ctx()
        val cfg = LovelaceParser.parseCard(JSONObject("""{
            "type": "custom:layout-card",
            "layout_type": "custom:masonry-layout",
            "layout": {
                "margin": "-4px 1em",
                "padding": "1rem 5%",
                "card_margin": "-2px 2% 6px 4%"
            },
            "cards": [
                {"type": "button", "entity": "light.kitchen"},
                {"type": "button", "entity": "light.kitchen"}
            ]
        }"""))
        val view = LayoutCardView(c, cfg, { child -> ButtonCardView(c, child) }, widthDp = 200)
        activity.setContentView(view, ViewGroup.LayoutParams(200, ViewGroup.LayoutParams.WRAP_CONTENT))
        shadowOf(Looper.getMainLooper()).idle()

        // Measure at 200 px: outer margin = (-4, 14, -4, 14), outer padding = (14, 10, 14, 10)
        // -> combined padding = (left=24, top=10, right=24, bottom=10).
        view.measure(
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        assertEquals(24, view.paddingLeft)
        assertEquals(10, view.paddingTop)
        assertEquals(24, view.paddingRight)
        assertEquals(10, view.paddingBottom)

        // Remeasure at 400 px: 5% becomes 20 px -> horizontal padding = 14 + 20 = 34 px.
        view.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        assertEquals(34, view.paddingLeft)
        assertEquals(34, view.paddingRight)

        // Column card_margin: negative top (-2) + positive bottom (6) collapses to 6 + (-2) = 4 -> second card topMargin = -2.
        val col = view.tracks.single()
        val firstLp = col.getChildAt(0).layoutParams as ViewGroup.MarginLayoutParams
        val secondLp = col.getChildAt(1).layoutParams as ViewGroup.MarginLayoutParams
        assertEquals(-2, firstLp.topMargin)
        assertEquals(6, firstLp.bottomMargin)
        assertEquals(-2, secondLp.topMargin)
    }

    @Test
    fun layoutCardNegativeSideMarginsPullContentPastEdges() {
        val c = ctx()
        val gridCfg = LovelaceParser.parseCard(JSONObject("""{
            "type": "custom:layout-card",
            "layout_type": "custom:grid-layout",
            "layout": {
                "grid-template-columns": "1fr 1fr",
                "margin": "0 -8px",
                "padding": "0"
            },
            "cards": [
                {"type": "button", "entity": "light.kitchen"},
                {"type": "button", "entity": "light.kitchen"}
            ]
        }"""))
        val grid = LayoutCardView(c, gridCfg, { child -> ButtonCardView(c, child) }, widthDp = 200)
        activity.setContentView(grid, ViewGroup.LayoutParams(200, ViewGroup.LayoutParams.WRAP_CONTENT))
        shadowOf(Looper.getMainLooper()).idle()
        grid.measure(
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        assertEquals(-8, grid.paddingLeft)
        assertEquals(-8, grid.paddingRight)
        val row = grid.tracks.single()
        // Row expands by 8 px on each side (width 216, left -8..208), splitting into two 108 px tracks (100 px card + 4+4 px margins).
        assertEquals(-8, row.left)
        assertEquals(208, row.right)
        assertEquals(100, row.getChildAt(0).measuredWidth)
        assertEquals(100, row.getChildAt(1).measuredWidth)

        val colCfg = LovelaceParser.parseCard(JSONObject("""{
            "type": "custom:layout-card",
            "layout_type": "custom:vertical-layout",
            "layout": {
                "width": 100,
                "max_width": 300,
                "margin": "0 -8px",
                "padding": "0"
            },
            "cards": [
                {"type": "button", "entity": "light.kitchen"}
            ]
        }"""))
        val cols = LayoutCardView(c, colCfg, { child -> ButtonCardView(c, child) }, widthDp = 200)
        activity.setContentView(cols, ViewGroup.LayoutParams(200, ViewGroup.LayoutParams.WRAP_CONTENT))
        shadowOf(Looper.getMainLooper()).idle()
        cols.measure(
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        cols.layout(0, 0, cols.measuredWidth, cols.measuredHeight)
        assertEquals(-8, cols.paddingLeft)
        assertEquals(-8, cols.paddingRight)
        assertEquals(216, cols.tracks.single().measuredWidth)
    }
}
