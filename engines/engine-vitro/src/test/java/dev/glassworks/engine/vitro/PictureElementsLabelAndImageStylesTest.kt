/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ElementBoxStyle
import dev.glassworks.engine.vitro.cards.ElementPadding
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
import kotlin.math.abs

/**
 * HA `picture-elements` `state-label` styles (`border*`, `border-radius`, `box-shadow`, `text-align`, `display`,
 * `overflow`) and `image` `padding` (#3994; verified against HA 2026.10–2026.12).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h600dp-land-mdpi")
class PictureElementsLabelAndImageStylesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf(*attrs)))
        idleMainLooper()
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun pngDataUri(w: Int, h: Int, color: Int): String {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val bytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        return "data:image/png;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun buildCard(elements: String, widthPx: Int = 382, rtl: Boolean = false, bgColor: Int = Color.BLACK): Pair<PictureElementsCardView, ViewGroup> {
        val oldFlags = activity.applicationInfo.flags
        if (rtl) activity.applicationInfo.flags = oldFlags or ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val bg = pngDataUri(20, 10, bgColor)
            val ctx = testContext(activity, store, testTheme())
            val card = PictureElementsCardView(
                ctx,
                LovelaceParser.parseCard(
                    JSONObject("""{"type":"picture-elements","image":"$bg","aspect_ratio":"2:1","elements":[$elements]}"""),
                ),
            )
            val host = FrameLayout(activity).apply { layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR }
            host.addView(card, FrameLayout.LayoutParams(widthPx + 2, ViewGroup.LayoutParams.WRAP_CONTENT))
            activity.setContentView(host)
            val deadline = System.nanoTime() + 2_000_000_000L
            while (System.nanoTime() < deadline) {
                idleMainLooper()
                val pending = all(card).filterIsInstance<ImageView>().any { it.visibility == View.VISIBLE && it.drawable == null }
                if (!pending) break
                Thread.sleep(5)
            }
            idleMainLooper()
            host.measure(MeasureSpec.makeMeasureSpec(widthPx + 2, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            host.layout(0, 0, host.measuredWidth, host.measuredHeight)
            val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
            return card to floor
        } finally {
            activity.applicationInfo.flags = oldFlags
        }
    }

    private fun render(floor: ViewGroup): Bitmap {
        val out = Bitmap.createBitmap(floor.width, floor.height, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.BLACK)
        floor.draw(Canvas(out))
        return out
    }

    @Test fun stateLabelAndImageStylesRouteNativelyAndUnsupportedFallBack() {
        fun reason(element: String) = WebFallback.cardReason(
            LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/x.png","elements":[$element]}""")),
        )
        for (style in listOf(
            """"border":"2px solid red"""",
            """"border":"1px solid rgba(255, 255, 255, 0.5)"""",
            """"border":"none"""",
            """"border":0""",
            """"border-top":"3px solid #00ff00","border-left-width":"4px","border-left-style":"solid","border-left-color":"currentcolor"""",
            """"border-width":"1px 2px 3px 4px","border-style":"solid none solid solid","border-color":"#ff0000"""",
            """"border-radius":"8px"""",
            """"border-radius":"4px 8px 12px 16px"""",
            """"border-radius":"50%"""",
            """"border-radius":0""",
            """"box-shadow":"0 2px 6px rgba(0, 0, 0, 0.4)"""",
            """"box-shadow":"0 0 0 2px #ff0000, 2px 4px 8px black"""",
            """"box-shadow":"none"""",
            """"text-align":"left"""",
            """"text-align":"right"""",
            """"text-align":"center"""",
            """"text-align":"start"""",
            """"text-align":"end"""",
            """"display":"block"""",
            """"display":"inline-block"""",
            """"display":"inline"""",
            """"display":"none"""",
            """"overflow":"visible"""",
            """"overflow":"hidden"""",
            """"overflow":"clip"""",
        )) {
            assertNull("native: $style", reason("""{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%",$style}}"""))
        }

        for (style in listOf(
            """"padding":"10px"""",
            """"padding":"4px 8px"""",
            """"padding":"2px 4px 6px 8px"""",
            """"padding":"5%"""",
            """"padding":0""",
            """"padding-top":"6px","padding-right":"10%","padding-bottom":"0","padding-left":"4px"""",
        )) {
            assertNull("native image: $style", reason("""{"type":"image","image":"/a.png","style":{"left":"50%","top":"50%",$style}}"""))
        }

        val badLabel = listOf(
            "display" to """"display":"flex"""",
            "display" to """"display":"grid"""",
            "overflow" to """"overflow":"scroll"""",
            "overflow" to """"overflow":"auto"""",
            "box-shadow" to """"box-shadow":"inset 0 2px 4px black"""",
            "box-shadow" to """"box-shadow":"0 2px -4px black"""",
            "border" to """"border":"2px dashed red"""",
            "border-style" to """"border-style":"dotted"""",
            "border-radius" to """"border-radius":"10px / 5px"""",
            "background" to """"background":"url(/local/x.png)"""",
            "text-align" to """"text-align":"justify"""",
        )
        for ((key, style) in badLabel) {
            val r = reason("""{"type":"state-label","entity":"sensor.t","style":{"left":"50%","top":"50%",$style}}""")
            assertNotNull("fallback expected for $style", r)
            assertTrue("reason names $key: $r", r!!.contains(key))
        }

        for (style in listOf(""""padding":"1em"""", """"padding":"-4px"""")) {
            val r = reason("""{"type":"image","image":"/a.png","style":{"left":"50%","top":"50%",$style}}""")
            assertNotNull("fallback expected for $style", r)
            assertTrue("reason names padding: $r", r!!.contains("padding"))
        }
    }

    @Test fun stateLabelBordersUseContentBoxAndDrawPerSideWithRadius() {
        put("sensor.t", "22", "unit_of_measurement" to "°C")
        val (_, floor) = buildCard(
            """
            {"type":"state-label","entity":"sensor.t","prefix":"A ","style":{"left":"10px","top":"10px","border":"2px solid #ff0000","transform":"none"}},
            {"type":"state-label","entity":"sensor.t","prefix":"B ","style":{"left":"10px","top":"60px","width":"120px","border":"1px solid #00ff00","transform":"none"}},
            {"type":"state-label","entity":"sensor.t","prefix":"C ","style":{"left":"10%","right":"20%","top":"110px","border":"2px solid #0000ff","transform":"none"}},
            {"type":"state-label","entity":"sensor.t","prefix":"D ","style":{"left":"200px","top":"10px","border-left":"4px solid #ff0000","border-bottom":"2px solid #00ff00","border-radius":"6px","transform":"none"}},
            {"type":"state-label","entity":"sensor.t","prefix":"E ","style":{"left":"200px","top":"60px","border-color":"#ff0000","transform":"none"}}
            """,
        )
        val a = floor.getChildAt(1) as ViewGroup
        val aInner = a.getChildAt(0)
        assertEquals(aInner.width + 4, a.width)
        assertEquals(aInner.height + 4, a.height)
        assertEquals(2, aInner.left)
        assertEquals(2, aInner.top)
        val bmp = render(floor)
        val topBorderPx = bmp.getPixel(a.left + a.width / 2, a.top + 1)
        assertTrue("top border draws red (r=${Color.red(topBorderPx)})", Color.red(topBorderPx) > 200)

        // content-box: width 120px + 1px border each side = 122px outer.
        val b = floor.getChildAt(2) as ViewGroup
        assertEquals(122, b.width)
        assertEquals(1, b.getChildAt(0).left)
        assertEquals(1, b.getChildAt(0).top)

        // Stretched left+right without width: outer width is w - l - r (267 px), NOT + 4.
        val c = floor.getChildAt(3)
        assertTrue("stretched outer width ~267 (got ${c.width})", abs(c.width - 267) <= 2)

        // Per-side borders + border-radius via HaCardDrawable.
        val d = floor.getChildAt(4) as ViewGroup
        val dInner = d.getChildAt(0)
        assertEquals(dInner.width + 4, d.width)
        assertEquals(dInner.height + 2, d.height)
        assertEquals(4, dInner.left)
        assertEquals(0, dInner.top)
        val drawable = d.background as? HaCardDrawable
        assertNotNull("uses HaCardDrawable", drawable)
        assertArrayEquals(intArrayOf(4, 0, 0, 2), drawable!!.borderSides)

        // border-color alone without border-style draws no border (initial style is none).
        val e = floor.getChildAt(5)
        val eText = all(e).filterIsInstance<TextView>().single()
        assertEquals(eText.width, e.width)
    }

    @Test fun stateLabelBoxShadowDrawsOutsideAndSurvivesTranslucentAlpha() {
        put("sensor.t", "22", "unit_of_measurement" to "°C")
        val (_, floor) = buildCard(
            """
            {"type":"state-label","entity":"sensor.t","style":{
                "left":"40px","top":"40px","width":"80px","background-color":"#202020",
                "box-shadow":"6px 6px 0px #ff0000","opacity":0.5,"transform":"none"
            }}
            """,
        )
        val box = floor.getChildAt(1)
        val bmp = render(floor)
        val outsidePx = bmp.getPixel(box.right + 3, box.bottom + 3)
        assertTrue("translucent box-shadow draws outside box (r=${Color.red(outsidePx)})", Color.red(outsidePx) > 80)
    }

    @Test fun stateLabelTextAlignDisplayNoneAndOverflowClip() {
        put("sensor.t", "74", "unit_of_measurement" to "%")
        put("sensor.long", "Very Long Overflowing Label Text")
        put("light.a", "on")
        val elements = """
            {"type":"state-label","entity":"sensor.t","style":{"left":"10px","top":"10px","width":"140px","text-align":"left","transform":"none"}},
            {"type":"state-label","entity":"sensor.t","style":{"left":"10px","top":"50px","width":"140px","text-align":"center","transform":"none"}},
            {"type":"state-label","entity":"sensor.t","style":{"left":"10px","top":"90px","width":"140px","text-align":"right","transform":"none"}},
            {"type":"state-label","entity":"sensor.t","style":{"left":"10px","top":"130px","width":"140px","text-align":"end","transform":"none"}},
            {"type":"conditional","conditions":[{"entity":"light.a","state":"on"}],"elements":[
                {"type":"state-label","entity":"sensor.t","prefix":"HID ","style":{"left":"200px","top":"10px","display":"none","transform":"none"}}
            ]},
            {"type":"state-label","entity":"sensor.long","style":{"left":"200px","top":"50px","width":"40px","color":"#00ff00","border":"2px solid #ffffff","border-radius":"6px","overflow":"hidden","transform":"none"}},
            {"type":"state-label","entity":"sensor.long","style":{"left":"200px","top":"110px","width":"40px","color":"#00ff00","overflow":"visible","transform":"none"}}
        """
        val (_, ltr) = buildCard(elements, rtl = false)
        val leftInner = (ltr.getChildAt(1) as ViewGroup).getChildAt(0)
        val centerInner = (ltr.getChildAt(2) as ViewGroup).getChildAt(0)
        val rightInner = (ltr.getChildAt(3) as ViewGroup).getChildAt(0)
        val endInnerLtr = (ltr.getChildAt(4) as ViewGroup).getChildAt(0)
        assertEquals(0, leftInner.left)
        assertTrue("center (${centerInner.left}) between left and right", centerInner.left in 30..65)
        assertEquals(140, rightInner.right)
        assertEquals("LTR end == right", 140, endInnerLtr.right)

        // display: none stays GONE even inside a passing conditional.
        assertEquals(View.GONE, ltr.getChildAt(5).visibility)

        // overflow: hidden clips green text outside the box; overflow: visible draws it past box.right.
        val clipped = ltr.getChildAt(6)
        val visible = ltr.getChildAt(7)
        val bmp = render(ltr)
        fun hasGreenPastRight(v: View): Boolean {
            for (x in (v.right + 4) until minOf(bmp.width, v.right + 40)) {
                for (y in v.top until v.bottom) {
                    if (Color.green(bmp.getPixel(x, y)) > 120) return true
                }
            }
            return false
        }
        assertTrue("overflow: visible draws past right edge", hasGreenPastRight(visible))
        assertTrue("overflow: hidden clips past right edge", !hasGreenPastRight(clipped))

        // RTL: end aligns left (0).
        val (_, rtl) = buildCard(elements, rtl = true)
        val endInnerRtl = (rtl.getChildAt(4) as ViewGroup).getChildAt(0)
        assertEquals("RTL end == left", 0, endInnerRtl.left)
    }

    @Test fun imageElementPaddingUsesContentBoxAndRespectsClickableClip() {
        val cyan = pngDataUri(40, 40, Color.CYAN)
        val (_, floor) = buildCard(
            """
            {"type":"image","image":"$cyan","style":{"left":"10px","top":"10px","width":"40px","padding":"10px","transform":"none"}},
            {"type":"image","image":"$cyan","style":{"left":"90px","top":"10px","width":"40px","height":"20px","padding":"10px","transform":"none"}},
            {"type":"image","image":"$cyan","tap_action":{"action":"none"},"style":{"left":"170px","top":"10px","width":"40px","height":"20px","padding":"10px","transform":"none"}},
            {"type":"image","image":"$cyan","style":{"left":"250px","top":"10px","width":"40px","padding":"10%","transform":"none"}}
            """,
            widthPx = 382,
        )
        // 40x40 image + 10px padding each side -> 60x60 outer, inner image at (10,10)-(50,50).
        val pad = floor.getChildAt(1) as ViewGroup
        assertEquals(60, pad.width)
        assertEquals(60, pad.height)
        val padImg = pad.getChildAt(0)
        assertEquals(10, padImg.left)
        assertEquals(10, padImg.top)
        assertEquals(40, padImg.width)
        assertEquals(40, padImg.height)

        // Clickable vs non-clickable clipping with height: 20px + padding: 10px -> outer 60x40, inner 40x40 at y=10..50.
        val click = floor.getChildAt(2)
        val noClick = floor.getChildAt(3)
        assertEquals(60, click.width)
        assertEquals(40, click.height)
        assertEquals(60, noClick.width)
        assertEquals(40, noClick.height)
        val bmp = render(floor)
        val clippedPx = bmp.getPixel(click.left + 20, click.top + 44)
        val overflowPx = bmp.getPixel(noClick.left + 20, noClick.top + 44)
        assertTrue("clickable image clips at padding box (b=${Color.blue(clippedPx)})", Color.blue(clippedPx) < 40)
        assertTrue("non-clickable image overflows past padding box (b=${Color.blue(overflowPx)})", Color.blue(overflowPx) > 200)

        // Percentage padding resolves against containing block width (382 * 10% ~= 38px each side).
        val pct = floor.getChildAt(4) as ViewGroup
        assertTrue("10% padding on 382px adds ~76px to 40px width (got ${pct.width})", abs(pct.width - 116) <= 2)
        assertTrue("10% vertical padding also resolves against width (got ${pct.height})", abs(pct.height - 116) <= 2)
    }

    @Test fun invalidBorderShorthandDropsWholeDeclaration() {
        put("sensor.t", "74", "unit_of_measurement" to "%")
        val (_, floor) = buildCard(
            """
            {"type":"state-label","entity":"sensor.t","style":{"left":"10px","top":"10px","border":"1px solid foo","transform":"none"}},
            {"type":"state-label","entity":"sensor.t","style":{"left":"10px","top":"50px","border":"1px solid rgb(a,b)","transform":"none"}},
            {"type":"state-label","entity":"sensor.t","style":{"left":"10px","top":"90px","border":"1px 2px solid #ff0000","transform":"none"}},
            {"type":"state-label","entity":"sensor.t","style":{"left":"10px","top":"130px","border":"2px solid #00ff00","border-top":"1px solid bogus","transform":"none"}}
            """,
        )
        assertNull("1px solid foo drops whole border", floor.getChildAt(1).background as? HaCardDrawable)
        assertNull("1px solid rgb(a,b) drops whole border", floor.getChildAt(2).background as? HaCardDrawable)
        assertNull("duplicate width drops whole border", floor.getChildAt(3).background as? HaCardDrawable)
        // Invalid border-top leaves earlier valid border intact on all four sides.
        val kept = floor.getChildAt(4).background as? HaCardDrawable
        assertNotNull("valid border stays when subsequent invalid border-top is dropped", kept)
        val style = ElementBoxStyle.parse(
            org.json.JSONObject("""{"border":"2px solid #00ff00","border-top":"1px solid bogus"}"""),
            Color.WHITE, 14f, 1f,
        )!!
        assertTrue("all four sides keep 2px solid green", style.borderWidths.all { it == 2 } && style.borderColors.all { it == Color.GREEN })
    }

    @Test fun invalidBoxShadowDropsWholeDeclaration() {
        for (bad in listOf(
            "2px 2px 4px foo",
            "2px 2px 4px rgb(a,b)",
            "2px 2px 5",
            "2px #ff0000 2px",
            "2px 2px 4px #ff0000, 1px 1px bogus",
            "2px 2px 4px #ff0000,",
        )) {
            val parsed = ElementBoxStyle.parse(org.json.JSONObject().put("box-shadow", bad), Color.WHITE, 14f, 1f)
            assertNull("invalid box-shadow '$bad' drops whole declaration", parsed?.boxShadows)
        }
    }

    @Test fun invalidFourValueFormsDropWholeDeclaration() {
        // border-width with an invalid word drops the whole declaration (leaving default 3px when style is solid, or no surface when style is also invalid).
        val bwBad = ElementBoxStyle.parse(org.json.JSONObject("""{"border-style":"solid","border-width":"2px foo"}"""), Color.WHITE, 14f, 1f)!!
        assertTrue("border-width: 2px foo drops whole width declaration (keeps CSS default 3px)", bwBad.borderWidths.all { it == 3 })

        // border-style with an invalid word drops the whole declaration (no border drawn).
        val bsBad = ElementBoxStyle.parse(org.json.JSONObject("""{"border-width":"2px","border-style":"solid bogus"}"""), Color.WHITE, 14f, 1f)
        assertNull("border-style: solid bogus drops whole declaration", bsBad)

        // border-color with an invalid word drops the whole declaration (keeps textColor).
        val bcBad = ElementBoxStyle.parse(org.json.JSONObject("""{"border":"2px solid #00ff00","border-color":"#ff0000 bogus"}"""), Color.WHITE, 14f, 1f)!!
        assertTrue("border-color: #ff0000 bogus keeps prior #00ff00", bcBad.borderColors.all { it == Color.GREEN })

        // border-radius with an invalid word drops the whole declaration (no surface created).
        val brBad = ElementBoxStyle.parse(org.json.JSONObject("""{"border-radius":"8px bogus"}"""), Color.WHITE, 14f, 1f)
        assertNull("border-radius: 8px bogus drops whole declaration", brBad)

        // image padding with an invalid word drops the whole padding declaration.
        val padBad = ElementPadding.parse(org.json.JSONObject("""{"padding":"10px bogus"}"""))
        assertTrue("padding: 10px bogus drops whole declaration", !padBad.hasPadding)
    }
}
