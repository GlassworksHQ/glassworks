/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaErrorCardView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
import kotlin.math.roundToInt

/**
 * HA `picture-elements` `right`/`bottom` positioning (LTR and RTL), static position when edges are omitted,
 * and `conditional` elements with unfinished conditions (#3994; verified against HA 2026.10–2026.12).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h600dp-land-mdpi")
class PictureElementsPositionAndConditionalTest {
    @get:Rule val pictures = PictureLoads()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf(*attrs)))
        idleMainLooper()
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun buildCard(elements: String, widthPx: Int = 382, rtl: Boolean = false, admin: Boolean = true): Pair<PictureElementsCardView, ViewGroup> {
        val oldFlags = activity.applicationInfo.flags
        if (rtl) activity.applicationInfo.flags = oldFlags or ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val ctx = testContext(
                activity, store, testTheme(),
                session = testSession(store, haUser = { JSONObject().put("id", "u1").put("is_admin", admin) }),
            )
            // CardSurface has 1 px border on each side, so outer card width is widthPx + 2 to make FloorplanLayout exact widthPx.
            val card = PictureElementsCardView(
                ctx,
                LovelaceParser.parseCard(
                    JSONObject("""{"type":"picture-elements","camera_image":"camera.floor_plan","aspect_ratio":"2:1","elements":[$elements]}"""),
                ),
            )
            val host = FrameLayout(activity).apply { layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR }
            host.addView(card, FrameLayout.LayoutParams(widthPx + 2, ViewGroup.LayoutParams.WRAP_CONTENT))
            activity.setContentView(host)
            idleMainLooper()
            host.measure(MeasureSpec.makeMeasureSpec(widthPx + 2, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            host.layout(0, 0, host.measuredWidth, host.measuredHeight)
            val floor = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
            return card to floor
        } finally {
            activity.applicationInfo.flags = oldFlags
        }
    }

    private fun childWithText(floor: ViewGroup, prefix: String): View {
        for (i in 1 until floor.childCount) {
            val c = floor.getChildAt(i)
            val hit = all(c).filterIsInstance<TextView>().any { it.text.toString().startsWith(prefix) }
            if (hit) return c
        }
        throw AssertionError("no floor child with text starting '$prefix'")
    }

    @Test fun rightAndBottomRouteNativelyAndUnsupportedUnitsStayOnWeb() {
        fun reason(elements: String) = WebFallback.cardReason(
            LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements","image":"/x.png","elements":[$elements]}""")),
        )
        assertNull(reason("""{"type":"state-label","entity":"sensor.t","style":{"right":"10%","bottom":"20%"}}"""))
        assertNull(reason("""{"type":"state-label","entity":"sensor.t","style":{"right":0,"bottom":"0"}}"""))
        assertNull(reason("""{"type":"state-label","entity":"sensor.t","style":{"right":"-10px","bottom":"-5px","width":"80px"}}"""))
        assertNull(reason("""{"type":"state-icon","entity":"light.a","style":{"right":"15%","bottom":"15%"}}"""))
        assertNull(reason("""{"type":"icon","icon":"mdi:home","style":{"right":"10px","bottom":"10px"}}"""))
        assertNull(reason("""{"type":"state-badge","entity":"sensor.t","style":{"right":"20%","bottom":"20%"}}"""))
        assertNull(reason("""{"type":"service-button","title":"Go","action":"light.toggle","style":{"right":"10%","bottom":"10%"}}"""))
        assertNull(reason("""{"type":"image","image":"/a.png","style":{"right":"5%","bottom":"5%","width":"40px"}}"""))

        val badRight = reason("""{"type":"state-label","entity":"sensor.t","style":{"right":"2em","top":"10%"}}""")
        assertNotNull("unsupported right unit goes to web", badRight)
        assertTrue("reason names right: $badRight", badRight!!.contains("right"))
        val badBottom = reason("""{"type":"state-label","entity":"sensor.t","style":{"left":"10%","bottom":"calc(10%)"}}""")
        assertNotNull("unsupported bottom value goes to web", badBottom)
        assertTrue("reason names bottom: $badBottom", badBottom!!.contains("bottom"))
    }

    @Test fun rightAndBottomPlacementMatchesHomeAssistantInLtrAndRtl() {
        put("sensor.temp", "22.5", "unit_of_measurement" to "°C")
        put("sensor.long", "Living Room Thermostat Reading")
        val elements = """
            {"type":"state-label","entity":"sensor.temp","prefix":"R10:","style":{"right":"10%","top":"20%"}},
            {"type":"state-label","entity":"sensor.temp","prefix":"R0S:","style":{"right":"0","top":"40%","transform":"none"}},
            {"type":"state-label","entity":"sensor.temp","prefix":"R0N:","style":{"right":0,"top":"40%","transform":"none"}},
            {"type":"state-label","entity":"sensor.temp","prefix":"RN:","style":{"right":"-10px","top":"60%","transform":"none"}},
            {"type":"state-label","entity":"sensor.temp","prefix":"RW:","style":{"right":"10%","top":"80%","width":"100px","transform":"none"}},
            {"type":"state-label","entity":"sensor.temp","prefix":"LR:","style":{"left":"10%","right":"20%","top":"10%","transform":"none"}},
            {"type":"state-label","entity":"sensor.temp","prefix":"LRW:","style":{"left":"10%","right":"20%","width":"80px","top":"30%","transform":"none"}},
            {"type":"state-label","entity":"sensor.temp","prefix":"B10:","style":{"left":"20%","bottom":"10%","transform":"none"}},
            {"type":"state-label","entity":"sensor.temp","prefix":"TB:","style":{"left":"50%","top":"20%","bottom":"20%","transform":"none"}},
            {"type":"state-label","entity":"sensor.temp","prefix":"TBH:","style":{"left":"70%","top":"20%","bottom":"20%","height":"40px","transform":"none"}},
            {"type":"service-button","title":"Very Long Button Title Here","action":"light.toggle","style":{"right":"70%","top":"50%","transform":"none"}},
            {"type":"state-label","entity":"sensor.long","prefix":"E:","style":{"right":"70%","top":"85%","transform":"none"}}
        """

        val (_, ltr) = buildCard(elements, widthPx = 382, rtl = false)
        assertEquals(382, ltr.width)
        assertEquals(191, ltr.height)

        // R10 with default translate(-50%, -50%): pre-transform right at 382 - 38.2, shifted left by width/2.
        val r10 = childWithText(ltr, "R10:")
        assertEquals((382f - 38.2f - r10.width * 1.5f).roundToInt(), r10.left, 1)

        // R0 (string "0" and number 0) and negative right with transform: none.
        val r0s = childWithText(ltr, "R0S:")
        val r0n = childWithText(ltr, "R0N:")
        assertEquals(382 - r0s.width, r0s.left)
        assertEquals(382 - r0n.width, r0n.left)
        val rn = childWithText(ltr, "RN:")
        assertEquals(382 + 10 - rn.width, rn.left)

        // right + explicit width.
        val rw = childWithText(ltr, "RW:")
        assertEquals(100, rw.width)
        assertEquals((382f - 38.2f - 100f).roundToInt(), rw.left, 1)

        // left + right without width stretches between edges.
        val lr = childWithText(ltr, "LR:")
        assertEquals(38, lr.left, 1)
        assertEquals(267, lr.width, 2)

        // Over-constrained left + right + width: LTR keeps left (38 px).
        val lrwLtr = childWithText(ltr, "LRW:")
        assertEquals(80, lrwLtr.width)
        assertEquals(38, lrwLtr.left, 1)

        // bottom alone, top+bottom stretch, and over-constrained top+bottom+height (top wins).
        val b10 = childWithText(ltr, "B10:")
        assertEquals((191f - 19.1f - b10.height).roundToInt(), b10.top, 1)
        val tb = childWithText(ltr, "TB:")
        assertEquals(38, tb.top, 1)
        assertEquals(115, tb.height, 2)
        val tbh = childWithText(ltr, "TBH:")
        assertEquals(40, tbh.height)
        assertEquals(38, tbh.top, 1)

        // Shrink-to-fit room for right-positioned elements is w - right (~114.6 px): button wraps to fit, nowrap label spills left.
        val btn = childWithText(ltr, "Very Long")
        assertEquals(115, btn.width, 2)
        assertEquals(0, btn.left, 1)
        val edgeLbl = childWithText(ltr, "E:")
        assertTrue("nowrap label keeps full single-line width (${edgeLbl.width}) past room 115", edgeLbl.width > 160)
        assertEquals((382f - 267.4f - edgeLbl.width).roundToInt(), edgeLbl.left, 2)

        // RTL: over-constrained left + right + width keeps RIGHT (382 - 76.4 - 80 = 225.6 px)!
        val (_, rtl) = buildCard(elements, widthPx = 382, rtl = true)
        val lrwRtl = childWithText(rtl, "LRW:")
        assertEquals(80, lrwRtl.width)
        assertEquals(226, lrwRtl.left, 2)
        val lrRtl = childWithText(rtl, "LR:")
        assertEquals(38, lrRtl.left, 1)
        assertEquals(267, lrRtl.width, 2)
    }

    @Test fun staticPositionWithoutLeftOrRightMatchesHomeAssistantInLtrAndRtl() {
        put("sensor.temp", "22.5", "unit_of_measurement" to "°C")
        val elements = """{"type":"state-label","entity":"sensor.temp","style":{}}"""
        val (_, ltr) = buildCard(elements, widthPx = 382, rtl = false)
        val lblLtr = ltr.getChildAt(1)
        // LTR static position (0, h) shifted by default translate(-50%, -50%).
        assertEquals((-lblLtr.width / 2f).roundToInt(), lblLtr.left, 1)
        assertEquals((191 - lblLtr.height / 2f).roundToInt(), lblLtr.top, 1)

        val (_, rtl) = buildCard(elements, widthPx = 382, rtl = true)
        val lblRtl = rtl.getChildAt(1)
        // RTL static position (right=0 -> left=w-cw, y=h) shifted by default translate(-50%, -50%).
        assertEquals((382 - lblRtl.width * 1.5f).roundToInt(), lblRtl.left, 1)
        assertEquals((191 - lblRtl.height / 2f).roundToInt(), lblRtl.top, 1)
    }

    @Test fun unfinishedConditionalElementDrawsErrorCardAtStaticPosition() {
        put("light.lamp", "on")
        val elements = """
            {"type":"conditional","conditions":[{"condition":"state","entity":"light.lamp"}],
             "elements":[{"type":"state-icon","entity":"light.lamp","style":{"left":"50%","top":"50%"}}]}
        """
        val (cardLtr, ltr) = buildCard(elements, widthPx = 382, rtl = false, admin = true)
        assertEquals("card height stays at picture height (error card is .element)", 191, ltr.height)
        val errLtr = all(cardLtr).filterIsInstance<HaErrorCardView>().singleOrNull()
        assertNotNull("unfinished conditional shows HaErrorCardView", errLtr)
        assertTrue("error card shrinks to its content width (${errLtr!!.width}), not full 382", errLtr.width in 130..240)
        // LTR static position (0, 191) shifted by translate(-50%, -50%).
        assertEquals((-errLtr.width / 2f).roundToInt(), errLtr.left, 1)
        assertEquals((191 - errLtr.height / 2f).roundToInt(), errLtr.top, 1)

        // RTL: error card static position starts at right=0, shifted left by width/2 -> horizontally inside the card,
        // and ErrorCardRow mirrors the icon to the right of the title with pageParagraph set.
        val (cardRtl, rtl) = buildCard(elements, widthPx = 382, rtl = true, admin = true)
        val errRtl = all(cardRtl).filterIsInstance<HaErrorCardView>().singleOrNull()
        assertNotNull(errRtl)
        assertEquals((382 - errRtl!!.width * 1.5f).roundToInt(), errRtl.left, 1)
        assertEquals((191 - errRtl.height / 2f).roundToInt(), errRtl.top, 1)
        val rowRtl = (errRtl.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
        val iconRtl = rowRtl.getChildAt(0)
        val titleRtl = rowRtl.getChildAt(1) as dev.glassworks.engine.vitro.ui.GeckoCutText
        assertTrue("RTL error card places icon right of title (icon.left=${iconRtl.left}, title.right=${titleRtl.right})", iconRtl.left >= titleRtl.right)
        assertTrue("RTL error card title uses pageParagraph for inline-start alignment", titleRtl.pageParagraph)
    }

    private fun assertEquals(expected: Int, actual: Int, delta: Int) {
        assertTrue("expected $expected ± $delta, got $actual", kotlin.math.abs(expected - actual) <= delta)
    }
}
