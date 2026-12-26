/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.FloorplanLayout
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** HA's picture-elements overlays: a bare 40 px state-badge for `state-icon`, a padded 14 px `state-label`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PictureElementsLookTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @Test
    fun stateIconAndStateLabelHaveNothingBehindThem() {
        val store = EntityStore()
        store.putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "A")))
        store.putLocal(EntityState("sensor.ink", "74", mapOf("unit_of_measurement" to "%")))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "/x.png", "elements": [
            {"type": "state-icon", "entity": "light.a", "style": {"top": "30%", "left": "30%"}},
            {"type": "state-label", "entity": "sensor.ink", "style": {"top": "70%", "left": "70%"}}]}""")))
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val dp = activity.resources.displayMetrics.density
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        val badge = icon.parent as View
        assertNull(badge.background)
        assertEquals((40 * dp).toInt(), badge.layoutParams.width)
        assertEquals((24 * dp).toInt(), icon.layoutParams.width)
        val label = all(card).filterIsInstance<TextView>().single { it.text.toString() == "74%" }
        assertNull(label.background)
        assertEquals(14f, label.textSize / dp, 0.5f)
        assertEquals((8 * dp).toInt(), label.paddingLeft)
    }

    /** state-badge.ts, the same in 2026.10, 2026.11 and 2026.12: the state's color, then `rgb_color`, then `hvac_action`, dimmed with the light (#4515). */
    @Test
    fun anIconHasTheColorOfItsState() {
        val store = EntityStore()
        val ctx = testContext(activity, store)
        fun tint(s: EntityState, element: String = "\"type\": \"state-icon\""): Int {
            store.putLocal(s)
            val card = PictureElementsCardView(ctx, LovelaceParser.parseCard(JSONObject(
                """{"type": "picture-elements", "image": "/x.png", "elements": [{$element, "entity": "${s.entityId}"}]}""")))
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            return all(card).filterIsInstance<MdiIconView>().single().tintColor
        }
        fun hex(c: Int) = String.format("%08x", c)
        val rgb = listOf(255, 170, 89)
        val lamp = EntityState("light.a", "on", mapOf("brightness" to 200, "rgb_color" to rgb))
        assertEquals("89 % of 255, 170, 89", hex(0xFFE3974F.toInt()), hex(tint(lamp)))
        assertEquals("full", hex(0xFFFFAA59.toInt()), hex(tint(lamp.copy(attributes = mapOf("brightness" to 255, "rgb_color" to rgb)))))
        val plain = ctx.theme.stateIconColor
        fun state(id: String, state: String, vararg more: Pair<String, Any?>) = EntityState(id, state, more.toMap())
        val battery = "device_class" to "battery"
        for ((s, name) in listOf(
            state("sensor.b", "80", battery) to "state-sensor-battery-high-color",
            state("sensor.b", "40", battery) to "state-sensor-battery-medium-color",
            state("sensor.b", "10", battery) to "state-sensor-battery-low-color",
            state("climate.a", "heat", "hvac_action" to "cooling") to "state-climate-cool-color",
            state("climate.a", "heat") to "state-climate-heat-color",
            state("alarm_control_panel.a", "triggered") to "state-alarm_control_panel-triggered-color",
            state("lock.a", "unlocked") to "state-lock-unlocked-color",
            state("switch.a", "on") to "state-switch-active-color",
        )) assertEquals("$s", hex(HaStateColor.property(ctx, name)!!), hex(tint(s)))
        for (s in listOf(state("light.a", "off"), state("sensor.t", "21"), state("climate.a", "heat", "hvac_action" to "idle"), state("switch.a", "off")))
            assertEquals("$s", hex(plain), hex(tint(s)))
        val gone = state("light.a", "unavailable")
        for (e in listOf("", ", \"state_color\": false")) assertEquals("unavailable$e", hex(HaStateColor.of(ctx, gone)!!), hex(tint(gone, "\"type\": \"state-icon\"$e")))
        assertEquals("state_color: false", hex(plain), hex(tint(lamp, "\"type\": \"state-icon\", \"state_color\": false")))
        assertEquals("an icon has the text's color, whatever its entity's state", hex(ctx.theme.primaryTextColor), hex(tint(lamp, "\"type\": \"icon\", \"icon\": \"mdi:lamp\"")))
    }

    /** The device run's `s-picture-elements-aspect_ratio-2-1` at 498 CSS px (#4482): a column of 746.7 px, laid out at 747. */
    @Test
    fun aFloorplanIsAsTallAsItsExactWidthMakesIt() {
        for (title in listOf(null, "Plan")) {
            val config = JSONObject("""{"type":"picture-elements","image":"/x.png","aspect_ratio":"2:1","elements":[]}""")
            if (title != null) config.put("title", title)
            for (exact in listOf(746.7f, 747f, 747.4f)) {
                val card = PictureElementsCardView(testContext(activity), LovelaceParser.parseCard(config))
                card.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = exact / activity.resources.displayMetrics.density }
                card.measure(MeasureSpec.makeMeasureSpec(747, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                val plan = ParityViews.all(card).filterIsInstance<FloorplanLayout>().single()
                val inner = exact - card.paddingLeft - card.paddingRight
                assertEquals("title=$title, width=$exact", Math.round(inner / 2f), plan.measuredHeight)
            }
        }
    }

    @Test
    fun anSvgFloorplanKeepsItsOwnRatioAndDrawsAtTheExactColumnsHeight() {
        val before = VitroCardContext.pendingImageLoads.get()
        val image = "data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 200 100'><rect width='200' height='100'/></svg>"
        val config = JSONObject("""{"type":"picture-elements","image":"$image","elements":[]}""")
        val card = PictureElementsCardView(testContext(activity), LovelaceParser.parseCard(config))
        val slot = object : FrameLayout.LayoutParams(247, ViewGroup.LayoutParams.WRAP_CONTENT), ExactOrigin.WidthCarrier {
            override var exactWidthPx = 246.7f
            override var widthKnown = true
            override var originFraction = 0f
        }
        activity.setContentView(FrameLayout(activity).apply { addView(card, slot) })
        ShadowLooper.idleMainLooper()
        awaitImageLoads(before)
        val plan = ParityViews.all(card).filterIsInstance<FloorplanLayout>().single()
        val bitmap = ((plan.getChildAt(0) as ImageView).drawable as BitmapDrawable).bitmap
        val height = (slot.exactWidthPx - card.paddingLeft - card.paddingRight) / 2f
        assertEquals("the SVG sets the shape even after rounding to whole pixels", height, plan.exactHeightPx, 0.001f)
        assertEquals("draw at the height the plan needs", Math.round(height), bitmap.height)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun untransformedLabelEdgesSnapFromTheExactFloorplanHeight() {
        // GeckoView's four borders in picture-elements-label-overflow-align and its RTL counterpart (#4605).
        val elements = listOf(12, 34, 56, 78).joinToString(",") { top ->
            """{"type":"state-label","entity":"sensor.long_text","style":{"top":"$top%","width":"40px","border":"2px solid red","transform":"none"}}"""
        }
        val config = JSONObject("""{"type":"picture-elements","aspect_ratio":"4:3","elements":[$elements]}""")
        val store = EntityStore()
        store.putLocal(EntityState("sensor.long_text", "Long state", emptyMap()))
        val card = PictureElementsCardView(testContext(activity, store), LovelaceParser.parseCard(config))
        val plan = ParityViews.all(card).filterIsInstance<FloorplanLayout>().single()
        fun edges(css: Float): List<Pair<Int, Int>> {
            card.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = css }
            card.measure(MeasureSpec.makeMeasureSpec(Math.round(css * 1.5f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            return (1..4).map { plan.getChildAt(it).let { box -> box.top to box.bottom } }
        }
        assertEquals(listOf(20 to 84, 57 to 120, 94 to 157, 130 to 194), edges(150f))
        assertEquals(listOf(67 to 131, 190 to 253, 313 to 376, 436 to 499), edges(497.8f))
    }

    @Test
    fun floorplanLayoutCentersOddSizedChildrenWithoutRoundingBias() {
        // #3414: CSS `left/top` + `translate(-50%, -50%)` rounds after subtracting half the child's size.
        // Rounding cx/cy first and subtracting integer measuredWidth / 2 biased odd-sized children +1 px on both axes
        // (e.g. a 95x179 state badge at 25%, 30% on a 223x223 floorplan: 55.75 - 47.5 = 8.25 -> 8, not 56 - 47 = 9;
        // 66.9 - 89.5 = -22.6 -> -23, not 67 - 89 = -22), while even-sized children stay put.
        val floorplan = FloorplanLayout(activity).apply { ratio = 1f }
        val odd = View(activity).apply { layoutParams = ViewGroup.LayoutParams(95, 179) }
        val even = View(activity).apply { layoutParams = ViewGroup.LayoutParams(40, 24) }
        floorplan.addView(odd, FloorplanLayout.Params(xFrac = 0.25f, yFrac = 0.30f))
        floorplan.addView(even, FloorplanLayout.Params(xFrac = 0.25f, yFrac = 0.30f))
        val exact = MeasureSpec.makeMeasureSpec(223, MeasureSpec.EXACTLY)
        floorplan.measure(exact, exact)
        floorplan.layout(0, 0, 223, 223)

        assertEquals(8 to -23, odd.left to odd.top)
        assertEquals(95 to 179, odd.width to odd.height)
        assertEquals(36 to 55, even.left to even.top)
        assertEquals(40 to 24, even.width to even.height)
    }
}
