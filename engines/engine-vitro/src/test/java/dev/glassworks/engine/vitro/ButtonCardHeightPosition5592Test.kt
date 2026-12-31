/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonGridLayout
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIcons
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Firefox 162.0.2 / button-card 7.1.1 parity for #5592 across all five panel densities (1, 1.33, 1.5, 2, 2.625)
 * and borders 0, 1, and 4 px: text box heights, `align-self`/`align-items: normal`, stretched padding floors,
 * narrow-room wrapping and empty `position: absolute` fields, and non-list `tooltip`/`spinner` styles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ButtonCardHeightPosition5592Test {
    private val store = EntityStore()

    @After
    fun resetLocale() = HaLocale.set(FrontendLocale(), notify = false)

    private fun reasons(json: String): Set<String> =
        LinkedHashSet<String>().also { ButtonCardCompat.check(JSONObject(json), it, LinkedHashSet()) }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun text(root: View, label: String): TextView =
        all(root).filterIsInstance<TextView>().single { it.visibility == View.VISIBLE && it.text.toString() == label }

    private fun posIn(child: View, ancestor: View): Pair<Int, Int> {
        var x = 0
        var y = 0
        var v: View? = child
        while (v != null && v !== ancestor) {
            x += v.left
            y += v.top
            v = v.parent as? View
        }
        return x to y
    }

    private fun buildCard(host: Activity, options: String, widthPx: Int, rtl: Boolean = false): CustomButtonCardView {
        HaLocale.set(FrontendLocale(language = if (rtl) "ar" else "en"), notify = false)
        val json = """{"type": "custom:button-card", $options}"""
        assertEquals("drawn natively", emptySet<String>(), reasons(json))
        val card = CustomButtonCardView(testContext(host, store), LovelaceParser.parseCard(JSONObject(json)))
        val page = FrameLayout(host).apply {
            clipChildren = false
            clipToPadding = false
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        page.addView(card, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        host.setContentView(page)
        idleMainLooper()
        page.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.AT_MOST),
        )
        page.layout(0, 0, widthPx, page.measuredHeight)
        return card
    }

    private fun inkBounds(bmp: Bitmap, left: Int, top: Int, right: Int, bottom: Int): IntArray? {
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = -1; var maxY = -1
        val x0 = left.coerceIn(0, bmp.width); val x1 = right.coerceIn(0, bmp.width)
        val y0 = top.coerceIn(0, bmp.height); val y1 = bottom.coerceIn(0, bmp.height)
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val c = bmp.getPixel(x, y)
                if (Color.red(c) > 150 && Color.green(c) > 150 && Color.blue(c) > 150) {
                    if (x < minX) minX = x; if (y < minY) minY = y
                    if (x > maxX) maxX = x; if (y > maxY) maxY = y
                }
            }
        }
        return if (maxX >= minX) intArrayOf(minX - left, minY - top, maxX - left, maxY - top) else null
    }

    private fun customDrawingOrderEnabled(card: CustomButtonCardView): Boolean {
        val grid = all(card).filterIsInstance<ButtonGridLayout>().single()
        val m = ViewGroup::class.java.getDeclaredMethod("isChildrenDrawingOrderEnabled")
        m.isAccessible = true
        return m.invoke(grid) as Boolean
    }

    private fun atPanelDensities(check: (Activity, Int, Float) -> Unit) {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val host = controller.get()
                check(host, dpi, host.resources.displayMetrics.density)
            }
        }
    }

    private fun borderDecl(px: Int): String = if (px == 0) """{"border": "none"}""" else """{"border": "${px}px solid #888"}"""

    private fun nearDev(msg: String, want: Int, got: Int) {
        assertTrue("$msg: want $want ±1 dev px (<2), got $got (diff=${abs(want - got)})", abs(want - got) <= 1)
    }

    @Test
    fun heightAndPositionAcrossAllFiveDensitiesAndThreeBordersMatchFirefox162() = atPanelDensities { host, dpi, dp ->
        fun px(css: Float): Int = (css * dp).roundToInt()
        val cardW = px(200f)
        val cardH = px(120f)
        for (borderCss in listOf(0, 1, 4)) {
            val b = CardSurface.borderPx(borderCss.toFloat(), dp)
            val padBoxW = cardW - 2 * b
            val padBoxH = cardH - 2 * b
            val padL = px(16f)
            val padR = px(26f) - padL
            val padT = px(12f)
            val padB = px(20f) - padT
            val gridW = padBoxW - padL - padR
            val gridH = padBoxH - padT - padB
            val row1H = gridH - px(40f)
            val card = buildCard(
                host,
                """"entity": "light.desk", "name": "TopL",
                    "show_state": true, "state_display": "BotR",
                    "show_label": true, "label": "PctPos",
                    "custom_fields": {"f": "FlowH"},
                    "styles": {
                        "card": [{"padding": "12px 10px 8px 16px"}, ${borderDecl(borderCss)}, {"height": "120px"}],
                        "grid": [{"grid-template-areas": "'i' 'f'"}, {"grid-template-rows": "40px 1fr"}],
                        "name": [{"position": "absolute"}, {"top": "4px"}, {"left": "6px"}, {"height": "30px"}, {"padding": "4px 0"}],
                        "state": [{"position": "absolute"}, {"bottom": "4px"}, {"right": "6px"}],
                        "label": [{"position": "absolute"}, {"top": "25%"}, {"left": "25%"}, {"height": "50%"}],
                        "custom_fields": {"f": [{"height": "50%"}, {"padding": "4px 0"}]}
                    }""",
                cardW,
            )
            val tag = "${dpi}dpi border=${borderCss}px (b=${b}px)"
            val name = text(card, "TopL")
            val state = text(card, "BotR")
            val label = text(card, "PctPos")
            val field = text(card, "FlowH")

            // Absolute name: border + inset, content-box height + vertical padding, TOP gravity.
            nearDev("$tag name.x", b + px(6f), posIn(name, card).first)
            nearDev("$tag name.y", b + px(4f), posIn(name, card).second)
            nearDev("$tag name.h", px(30f) + 2 * px(4f), name.height)
            assertEquals("$tag name gravity TOP", Gravity.TOP, name.gravity and Gravity.VERTICAL_GRAVITY_MASK)

            // Absolute state anchored to padding-box bottom-right (inside border).
            nearDev("$tag state.right", cardW - b - px(6f), posIn(state, card).first + state.width)
            nearDev("$tag state.bottom", cardH - b - px(4f), posIn(state, card).second + state.height)

            // Absolute label with % insets and % height against ha-card's padding box (cardW - 2b, cardH - 2b).
            nearDev("$tag label.x", b + (padBoxW * 0.25f).roundToInt(), posIn(label, card).first)
            nearDev("$tag label.y", b + (padBoxH * 0.25f).roundToInt(), posIn(label, card).second)
            nearDev("$tag label.h", (padBoxH * 0.5f).roundToInt(), label.height)
            assertEquals("$tag label gravity TOP", Gravity.TOP, label.gravity and Gravity.VERTICAL_GRAVITY_MASK)

            // Flow custom field with height: 50% + padding: 4px 0 in 1fr row inside border + card padding.
            val wantFieldH = (row1H * 0.5f).roundToInt() + 2 * px(4f)
            nearDev("$tag field.x", b + padL, posIn(field, card).first)
            nearDev("$tag field.w", gridW, field.width)
            nearDev("$tag field.h", wantFieldH, field.height)
            nearDev("$tag field.y", b + padT + px(40f) + Math.floorDiv(row1H - wantFieldH + 1, 2), posIn(field, card).second)
            assertEquals("$tag field gravity TOP", Gravity.TOP, field.gravity and Gravity.VERTICAL_GRAVITY_MASK)
        }
    }

    @Test
    fun alignSelfNormalAndGridAlignItemsNormalStretchAndTopAlignText() = atPanelDensities { host, dpi, dp ->
        fun px(css: Float): Int = (css * dp).roundToInt()
        val cardW = px(200f)
        for (borderCss in listOf(0, 1, 4)) {
            val b = CardSurface.borderPx(borderCss.toFloat(), dp)
            val innerH = px(100f) - 2 * b
            val tag = "${dpi}dpi border=${borderCss}px"

            // Firefox 162 R1: align-self: normal overrides default #container align-items: center and stretches to row height.
            val r1 = buildCard(
                host,
                """"show_icon": false, "name": "NormDef",
                    "styles": {"card": [{"padding": "0"}, ${borderDecl(borderCss)}, {"height": "100px"}],
                    "name": [{"align-self": "normal"}]}""",
                cardW,
            )
            val n1 = text(r1, "NormDef")
            nearDev("$tag R1 height", innerH, n1.height)
            nearDev("$tag R1 y", b, posIn(n1, r1).second)
            assertEquals("$tag R1 gravity TOP", Gravity.TOP, n1.gravity and Gravity.VERTICAL_GRAVITY_MASK)

            // Firefox 162 X1: grid align-items: normal stretches custom_field and top-aligns its text.
            val x1 = buildCard(
                host,
                """"show_icon": false, "show_name": false, "custom_fields": {"f": "NormalStretch"},
                    "styles": {"card": [{"padding": "0"}, ${borderDecl(borderCss)}, {"height": "100px"}],
                    "grid": [{"grid-template-areas": "'f'"}, {"grid-template-rows": "1fr"}, {"align-items": "normal"}]}""",
                cardW,
            )
            val f1 = text(x1, "NormalStretch")
            nearDev("$tag X1 height", innerH, f1.height)
            nearDev("$tag X1 y", b, posIn(f1, x1).second)
            assertEquals("$tag X1 gravity TOP", Gravity.TOP, f1.gravity and Gravity.VERTICAL_GRAVITY_MASK)

            // Firefox 162 R1b: abs with no insets and align-self/justify-self: normal aligns to container start, not center.
            val r1b = buildCard(
                host,
                """"show_icon": false, "name": "AbsNorm",
                    "styles": {"card": [{"padding": "10px"}, ${borderDecl(borderCss)}, {"height": "100px"}],
                    "name": [{"position": "absolute"}, {"align-self": "normal"}, {"justify-self": "normal"}]}""",
                cardW,
            )
            val nb = text(r1b, "AbsNorm")
            nearDev("$tag R1b x", b + px(10f), posIn(nb, r1b).first)
            nearDev("$tag R1b y", b + px(10f), posIn(nb, r1b).second)
        }
    }

    @Test
    fun stretchedPaddingExceedingAvailableRoomKeepsPaddingBoxSize() = atPanelDensities { host, dpi, dp ->
        fun px(css: Float): Int = (css * dp).roundToInt()
        val cardW = px(200f)
        for (borderCss in listOf(0, 1, 4)) {
            val b = CardSurface.borderPx(borderCss.toFloat(), dp)
            val tag = "${dpi}dpi border=${borderCss}px"

            // Firefox 162 E1, E2, C6: abs top+bottom and left+right stretch floors at CSS padding when avail < padding;
            // unset/auto self-alignment keeps the start inset without safe-clamping, while explicit stretch safe-clamps.
            val absPad = buildCard(
                host,
                """"show_icon": false, "show_name": false,
                    "custom_fields": {"fh": "PadBig", "fw": "PadW", "fs": "PadStr"},
                    "styles": {"card": [{"padding": "0"}, ${borderDecl(borderCss)}, {"height": "100px"}],
                    "custom_fields": {
                        "fh": [{"position": "absolute"}, {"top": "20px"}, {"bottom": "20px"}, {"left": "10px"}, {"padding": "40px 0"}],
                        "fw": [{"position": "absolute"}, {"top": "10px"}, {"left": "60px"}, {"right": "60px"}, {"padding": "0 60px"}],
                        "fs": [{"position": "absolute"}, {"top": "20px"}, {"bottom": "20px"}, {"left": "10px"}, {"padding": "40px 0"}, {"align-self": "stretch"}]
                    }}""",
                cardW,
            )
            val fh = text(absPad, "PadBig")
            val fw = text(absPad, "PadW")
            val fs = text(absPad, "PadStr")
            val padBoxH = px(100f) - 2 * b
            nearDev("$tag E1 h = padH (80dp)", 2 * px(40f), fh.height)
            nearDev("$tag E1 auto y stays at b + 20dp", b + px(20f), posIn(fh, absPad).second)
            nearDev("$tag E2 w = padW (120dp)", 2 * px(60f), fw.width)
            nearDev("$tag E2 auto x stays at b + 60dp", b + px(60f), posIn(fw, absPad).first)
            nearDev("$tag C6 explicit stretch h = padH (80dp)", 2 * px(40f), fs.height)
            nearDev("$tag C6 explicit stretch y safe-clamps", b + minOf(px(20f), padBoxH - fs.height), posIn(fs, absPad).second)

            // Firefox 162 X2: flow stretch with padding 30px 40px inside 60x40 grid cell keeps 80x60 padding box.
            val flowPad = buildCard(
                host,
                """"show_icon": false, "show_name": false,
                    "custom_fields": {"f": "FlowPadBig"},
                    "styles": {"card": [{"padding": "0"}, ${borderDecl(borderCss)}, {"height": "80px"}],
                    "grid": [{"grid-template-areas": "'f'"}, {"grid-template-columns": "60px"}, {"grid-template-rows": "40px"}, {"align-items": "stretch"}],
                    "custom_fields": {"f": [{"padding": "30px 40px"}]}}""",
                cardW,
            )
            val fp = text(flowPad, "FlowPadBig")
            nearDev("$tag X2 w = padW (80dp)", 2 * px(40f), fp.width)
            nearDev("$tag X2 h = padH (60dp)", 2 * px(30f), fp.height)
        }
    }

    @Test
    fun absoluteNarrowWrapAndEmptyFieldMatchFirefox162() = atPanelDensities { host, dpi, dp ->
        fun px(css: Float): Int = (css * dp).roundToInt()
        val cardW = px(200f)
        for (borderCss in listOf(0, 1, 4)) {
            val b = CardSurface.borderPx(borderCss.toFloat(), dp)
            val tag = "${dpi}dpi border=${borderCss}px"

            // Firefox 162 X3: abs wrapping text with availW (40) < padW (60) uses padW + longest word instead of collapsing.
            val wrapCard = buildCard(
                host,
                """"show_icon": false, "show_name": false,
                    "custom_fields": {"f": "Wrap words here"},
                    "styles": {"card": [{"padding": "0"}, ${borderDecl(borderCss)}, {"height": "120px"}],
                    "custom_fields": {"f": [{"position": "absolute"}, {"top": "10px"}, {"left": "160px"}, {"padding": "0 30px"}, {"white-space": "normal"}]}}""",
                cardW,
            )
            val wf = text(wrapCard, "Wrap words here")
            nearDev("$tag X3 x", b + px(160f), posIn(wf, wrapCard).first)
            assertTrue("$tag X3 width > padW (${wf.width} > ${2 * px(30f)})", wf.width > 2 * px(30f))
            assertTrue("$tag X3 wraps across multiple lines (${wf.lineCount})", wf.lineCount >= 2)

            // Firefox 162 X8: empty abs custom_field sizes to padding only without height, or height + padding with height.
            val emptyCard = buildCard(
                host,
                """"show_icon": false, "show_name": false,
                    "custom_fields": {"f1": "", "f2": ""},
                    "styles": {"card": [{"padding": "0"}, ${borderDecl(borderCss)}, {"height": "100px"}],
                    "custom_fields": {
                        "f1": [{"position": "absolute"}, {"top": "10px"}, {"left": "10px"}, {"padding": "4px 0"}],
                        "f2": [{"position": "absolute"}, {"top": "30px"}, {"left": "10px"}, {"height": "40px"}, {"padding": "4px 0"}]
                    }}""",
                cardW,
            )
            val empties = all(emptyCard).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isEmpty() }
            assertEquals("$tag X8 two empty fields", 2, empties.size)
            val f1 = empties.minBy { posIn(it, emptyCard).second }
            val f2 = empties.maxBy { posIn(it, emptyCard).second }
            nearDev("$tag X8 empty without height = padH (8dp)", 2 * px(4f), f1.height)
            nearDev("$tag X8 empty with height = 40dp + padH", px(40f) + 2 * px(4f), f2.height)
        }
    }

    @Test
    fun heightUnitsEmAutoPercentAndNoIconAbsoluteAlignMatchFirefox162() = atPanelDensities { host, dpi, dp ->
        fun px(css: Float): Int = (css * dp).roundToInt()
        val cardW = px(200f)
        for (borderCss in listOf(0, 1, 4)) {
            val b = CardSurface.borderPx(borderCss.toFloat(), dp)
            val padBoxH = px(120f) - 2 * b
            val tag = "${dpi}dpi border=${borderCss}px"

            // Firefox 162 H6 & H7: em height resolves against own font-size, else card font-size.
            val emCard = buildCard(
                host,
                """"show_icon": false, "name": "EmOwn", "show_label": true, "label": "EmCard",
                    "styles": {"card": [{"padding": "0"}, ${borderDecl(borderCss)}, {"font-size": "20px"}],
                    "name": [{"font-size": "24px"}, {"height": "2em"}],
                    "label": [{"height": "2em"}]}""",
                cardW,
            )
            nearDev("$tag H6 own font-size 2em = 48dp", px(48f), text(emCard, "EmOwn").height)
            nearDev("$tag H7 card font-size 2em = 40dp", px(40f), text(emCard, "EmCard").height)

            // Firefox 162 H20: no-icon sheet sets align-self: end on #name and start on #label; abs top+bottom honors both.
            val noIcon = buildCard(
                host,
                """"show_icon": false, "name": "NoIconN", "show_label": true, "label": "NoIconL",
                    "styles": {"card": [{"padding": "10px"}, ${borderDecl(borderCss)}, {"height": "120px"}],
                    "name": [{"position": "absolute"}, {"top": "10px"}, {"bottom": "20px"}],
                    "label": [{"position": "absolute"}, {"top": "10px"}, {"bottom": "20px"}]}""",
                cardW,
            )
            val nn = text(noIcon, "NoIconN")
            val nl = text(noIcon, "NoIconL")
            nearDev("$tag H20 name bottom at cardH - b - 20dp", b + padBoxH - px(20f), posIn(nn, noIcon).second + nn.height)
            nearDev("$tag H20 label top at b + 10dp", b + px(10f), posIn(nl, noIcon).second)
        }
    }

    @Test
    fun positionedPartsPaintAboveStaticFlowFieldsAsInCss() {
        RuntimeEnvironment.setQualifiers("w960dp-h1200dp-160dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = controller.get()
            val card = buildCard(
                host,
                """"show_icon": false, "show_name": false, "show_label": true, "label": "AbsL", "custom_fields": {"f": "FlowF"},
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "80px"}],
                    "grid": [{"grid-template-areas": "'f'"}, {"grid-template-rows": "1fr"}],
                    "label": [{"position": "absolute"}, {"top": "10px"}, {"left": "10px"}, {"width": "60px"}, {"height": "60px"}, {"background-color": "#6b4c24"}],
                    "custom_fields": {"f": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#4b2c5e"}]}}""",
                120,
            )
            val bmp = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
            card.draw(Canvas(bmp))
            // Label is before custom_fields in the DOM, but position: absolute paints over static flow (CSS 2.1 App. E).
            assertEquals(Color.rgb(0x6b, 0x4c, 0x24), bmp.getPixel(40, 40))
            assertEquals(Color.rgb(0x4b, 0x2c, 0x5e), bmp.getPixel(95, 40))
        }
    }

    @Test
    fun iconAndTranslucentPaintingOrderMatchFirefox162() {
        RuntimeEnvironment.setQualifiers("w960dp-h1200dp-160dpi")
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        // P3: styles.img_cell position: static is rejected to the web view.
        val p3Reasons = reasons(
            """{"type": "custom:button-card", "entity": "light.a", "styles": {"img_cell": [{"position": "static"}]}}""",
        )
        assertTrue("styles.img_cell position: static goes to web view, got $p3Reasons", p3Reasons.isNotEmpty())

        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = controller.get()
            fun sample(opts: String, x: Int = 20, y: Int = 15): Int {
                val card = buildCard(host, opts, 200)
                val bmp = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
                card.draw(Canvas(bmp))
                return bmp.getPixel(x, y)
            }
            // Firefox 162 P1: static custom_fields.i in area 'i' vs #img-cell (position: relative in styles.ts:250) -> #img-cell wins (#2266aa).
            assertEquals(
                Color.rgb(0x22, 0x66, 0xaa),
                sample(
                    """"entity": "light.a", "show_name": false, "custom_fields": {"i": "F"},
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "50px"}],
                    "grid": [{"grid-template-areas": "'i'"}, {"grid-template-rows": "1fr"}],
                    "img_cell": [{"background-color": "#2266aa"}],
                    "custom_fields": {"i": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}}""",
                ),
            )
            // Firefox 162 P2: abs custom_fields.i over #img-cell -> later DOM positioned child wins (#aa2222).
            assertEquals(
                Color.rgb(0xaa, 0x22, 0x22),
                sample(
                    """"entity": "light.a", "show_name": false, "custom_fields": {"i": "F"},
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "50px"}],
                    "grid": [{"grid-template-areas": "'i'"}, {"grid-template-rows": "1fr"}],
                    "img_cell": [{"background-color": "#2266aa"}],
                    "custom_fields": {"i": [{"position": "absolute"}, {"top": "0"}, {"left": "0"}, {"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}}""",
                ),
            )
            // Firefox 162 P4: static name with negative margin over #img-cell -> #img-cell wins (#2266aa).
            assertEquals(
                Color.rgb(0x22, 0x66, 0xaa),
                sample(
                    """"entity": "light.a", "name": "N",
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "50px"}],
                    "grid": [{"grid-template-areas": "'i' 'n'"}, {"grid-template-rows": "30px 20px"}],
                    "img_cell": [{"background-color": "#2266aa"}],
                    "name": [{"margin-top": "-25px"}, {"height": "30px"}, {"width": "100%"}, {"background-color": "#aa2222"}]}""",
                ),
            )
            // Firefox 162 O1: static name opacity: 0.8 paints in Step 8 above static custom_fields.n (blended green over red).
            val o1 = sample(
                """"entity": "light.a", "show_icon": false, "name": "N", "custom_fields": {"n": "F"},
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "50px"}],
                "grid": [{"grid-template-areas": "'n'"}, {"grid-template-rows": "1fr"}],
                "name": [{"opacity": "0.8"}, {"width": "100%"}, {"height": "100%"}, {"background-color": "#22aa22"}],
                "custom_fields": {"n": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}}""",
            )
            assertTrue("O1 expected green-dominant blend (Firefox 162: rgb(61,142,34)), got ${Color.red(o1)},${Color.green(o1)},${Color.blue(o1)}", Color.green(o1) > Color.red(o1) + 50)
            // Firefox 162 O2: static name opacity: 1 stays in normal flow -> later custom_fields.n wins (#aa2222).
            assertEquals(
                Color.rgb(0xaa, 0x22, 0x22),
                sample(
                    """"entity": "light.a", "show_icon": false, "name": "N", "custom_fields": {"n": "F"},
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "50px"}],
                    "grid": [{"grid-template-areas": "'n'"}, {"grid-template-rows": "1fr"}],
                    "name": [{"opacity": "1"}, {"width": "100%"}, {"height": "100%"}, {"background-color": "#22aa22"}],
                    "custom_fields": {"n": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}}""",
                ),
            )
            // Firefox 162 O3: static name opacity: 0.8 vs abs custom_fields.n -> later DOM Step 8 wins (#aa2222).
            assertEquals(
                Color.rgb(0xaa, 0x22, 0x22),
                sample(
                    """"entity": "light.a", "show_icon": false, "name": "N", "custom_fields": {"n": "F"},
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "50px"}],
                    "grid": [{"grid-template-areas": "'n'"}, {"grid-template-rows": "1fr"}],
                    "name": [{"opacity": "0.8"}, {"width": "100%"}, {"height": "100%"}, {"background-color": "#22aa22"}],
                    "custom_fields": {"n": [{"position": "absolute"}, {"top": "0"}, {"left": "0"}, {"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}}""",
                ),
            )
            // Firefox 162 O4: #img-cell vs static custom_fields.i opacity: 0.8 -> later DOM Step 8 wins (blended red over blue).
            val o4 = sample(
                """"entity": "light.a", "show_name": false, "custom_fields": {"i": "F"},
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "50px"}],
                "grid": [{"grid-template-areas": "'i'"}, {"grid-template-rows": "1fr"}],
                "img_cell": [{"background-color": "#2266aa"}],
                "custom_fields": {"i": [{"opacity": "0.8"}, {"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}}""",
            )
            assertTrue("O4 expected red-dominant blend (Firefox 162: rgb(142,47,61)), got ${Color.red(o4)},${Color.green(o4)},${Color.blue(o4)}", Color.red(o4) > Color.blue(o4) + 50)
        }
    }

    @Test
    fun customDrawingOrderEnabledOnlyWhenOrderDiffers() {
        RuntimeEnvironment.setQualifiers("w960dp-h1200dp-160dpi")
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "A")))
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = controller.get()
            // Normal card: #img-cell in its own row, no overlap -> custom drawing order OFF.
            val plain = buildCard(host, """"entity": "light.a", "name": "Desk", "show_state": true""", 200)
            assertFalse("normal card must not enable custom drawing order", customDrawingOrderEnabled(plain))

            // Only the last child is absolute (no later static child) -> custom drawing order OFF.
            val lastAbs = buildCard(
                host,
                """"entity": "light.a", "name": "Desk", "custom_fields": {"f": "Badge"},
                    "styles": {"custom_fields": {"f": [{"position": "absolute"}, {"top": "4px"}, {"right": "4px"}]}}""",
                200,
            )
            assertFalse("last-child absolute card must not enable custom drawing order", customDrawingOrderEnabled(lastAbs))

            // #img-cell overlapped by static custom_fields.i -> custom drawing order ON.
            val iconOverlap = buildCard(
                host,
                """"entity": "light.a", "show_name": false, "custom_fields": {"i": "F"},
                    "styles": {"card": [{"padding": "0"}, {"height": "50px"}],
                    "grid": [{"grid-template-areas": "'i'"}, {"grid-template-rows": "1fr"}],
                    "custom_fields": {"i": [{"width": "100%"}, {"height": "100%"}]}}""",
                200,
            )
            assertTrue("icon overlapped by static field must enable custom drawing order", customDrawingOrderEnabled(iconOverlap))

            // Positioned label before static custom_fields.f -> custom drawing order ON.
            val absLabel = buildCard(
                host,
                """"show_icon": false, "show_name": false, "show_label": true, "label": "L", "custom_fields": {"f": "F"},
                    "styles": {"label": [{"position": "absolute"}, {"top": "0"}, {"left": "0"}]}""",
                200,
            )
            assertTrue("absolute label before static field must enable custom drawing order", customDrawingOrderEnabled(absLabel))

            // Translucent static name before static custom_fields.n -> custom drawing order ON.
            val translucent = buildCard(
                host,
                """"show_icon": false, "name": "N", "custom_fields": {"n": "F"},
                    "styles": {"name": [{"opacity": "0.8"}]}""",
                200,
            )
            assertTrue("translucent name before static field must enable custom drawing order", customDrawingOrderEnabled(translucent))
        }
    }

    @Test
    fun stateOpacityChangeInvalidatesGridOnlyWhenDrawingOrderChanges() {
        RuntimeEnvironment.setQualifiers("w960dp-h1200dp-160dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = controller.get()
            // Case 1: opacity 1 -> 0.8 via state change (same sizes) changes drawing order -> grid invalidated & pixel flips.
            store.putLocal(EntityState("light.op", "off", mapOf("friendly_name" to "Op")))
            val flipCard = buildCard(
                host,
                """"entity": "light.op", "show_icon": false, "name": "N", "custom_fields": {"n": "F"},
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "50px"}],
                    "grid": [{"grid-template-areas": "'n'"}, {"grid-template-rows": "1fr"}],
                    "name": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#22aa22"}],
                    "custom_fields": {"n": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}},
                    "state": [{"value": "on", "styles": {"name": [{"opacity": "0.8"}]}}]""",
                200,
            )
            val flipGrid = all(flipCard).filterIsInstance<ButtonGridLayout>().single()
            val beforeBmp = Bitmap.createBitmap(flipCard.width, flipCard.height, Bitmap.Config.ARGB_8888)
            flipCard.draw(Canvas(beforeBmp))
            assertEquals(Color.rgb(0xaa, 0x22, 0x22), beforeBmp.getPixel(20, 15))

            Shadows.shadowOf(flipGrid).clearWasInvalidated()
            store.putLocal(EntityState("light.op", "on", mapOf("friendly_name" to "Op")))
            idleMainLooper()
            assertTrue("grid must invalidate when state change alters drawing order", Shadows.shadowOf(flipGrid).wasInvalidated())
            val afterBmp = Bitmap.createBitmap(flipCard.width, flipCard.height, Bitmap.Config.ARGB_8888)
            flipCard.draw(Canvas(afterBmp))
            val flipped = afterBmp.getPixel(20, 15)
            assertTrue("overlap pixel must flip to translucent green on top, got ${Color.red(flipped)},${Color.green(flipped)},${Color.blue(flipped)}", Color.green(flipped) > Color.red(flipped) + 50)

            // Case 2: opacity 0.8 -> 0.6 keeps the exact same drawing order -> grid is not invalidated by refreshDrawingOrder.
            store.putLocal(EntityState("light.same", "off", mapOf("friendly_name" to "Same")))
            val sameCard = buildCard(
                host,
                """"entity": "light.same", "show_icon": false, "name": "N", "custom_fields": {"n": "F"},
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "50px"}],
                    "grid": [{"grid-template-areas": "'n'"}, {"grid-template-rows": "1fr"}],
                    "name": [{"opacity": "0.8"}, {"width": "100%"}, {"height": "100%"}, {"background-color": "#22aa22"}],
                    "custom_fields": {"n": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}},
                    "state": [{"value": "on", "styles": {"name": [{"opacity": "0.6"}]}}]""",
                200,
            )
            val sameGrid = all(sameCard).filterIsInstance<ButtonGridLayout>().single()
            Shadows.shadowOf(sameGrid).clearWasInvalidated()
            store.putLocal(EntityState("light.same", "on", mapOf("friendly_name" to "Same")))
            idleMainLooper()
            assertFalse("grid must not invalidate when drawing order is unchanged", Shadows.shadowOf(sameGrid).wasInvalidated())
        }
    }

    @Test
    fun contentSizedCardWithRelaxedTextMatchesFreshCardAcrossRemeasures() = atPanelDensities { host, dpi, dp ->
        fun px(css: Float): Int = (css * dp).roundToInt()
        val w1 = px(200f)
        val w2 = px(260f)
        val tag = "${dpi}dpi"
        // Content-sized card (no fixed card height) with both a wrapping relaxed text (explicit line-height so exactTextOf uses lineCount)
        // and a single-line relaxed text with % padding.
        val opts = """"show_icon": false, "show_name": false, "custom_fields": {"w": "a b cccc", "p": "PadW"},
            "styles": {"card": [{"padding": "0"}, {"border": "none"}],
            "grid": [{"grid-template-areas": "'w' 'p'"}, {"grid-template-columns": "80px"}, {"grid-template-rows": "auto auto"}],
            "custom_fields": {
                "w": [{"align-self": "stretch"}, {"justify-self": "stretch"}, {"padding": "0 40px"}, {"white-space": "normal"}, {"line-height": "20px"}],
                "p": [{"align-self": "stretch"}, {"justify-self": "stretch"}, {"padding": "30px 50%"}]
            }}"""
        val reused = buildCard(host, opts, w1)
        // Measure a second time at the exact same width w1.
        reused.measure(
            View.MeasureSpec.makeMeasureSpec(w1, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val fresh1 = buildCard(host, opts, w1)
        assertEquals("$tag same-width remeasure height", fresh1.measuredHeight, reused.measuredHeight)
        assertEquals("$tag same-width remeasure exactHeightPx", fresh1.exactHeightPx, reused.exactHeightPx, 0.01f)
        assertEquals("$tag same-width remeasure w height", text(fresh1, "a b cccc").measuredHeight, text(reused, "a b cccc").measuredHeight)
        assertEquals("$tag same-width remeasure p width", text(fresh1, "PadW").measuredWidth, text(reused, "PadW").measuredWidth)

        // Now measure the reused card at a different width w2 and compare to a fresh card built at w2.
        reused.measure(
            View.MeasureSpec.makeMeasureSpec(w2, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        reused.layout(0, 0, w2, reused.measuredHeight)
        val fresh2 = buildCard(host, opts, w2)
        assertEquals("$tag width-change remeasure height", fresh2.measuredHeight, reused.measuredHeight)
        assertEquals("$tag width-change remeasure exactHeightPx", fresh2.exactHeightPx, reused.exactHeightPx, 0.01f)
        val rw = text(reused, "a b cccc"); val fw = text(fresh2, "a b cccc")
        assertEquals("$tag width-change w size", fw.measuredWidth to fw.measuredHeight, rw.measuredWidth to rw.measuredHeight)
        val rp = text(reused, "PadW"); val fp = text(fresh2, "PadW")
        assertEquals("$tag width-change p size", fp.measuredWidth to fp.measuredHeight, rp.measuredWidth to rp.measuredHeight)
        assertEquals("$tag width-change p padding", listOf(fp.paddingLeft, fp.paddingTop, fp.paddingRight, fp.paddingBottom), listOf(rp.paddingLeft, rp.paddingTop, rp.paddingRight, rp.paddingBottom))
    }

    @Test
    fun paddingFilledBoxShowsTextInEndPaddingAcrossDensitiesAndRtl() = atPanelDensities { host, dpi, dp ->
        fun px(css: Float): Int = (css * dp).roundToInt()
        val cardW = px(200f)
        val tag = "${dpi}dpi"

        // Absolute PadBig (vertical content=0) + PadW (horizontal content=0) in LTR & RTL.
        for (rtl in listOf(false, true)) {
            val dir = if (rtl) "rtl" else "ltr"
            val padBigCard = buildCard(
                host,
                """"show_icon": false, "show_name": false, "custom_fields": {"fh": "PadBig"},
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "100px"}],
                    "custom_fields": {
                        "fh": [{"position": "absolute"}, {"top": "20px"}, {"bottom": "20px"}, {"left": "10px"}, {"padding": "40px 0"}, {"color": "#ffffff"}, {"background-color": "#244669"}]
                    }}""",
                cardW,
                rtl = rtl,
            )
            val fh = text(padBigCard, "PadBig")
            nearDev("$tag $dir PadBig box height = 80dp", px(80f), fh.height)
            val fhBmp = Bitmap.createBitmap(padBigCard.width, padBigCard.height, Bitmap.Config.ARGB_8888)
            padBigCard.draw(Canvas(fhBmp))
            val (fhx, fhy) = posIn(fh, padBigCard)
            val fhInk = inkBounds(fhBmp, fhx, fhy, fhx + fh.width, fhy + fh.height)
            assertNotNull("$tag $dir PadBig must draw text into bottom padding", fhInk)
            assertTrue("$tag $dir PadBig text starts at padTop (${px(40f)}), got minY=${fhInk!![1]}", fhInk[1] >= px(40f) - 1)
            assertTrue("$tag $dir PadBig text stays inside box (${fh.height}), got maxY=${fhInk[3]}", fhInk[3] < fh.height)

            val padWCard = buildCard(
                host,
                """"show_icon": false, "show_name": false, "custom_fields": {"fw": "PadW"},
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "100px"}],
                    "custom_fields": {
                        "fw": [{"position": "absolute"}, {"top": "10px"}, {"left": "60px"}, {"right": "60px"}, {"padding": "0 60px"}, {"color": "#ffffff"}, {"background-color": "#426842"}]
                    }}""",
                cardW,
                rtl = rtl,
            )
            val fw = text(padWCard, "PadW")
            nearDev("$tag $dir PadW box width = 120dp", px(120f), fw.width)
            val fwBmp = Bitmap.createBitmap(padWCard.width, padWCard.height, Bitmap.Config.ARGB_8888)
            padWCard.draw(Canvas(fwBmp))
            val (fwx, fwy) = posIn(fw, padWCard)
            val fwInk = inkBounds(fwBmp, fwx, fwy, fwx + fw.width, fwy + fw.height)
            assertNotNull("$tag $dir PadW must draw text into end padding", fwInk)
            if (!rtl) {
                assertTrue("$tag ltr PadW text starts at padLeft (${px(60f)}), got minX=${fwInk!![0]}", fwInk[0] >= px(60f) - 1)
            } else {
                assertTrue("$tag rtl PadW text ends at w - padRight (${px(60f)}), got maxX=${fwInk!![2]}", fwInk[2] <= px(60f) + 1)
            }

            // Grid stretched box with padding exceeding cell size (60x40 cell, pad 30 40 -> 80x60 box, content 0x0).
            val gridCard = buildCard(
                host,
                """"show_icon": false, "show_name": false, "custom_fields": {"f": "PadW"},
                    "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "100px"}],
                    "grid": [{"grid-template-areas": "'f'"}, {"grid-template-columns": "60px"}, {"grid-template-rows": "40px"}],
                    "custom_fields": {"f": [{"align-self": "stretch"}, {"justify-self": "stretch"}, {"padding": "30px 40px"}, {"color": "#ffffff"}, {"background-color": "#244669"}]}}""",
                cardW,
                rtl = rtl,
            )
            val gf = text(gridCard, "PadW")
            nearDev("$tag $dir GridPadBoth w = 80dp", px(80f), gf.width)
            nearDev("$tag $dir GridPadBoth h = 60dp", px(60f), gf.height)
            // Re-measuring must restore clip/ellipsize/horizontal-scrolling cleanly so "PadW" stays on one unbounded line.
            gridCard.measure(
                View.MeasureSpec.makeMeasureSpec(cardW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(px(100f), View.MeasureSpec.EXACTLY),
            )
            gridCard.layout(0, 0, cardW, gridCard.measuredHeight)
            assertEquals("$tag $dir GridPadBoth keeps whole text on line 0 after re-measure", gf.layout.text.length, gf.layout.getLineEnd(0))
            val gbmp = Bitmap.createBitmap(gridCard.width, gridCard.height, Bitmap.Config.ARGB_8888)
            gridCard.draw(Canvas(gbmp))
            val (gx, gy) = posIn(gf, gridCard)
            val gInk = inkBounds(gbmp, gx, gy, gx + gf.width, gy + gf.height)
            assertNotNull("$tag $dir GridPadBoth must draw text into end/bottom padding", gInk)
            assertTrue("$tag $dir GridPadBoth text starts at padTop (${px(30f)}), got minY=${gInk!![1]}", gInk[1] >= px(30f) - 1)
            if (!rtl) {
                assertTrue("$tag ltr GridPadBoth text starts at padLeft (${px(40f)}), got minX=${gInk[0]}", gInk[0] >= px(40f) - 1)
            } else {
                assertTrue("$tag rtl GridPadBoth text ends at w - padRight (${px(40f)}), got maxX=${gInk[2]}", gInk[2] <= px(40f) + 1)
            }
        }

        // Ellipsis threshold (Firefox 162 PartialH): contentW=40dp keeps ellipsis inside content box; contentW=10dp spills into end padding.
        val partialCard = buildCard(
            host,
            """"show_icon": false, "show_name": false, "custom_fields": {"f1": "PadW", "f2": "VeryLongPadText123456"},
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "70px"}],
                "custom_fields": {
                    "f1": [{"position": "absolute"}, {"top": "4px"}, {"left": "50px"}, {"right": "50px"}, {"padding": "0 45px"}, {"color": "#ffffff"}, {"background-color": "#426842"}],
                    "f2": [{"position": "absolute"}, {"top": "34px"}, {"left": "40px"}, {"right": "40px"}, {"padding": "0 40px"}, {"color": "#ffffff"}, {"background-color": "#244669"}]
                }}""",
            cardW,
        )
        val f1 = text(partialCard, "PadW")
        val f2 = text(partialCard, "VeryLongPadText123456")
        val pbmp = Bitmap.createBitmap(partialCard.width, partialCard.height, Bitmap.Config.ARGB_8888)
        partialCard.draw(Canvas(pbmp))
        val (f1x, f1y) = posIn(f1, partialCard)
        val f1Ink = inkBounds(pbmp, f1x, f1y, f1x + f1.width, f1y + f1.height)
        assertNotNull("$tag PartialH f1 (contentW=10dp) must spill into right padding", f1Ink)
        assertTrue("$tag PartialH f1 spills past content right (${px(55f)}), got maxX=${f1Ink!![2]}", f1Ink[2] > px(65f))
        val (f2x, f2y) = posIn(f2, partialCard)
        val f2Ink = inkBounds(pbmp, f2x, f2y, f2x + f2.width, f2y + f2.height)
        assertNotNull("$tag PartialH f2 (contentW=40dp) draws ellipsized text", f2Ink)
        assertTrue("$tag PartialH f2 stays inside content right (${px(80f)}), got maxX=${f2Ink!![2]}", f2Ink[2] <= px(80f) + 1)
    }

    @Test
    fun nonListTooltipAndSpinnerStylesGoToWebViewWithButtonCardError() {
        for (bad in listOf(
            """{"type": "custom:button-card", "entity": "light.a", "styles": {"tooltip": {"color": "red"}}}""",
            """{"type": "custom:button-card", "entity": "light.a", "styles": {"spinner": {"color": "red"}}}""",
            """{"type": "custom:button-card", "entity": "light.a", "styles": {"tooltip": 3}}""",
            """{"type": "custom:button-card", "entity": "light.a", "styles": {"spinner": true}}""",
            """{"type": "custom:button-card", "entity": "light.a", "state": [{"value": "on", "styles": {"tooltip": {"color": "red"}}}]}""",
            """{"type": "custom:button-card", "entity": "light.a", "state": [{"value": "on", "styles": {"spinner": {"color": "red"}}}]}""",
        )) {
            val r = reasons(bad)
            assertTrue("expected button-card error reason for $bad, got $r", r.any { "button-card itself shows an error for this" in it })
        }
        for (ok in listOf(
            """{"type": "custom:button-card", "entity": "light.a", "styles": {"tooltip": [{"color": "red"}]}}""",
            """{"type": "custom:button-card", "entity": "light.a", "styles": {"spinner": [{"color": "red"}]}}""",
            """{"type": "custom:button-card", "entity": "light.a", "styles": {"tooltip": "color: red"}}""",
            """{"type": "custom:button-card", "entity": "light.a", "styles": {"spinner": false}}""",
        )) {
            assertEquals("drawn natively: $ok", emptySet<String>(), reasons(ok))
        }
    }

    @Test
    fun renderSideBySidePicturesWhenRequested() {
        val dir = System.getProperty("vitro.mockupDir")?.let(::File) ?: return
        dir.mkdirs()
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        for (dpi in listOf(160, 240)) {
            RuntimeEnvironment.setQualifiers("w960dp-h1200dp-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val host = controller.get()
                MdiIcons.init(host)
                MdiIcons.catalogSize()
                val dp = host.resources.displayMetrics.density
                val cardW = (200 * dp).roundToInt()
                val gap = (10 * dp).roundToInt()
                val theme = testTheme(dark = true)
                val col = LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(gap, gap, gap, gap)
                    setBackgroundColor(Color.rgb(20, 22, 26))
                }
                val cases = listOf(
                    """"entity": "light.desk", "name": "TopL", "show_state": true, "state_display": "BotR", "show_label": true, "label": "PctPos", "custom_fields": {"f": "FlowH"},
                        "styles": {"card": [{"padding": "12px 10px 8px 16px"}, {"border": "none"}, {"height": "120px"}],
                        "grid": [{"grid-template-areas": "'i' 'f'"}, {"grid-template-rows": "40px 1fr"}],
                        "name": [{"position": "absolute"}, {"top": "4px"}, {"left": "6px"}, {"height": "30px"}, {"padding": "4px 0"}, {"background-color": "#244669"}],
                        "state": [{"position": "absolute"}, {"bottom": "4px"}, {"right": "6px"}, {"background-color": "#426842"}],
                        "label": [{"position": "absolute"}, {"top": "25%"}, {"left": "25%"}, {"height": "50%"}, {"background-color": "#6b4c24"}],
                        "custom_fields": {"f": [{"height": "50%"}, {"padding": "4px 0"}, {"background-color": "#4b2c5e"}]}}""",
                    """"entity": "light.desk", "name": "TopL", "show_state": true, "state_display": "BotR", "show_label": true, "label": "PctPos", "custom_fields": {"f": "FlowH"},
                        "styles": {"card": [{"padding": "12px 10px 8px 16px"}, {"border": "4px solid #888"}, {"height": "120px"}],
                        "grid": [{"grid-template-areas": "'i' 'f'"}, {"grid-template-rows": "40px 1fr"}],
                        "name": [{"position": "absolute"}, {"top": "4px"}, {"left": "6px"}, {"height": "30px"}, {"padding": "4px 0"}, {"background-color": "#244669"}],
                        "state": [{"position": "absolute"}, {"bottom": "4px"}, {"right": "6px"}, {"background-color": "#426842"}],
                        "label": [{"position": "absolute"}, {"top": "25%"}, {"left": "25%"}, {"height": "50%"}, {"background-color": "#6b4c24"}],
                        "custom_fields": {"f": [{"height": "50%"}, {"padding": "4px 0"}, {"background-color": "#4b2c5e"}]}}""",
                    """"show_icon": false, "name": "NormDef",
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "90px"}],
                        "name": [{"align-self": "normal"}, {"background-color": "#244669"}]}""",
                    """"show_icon": false, "show_name": false, "custom_fields": {"fh": "PadBig", "fw": "PadW"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "100px"}],
                        "custom_fields": {
                            "fh": [{"position": "absolute"}, {"top": "20px"}, {"bottom": "20px"}, {"left": "10px"}, {"padding": "40px 0"}, {"background-color": "#244669"}],
                            "fw": [{"position": "absolute"}, {"top": "10px"}, {"left": "60px"}, {"right": "60px"}, {"padding": "0 60px"}, {"background-color": "#426842"}]
                        }}""",
                    """"show_icon": false, "show_name": false, "custom_fields": {"f": "Wrap words here"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "100px"}],
                        "custom_fields": {"f": [{"position": "absolute"}, {"top": "10px"}, {"left": "120px"}, {"padding": "0 30px"}, {"white-space": "normal"}, {"background-color": "#244669"}]}}""",
                )
                for (opts in cases) {
                    val json = """{"type": "custom:button-card", $opts}"""
                    val card = CustomButtonCardView(testContext(host, store, theme = theme), LovelaceParser.parseCard(JSONObject(json)))
                    col.addView(card, LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
                }
                host.setContentView(col)
                idleMainLooper()
                val totalW = cardW + 2 * gap
                col.measure(
                    View.MeasureSpec.makeMeasureSpec(totalW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST),
                )
                col.layout(0, 0, totalW, col.measuredHeight)
                val out = Bitmap.createBitmap(col.width.coerceAtLeast(1), col.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                col.draw(Canvas(out))
                File(dir, "vitro-5592-${dpi}dpi.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }

                // Review side-by-side: Card 4 (LTR + RTL), Grid padded stretch, and painting-order overlaps (P1, P2, O1).
                val reviewCases = listOf(
                    false to """"show_icon": false, "show_name": false, "custom_fields": {"fh": "PadBig", "fw": "PadW"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "100px"}],
                        "custom_fields": {
                            "fh": [{"position": "absolute"}, {"top": "20px"}, {"bottom": "20px"}, {"left": "10px"}, {"padding": "40px 0"}, {"background-color": "#244669"}],
                            "fw": [{"position": "absolute"}, {"top": "10px"}, {"left": "60px"}, {"right": "60px"}, {"padding": "0 60px"}, {"background-color": "#426842"}]
                        }}""",
                    true to """"show_icon": false, "show_name": false, "custom_fields": {"fh": "PadBig", "fw": "PadW"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "100px"}],
                        "custom_fields": {
                            "fh": [{"position": "absolute"}, {"top": "20px"}, {"bottom": "20px"}, {"left": "10px"}, {"padding": "40px 0"}, {"background-color": "#244669"}],
                            "fw": [{"position": "absolute"}, {"top": "10px"}, {"left": "60px"}, {"right": "60px"}, {"padding": "0 60px"}, {"background-color": "#426842"}]
                        }}""",
                    false to """"show_icon": false, "show_name": false, "custom_fields": {"f": "PadW"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "80px"}],
                        "grid": [{"grid-template-areas": "'f'"}, {"grid-template-columns": "60px"}, {"grid-template-rows": "40px"}],
                        "custom_fields": {"f": [{"align-self": "stretch"}, {"justify-self": "stretch"}, {"padding": "30px 40px"}, {"background-color": "#244669"}]}}""",
                    false to """"entity": "light.desk", "show_name": false, "custom_fields": {"i": "StaticUnder"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "60px"}],
                        "grid": [{"grid-template-areas": "'i'"}, {"grid-template-rows": "1fr"}],
                        "img_cell": [{"width": "60%"}, {"background-color": "#2266aa"}],
                        "custom_fields": {"i": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}}""",
                    false to """"entity": "light.desk", "show_name": false, "custom_fields": {"i": "AbsOver"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "60px"}],
                        "grid": [{"grid-template-areas": "'i'"}, {"grid-template-rows": "1fr"}],
                        "img_cell": [{"background-color": "#2266aa"}],
                        "custom_fields": {"i": [{"position": "absolute"}, {"top": "12px"}, {"left": "40px"}, {"width": "120px"}, {"height": "36px"}, {"background-color": "#aa2222"}]}}""",
                    false to """"show_icon": false, "name": "Op0.8Over", "custom_fields": {"n": "StaticUnder"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "60px"}],
                        "grid": [{"grid-template-areas": "'n'"}, {"grid-template-rows": "1fr"}],
                        "name": [{"opacity": "0.8"}, {"width": "65%"}, {"height": "100%"}, {"background-color": "#22aa22"}],
                        "custom_fields": {"n": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}}""",
                )
                val rendered = reviewCases.map { (rtl, opts) ->
                    HaLocale.set(FrontendLocale(language = if (rtl) "ar" else "en"), notify = false)
                    val json = """{"type": "custom:button-card", $opts}"""
                    val wrap = FrameLayout(host).apply {
                        layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    }
                    val card = CustomButtonCardView(testContext(host, store, theme = theme), LovelaceParser.parseCard(JSONObject(json)))
                    wrap.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT))
                    host.setContentView(wrap)
                    idleMainLooper()
                    wrap.measure(
                        View.MeasureSpec.makeMeasureSpec(cardW, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.AT_MOST),
                    )
                    wrap.layout(0, 0, cardW, wrap.measuredHeight)
                    Bitmap.createBitmap(cardW, wrap.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { b ->
                        wrap.draw(Canvas(b))
                    }
                }
                HaLocale.set(FrontendLocale(), notify = false)
                val totalH = gap + rendered.sumOf { it.height + gap }
                val rout = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
                val rc = Canvas(rout)
                rc.drawColor(Color.rgb(20, 22, 26))
                var ry = gap
                for (b in rendered) {
                    rc.drawBitmap(b, gap.toFloat(), ry.toFloat(), null)
                    ry += b.height + gap
                }
                File(dir, "vitro-5592-review-${dpi}dpi.png").outputStream().use { rout.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
