/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackDecision
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The glance card's content and lines as GeckoView draws them at 1.5x (the device parity run's web dump, frontend
 * 20261028.5): each 22.4 px line ends where the browser rounds its exact edge, and a title wraps. GeckoView's cards
 * hold 199.2 device px inside their borders with names and states, 165.6 with one of them, 115.2 without the icon,
 * and 327.6 under a two-line title. The card's border isn't the glance card's: [content] leaves it out.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: a title that wraps, a name too wide for its column
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class GlanceCardTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun context(fontScale: Float = 1f, catalog: ThemeCatalog = ThemeCatalog()): VitroCardContext {
        val store = EntityStore()
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Pendant")))
        store.putLocal(EntityState("switch.patio", "on", mapOf("friendly_name" to "Patio Heater")))
        store.putLocal(EntityState("sensor.living_temp", "21.4", mapOf("friendly_name" to "Living Room Temperature", "unit_of_measurement" to "°C")))
        return VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = ThemeResolver.resolve(catalog, true).copy(fontScale = fontScale),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun glance(
        extra: String = "",
        entities: String = """["light.kitchen", "switch.patio"]""",
        cssWidth: Int = 324,
        ctx: VitroCardContext = context(),
        originY: Float? = null,
    ): GlanceCardView {
        val card = GlanceCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "glance", "entities": $entities $extra}""")))
        if (originY != null) card.layoutParams = HaGridLayout.LayoutParams(span = 12).apply { originFractionY = originY }
        val dp = activity.resources.displayMetrics.density
        card.measure(View.MeasureSpec.makeMeasureSpec((cssWidth * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return card
    }

    /** `ha-card` has no `overflow: hidden`: a section's `rows` too few for the card don't cut its items (#4235). */
    @Test fun aCardLowerThanItsItemsLetsThemRunOnPastItsEdge() {
        val card = glance(""", "title": "Den"""")
        val own = card.measuredHeight
        val item = cells(card).first().height
        assertFalse(card.contentSpills)
        fun give(height: Int) {
            card.measure(View.MeasureSpec.makeMeasureSpec(card.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        }
        give(own / 2)
        assertTrue("runs on", card.contentSpills)
        assertEquals("each item is as tall as before", item, cells(card).first().height)
        assertFalse((card.getChildAt(0) as ViewGroup).clipChildren)
        // The room under the items may go before anything shows past the edge.
        give(own - 8)
        assertFalse("fits again", card.contentSpills)
        assertTrue((card.getChildAt(0) as ViewGroup).clipChildren)
        give(own * 2)
        assertFalse(card.contentSpills)
    }

    @Test fun eightColumnsStartANewRowAtTheNinthEntity() {
        val entities = List(9) { """"switch.patio"""" }.joinToString(",", "[", "]")
        val cells = icons(glance(""", "columns": 8""", entities, cssWidth = 480)).map { it.parent as View }
        assertEquals(9, cells.size)
        assertTrue(cells[7].left > cells[6].left)
        assertTrue(cells[7].parent === cells[0].parent)
        assertTrue(cells[8].parent !== cells[0].parent)
        assertEquals(cells[0].left, cells[8].left)
    }

    /** What TalkBack reads for each item: its own name, or null when it reads the item's texts. */
    private fun spoken(card: GlanceCardView) = cells(card).map { it.createAccessibilityNodeInfo().contentDescription?.toString() }

    private fun cells(card: GlanceCardView) = (card.getChildAt(0) as ViewGroup).let { root ->
        val grid = root.getChildAt(root.childCount - 1) as ViewGroup
        (0 until grid.childCount).flatMap { r -> (grid.getChildAt(r) as ViewGroup).let { row -> (0 until row.childCount).map(row::getChildAt) } }
    }

    @Test fun anItemWithoutItsNameOnScreenStillHasOneForTalkBack() {
        val ctx = context()
        val entities = """["light.kitchen", {"entity": "switch.patio", "name": "Heater"}, "sensor.living_temp"]"""
        val icons = glance(""", "show_name": false, "show_state": false""", entities, ctx = ctx)
        assertEquals(listOf("Kitchen Pendant", "Heater", "Living Room Temperature"), spoken(icons))
        // The state on screen is read too, not hidden behind the name.
        val states = glance(""", "show_name": false""", entities, ctx = ctx)
        assertEquals(listOf("Kitchen Pendant, On", "Heater, On", "Living Room Temperature, 21.4\u00A0°C"), spoken(states))
        assertEquals("Kitchen Pendant, On", spoken(glance(""", "show_name": false, "show_icon": false""", entities, ctx = ctx)).first())
        // Home Assistant renames the lamp and turns it off: read as it is now. A configured name stays.
        ctx.store.putLocal(EntityState("light.kitchen", "off", mapOf("friendly_name" to "Island Pendant")))
        ctx.store.putLocal(EntityState("switch.patio", "on", mapOf("friendly_name" to "Deck Heater")))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("Island Pendant", "Heater"), spoken(icons).take(2))
        assertEquals("Island Pendant, Off", spoken(states).first())
    }

    @Test fun anItemThatShowsItsNameIsReadOnce() {
        for (extra in listOf("", """, "show_state": false""", """, "show_icon": false""")) {
            val card = glance(extra)
            // No name of its own: TalkBack reads the texts in it.
            assertEquals(extra, listOf(null, null), spoken(card))
            assertEquals(extra, "Kitchen Pendant", texts(cells(card).first()).first().text.toString())
        }
    }

    /** The card's height inside its border (the glance card sets no padding of its own). */
    private fun GlanceCardView.content(): Int = measuredHeight - paddingTop - paddingBottom

    private fun texts(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun words(v: View) = texts(v).filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    @Test
    fun anItemHidesItsOwnStateAndSitsInTheMiddleOfItsRow() {
        val card = glance(entities = """[{"entity": "light.kitchen", "show_state": false}, "switch.patio"]""")
        val (without, with) = cells(card)
        assertEquals(listOf("Kitchen Pendant"), words(without))
        assertEquals(listOf("Patio Heater", "On"), words(with))
        // `.entities { align-items: center }`: half of the 22.4 px line it doesn't have, at 1.5x.
        assertEquals(17, without.top - with.top)
        assertEquals("the row is as tall as ever", glance().content(), card.content())
        assertEquals("a row without any state is a line shorter", glance(""", "show_state": false""").content(), glance(entities = """[{"entity": "light.kitchen", "show_state": false}]""").content())
        // A `show_state` that isn't `false` is none.
        assertEquals(listOf("Kitchen Pendant", "On"), words(glance(entities = """[{"entity": "light.kitchen", "show_state": 0}]""")))
    }

    @Test
    fun anItemSaysHowLongAgoItChanged() {
        val ctx = context()
        fun put(state: String, ago: Long) = ctx.store.putLocal(EntityState("light.kitchen", state, mapOf("friendly_name" to "Kitchen"), lastChanged = (System.currentTimeMillis() - ago) / 1000.0))
        put("on", 5 * 60_000L)
        val card = glance(entities = """[{"entity": "light.kitchen", "show_last_changed": true}, {"entity": "light.kitchen", "show_last_changed": false}]""", ctx = ctx)
        assertEquals(listOf(listOf("Kitchen", "5 minutes ago"), listOf("Kitchen", "On")), cells(card).map(::words))
        put("off", 0L)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(listOf("Kitchen", "Now"), listOf("Kitchen", "Off")), cells(card).map(::words))
    }

    @Test
    fun aMissingEntityIsNamedWhateverItsShowState() {
        val ctx = context()
        // Home Assistant has answered, without a light.hall.
        ctx.store.markSnapshot(emptySet())
        val card = glance(entities = """[{"entity": "light.hall", "show_state": false}, "switch.patio"]""", ctx = ctx)
        assertEquals(listOf("Entity not found", "light.hall"), words(cells(card).first()))
    }

    @Test
    fun aStackKeepsTheTitleFractionThroughTheGlanceStateBaseline() {
        // x-census-horizontal-stack-of-vertical-stacks (#2912). At w150 Humidity wraps to seven lines,
        // Boost to five. GeckoView keeps the name and the state on independent baselines.
        fun baselines(title: String, width: Int): List<Int> {
            val ctx = context()
            val css = "ha-card { border-left: 4px solid orange; padding: 4px 12px; font-size: 13px; font-weight: bold; margin-bottom: 0; }"
            val config = LovelaceParser.parseCard(JSONObject().put("type", "markdown").put("content", "**$title**")
                .put("card_mod", JSONObject().put("style", css)))
            val header = MarkdownCardView(ctx, config).apply { applyCardMod(config) }
            val card = glance(ctx = ctx)
            val stack = ExactStackColumn(activity).apply {
                addView(header, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 12 })
            }
            stack.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            stack.layout(0, 0, width, stack.measuredHeight)
            return listOf(card.top) + texts(card).take(2).map {
                val rect = android.graphics.Rect()
                stack.offsetDescendantRectToMyCoords(it, rect)
                rect.top + it.baseline
            }
        }
        // The GeckoView strips in run 50549685471 put the states at 272 for one title line,
        // 459 for seven and 396 for five. These are device px from the stack's top.
        for (width in listOf(237, 367, 498)) {
            assertEquals(listOf(105, 154, 272), baselines("Humidity", width))
        }
        assertEquals(listOf(292, 341, 459), baselines("Humidity", 107))
        assertEquals(listOf(230, 279, 396), baselines("Boost", 106))
    }

    @Test
    fun aStandaloneGlanceKeepsItsFractionalHeaderAboveTheState() {
        // w324 s-glance-title-living-room, run 50549685471: the ink ends at 251 (baseline 252).
        fun baseline(fraction: Float): Int {
            val card = glance(""", "title": "Living Room"""", originY = fraction)
            val state = texts(card).first { it.text.toString() == "On" }
            val rect = android.graphics.Rect()
            card.offsetDescendantRectToMyCoords(state, rect)
            return rect.top + state.baseline
        }
        assertEquals(252, baseline(0f))
        // A grid cell at y=99.6 starts 0.4 px above its rounded origin. Its baseline rounds down.
        assertEquals(251, baseline(-0.4f))
    }

    private fun measuredParagraph(): MarkdownCardView {
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"markdown","text_only":true,"content":"Hello"}"""))
        val card = MarkdownCardView(context(), config)
        card.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertTrue(card.exactHeightPx.isFinite())
        return card
    }

    @Test
    fun stretchedMarkdownDoesNotPassItsParagraphFractionToTheNextCard() {
        val card = measuredParagraph()
        val width = View.MeasureSpec.makeMeasureSpec(card.measuredWidth, View.MeasureSpec.EXACTLY)
        card.measure(width, View.MeasureSpec.makeMeasureSpec(card.measuredHeight + 1, View.MeasureSpec.EXACTLY))
        assertTrue(card.exactHeightPx.isNaN())
    }

    @Test
    fun failedMarkdownDoesNotReportTheHeightOfItsOldParagraph() {
        val card = measuredParagraph()
        card.fail("draw", IllegalStateException("failed paragraph"))
        ShadowLooper.idleMainLooper()
        assertTrue(card.exactHeightPx.isNaN())
    }

    @Test
    fun twoGlanceHeadersCarryTheirFractionIntoTheFollowingCard() {
        // glance-stack-fractional-heights: two 202.4 px cards, each followed by a 12 px gap.
        val hall = glance(""", "title": "Hall", "show_icon": false""")
        val loft = glance(""", "title": "Loft", "show_icon": false""")
        val desk = glance()
        val cards = listOf(hall, loft, desk)
        stackCards(cards, gap = 12)
        assertEquals(listOf(0, 214, 429), cards.map { it.top })
        // Loft starts at 214.4 px. Its title baseline at 214.4 + 1 + 30 + 34.1 snaps to 280.
        val title = texts(loft).first { it.text.toString() == "Loft" }
        val titleBox = android.graphics.Rect()
        (loft.parent as ViewGroup).offsetDescendantRectToMyCoords(title, titleBox)
        assertEquals(280, titleBox.top + title.baseline)
        // The icon starts at 428.8 + 1 + 24 + 33.6 + 24 = 511.4.
        val iconBox = android.graphics.Rect()
        (desk.parent as ViewGroup).offsetDescendantRectToMyCoords(icons(desk).first(), iconBox)
        assertEquals(511, iconBox.top)
    }

    @Test
    fun aGlanceNameSnapsFromTheExactTopOfItsCard() {
        val first = glance(""", "show_name": false""")
        val next = glance()
        stackCards(listOf(first, next))
        val name = texts(next).first()
        val box = android.graphics.Rect()
        (next.parent as ViewGroup).offsetDescendantRectToMyCoords(name, box)
        // The first card ends at 167.6. The name's baseline is 1 + 24 + 23.8 px below it.
        assertEquals(216, box.top + name.baseline)
    }

    @Test
    fun aScaledGlanceReservesItsFullNameAndStateLines() {
        val card = glance(ctx = context(fontScale = 1.25f))
        // Two 28 CSS px lines, a 56 px badge and 32 px of padding and margins.
        assertEquals(216, card.content())
        assertEquals(listOf(42, 42), texts(card).take(2).map { it.height })
    }

    @Test
    @Config(qualifiers = "220dpi")
    fun fractionalGlanceIconAndNameSnapOnTheSameGrid() {
        // 7.05 CSS px is 9.69375 device px. The cell starts 0.30625 px above its rounded top.
        val card = glance(originY = -0.30625f)
        val name = texts(card).first()
        val box = android.graphics.Rect()
        card.offsetDescendantRectToMyCoords(name, box)
        val baseline = box.top + name.baseline
        box.setEmpty()
        card.offsetDescendantRectToMyCoords(icons(card).first(), box)
        // The icon's 16 + 22.4 + 16 CSS px put it just below 74.5 px. At 44 app units per
        // device px it lands on the half, so its top rounds to 75 inside the 1 px border.
        assertEquals(listOf(45, 76), listOf(baseline, box.top))
    }

    @Test
    @Config(qualifiers = "220dpi")
    fun fractionalGlancePaddingCarriesIntoTheNextCard() {
        val cards = List(4) { glance() }
        stackCards(cards)
        // 132.8 CSS px inside the border, including the 5.5 device px below the last row.
        val step = 132.8f * 1.375f + cards.first().run { paddingTop + paddingBottom }
        assertEquals(cards.indices.map { Math.round(it * step) }, cards.map { it.top })
    }

    @Test
    @Config(qualifiers = "220dpi")
    fun fractionalMarkdownPaddingAndMarginsCarryIntoTheNextCard() {
        val ctx = context()
        fun checkCards(css: String, height: Float) {
            val config = LovelaceParser.parseCard(JSONObject().put("type", "markdown").put("text_only", true)
                .put("content", "Hello").put("card_mod", JSONObject().put("style", JSONObject().put("ha-markdown$", css))))
            val cards = List(4) { MarkdownCardView(ctx, config) }
            stackCards(cards)
            assertEquals(cards.indices.map { Math.round(it * height * 1.375f) }, cards.map { it.top })
            assertEquals(height * 1.375f, cards.first().exactHeightPx, 0.001f)
        }
        // 22.4 CSS px of text and 2 px of host padding on each side.
        checkCards("", 26.4f)
        checkCards("ha-markdown-element p { padding-top: 1px; margin-bottom: 1px !important; }", 28.4f)
    }

    private fun stackCards(cards: List<View>, gap: Int = 0, width: Int = 500) {
        val stack = ExactStackColumn(activity)
        for ((index, card) in cards.withIndex()) {
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (index > 0) lp.topMargin = gap
            stack.addView(card, lp)
        }
        stack.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        stack.layout(0, 0, width, stack.measuredHeight)
    }

    @Test
    fun aGlanceCardIsAsTallAsGeckoViewDrawsIt() {
        assertEquals(1.5f, activity.resources.displayMetrics.density)
        // 24 + 33.6 + 84 + 33.6 + 18 + 6: lines of 34 and 33, not 34 each.
        assertEquals(199, glance().content())
        assertEquals(166, glance(""", "show_state": false""").content())
        assertEquals(166, glance(""", "show_name": false""").content())
        // Without the icon: 24 + 33.6 + 33.6 + 18 + 6.
        assertEquals(115, glance(""", "show_icon": false""").content())
    }

    private fun livingRoomBaselines(card: GlanceCardView, root: ViewGroup = card): List<Int> {
        val title = texts(card).first { it.text.toString() == "Living Room" }
        val box = android.graphics.Rect()
        root.offsetDescendantRectToMyCoords(title, box)
        return (0 until title.lineCount).map { box.top + title.paddingTop + title.layout.getLineBaseline(it) }
    }

    @Test
    fun wrappedTitleSnapsEachLineFromTheExactStackTop() {
        val hall = glance(""", "title": "Hall", "show_icon": false""", cssWidth = 150)
        val room = glance(""", "title": "Living Room"""", cssWidth = 150)
        stackCards(listOf(hall, room), gap = 12, width = 225)
        // The first card and gap take 214.4 px. The baselines are at 279.5 and 322.7.
        assertEquals(214, room.top)
        assertEquals(listOf(280, 323), livingRoomBaselines(room, room.parent as ViewGroup))
    }

    @Test
    fun fractionalTitleCanMoveOnlyItsSecondLine() {
        // At 0.2 px the baselines are 65.3 and 108.5. Moving the whole title cannot give a 44 px gap.
        val room = glance(""", "title": "Living Room"""", cssWidth = 150, originY = 0.2f)
        assertEquals(listOf(65, 109), livingRoomBaselines(room))
    }

    @Test
    fun livingRoomTitleUsesGeckosBaselineAtEveryDeviceWidth() {
        // s-glance-title-living-room at hdpi. The first baseline is 1 px of border + 30 px of
        // padding + 34.1 px of ascent and half-leading. The wrapped line starts 43.2 px later.
        for (width in listOf(150, 324, 498, 672)) {
            val card = glance(""", "title": "Living Room"""", cssWidth = width)
            assertEquals("w$width", if (width == 150) listOf(65, 108) else listOf(65), livingRoomBaselines(card))
        }
    }

    @Test
    fun aLongTitleWrapsAsHasCardHeaderDoes() {
        val card = glance(""", "title": "Living Room"""", cssWidth = 150)
        val title = texts(card).first { it.text.toString() == "Living Room" }
        assertEquals(2, title.lineCount)
        assertNull(title.ellipsize)
        // (20 + 2 × 28.8 + 24) and the rows from 152.4: 327.6 in GeckoView.
        assertEquals(328, card.content())
        // One line where it fits: 20 + 28.8 + 24, the rows from 109.2.
        assertEquals(284, glance(""", "title": "Living Room"""").content())
    }

    @Test
    fun aTitleWordWiderThanTheCardStaysWholeAndRunsPastItsBox() {
        // x-census-glance-icons-titled at w150 (#1440): "Downstairs" is 117.4 px in HA's 24 px header and the title's box
        // is 116 px. `h1.card-header` breaks between words only, so the word stays on one line and runs over the end
        // padding; Android broke it into "Downstair" / "s" and the rows under it moved down a line.
        val card = glance(""", "title": "Downstairs"""", cssWidth = 150)
        val title = texts(card).first { it.text.toString() == "Downstairs" }
        assertEquals(1, title.lineCount)
        val box = card.width - card.paddingLeft - card.paddingRight - title.paddingLeft - title.paddingRight
        assertTrue("the word is wider than its box", title.paint.measureText("Downstairs") > box)
        assertTrue("its line isn't cut by the view's own box", title.width - title.paddingLeft - title.paddingRight >= title.paint.measureText("Downstairs"))
        assertEquals("from the box's start", (title.parent as ViewGroup).paddingLeft, title.left)
        // The rows sit under one title line: as tall as a card whose title fits.
        assertEquals(glance(""", "title": "Downstairs"""").content(), card.content())
        assertEquals("Downstairs", title.contentDescription)

        // Two words break between them, as Gecko does: the short one alone, the long one whole on the next line.
        val two = texts(glance(""", "title": "Big Downstairs"""", cssWidth = 150)).first { it.text.toString().replace('\n', ' ') == "Big Downstairs" }
        assertEquals(2, two.lineCount)
        assertEquals("Big", two.text.substring(two.layout.getLineStart(0), two.layout.getLineEnd(0)).trim())
        assertEquals("Downstairs", two.text.substring(two.layout.getLineStart(1), two.layout.getLineEnd(1)).trim())

        // Wide enough again, the title is the whole text it was, in its own box.
        val wide = texts(glance(""", "title": "Downstairs"""", cssWidth = 324)).first { it.text.toString() == "Downstairs" }
        assertEquals(1, wide.lineCount)
        assertNull(wide.contentDescription)
    }

    /** The first icon's ink columns (drawn with it, against without it) and its item's box, in [card]'s px. */
    private fun firstIconInk(card: GlanceCardView): Pair<List<Int>, android.graphics.Rect> {
        val icon = icons(card).first()
        val item = icon.parent as View
        fun draw() = android.graphics.Bitmap.createBitmap(card.width, card.height, android.graphics.Bitmap.Config.ARGB_8888).also { card.draw(android.graphics.Canvas(it)) }
        val with = draw()
        icon.visibility = View.INVISIBLE
        val without = draw()
        icon.visibility = View.VISIBLE
        val box = android.graphics.Rect(0, 0, item.width, item.height)
        card.offsetDescendantRectToMyCoords(item, box)
        return (0 until card.width).filter { x -> (0 until card.height).any { y -> with.getPixel(x, y) != without.getPixel(x, y) } } to box
    }

    @Test
    fun anIconWiderThanItsItemDrawsWholeOverItsPaddingAndPastItsEdges() {
        // #2206: two items in a 71 px glance card (a column of a horizontal stack at 150 px) are 11.5 px inside their
        // 4 px padding. HA's 24 px icon overflows `.entity` (which has no overflow of its own), centered, and draws
        // whole; Vitro clipped it to the item's padding, cutting a timer's arcs on both sides.
        val timer = """{"entity": "light.kitchen", "icon": "mdi:timer-outline"}"""
        val (ink, item) = firstIconInk(glance(""", "columns": 2""", entities = """[$timer, "switch.patio"]""", cssWidth = 71))
        val pad = (4 * activity.resources.displayMetrics.density).toInt()
        assertTrue("the icon's ink $ink, its item's content [${item.left + pad}, ${item.right - pad})",
            ink.first() < item.left + pad && ink.last() >= item.right - pad)
        // Four items there are narrower than the glyph itself: it runs past the item on both sides, into the card's
        // 16 px padding on the left and over the next item on the right.
        val four = """[$timer, "switch.patio", "light.kitchen", "switch.patio"]"""
        val (wide, narrow) = firstIconInk(glance(""", "columns": 4""", entities = four, cssWidth = 71))
        assertTrue("the icon's ink $wide, its item [${narrow.left}, ${narrow.right})", wide.first() < narrow.left && wide.last() >= narrow.right)
    }

    @Test
    fun aTitleWordRunningPastTheCardSpillsItAsHaCardClipsNothing() {
        // glance-title-hebrew-neutral at w150 on the device (#2679): "(הטמפרטורות)" runs past the card's edge, and
        // GeckoView draws its ")" there (`ha-card` has no `overflow`) where Vitro's card cut it. A word past the card
        // spills it ([CardSpill]): nothing between the title and the card clips, and the card has no layer to cut it.
        val dp = activity.resources.displayMetrics.density
        val card = glance(""", "title": "Temperaturesensor"""", cssWidth = 150)
        val title = texts(card).first { it.text.toString() == "Temperaturesensor" }
        assertTrue("the word runs past the card", title.left + title.totalPaddingLeft + title.paint.measureText("Temperaturesensor") > card.width)
        assertTrue(card.contentSpills)
        // A word that runs only into the title's end padding ("Downstairs", 1.4 px over its box) stays inside the card:
        // the card keeps its clip and its layer.
        assertFalse(glance(""", "title": "Downstairs"""", cssWidth = 150).contentSpills)
        // Wide enough again, the same card clips as it did.
        card.measure(View.MeasureSpec.makeMeasureSpec((324 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        assertFalse(card.contentSpills)
        // Out of the window, the title lets its card go: a card rebuilt around a new title would otherwise stay a
        // spilling card, with no layer, for a title nobody holds.
        val held = glance(""", "title": "Temperaturesensor"""", cssWidth = 150)
        activity.setContentView(held)
        assertTrue(held.contentSpills)
        activity.setContentView(View(activity))
        assertFalse(held.contentSpills)
    }

    @Test
    fun aTitleWordPastItsParentOutsideACardUnclipsNothing() {
        // Outside a card (More Info's vacuum areas, whose dialog clips as HA's `ha-dialog` content does), nothing spills:
        // no view above the title stops clipping.
        val dp = activity.resources.displayMetrics.density
        val parent = android.widget.FrameLayout(activity)
        val outer = android.widget.FrameLayout(activity).apply { addView(parent) }
        parent.addView(dev.glassworks.engine.vitro.cards.cssBlockText(context(), 24f, 0xffffffff.toInt()).apply { text = "Temperaturesensor" })
        outer.measure(View.MeasureSpec.makeMeasureSpec((150 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertTrue(parent.getChildAt(0).measuredWidth > parent.measuredWidth)
        assertTrue(parent.clipChildren && parent.clipToPadding && outer.clipChildren && outer.clipToPadding)
    }

    @Test
    fun aSqueezedItemShowsItsFirstLettersCutAsGeckoViewDoes() {
        val six = """["sensor.living_temp", "light.kitchen", "switch.patio", "sensor.living_temp", "light.kitchen", "switch.patio"]"""
        val narrow = texts(glance(entities = six, cssWidth = 150)).first { it.text.toString() == "Living Room Temperature" }
        // An 11 px column: no letter fits before the "…", so the name is cut at its box, from its start.
        assertNull(narrow.ellipsize)
        assertTrue(narrow.paint.measureText(narrow.text.toString()) > narrow.width)
        // Where a letter and the "…" fit, it shows its ellipsis: Android's, or Gecko's cut where Android keeps other
        // characters (GeckoCutText).
        val wide = texts(glance(entities = six, cssWidth = 672)).first { it.text.toString() == "Living Room Temperature" }
        val line = wide.layout
        assertTrue(line.getEllipsisCount(0) > 0 || line.text.endsWith("…"))
        assertFalse(wide.paint.measureText("L…") > wide.width)
    }

    @Test
    fun aLineCutWithItsEllipsisStartsAtItsBoxLeftEdgeAsCssAlignsAnOverflowingLine() {
        val five = """["sensor.living_temp", "sensor.living_temp", "sensor.living_temp", "sensor.living_temp", "sensor.living_temp"]"""
        val cut = texts(glance(entities = five, cssWidth = 498)).first { it.text.toString() == "Living Room Temperature" }
        val line = cut.layout
        // Cut with its "…" (Android's or Gecko's), not squeezed to a clip.
        assertTrue(line.getEllipsisCount(0) > 0 || line.text.endsWith("…"))
        // CSS start-aligns a line too wide for its box before the ellipsis cuts it: its first glyph at the box's left
        // edge, not centered in the room the "…" leaves (t-glance-added-to-removed).
        assertEquals(android.view.Gravity.START, cut.gravity and android.view.Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
        // A line that fits stays centered.
        val whole = texts(glance(cssWidth = 498)).first { it.text.toString() == "Patio Heater" }
        assertEquals(android.view.Gravity.CENTER_HORIZONTAL, whole.gravity and android.view.Gravity.HORIZONTAL_GRAVITY_MASK)
    }

    @Test
    fun aWarningBesideAnItemIsLaidOutWithExactEdgesAsGeckoViewDoes() {
        // t-glance-added-to-removed at 324: the light is gone, the switch stays. GeckoView's warning is 50% - 4 px
        // wide (a LinearLayout would give it half of what's left after its margins: 3 px more), 127.2 px tall (three
        // rounded lines and the padding make 128), centered in the row the item beside it makes 169.2 px tall.
        val store = EntityStore()
        store.putLocal(EntityState("switch.patio", "on", mapOf("friendly_name" to "Patio Heater")))
        val owner = Any()
        store.resetSnapshot(owner)
        store.markSnapshot(setOf("light.kitchen", "switch.patio"), owner)
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val card = GlanceCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "glance", "entities": ["light.kitchen", "switch.patio"]}""")))
        card.measure(View.MeasureSpec.makeMeasureSpec((324 * 1.5f).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        fun find(v: View): View? =
            if (v is dev.glassworks.engine.vitro.cards.GlanceGrid) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val row = (find(card) as ViewGroup).getChildAt(0) as ViewGroup
        val warning = row.getChildAt(0)
        val item = row.getChildAt(1)
        val rowWidth = row.width
        assertEquals(Math.round(rowWidth / 2f) - 6, warning.width)
        assertEquals(rowWidth - Math.round(rowWidth / 2f), item.width)
        assertEquals(127, warning.height)
        assertEquals(169, row.height)
        // 169.2 - 127.2 = 42 px: 21 above the warning, where the browser puts it.
        assertEquals(21, warning.top)
        assertEquals(3, warning.left)
    }

    private fun icons(card: View): List<MdiIconView> {
        val icons = ArrayList<MdiIconView>()
        fun collect(v: View) { if (v is MdiIconView) icons += v else if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i)) }
        collect(card)
        return icons
    }

    private fun palette(red: String) = ThemeCatalog(
        defaultTheme = "palette",
        themes = mapOf("palette" to ThemeCatalog.ThemeDefinition(
            base = mapOf("red-color" to red, "primary-text-color" to "#123abc"),
            dark = mapOf("disabled-color" to "#abcdef"),
        )),
    )

    @Test
    fun glanceReadsThemeValuesAsCssEvenWhenTheNameIsAlsoAPaletteOption() {
        fun tints(value: String): List<Int> {
            val ctx = context(catalog = palette(value))
            val entities = """["light.kitchen",{"entity":"switch.patio","color":"var(--red-color)"}]"""
            return icons(glance(""", "color":"red"""", entities, ctx = ctx)).map { it.tintColor }
        }
        val tomato = 0xffff6347.toInt()
        val orange = 0xffffa500.toInt()
        val hex = 0xff156789.toInt()
        assertEquals(listOf(tomato, tomato, orange, orange, hex, hex),
            tints("tomato") + tints("orange") + tints("#156789"))
    }

    @Test
    fun glanceUsesTheDarkThemeAndKeepsTheOptionPalette() {
        val ctx = context(catalog = palette("orange"))
        val entities = """["light.kitchen",{"entity":"switch.patio","color":"var(--disabled-color)"}]"""
        val card = glance(""", "color":"primary-text"""", entities, ctx = ctx)
        assertEquals(listOf(0xff123abc.toInt(), 0xffabcdef.toInt()), icons(card).map { it.tintColor })
        assertEquals(0xffff9800.toInt(), icons(glance(""", "color":"orange"""", ctx = ctx)).first().tintColor)
    }

    @Test
    fun glanceHandsAnUnresolvedThemeColorToTheFrontendOnlyWhereUsed() {
        val host = VitroView(activity, EntityStore(), android.graphics.Color.BLACK)
        fun reason(entities: String, color: String = "red") = host.fallbackDecision(LovelaceParser.parseView(0,
            JSONObject("""{"cards":[{"type":"glance","color":"$color","entities":$entities}]}""")))
        val defaults = """["switch.patio"]"""
        for (value in listOf("oklch(60% 0.2 30)", "var(--missing)", "var(--red-color)")) {
            host.setThemes(palette(value))
            val decision = reason(defaults)
            assertEquals(value, "glance", decision?.cardType)
            assertEquals(value, "an unsupported theme color for an icon", decision?.reason)
            assertEquals(value, "glance", reason("""[{"entity":"switch.patio","color":"var(--red-color)"}]""", "blue")?.cardType)
            assertNull(reason("""[{"entity":"switch.patio","color":"blue"}]"""))
        }
        host.setThemes(palette("tomato"))
        assertNull(reason(defaults))
    }

    @Test
    fun entitiesRowsHandAnUnresolvedThemeColorOnToo() {
        val host = VitroView(activity, EntityStore(), android.graphics.Color.BLACK)
        host.setThemes(palette("oklch(60% 0.2 30)"))
        fun type(card: String) = host.fallbackDecision(LovelaceParser.parseView(0, JSONObject("""{"cards":[$card]}""")))?.cardType
        assertEquals("entities", type("""{"type":"entities","color":"red","entities":["switch.patio"]}"""))
        assertEquals("entities", type("""{"type":"entities","entities":["light.kitchen",{"entity":"switch.patio","color":"red"}]}"""))
        assertEquals("entities", type("""{"type":"entities","entities":[{"type":"conditional","conditions":[],"row":{"entity":"switch.patio","color":"red"}}]}"""))
        assertNull(type("""{"type":"entities","color":"blue","entities":["switch.patio"]}"""))
    }

    @Test
    fun glanceChecksItsOwnThemeNotItsStacksAndSkipsHiddenIcons() {
        val host = VitroView(activity, EntityStore(), android.graphics.Color.BLACK)
        host.setThemes(palette("oklch(0.7 0.1 150)").copy(defaultTheme = "default"))
        fun route(show: Boolean, stack: String = "default", own: String = "palette") = host.fallbackDecision(LovelaceParser.parseView(0, JSONObject("""
            {"cards":[{"type":"vertical-stack","theme":"$stack","cards":[
              {"type":"glance","theme":"$own","color":"red","show_icon":$show,"entities":["switch.patio"]}
            ]}]}
        """)))
        assertNull("Home Assistant's stack has no theme", route(true, stack = "palette", own = "default"))
        assertEquals("glance", route(true)?.cardType)
        assertNull(route(false))
        host.setThemes(palette("color-mix(in srgb, blue 25%, red)").copy(defaultTheme = "default"))
        assertNull("a mix is one it reads", route(true))
    }

    @Test
    fun glanceChecksColorsInAutoEntitiesTemplatesUntilTheThemeChanges() {
        val store = EntityStore()
        store.putLocal(EntityState("switch.patio", "on", emptyMap()))
        val host = VitroView(activity, store, android.graphics.Color.BLACK)
        val view = LovelaceParser.parseView(0, JSONObject("""
            {"cards":[{"type":"custom:auto-entities","card":{"type":"glance","color":"blue"},
              "filter":{"include":[{"domain":"switch","options":{"color":"red"}}]}}]}
        """))
        host.setThemes(palette("oklch(60% 0.2 30)"))
        assertEquals("glance", host.fallbackDecision(view)?.cardType)
        host.setThemes(palette("tomato"))
        assertNull(host.fallbackDecision(view))
    }

    @Test
    fun glanceCardColorFollowsTheDomainActiveRule() {
        val ctx = context()
        ctx.store.putLocal(EntityState("lock.front", "locked", emptyMap()))
        ctx.store.putLocal(EntityState("cover.door", "closed", emptyMap()))
        ctx.store.putLocal(EntityState("alert.door", "off", emptyMap()))
        val card = glance(""", "color":"red"""", """["lock.front","cover.door","alert.door"]""", ctx = ctx)
        val normal = ctx.theme.stateIconColor
        assertEquals(listOf(normal, normal, 0xfff44336.toInt()), icons(card).map { it.tintColor })
    }

    @Test
    fun aGlanceColorOnlyTintsActiveIconsOnTheCardOrEntity() {
        val theme = context().theme
        val normal = theme.stateIconColor
        val unavailable = theme.disabledTextColor
        val red = 0xFFF44336.toInt()
        val custom = 0xFF12AB34.toInt()
        for ((color, expected) in listOf(
            "red" to red, "#12ab34" to custom, "rgb(18, 171, 52)" to custom,
            "var(--red-color)" to red, "var(--accent-color)" to theme.accentColor,
            "primary-text" to theme.primaryTextColor, "var(--secondary-text-color)" to theme.secondaryTextColor,
        )) {
            for (state in listOf("on", "off", "unavailable")) {
                val ctx = context()
                ctx.store.putLocal(EntityState("light.kitchen", state, emptyMap()))
                ctx.store.putLocal(EntityState("switch.patio", state, emptyMap()))
                val tint = when (state) {
                    "on" -> expected
                    "off" -> normal
                    else -> unavailable
                }
                val card = glance(""", "color": "$color"""", ctx = ctx)
                assertEquals("$color on card, $state", listOf(tint, tint), icons(card).map { it.tintColor })
                val entities = """[{"entity":"light.kitchen","color":"$color"},{"entity":"switch.patio","color":"none"}]"""
                val override = glance(""", "color": "amber"""", entities, ctx = ctx)
                assertEquals("$color on entity, $state", listOf(tint, if (state == "unavailable") unavailable else normal),
                    icons(override).map { it.tintColor })
            }
        }
    }

    @Test
    fun glanceKeepsTheCardColorUnlessTheEntityOverridesItAtEveryDeviceWidth() {
        val ctx = context()
        val red = 0xFFF44336.toInt()
        for (width in listOf(150, 324, 498, 672)) {
            fun check(color: String, expected: List<Int>, override: String? = null) {
                val switch = JSONObject().put("entity", "switch.patio").put("color", override)
                val view = glance(""", "color":"$color"""", """["light.kitchen",$switch]""", width, ctx)
                assertEquals("$width px, $color with $override", expected, icons(view).map { it.tintColor })
            }
            check("red", listOf(red, red))
            check("", listOf(0xFFFFC107.toInt(), ctx.theme.stateIconColor))
            check("#12ab34", listOf(0xFF12AB34.toInt(), 0xFF842DD3.toInt()), "rgb(132, 45, 211)")
            check("var(--primary-color)", listOf(ctx.theme.primaryColor, red), "var(--red-color)")
        }
    }

    @Test
    fun anEmptyGlanceColorUsesTheLightOnlyDefaultEvenOverACardColor() {
        val expected = listOf(0xFFFFC107.toInt(), context().theme.stateIconColor)
        val card = glance(""", "color": """"")
        assertEquals(expected, icons(card).map { it.tintColor })
        val entities = """[{"entity":"light.kitchen","color":""},{"entity":"switch.patio","color":""}]"""
        val override = glance(""", "color": "red"""", entities)
        assertEquals(expected, icons(override).map { it.tintColor })
    }

    @Test
    fun aNullGlanceColorLeavesStateColorToLightsUnlessAnEntityOverridesIt() {
        val amber = 0xFFFFC107.toInt()
        val normal = context().theme.stateIconColor
        fun colors(card: View) = icons(card).map { it.tintColor }
        assertEquals(listOf(amber, amber), colors(glance()))
        assertEquals(listOf(amber, normal), colors(glance(""", "color": null""")))
        val overrides = """[{"entity":"light.kitchen","color":"none"},{"entity":"switch.patio","color":"state"}]"""
        assertEquals(listOf(normal, amber), colors(glance(""", "color": null""", overrides)))
    }

    /**
     * The five `.entity` boxes of a 672 px card are 191.6 device px wide each (a fifth of 958), and GeckoView rounds
     * each icon's left edge to the nearest device px from its exact position: 103, 294, 486, 678 and 869 from the
     * card's left, where a LinearLayout's whole-px columns put four of them a px left (device parity case
     * w672/m-glance-cover, the card's icons measured on the emulator).
     */
    @Test
    fun anIconSitsWhereGeckoViewSnapsIt() {
        val five = """["light.kitchen", "switch.patio", "sensor.living_temp", "light.kitchen", "switch.patio"]"""
        val card = glance(entities = five, cssWidth = 672)
        val icons = icons(card)
        assertEquals(5, icons.size)
        assertEquals(1008, card.width)
        val border = card.contentInsetPx
        assertEquals("the border GeckoView lays out at 1.5x", 1, border)
        val lefts = icons.map { icon ->
            val box = android.graphics.Rect(0, 0, icon.width, icon.height)
            card.offsetDescendantRectToMyCoords(icon, box)
            box.left + Math.round(icon.translationX)
        }
        assertEquals(listOf(103, 294, 486, 678, 869), lefts)
    }
}
