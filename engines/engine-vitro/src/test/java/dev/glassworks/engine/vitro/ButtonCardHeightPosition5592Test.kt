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

    private fun buildCard(host: Activity, options: String, widthPx: Int): CustomButtonCardView {
        val json = """{"type": "custom:button-card", $options}"""
        assertEquals("drawn natively", emptySet<String>(), reasons(json))
        val card = CustomButtonCardView(testContext(host, store), LovelaceParser.parseCard(JSONObject(json)))
        val page = FrameLayout(host).apply { clipChildren = false; clipToPadding = false }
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
            }
        }
    }
}
