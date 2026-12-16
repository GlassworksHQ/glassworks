/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * A card in a sections grid is a fraction of a px short of the view's whole px, and GeckoView centers and snaps its
 * content from the exact box (#1197: the door-open button at 498 px, ink 16.1% against 15%). Every position here is
 * card-relative device px, read from device run 46832386994 (emulator API 29, 1.5x): the web's text boxes, and the
 * ink of both engines' screenshots for where GeckoView drew them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class GridFractionParityTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp get() = activity.resources.displayMetrics.density

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    ).also { it.viewType = "sections" }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    /**
     * [card] as a full-width card of a section [columnSpan] columns wide: [widthPx] device px, 12 tracks a column, 12 px
     * gaps (HA's 8 px at 1.5x), as the sections view builds a section.
     */
    private fun <T : View> inSection(card: T, widthPx: Int, columnSpan: Int, height: Int = 0): T {
        val gap = (8 * dp).toInt()
        val grid = HaGridLayout(activity, 12 * columnSpan, gap, gap, stretch = true)
        grid.addView(card, HaGridLayout.LayoutParams(12 * columnSpan, if (height > 0) height else null))
        // A root that holds the grid at its own width: the activity's own layout pass would give it the whole screen.
        val root = android.widget.FrameLayout(activity)
        activity.setContentView(root)
        root.addView(grid, android.widget.FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        return card
    }

    private fun draw(v: View): Bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    /** The first device column of [bmp] (rows [top] until [bottom], from [from]) whose pixel is far from [bg]. */
    private fun firstInk(bmp: Bitmap, top: Int, bottom: Int, from: Int, bg: Int): Int {
        fun far(c: Int): Boolean {
            val d = intArrayOf(16, 8, 0).sumOf { Math.abs(((c shr it) and 0xff) - ((bg shr it) and 0xff)) }
            return d > 120
        }
        for (x in from until bmp.width) for (y in top until bottom) if (far(bmp.getPixel(x, y))) return x
        error("no ink in rows $top..$bottom")
    }

    /** [v]'s top and left against [root]. */
    private fun at(root: View, v: View): Pair<Int, Int> {
        val a = IntArray(2).also(root::getLocationInWindow)
        val b = IntArray(2).also(v::getLocationInWindow)
        return (b[0] - a[0]) to (b[1] - a[1])
    }

    /**
     * Where a `TextView` draws its first line's left edge, as the layout's own line start inside the view.
     */
    private fun TextView.lineStart(): Float = layout.getLineLeft(0) + compoundPaddingLeft

    private fun rowSwitches(width: Int, span: Int, rtl: Boolean): List<HaSwitchView> {
        if (rtl) activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        store.putLocal(EntityState("light.porch", "off", emptyMap()))
        store.putLocal(EntityState("light.hall", "on", emptyMap()))
        val rows = EntitiesCardView(ctx(), card("""{"type":"entities","entities":["light.porch","light.hall"]}"""))
        // auto-entities wraps the card in a full-width frame.
        val wrapper = android.widget.FrameLayout(activity)
        wrapper.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        wrapper.addView(rows)
        inSection(wrapper, width, span)
        val switches = all(rows).filterIsInstance<HaSwitchView>()
        assertEquals(2, switches.size)
        for (switch in switches) assertEquals(wrapper.layoutDirection, switch.layoutDirection)
        return switches
    }

    // ha-entity-toggle.ts:172–175 (20261125.1) sets a 38 × 20 track and a 14 px thumb. At 1.5×,
    // the 746.7 px cell ends 0.3 px early in LTR and starts 0.3 px late in RTL. Web Awesome
    // reverses the thumb translation in :dir(rtl).
    @Test
    fun entitySwitchSnapsBothEndsFromTheGridEdge() {
        for ((index, width) in listOf(225, 486, 747, 1008).withIndex()) {
            for (rtl in listOf(false, true)) for (switch in rowSwitches(width, index + 1, rtl)) {
                val bmp = draw(switch)
                assertEquals(57 to 30, bmp.width to bmp.height)
                val left = (if (!rtl && width == 747) 4 else 5) + (if (switch.isOn != rtl) 27 else 0)
                // Ignore the 1 px track border, which also has a blue channel above 100.
                val columns = (1 until bmp.width - 1).filter { (bmp.getPixel(it, 15) and 255) > 100 }
                assertEquals("thumb at width $width, rtl=$rtl, on=${switch.isOn}", (left until left + 21).toList(), columns)
                val lines = (1 until bmp.height - 1).filter { (bmp.getPixel(left + 10, it) and 255) > 100 }
                assertEquals("vertical inset at width $width", (5..25).toList(), lines)
            }
        }
    }

    private fun thumbStarts(width: Int, rtl: Boolean): List<Int> =
        rowSwitches(width, 3, rtl).map { switch ->
            val bmp = draw(switch)
            (dp.toInt() until bmp.width).first { (bmp.getPixel(it, bmp.height / 2) and 255) > 100 }
        }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-280dpi")
    fun entitySwitchAccountsForTheFractionAtTheLeftEdgeInRtl() {
        // At 1.75× Gecko lays out the 492 CSS px cell from x0.35 to 861. The off/on
        // thumb boxes start at 37.10 and 5.60. Without the fraction the latter starts at 5.25.
        assertEquals(listOf(37, 6), thumbStarts(861, rtl = true))
        assertEquals(listOf(37, 5), thumbStarts(868, rtl = true))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-420dpi")
    fun entitySwitchAccountsForTheMeasuredTrackWidth() {
        // At 2.625× Gecko paints at x1210 and x1257 in a 496 CSS px row before padding.
        // Android measures 99 px for the track (99.75 before truncation), so its origin is 1203.
        assertEquals(listOf(7, 54), thumbStarts(1302, rtl = false))
    }

    private fun doorButton(): ButtonCardView {
        store.putLocal(EntityState("binary_sensor.binary_sensor_door_open", "on", mapOf("friendly_name" to "Back Door", "device_class" to "door")))
        return ButtonCardView(ctx(), card("""{"type": "button", "entity": "binary_sensor.binary_sensor_door_open", "grid_options": {"columns": "full"}}"""))
    }

    /**
     * A name's ink starts where its first glyph's bearing leaves it from the line's start, so the line's start is the
     * name's ink column less that bearing: a reference of the same text drawn from x = 0.
     */
    private fun bearing(label: TextView): Int {
        val ref = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888)
        Canvas(ref).apply { drawColor(0xff000000.toInt()) }.drawText(label.text.toString(), 0f, 50f, android.text.TextPaint(label.paint).apply { color = 0xffffffff.toInt() })
        return firstInk(ref, 0, 80, 0, 0xff000000.toInt())
    }

    private fun labelInk(card: View, label: TextView): Int {
        val bmp = draw(card)
        val top = at(card, label).second
        // Rows of the line, columns from inside the card's rounded border; the pixel above the line is the card's own.
        val bg = bmp.getPixel(card.width / 2, top + 1)
        return firstInk(bmp, top + 2, top + label.height - 2, 6, bg)
    }

    @Test
    fun theDoorOpenButtonsNameStartsWhereGeckoViewRoundsItsExactPosition() {
        // The run's web text boxes, card-relative (their left less the card's): 449.0 of a 1008 px card (w672), 188.0 of
        // 486 (w324), 318.35 of 746.7 (w498, 363.35 of the card at 45).
        // (w150's 57.5 of 225 is a half, which GeckoView drew at 57; whether the host's text width is Gecko's to an app unit
        // decides it there, so it isn't pinned.) Vitro drew each a px right (the ink matched the web's at a one px shift at all four widths): Android
        // centers a line on `(width - (lineMax & ~1)) >> 1` whole px.
        assertEquals(1.5f, dp, 0f)
        for ((widthPx, span, start) in listOf(Triple(1008, 4, 449), Triple(486, 2, 188), Triple(747, 3, 318))) {
            val button = inSection(doorButton(), widthPx, span, height = 180)
            val label = all(button).filterIsInstance<TextView>().single { it.text.toString() == "Back Door" }
            assertEquals("one line at $widthPx", 1, label.lineCount)
            val ink = labelInk(button, label)
            assertEquals("the ink of 'Back Door' at $widthPx", start + bearing(label), ink)
        }
    }

    @Test
    fun theGridsFractionReachesTheButtonsCentering() {
        // 36 tracks of 363 app units (6.05 px): the card is 497.8 CSS px, 746.7 device px, in a 747 px view. Without the
        // fraction the name's start (318.35) would be read as 318.5 and drawn a px right.
        val button = inSection(doorButton(), 747, 3, height = 180)
        assertEquals(497.8f, (button.layoutParams as HaGridLayout.LayoutParams).exactWidthCss, 1e-3f)
        assertEquals(747, button.width)
        val label = all(button).filterIsInstance<TextView>().single { it.text.toString() == "Back Door" }
        assertEquals("a centered one-line span keeps Android's alignment under the shift", Gravity.CENTER_HORIZONTAL, label.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        // The view's own start inside the card, then the line's start Layout draws it from.
        val lineMax = label.layout.getLineMax(0)
        val drawn = at(button, label).first + label.compoundPaddingLeft + ((label.layout.width - (lineMax.toInt() and 1.inv())) shr 1)
        assertEquals(318, drawn)
    }

    @Test
    fun theDoorOpenIconIsCenteredOnTheExactBoxAtTheDevicePxGeckoViewPicks() {
        // The box is 40% of the 744.7 px inside the borders, centered: 224.41 from the card's left to 522.29, which GeckoView
        // snaps to 224 and 522 (298 wide). The glyph is a square svg fit in that box, so it starts 224 + (298 - side) / 2
        // in: the column's center put it half a px right of that. At w672 the box is whole (303 to 705, 402) and nothing
        // moves.
        val narrow = inSection(doorButton(), 747, 3, height = 180)
        val glyph = all(narrow).filterIsInstance<MdiIconView>().single()
        val side = minOf(glyph.width, glyph.height)
        assertEquals(224 + (298 - side) / 2f, at(narrow, glyph).first + (glyph.width - side) / 2f + glyph.translationX, 1e-3f)
        assertEquals("the column's own center is 0.5 px right of it", -0.5f, glyph.translationX, 1e-3f)
        val wide = inSection(doorButton(), 1008, 4, height = 180)
        val glyph672 = all(wide).filterIsInstance<MdiIconView>().single()
        val side672 = minOf(glyph672.width, glyph672.height)
        assertEquals(303 + (402 - side672) / 2f, at(wide, glyph672).first + (glyph672.width - side672) / 2f + glyph672.translationX, 1e-3f)
        assertEquals(0f, glyph672.translationX, 1e-3f)
    }

    @Test
    fun theButtonsIconCentersInsideEachSidesBorder() {
        // A card_mod stripe down the left: `ha-state-icon` is 40% of the content box between the left and right borders,
        // centered in it, so the glyph sits half the sides' difference right of the card's center, not on it.
        store.putLocal(EntityState("binary_sensor.binary_sensor_door_open", "on", mapOf("friendly_name" to "Back Door", "device_class" to "door")))
        val striped = ButtonCardView(ctx(), card("""{"type": "button", "entity": "binary_sensor.binary_sensor_door_open", "grid_options": {"columns": "full"}}"""))
        // The card's card_mod, as the view applies it to the card it builds.
        striped.applyStyleCss("ha-card { border-left: 12px solid red; }")
        val button = inSection(striped, 747, 3, height = 180)
        val insets = button.contentInsets
        assertTrue("a wider left border: ${insets.toList()}", insets[0] > insets[2] + 10)
        val cardW = (button.layoutParams as HaGridLayout.LayoutParams).exactWidthCss * dp
        val glyph = all(button).filterIsInstance<MdiIconView>().single()
        // Within the half px the box's snapping moves it.
        val center = at(button, glyph).first + glyph.width / 2f + glyph.translationX
        assertEquals("centered in the content box", insets[0] + (cardW - insets[0] - insets[2]) / 2f, center, 0.5f)
    }

    @Test
    fun aTileAndAGlanceInTheSameGridStayWhereTheDeviceRunMeasuredThem() {
        // At w498 (shard 8, `b011`/`b010` of run 46832386994): the tile's name starts 84 px into its card (web 83.5), the
        // glance's "Next sunrise" 141 (web 140.75) in a column a half of the card: neither is the button's, so neither
        // moves with the fraction.
        store.putLocal(EntityState("light.light_on_dimmed", "on", mapOf("friendly_name" to "Kitchen Pendant", "brightness" to 166)))
        val tile = inSection(TileCardView(ctx(), card("""{"type": "tile", "entity": "light.light_on_dimmed", "grid_options": {"columns": "full"}}""")), 747, 3)
        val name = all(tile).filterIsInstance<TextView>().first { it.text.toString() == "Kitchen Pendant" }
        assertEquals(84, at(tile, name).first)
        store.putLocal(EntityState("sensor.next_sunrise", "In 3 hours", mapOf("friendly_name" to "Next sunrise")))
        store.putLocal(EntityState("sensor.router_uptime", "3 days", mapOf("friendly_name" to "Router uptime")))
        val glance = inSection(GlanceCardView(ctx(), card("""{"type": "glance", "entities": ["sensor.next_sunrise", "sensor.router_uptime"], "grid_options": {"columns": "full"}}""")), 747, 3)
        val first = all(glance).filterIsInstance<TextView>().first { it.text.toString() == "Next sunrise" }
        assertEquals(141f, at(glance, first).first + first.lineStart(), 1f)
    }
}
