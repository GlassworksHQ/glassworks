/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs
import kotlin.math.floor

/**
 * Icon-in-shape alignment and label baseline checks for `custom:mushroom-template-card` across layouts,
 * stretching containers, features, `card_mod` padding, RTL, borders, and densities (#4773, #4754).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomTemplateLayoutTest {
    private val store = EntityStore()

    private fun seed() {
        store.putLocal(
            EntityState(
                "light.desk",
                "on",
                mapOf("friendly_name" to "Desk", "brightness" to 128, "supported_color_modes" to listOf("brightness")),
            ),
        )
    }

    private fun render(dpi: Int, dashJson: String, rtl: Boolean = false, widthCss: Int = 500, heightCss: Int = 1200): Pair<VitroView, Float> {
        RuntimeEnvironment.setQualifiers((if (rtl) "+ldrtl-" else "+ldltr-") + "${dpi}dpi")
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        seed()
        val vv = VitroView(activity, store, 0).apply {
            useTestSession(fetchHistory = { _, _, done -> done(emptyMap()) })
            holdFirstBuildForStatesMs = 0
        }
        if (rtl) vv.layoutDirection = View.LAYOUT_DIRECTION_RTL
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashJson)), null)
        val dp = activity.resources.displayMetrics.density
        val w = (widthCss * dp).toInt()
        val h = (heightCss * dp).toInt()
        repeat(3) {
            ShadowLooper.idleMainLooper()
            vv.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            vv.layout(0, 0, w, h)
        }
        return vv to dp
    }

    private fun tiles(root: View): List<TileCardView> {
        val out = ArrayList<TileCardView>()
        fun walk(v: View) {
            if (v is TileCardView && v.mushroom != null) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun baselineIn(tv: TextView, ancestor: View): Int =
        GeckoSnap.topIn(tv, ancestor) + tv.baseline + tv.translationY.toInt()

    private fun assertIconCenteredInShape(id: String, card: TileCardView) {
        val m = requireNotNull(card.mushroom)
        if (m.icon.visibility != View.VISIBLE || (m.avatar.parent as View).visibility != View.VISIBLE) return
        val dp = card.resources.displayMetrics.density
        // Integer avatar.top and snapped svgTop can round in opposite directions (e.g., 14.1 -> 15 vs 23.225 -> 23 at
        // 240 dpi, or floor(36*dp) losing 0.925 px at 213/420 dpi), giving up to 1.45 px while svgTop stays exact.
        val tolPx = 1.5
        val shapeTop = GeckoSnap.topIn(m.avatar, card)
        val glyphTop = GeckoSnap.topIn(m.icon, card)
        val strutInset = ExactOrigin.tileSvgInsetAu(card.cardContext).toDouble() / GeckoSnap.perPx(dp)
        val expectedTop = shapeTop + strutInset
        assertTrue(
            "$id: glyph [$glyphTop..${glyphTop + m.icon.height}] must align with shape [$shapeTop..${shapeTop + m.avatar.height}] + strutInset $strutInset (expected $expectedTop)",
            abs(glyphTop - expectedTop) <= tolPx,
        )
    }

    private fun borderMod(border: Int, padCss: Int = 0): String {
        val parts = ArrayList<String>()
        if (border != 1) parts += "border-width: ${border}px;"
        if (padCss > 0) parts += "padding: ${padCss}px;"
        return if (parts.isEmpty()) "" else ""","card_mod":{"style":"ha-card { ${parts.joinToString(" ")} }"}"""
    }

    /** Opus finding 1: horizontal and vertical templates stretched in a horizontal-stack or conditional keep glyph centered in shape. */
    @Test fun stretchedTemplateInHorizontalStackAndConditionalCentersGlyphInShape() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            val (vv, dp) = render(
                dpi,
                """{"views":[{"cards":[
                    {"type":"horizontal-stack","cards":[
                        {"type":"custom:mushroom-template-card","primary":"Desk","secondary":"On","icon":"mdi:desk"},
                        {"type":"custom:gap-card","height":120}
                    ]},
                    {"type":"horizontal-stack","cards":[
                        {"type":"custom:mushroom-template-card","vertical":true,"primary":"Vert","secondary":"On","icon":"mdi:desk"},
                        {"type":"custom:gap-card","height":180}
                    ]},
                    {"type":"horizontal-stack","cards":[
                        {"type":"conditional","conditions":[{"condition":"state","entity":"light.desk","state":"on"}],
                         "card":{"type":"custom:mushroom-template-card","primary":"Cond","secondary":"On","icon":"mdi:desk"}},
                        {"type":"custom:gap-card","height":120}
                    ]}
                ]}]}""",
            )
            val cards = tiles(vv)
            assertEquals(3, cards.size)
            for ((i, card) in cards.withIndex()) {
                val id = "$dpi dpi stretched[$i]"
                assertIconCenteredInShape(id, card)
                val m = requireNotNull(card.mushroom)
                val shapeTop = GeckoSnap.topIn(m.avatar, card)
                val glyphTop = GeckoSnap.topIn(m.icon, card)
                // At 1x: 120px card has 36px shape at 42..78 and 24px glyph at 48..72.
                if (dpi == 160 && i != 1) {
                    assertEquals("$id card height", 120, card.height)
                    assertEquals("$id shapeTop", 42, shapeTop)
                    assertEquals("$id glyphTop", 48, glyphTop)
                }
            }
        }
    }

    /** Opus finding 2: vertical template with features in a fixed 3-row sections slot centers shape, glyph, and labels together. */
    @Test fun verticalTemplateWithFeaturesInFixedSectionsSlotCentersShapeGlyphAndLabels() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            val (vv, dp) = render(
                dpi,
                """{"views":[{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[
                    {"type":"custom:mushroom-template-card","entity":"light.desk","vertical":true,
                     "primary":"Desk","secondary":"On","icon":"mdi:desk",
                     "features":[{"type":"light-brightness"}],
                     "grid_options":{"columns":12,"rows":3}}
                ]}]}]}""",
            )
            val card = tiles(vv).single()
            val m = requireNotNull(card.mushroom)
            assertIconCenteredInShape("$dpi dpi fixed-3row vertical+feature", card)
            if (dpi == 160) {
                // 3 rows = 184 px, feature + gap = 54 px, room = 130 px, content = 10 + 36 + 2 + 48 + 10 = 106 px -> +12 px shift.
                assertEquals("shapeTop at 1x", 22, GeckoSnap.topIn(m.avatar, card))
                assertEquals("glyphTop at 1x", 28, GeckoSnap.topIn(m.icon, card))
                assertTrue("labels below shape at 1x", GeckoSnap.topIn(m.primary, card) >= 58)
            }
            // Labels stay below the shape (never overlapping the icon circle) at every density.
            val shapeBottom = GeckoSnap.topIn(m.avatar, card) + m.avatar.height
            assertTrue(
                "$dpi dpi labels (${GeckoSnap.topIn(m.primary, card)}) below shape bottom ($shapeBottom)",
                GeckoSnap.topIn(m.primary, card) >= shapeBottom,
            )
        }
    }

    /** Opus finding 3: vertical template with features and card_mod padding keeps labels below the shape (no -paddingTop jump). */
    @Test fun verticalTemplateWithFeaturesAndCardModPaddingKeepsLabelsInPlace() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            val (vv, dp) = render(
                dpi,
                """{"views":[{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[
                    {"type":"custom:mushroom-template-card","entity":"light.desk","vertical":true,
                     "primary":"Pad","secondary":"On","icon":"mdi:desk",
                     "features":[{"type":"light-brightness"}],
                     "grid_options":{"columns":12,"rows":"auto"},
                     "card_mod":{"style":"ha-card { padding: 16px; }"}}
                ]}]}]}""",
            )
            val card = tiles(vv).single()
            val m = requireNotNull(card.mushroom)
            assertIconCenteredInShape("$dpi dpi padded vertical+feature", card)
            val shapeTop = GeckoSnap.topIn(m.avatar, card)
            val shapeBottom = shapeTop + m.avatar.height
            val primaryBase = baselineIn(m.primary, card)
            val fm = m.primary.paint.fontMetrics
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, m.primary.textSize, 22.4f * dp, m.primary.typeface)
            val borderOver = floor(dp) - dp
            val expectedBase = ExactOrigin.roundHalfUp(ExactOrigin.ofY(card).toDouble() + 16.0 * dp + borderOver + 56.0 * dp + above)
            assertEquals("$dpi dpi primary baseline", expectedBase, primaryBase)
            assertTrue("$dpi dpi primary baseline ($primaryBase) well below shape bottom ($shapeBottom)", primaryBase > shapeBottom + (8 * dp).toInt())
        }
    }

    /**
     * GeckoView-measured default Mushroom template label baselines at 1x, 4/3x (213 dpi), and 2.625x (420 dpi)
     * with borders 0 and 1 (#4754). Values measured from GeckoView `web.png` ink bottom rows (no descenders)
     * in `rtl-3` (`zz-rtl-4754-d100/d133/d262-b0/b1`).
     */
    @Test fun defaultTemplateLabelsMatchGeckoViewMeasuredBaselines() {
        data class Row(val dpi: Int, val border: Int, val deskP: Int, val deskS: Int, val primaryOnly: Int, val secondOnly: Int, val vertP: Int, val vertS: Int, val iconTops: List<Int>)
        // GeckoView label baselines and rounded SVG tops relative to the rounded top of each card.
        // Primary has a descender: use its line box top and Roboto ascent, not the last painted row.
        val measured = listOf(
            Row(160, 0, deskP = 24, deskS = 43, primaryOnly = 32, secondOnly = 32, vertP = 71, vertS = 89, iconTops = listOf(15, 15, 15, 15)),
            Row(160, 1, deskP = 25, deskS = 44, primaryOnly = 33, secondOnly = 33, vertP = 72, vertS = 90, iconTops = listOf(16, 16, 16, 16)),
            Row(213, 0, deskP = 33, deskS = 56, primaryOnly = 42, secondOnly = 42, vertP = 95, vertS = 118, iconTops = listOf(20, 20, 21, 20)),
            Row(213, 1, deskP = 34, deskS = 57, primaryOnly = 43, secondOnly = 43, vertP = 96, vertS = 119, iconTops = listOf(21, 21, 22, 21)),
            Row(420, 0, deskP = 64, deskS = 111, primaryOnly = 83, secondOnly = 82, vertP = 185, vertS = 232, iconTops = listOf(39, 39, 40, 40)),
            Row(420, 1, deskP = 66, deskS = 113, primaryOnly = 85, secondOnly = 84, vertP = 187, vertS = 234, iconTops = listOf(41, 41, 42, 42)),
        )
        for (row in measured) {
            val bm = borderMod(row.border)
            val (vv, _) = render(
                row.dpi,
                """{"views":[{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[
                    {"type":"vertical-stack","grid_options":{"columns":12,"rows":"auto"},"cards":[
                        {"type":"custom:mushroom-template-card","primary":"Desk","secondary":"On","icon":"mdi:desk"$bm},
                        {"type":"custom:mushroom-template-card","primary":"Primary","icon":"mdi:desk"$bm},
                        {"type":"custom:mushroom-template-card","secondary":"Second","icon":"mdi:desk"$bm},
                        {"type":"custom:mushroom-template-card","primary":"VertBoth","secondary":"On","icon":"mdi:desk","vertical":true$bm}
                    ]}
                ]}]}]}""",
            )
            val cards = tiles(vv)
            assertEquals(4, cards.size)
            val id = "${row.dpi} dpi b=${row.border}"
            val tol = if (row.dpi == 160) 0 else 1
            fun check(label: String, expected: Int, actual: Int) =
                assertTrue("$id $label: expected $expected (±$tol) but was $actual", abs(actual - expected) <= tol)
            check("c0 Desk", row.deskP, baselineIn(cards[0].mushroom!!.primary, cards[0]))
            check("c0 On", row.deskS, baselineIn(cards[0].mushroom!!.secondary, cards[0]))
            check("c1 Primary", row.primaryOnly, baselineIn(cards[1].mushroom!!.primary, cards[1]))
            check("c2 Second", row.secondOnly, baselineIn(cards[2].mushroom!!.secondary, cards[2]))
            val verticalName = baselineIn(cards[3].mushroom!!.primary, cards[3])
            if (row.dpi == 420) {
                // The name's center is 67.2 CSS px below the container top. Android uses 2.625 px
                // per CSS px and a 35/9 px ascent/descent, GeckoView uses 60/23 and 34/9 (#4880).
                // Snapped from the fourth card's origin those give 187/189 vs 185/187.
                assertEquals("$id c3 VertBoth (GeckoView ${row.vertP})", if (row.border == 0) 187 else 189, verticalName)
            } else check("c3 VertBoth", row.vertP, verticalName)
            check("c3 On", row.vertS, baselineIn(cards[3].mushroom!!.secondary, cards[3]))
            // Rounded ha-icon Y relative to the rounded card top in the same GeckoView captures.
            for ((i, c) in cards.withIndex()) check("c$i icon", row.iconTops[i], GeckoSnap.topIn(c.mushroom!!.icon, c))
        }
    }

    @Test fun aStackCentersTheTemplateInItsMeasuredHeight() {
        val (vv, _) = render(160, """{"views":[{"cards":[{"type":"vertical-stack","cards":[
            {"type":"custom:mushroom-template-card","primary":"Mail","secondary":"2 letters","icon":"mdi:mailbox",
             "card_mod":{"style":"ha-card { height: 200px; }"}},
            {"type":"custom:mushroom-template-card","primary":"Next","icon":"mdi:mailbox"}
        ]}]}]}""")
        val (mail, next) = tiles(vv)
        // GeckoView with Mushroom 5.3.0 at 1.5x: 178 px for the stack, icons 95 px apart.
        // Both cards keep their natural height despite the first card's height declaration.
        assertEquals(56, mail.height)
        assertEquals(64, GeckoSnap.topIn(next, vv) - GeckoSnap.topIn(mail, vv))
        assertEquals(10, GeckoSnap.topIn(mail.mushroom!!.avatar, mail))
    }

    @Test fun standaloneTemplatesKeepGlyphCenteredAndLabelsInPlaceAcrossDensitiesAndBorders() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            for (border in listOf(0, 1, 4)) {
                for (rtl in listOf(false, true)) {
                    for (pad in listOf(0, 16)) {
                        val bm = borderMod(border, pad)
                        val dash = """{"views":[{"cards":[
                            {"type":"custom:mushroom-template-card","entity":"light.desk","primary":"Desk","secondary":"On","icon":"mdi:desk"$bm},
                            {"type":"custom:mushroom-template-card","entity":"light.desk","vertical":true,"primary":"Desk","secondary":"On","icon":"mdi:desk"$bm},
                            {"type":"custom:mushroom-template-card","entity":"light.desk","multiline_secondary":true,"primary":"Desk","secondary":"One\nTwo","icon":"mdi:desk"$bm},
                            {"type":"custom:mushroom-template-card","entity":"light.desk","vertical":true,"primary":"Desk","secondary":"On","icon":"mdi:desk","features":[{"type":"light-brightness"}]$bm}
                        ]}]}"""
                        val (vv, _) = render(dpi, dash, rtl = rtl, heightCss = 1600)
                        val cards = tiles(vv)
                        assertEquals(4, cards.size)
                        for ((i, card) in cards.withIndex()) {
                            val id = "standalone dpi=$dpi b=$border rtl=$rtl pad=$pad card[$i]"
                            assertIconCenteredInShape(id, card)
                            val m = requireNotNull(card.mushroom)
                            val pBase = baselineIn(m.primary, card)
                            val sBase = baselineIn(m.secondary, card)
                            assertTrue("$id primary ($pBase) above secondary ($sBase)", pBase < sBase)
                            if (m.row.orientation == LinearLayout.VERTICAL) {
                                val shapeBottom = GeckoSnap.topIn(m.avatar, card) + m.avatar.height
                                assertTrue("$id vertical primary ($pBase) below shape ($shapeBottom)", pBase > shapeBottom)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Opus finding 4: default multiline templates under fractional stack origins follow GeckoView's stack fraction
     * (measured in `rtl-3` `zz-rtl-opus-multi-d100/d133/d262-b0/b1`: at 1x moving ofY from -0.2 to 0.0 shifts line 2
     * from 58 to 59 px; at 213 dpi c1 matches 0 px on all 3 lines).
     */
    @Test fun defaultMultilineTemplateUnderFractionalTopFollowsStackOrigin() {
        for (dpi in listOf(160, 213, 420)) {
            for (border in listOf(0, 1)) {
                val bm = borderMod(border)
                val (vv, _) = render(
                    dpi,
                    """{"views":[{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[
                        {"type":"vertical-stack","grid_options":{"columns":12,"rows":"auto"},"cards":[
                            {"type":"custom:mushroom-template-card","vertical":true,"primary":"Spacer","secondary":"On","icon":"mdi:desk"$bm},
                            {"type":"custom:mushroom-template-card","primary":"Multi1","secondary":"One\nTwo","multiline_secondary":true,"icon":"mdi:desk"$bm},
                            {"type":"custom:mushroom-template-card","primary":"Multi2","secondary":"One\nTwo","multiline_secondary":true,"icon":"mdi:desk"$bm},
                            {"type":"custom:mushroom-template-card","vertical":true,"primary":"VMulti","secondary":"One\nTwo","multiline_secondary":true,"icon":"mdi:desk"$bm}
                        ]}
                    ]}]}]}""",
                    heightCss = 1800,
                )
                val cards = tiles(vv)
                assertEquals(4, cards.size)
                val id = "$dpi dpi b=$border"
                for (i in 1..3) assertIconCenteredInShape("$id c$i", cards[i])
                if (dpi == 160) {
                    // Measured in GeckoView (b002/b003): c1 (ofY=-0.2) Multi1=25/26, One=43/44; c2 (ofY=0.0) line 2 shifts +1 px.
                    val bOff = border
                    assertEquals("$id c1 primary", 25 + bOff, baselineIn(cards[1].mushroom!!.primary, cards[1]))
                    assertEquals("$id c2 primary", 25 + bOff, baselineIn(cards[2].mushroom!!.primary, cards[2]))
                    val c1Line2 = baselineIn(cards[1].mushroom!!.secondary, cards[1]) +
                        cards[1].mushroom!!.secondary.layout.getLineBaseline(1) - cards[1].mushroom!!.secondary.layout.getLineBaseline(0)
                    val c2Line2 = baselineIn(cards[2].mushroom!!.secondary, cards[2]) +
                        cards[2].mushroom!!.secondary.layout.getLineBaseline(1) - cards[2].mushroom!!.secondary.layout.getLineBaseline(0)
                    assertEquals("$id line 2 shifts +1 px as ofY moves -0.2 -> 0.0", c1Line2 + 1, c2Line2)
                }
            }
        }
    }

    /** Opus optional finding: vertical HA tile with features at 213 dpi places slider at GeckoView's exact 137 px top (not 135). */
    @Test fun verticalHaTileWithFeaturesAt213DpiAlignsFeatureBelowExactRowHeight() {
        val (vv, _) = render(
            213,
            """{"views":[{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[
                {"type":"tile","entity":"light.desk","vertical":true,"features":[{"type":"light-brightness"}],"grid_options":{"columns":12,"rows":"auto"}}
            ]}]}]}""",
        )
        val out = ArrayList<TileCardView>()
        fun walk(v: View) {
            if (v is TileCardView && v.mushroom == null) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(vv)
        val tile = out.single()
        val col = requireNotNull(tile.tileContainer)
        assertTrue(col.childCount >= 2)
        val slider = col.getChildAt(1)
        // Measured in GeckoView (b005 c4): slider top = 137 (was 135 before rowExactPx).
        assertEquals(137, GeckoSnap.topIn(slider, tile))
    }

    /**
     * Matrix sweep across standalone, stretched horizontal-stack, fixed sections slot, rows:auto, and stretched
     * conditional; horizontal, vertical, and multiline; with and without features; card_mod padding; LTR and RTL;
     * densities 1, 1.33, 1.5, 2, 2.625; borders 0, 1, 4.
     */
    @Test fun matrixSweepCentersGlyphInShapeAndAlignsLabels() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            for (border in listOf(0, 1, 4)) {
                for (rtl in listOf(false, true)) {
                    for (pad in listOf(0, 16)) {
                        val bm = borderMod(border, pad)
                        fun tpl(extra: String) = """{"type":"custom:mushroom-template-card","entity":"light.desk","primary":"Desk","secondary":"On","icon":"mdi:desk"$extra$bm}"""
                        val feat = ""","features":[{"type":"light-brightness"}]"""
                        val dash = """{"views":[{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[
                            ${tpl(""","grid_options":{"columns":6,"rows":"auto"}""")},
                            ${tpl(""","grid_options":{"columns":6,"rows":2}""")},
                            ${tpl(""","vertical":true,"grid_options":{"columns":6,"rows":"auto"}""")},
                            ${tpl(""","multiline_secondary":true,"grid_options":{"columns":6,"rows":"auto"}""")},
                            ${tpl(""","multiline_secondary":true,"grid_options":{"columns":6,"rows":2}""")},
                            ${tpl("""$feat,"grid_options":{"columns":12,"rows":"auto"}""")},
                            ${tpl(""","vertical":true$feat,"grid_options":{"columns":12,"rows":"auto"}""")},
                            ${tpl(""","vertical":true$feat,"grid_options":{"columns":12,"rows":3}""")},
                            {"type":"horizontal-stack","grid_options":{"columns":12,"rows":"auto"},"cards":[
                                ${tpl("")},
                                {"type":"custom:gap-card","height":140}
                            ]},
                            {"type":"horizontal-stack","grid_options":{"columns":12,"rows":"auto"},"cards":[
                                ${tpl(""","vertical":true""")},
                                {"type":"custom:gap-card","height":180}
                            ]},
                            {"type":"horizontal-stack","grid_options":{"columns":12,"rows":"auto"},"cards":[
                                ${tpl(""","multiline_secondary":true""")},
                                {"type":"custom:gap-card","height":140}
                            ]},
                            {"type":"horizontal-stack","grid_options":{"columns":12,"rows":"auto"},"cards":[
                                {"type":"conditional","conditions":[{"condition":"state","entity":"light.desk","state":"on"}],
                                 "card":${tpl("")}},
                                {"type":"custom:gap-card","height":140}
                            ]}
                        ]}]}]}"""
                        val (vv, dp) = render(dpi, dash, rtl = rtl, heightCss = 3200)
                        val cards = tiles(vv)
                        assertEquals(12, cards.size)
                        for ((i, card) in cards.withIndex()) {
                            val id = "dpi=$dpi b=$border rtl=$rtl pad=$pad card[$i]"
                            assertIconCenteredInShape(id, card)
                            val m = requireNotNull(card.mushroom)
                            val pBase = baselineIn(m.primary, card)
                            val sBase = baselineIn(m.secondary, card)
                            assertTrue("$id primary ($pBase) above secondary ($sBase)", pBase < sBase)
                            if (m.row.orientation == LinearLayout.VERTICAL) {
                                val shapeBottom = GeckoSnap.topIn(m.avatar, card) + m.avatar.height
                                assertTrue("$id vertical primary ($pBase) below shape ($shapeBottom)", pBase > shapeBottom)
                            } else {
                                // Horizontal: primary and secondary bracket the shape's vertical center.
                                val shapeTop = GeckoSnap.topIn(m.avatar, card)
                                val shapeBottom = shapeTop + m.avatar.height
                                assertTrue("$id horizontal labels [$pBase..$sBase] align with shape [$shapeTop..$shapeBottom]", pBase >= shapeTop && sBase <= shapeBottom + (12 * dp).toInt())
                            }
                        }
                    }
                }
            }
        }
    }
}
