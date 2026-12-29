/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.GlanceLine
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MasonryColumnsLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.SidebarColumnsLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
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
import org.robolectric.shadows.ShadowLooper

/**
 * The dashboard in a right-to-left HA language, as a panel lays it out (#3065): the app declares no `supportsRtl`, so
 * every view resolves left to right, and only the Hebrew profile says the page reads from the right. HA mirrors the
 * sections grid (its first column on the right), a tile (its icon on the right), and an entities row (its icon on the
 * right, its toggle on the left). The same views in an English profile stay left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class DashboardRtlMirrorTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun ctx(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    ).apply { cardLayout = "grid" }

    private fun show(view: View, widthPx: Int): View {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        return view
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun x(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[0]

    private fun store(vararg states: EntityState) = EntityStore().also { s -> states.forEach { s.putLocal(it) } }

    private fun lamp() = EntityState("light.salon_lamp", "on", mapOf("friendly_name" to "מנורה"), lastChanged = 0.0)

    private fun grid(): List<View> {
        val grid = HaGridLayout(activity, 2, 12, 12, stretch = false)
        val cells = List(2) { View(activity).apply { minimumHeight = 40 } }
        cells.forEach { grid.addView(it, HaGridLayout.LayoutParams(span = 1)) }
        show(grid, 600)
        return cells
    }

    // About 800 CSS px wide, always an odd device width. Both columns start with 80 px of
    // content. The sidebar then gets a third of the free space, masonry splits it equally.
    private fun oddWidths(check: (width: Int, edge: Int, fraction: Float) -> Unit) {
        for ((dpi, width) in listOf(160 to 801, 213 to 1065, 240 to 1199, 320 to 1599, 420 to 2099)) {
            english()
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            assertEquals(dpi, activity.resources.displayMetrics.densityDpi)
            val side = 80 + (width - 160) / 3.0
            val edge = Math.round(side).toInt()
            check(width, edge, (side - edge).toFloat())
        }
    }

    private fun column() = FrameLayout(activity).apply { addView(View(activity), 80, 40) }

    @Test
    fun masonryStartsOnTheProfilesLeadingEdgeAndRoundsTheSharedEdgeOnce() = oddWidths { width, _, _ ->
        fun columns(): Pair<View, View> {
            val first = column()
            val second = column()
            val masonry = MasonryColumnsLayout(activity) { width }
            masonry.addView(first)
            masonry.addView(second)
            show(masonry, width)
            return first to second
        }
        val (left, right) = columns()
        val edge = (width + 1) / 2
        assertEquals(0, left.left)
        assertEquals(edge, left.right)
        assertEquals(left.right, right.left)
        hebrew()
        val (first, second) = columns()
        assertEquals("width $width", edge, first.left)
        assertEquals(width, first.right)
        assertEquals(0, second.left)
        assertEquals(first.left, second.right)
        assertEquals(-0.5f, ExactOrigin.of(first), 0f)
        assertEquals(0f, ExactOrigin.of(second), 0f)
    }

    @Test
    fun sidebarMainColumnStartsOnTheProfilesLeadingEdge() = oddWidths { width, edge, fraction ->
        fun columns(): Pair<View, View> {
            val main = column()
            val side = column()
            show(SidebarColumnsLayout(activity, main, side), width)
            return main to side
        }
        val (left, right) = columns()
        assertEquals(0, left.left)
        assertEquals(width - edge, right.left)
        assertEquals(-fraction, ExactOrigin.of(right), 0.0001f)
        hebrew()
        val (main, side) = columns()
        assertEquals("width $width", 0, side.left)
        assertEquals(edge, side.right)
        assertEquals(side.right, main.left)
        assertEquals(width, main.right)
        assertEquals(fraction, ExactOrigin.of(main), 0.0001f)
        assertEquals(0f, ExactOrigin.of(side), 0f)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun sidebarSharesSpaceWithAnEntitiesCardAtItsNaturalWidth() {
        hebrew()
        val side = sidebarBesideEntities()
        assertEquals(6, side.left)
        // rtl-he-view-sidebar in GeckoView, HA 2026.10–12: 355.92 CSS px plus two 4 px margins.
        assertEquals(546, side.width)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun anEnglishProfileKeepsTheSameSidebarWidthOnTheRight() {
        english()
        val side = sidebarBesideEntities()
        assertEquals(1614, side.right)
        assertEquals(546, side.width)
    }

    // Keep the card names the same so only the HA profile language changes.
    private fun sidebarBesideEntities(): View {
        val temp = EntityState("sensor.salon_temperature", "21.5", mapOf(
            "friendly_name" to "טמפרטורה", "unit_of_measurement" to "°C"), lastChanged = 0.0)
        val kitchen = EntityState("light.kitchen_lamp", "off", mapOf("friendly_name" to "תאורה"), lastChanged = 0.0)
        val kettle = EntityState("switch.kitchen_kettle", "on", mapOf("friendly_name" to "קומקום"), lastChanged = 0.0)
        val page = VitroView(activity, store(lamp(), temp, kitchen, kettle), android.graphics.Color.BLACK)
        page.useTestSession()
        page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"sidebar","cards":[
            {"type":"entities","title":"סלון","show_header_toggle":false,
             "entities":["light.salon_lamp","sensor.salon_temperature","light.kitchen_lamp"]},
            {"type":"tile","entity":"switch.kitchen_kettle","view_layout":{"position":"sidebar"}}
        ]}]}""")), null)
        show(page, 1620)
        return all(page).filterIsInstance<SidebarColumnsLayout>().single().getChildAt(1)
    }

    @Test
    fun theSectionsGridRunsFromTheRight() {
        val (first, second) = grid()
        assertEquals("English: the first column on the left", 0, first.left)
        hebrew()
        val (a, b) = grid()
        assertEquals("Hebrew: the first column ends at the grid's right edge", 600, a.right)
        assertTrue("Hebrew: the second column left of the first (${b.left} < ${a.left})", b.right <= a.left)
        assertEquals("a cell keeps its width", second.width, b.width)
    }

    private fun tile(): Pair<View, TextView> {
        val raw = JSONObject("""{"type": "tile", "entity": "light.salon_lamp"}""")
        val card = show(TileCardView(ctx(store(lamp())), CardConfig("tile", raw)), 480)
        val icon = all(card).filterIsInstance<MdiIconView>().first()
        val name = all(card).filterIsInstance<TextView>().first { it.text.toString() == "מנורה" }
        return icon to name
    }

    @Test
    fun aTilePutsItsIconOnTheRight() {
        val (icon, name) = tile()
        assertTrue("English: the icon left of the name", x(icon) < x(name))
        hebrew()
        val (rIcon, rName) = tile()
        assertTrue("Hebrew: the icon right of the name (${x(rIcon)} > ${x(rName)})", x(rIcon) > x(rName) + rName.width - 1)
        assertEquals("Hebrew: the name ends by the icon", Layout.DIR_RIGHT_TO_LEFT, rName.layout.getParagraphDirection(0))
    }

    @Test
    fun aTileStateTakesThePageDirection() {
        hebrew()
        val raw = JSONObject("""{"type": "tile", "entity": "sensor.salon_temperature"}""")
        val temp = EntityState("sensor.salon_temperature", "21.5", mapOf("friendly_name" to "טמפרטורה", "unit_of_measurement" to "°C"), lastChanged = 0.0)
        val card = show(TileCardView(ctx(store(temp)), CardConfig("tile", raw)), 480)
        val state = all(card).filterIsInstance<TextView>().first { it.text.toString().contains("21") }
        // HA's line inherits `direction: rtl`: "21.5 °C" reads from the right, as "C° 21.5", against the box's right.
        assertEquals("${state.text}: a right-to-left paragraph", Layout.DIR_RIGHT_TO_LEFT, state.layout.getParagraphDirection(0))
    }

    /** Android's END ellipsis hides the wrong side of an embedded left-to-right run (#3111). */
    private fun visible(layout: Layout) = layout.text.toString().filterNot { it in "\u200e\u200f\ufeff" }

    @Test fun aNarrowHebrewTileKeepsTheEndOfItsEnglishName() {
        hebrew()
        val raw = JSONObject("""{"type":"tile","entity":"light.salon_lamp","name":"Kitchen ceiling light"}""")
        val tile = show(TileCardView(ctx(store(lamp())), CardConfig("tile", raw)), 225)
        val name = all(tile).filterIsInstance<TextView>().first { it.text.toString() == "Kitchen ceiling light" }
        val shown = visible(name.layout)
        assertTrue(shown, shown.endsWith("light…") && !shown.contains("Kitchen"))
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, name.layout.getParagraphDirection(0))
    }

    @Test fun aShortFinalLetterFitsTheRowEvenWhenTheFirstLetterDoesNot() {
        hebrew()
        val raw = JSONObject("""{"type":"entities","entities":[{"entity":"light.salon_lamp","name":"Kitchen ceiling light"}]}""")
        val card = show(EntitiesCardView(ctx(store(lamp())), LovelaceParser.parseCard(raw)), 225)
        val row = all(card).filterIsInstance<EntityRowView>().single()
        val line = row.drawnTexts().first().layout
        assertEquals("t…", visible(line))
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, line.getParagraphDirection(0))
    }

    private fun narrowHeader(title: String, withIcon: Boolean): GeckoCutText {
        hebrew()
        val raw = JSONObject("""{"type":"entities","entities":["light.salon_lamp"]}""")
            .put("title", title).put("show_header_toggle", withIcon)
        if (withIcon) raw.put("icon", "mdi:lightbulb")
        val card = show(EntitiesCardView(ctx(store(lamp())), LovelaceParser.parseCard(raw)), 225)
        return all(card).filterIsInstance<GeckoCutText>().first { it.text.toString().trim() == title }
    }

    @Test fun theIconLeavesRoomForJustTheEllipsisInAnRtlHeader() {
        val title = narrowHeader("Kitchen", withIcon = true)
        assertEquals("…", visible(title.layout).trimStart())
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, title.layout.getParagraphDirection(0))
    }

    @Test fun aHebrewOnlyHeaderKeepsItsFirstLetters() {
        val original = "מנורת התקרה במטבח"
        val title = narrowHeader(original, withIcon = false)
        val shown = visible(title.layout)
        assertTrue(shown, shown.endsWith("…") && shown.length > 1 && original.startsWith(shown.dropLast(1)))
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, title.layout.getParagraphDirection(0))
    }

    @Test fun aCutRtlMenuValueKeepsItsWholeLineStyle() {
        hebrew()
        val color = android.text.style.ForegroundColorSpan(android.graphics.Color.RED)
        val value = GeckoCutText(activity).apply {
            rtlEllipsis = true
            exactEllipsis = true
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            textSize = 14f
            text = android.text.SpannableString("Kitchen ceiling light").apply {
                setSpan(color, 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        show(value, 135)
        val line = value.layout.text as android.text.Spanned
        assertTrue(visible(value.layout), visible(value.layout).endsWith("light…"))
        assertEquals(0, line.getSpanStart(color))
        assertEquals(line.length - 1, line.getSpanEnd(color))
    }

    @Test fun aNativeRtlParagraphAlsoKeepsTheVisualRightEnd() {
        hebrew()
        val label = object : GeckoCutText(activity) {
            override fun getLayoutDirection() = LAYOUT_DIRECTION_RTL
        }.apply {
            layoutParams = FrameLayout.LayoutParams(135, ViewGroup.LayoutParams.WRAP_CONTENT)
            pageParagraph = true
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            textSize = 14f
            text = "Kitchen ceiling light"
        }
        label.measure(View.MeasureSpec.makeMeasureSpec(135, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        label.layout(0, 0, 135, label.measuredHeight)
        val shown = visible(label.layout)
        assertTrue(shown, shown.endsWith("light…") && !shown.contains("Kitchen"))
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, label.layout.getParagraphDirection(0))
    }

    private fun secondaryLabel(): TextView {
        val raw = JSONObject("""{"type":"entities","entities":[{"entity":"switch.coffee_maker","secondary_info":"entity-id"}]}""")
        val coffee = EntityState("switch.coffee_maker", "off", mapOf("friendly_name" to "מכונת קפה"))
        val card = show(EntitiesCardView(ctx(store(coffee)), LovelaceParser.parseCard(raw)), 225)
        return all(card).filterIsInstance<TextView>().first { it.text.toString() == "switch.coffee_maker" }
    }

    @Test fun theSameSecondaryLineFollowsAnEnglishToHebrewSwitch() {
        val id = secondaryLabel()
        assertEquals(Layout.DIR_LEFT_TO_RIGHT, id.layout.getParagraphDirection(0))
        hebrew()
        id.requestLayout()
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("r…", visible(id.layout))
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, id.layout.getParagraphDirection(0))
        english()
        id.requestLayout()
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals(Layout.DIR_LEFT_TO_RIGHT, id.layout.getParagraphDirection(0))
    }

    @Test fun theSecondaryLineKeepsTheRightEndOfAnEntityId() {
        hebrew()
        val id = secondaryLabel()
        assertEquals("r…", visible(id.layout))
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, id.layout.getParagraphDirection(0))
    }

    @Test fun aFractionalGlanceColumnKeepsTheMarkerOnTheFirstLine() {
        hebrew()
        // First of four columns in a 150 CSS px card. Android gives the 31.75 px box only 31 whole px.
        val state = GlanceLine(ctx(store())).apply {
            exactBox = 31.75f
            text = "21.4\u00a0°C"
        }
        show(state, 31)
        val layout = state.layout
        assertEquals(".4…", visible(layout))
        assertEquals("the ellipsis fits on the visible line", layout.text.length, layout.getLineEnd(0))
    }

    @Test fun aGlanceStateKeepsItsRightmostDigitOrPercentSign() {
        hebrew()
        for ((text, end) in listOf("21.4 °C" to "4", "47%" to "%", "10:08" to ":08")) {
            val v = GlanceLine(ctx(store())).apply { this.text = text }
            val width = kotlin.math.ceil(v.paint.measureText("$end…")).toInt() + 1
            show(v, width)
            assertEquals(text, "$end…", visible(v.layout))
            assertEquals(Layout.DIR_RIGHT_TO_LEFT, v.layout.getParagraphDirection(0))
        }
    }

    private fun row(widthPx: Int = 480): EntityRowView {
        val parsed = LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["light.salon_lamp"]}"""))
        val card = show(EntitiesCardView(ctx(store(lamp())), parsed), widthPx)
        return all(card).filterIsInstance<EntityRowView>().single()
    }

    @Test
    fun anEntitiesRowPutsItsIconOnTheRightAndItsToggleOnTheLeft() {
        val ltr = row()
        assertTrue("English: the icon left of the name", ltr.iconBounds().left < ltr.drawnTexts().first().left)
        hebrew()
        val rtl = row()
        val name = rtl.drawnTexts().first()
        assertTrue("Hebrew: the icon right of the name", rtl.iconBounds().left >= name.left + name.clipWidth)
        val toggle = rtl.switch!!
        assertTrue("Hebrew: the toggle left of the name (${toggle.right} <= ${name.left})", toggle.right <= name.left)
    }

    /** A 150 CSS px card: GeckoView draws the name's first letters from the box's right edge, cut 8 px past its left. */
    @Test
    fun aSqueezedNameShowsItsFirstLettersFromTheRight() {
        hebrew()
        val r = row(225)
        assertTrue("the name is squeezed, no ellipsis", r.nameSqueezed)
        val name = r.drawnTexts().first()
        assertEquals("its line ends at the box's right edge, by the icon", r.iconBounds().left - 36, name.left + name.layout.width)
        assertEquals("its clip ends at the box's right edge and runs past its left one", name.left + name.layout.width, name.clipLeft + name.clipWidth)
        assertTrue("no ellipsis", !name.layout.text.contains('\u2026'))
    }

    /** A horizontal stack's cards run from the right inside its padding, which card-mod sets physically (left 10, right 30). */
    @Test
    fun aStackMirrorsInsideItsPadding() {
        hebrew()
        val row = dev.glassworks.engine.vitro.ui.HorizontalStackRow(activity, 8).apply {
            setPadding(10, 0, 30, 0)
            dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(8, 0) }
            showDividers = android.widget.LinearLayout.SHOW_DIVIDER_MIDDLE
        }
        val cards = List(2) { View(activity).apply { minimumHeight = 40 } }
        cards.forEach { row.addView(it, android.widget.LinearLayout.LayoutParams(0, 40, 1f)) }
        show(row, 208)
        assertEquals("the first card ends at the right padding", 208 - 30, cards[0].right)
        assertEquals("the second card starts at the left padding", 10, cards[1].left)
    }
}
