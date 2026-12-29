/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.TodoHeaderRow
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoItemRow
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaCheckbox
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The six shopping-list rows in #2450, measured on the 324 CSS px GeckoView card at 1.5x. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodoRowGeometryTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun card(
        dark: Boolean, first: String = "Replace", scale: Float = 1f, version: String = "2026.12.0", features: Int = 4,
        hideCreate: Boolean = true,
    ): TodoListCardView {
        val store = EntityStore()
        store.putLocal(EntityState("todo.chores", "3", mapOf("supported_features" to features)))
        val session = testSession(store = store, haConfig = { JSONObject().put("version", version) })
        val ctx = testContext(activity, theme = testTheme(dark).copy(fontScale = scale), session = session)
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"todo-list","entity":"todo.chores","hide_create":$hideCreate}"""))
        return TodoListCardView(ctx, config).apply {
            activity.setContentView(this)
            setItemsForTest(listOf(first, "Descale", "Test", "Clean the dryer filter", "Water", "Wipe").mapIndexed { i, title ->
                TodoItem(i.toString(), title, i >= 3, due = if (i < 5) "2030-01-15" else null)
            })
            measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            layout(0, 0, measuredWidth, measuredHeight)
        }
    }

    @Test
    fun aDueLineRunsFromTheEndRightToLeftOnEveryRelease() {
        // `.due` is a flex row: right to left the clock sits at the line's right edge and the time to its left, 4 px
        // apart, before 2026.12 and after (#2936). Right to left only in an app that says it supports it (the test app
        // doesn't by itself; BarCardLayoutTest).
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            for (version in listOf("2026.11.0", "2026.12.0")) {
                val list = card(dark = true, version = version)
                val host = android.widget.FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
                (list.parent as ViewGroup).removeView(list)
                activity.setContentView(host)
                host.addView(list)
                relayout(list, 486)
                val due = descendants(list).filterIsInstance<ViewGroup>().first { it.javaClass.simpleName == "DueRow" }
                val clock = due.getChildAt(0)
                val time = due.getChildAt(1)
                val gap = Math.round(4 * activity.resources.displayMetrics.density)
                assertEquals("$version: the clock at the line's right edge", due.width, clock.right)
                assertEquals("$version: the time before the clock, 4 px apart", clock.left - gap, time.right)
            }
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun top(view: View): Int = generateSequence(view) { it.parent as? View }.takeWhile { it !is TodoListCardView }.sumOf { it.top }

    private fun bitmap(view: View): Bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
        view.draw(Canvas(it))
    }

    private fun relayout(list: TodoListCardView, width: Int = 960) {
        list.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        list.layout(0, 0, list.measuredWidth, list.measuredHeight)
    }

    @Test fun taskDescriptionsLeaveTheWholeSummaryVisible() {
        // Both entries are active. The check mark belongs to their Markdown.
        val items = listOf(null, "2030-01-15").flatMapIndexed { i, due ->
            listOf(
                TodoItem("open$i", "Open task", false, due = due, description = "- [ ] Filters"),
                TodoItem("done$i", "Done task", false, due = due, description = "- [x] Bulbs"),
            )
        }
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val scales = listOf(160, 213, 240, 280, 320, 360, 420, 480, 520, 560).map { it / 160f } + 1.33f
            for (dp in scales) {
                metrics.density = dp
                for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0")) {
                    val list = card(true, version = version)
                    list.setItemsForTest(items)
                    for (dir in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                        list.layoutDirection = dir
                        relayout(list, Math.round(324 * dp))
                        val rows = descendants(list).filterIsInstance<TodoItemRow>().toList()
                        assertEquals(items.size, rows.size)
                        rows.forEachIndexed { i, row ->
                            assertEquals(dir, row.layoutDirection)
                            assertWholeSummary(row, "$version $dp $dir ${items[i].uid}")
                        }
                    }
                }
            }
        } finally {
            activity.applicationInfo.flags = flags
            metrics.density = original
        }
    }

    private fun assertWholeSummary(row: TodoItemRow, tag: String) {
        // Compare the label drawn on its own with the same pixels through the column's clip.
        val label = row.summary
        val box = Rect(0, 0, label.width, label.height)
        row.offsetDescendantRectToMyCoords(label, box)
        // Draw both samples at the same origin. At fractional text sizes Skia can round a glyph
        // differently after translation. Keep the row and its column clips in both comparisons.
        val drawn = Bitmap.createBitmap(box.width(), box.height(), Bitmap.Config.ARGB_8888)
        row.draw(Canvas(drawn).apply { translate(-box.left.toFloat(), -box.top.toFloat()) })
        assertTrue("Clipped summary at $tag", bitmap(label).sameAs(drawn))

        val alone = Bitmap.createBitmap(row.width, row.height, Bitmap.Config.ARGB_8888)
        label.draw(Canvas(alone).apply { translate(box.left.toFloat(), box.top.toFloat()) })
        fun crop(b: Bitmap) = Bitmap.createBitmap(b, box.left, box.top, box.width(), box.height())
        val throughColumn = crop(bitmap(row))
        assertTrue("Clipped summary in the full row at $tag", crop(alone).sameAs(throughColumn))
        if (System.getProperty("vitro.mockupDir") != null && !drawn.sameAs(throughColumn)) {
            println("Glyph rounding differs between origins at $tag in $box")
        }
    }

    private fun assertScaledRows(scale: Float) {
        val list = card(true, scale = scale)
        relayout(list)
        val rows = descendants(list).filterIsInstance<TodoItemRow>().toList()
        // The 12 + 8 px insets stay fixed. The summary and time scale together.
        val pitch = (40f + (14f + 12f) * 1.6f * scale) * 1.5f
        assertEquals(pitch * 2, (top(rows[2]) - top(rows[0])).toFloat(), 1f)
        val row = rows.first()
        assertEquals(21f * scale, row.summary.textSize, 0.01f)
        val due = requireNotNull(row.due)
        assertEquals(18f * scale, due.textSize, 0.01f)
        assertEquals(30f, (top(row.summary) - top(row)).toFloat(), 1f)
        assertEquals(30f, (top(row) + row.height - top(due) - due.height).toFloat(), 1f)
        assertEquals(68.46f * scale, (top(row) - 13).toFloat(), 1f)
    }

    @Test fun opticalSizesFollowTheRenderedSummaryDateAndSectionTitle() {
        val family = VitroFonts.family
        val load = Inter.load
        try {
            Inter.load = { File(RepoFiles.root, "core/src/main/res/font/inter.ttf").readBytes() }
            VitroFonts.family = "Inter"
            val list = card(true, scale = 1.5f)
            val row = descendants(list).filterIsInstance<TodoItemRow>().first()
            val title = descendants(list).filterIsInstance<TodoHeaderRow>().first().getChildAt(0) as TextView
            assertSame(Inter.typeface(activity, Inter.REGULAR, 21f), row.summary.typeface)
            assertSame(Inter.typeface(activity, Inter.REGULAR, 18f), requireNotNull(row.due).typeface)
            assertSame(Inter.typeface(activity, Inter.MEDIUM, 21f), title.typeface)
        } finally {
            VitroFonts.family = family
            Inter.load = load
        }
    }

    @Test fun oneAndAHalfSizeDatesIncreaseTheRowPitch() = assertScaledRows(1.5f)
    @Test fun doubleSizeItemsKeepTheirVerticalInsets() = assertScaledRows(2f)

    @Test fun sectionTitleGrowsAndShrinksWithTheNumberOfLines() {
        val list = card(true)
        val header = descendants(list).filterIsInstance<TodoHeaderRow>().first()
        val title = header.getChildAt(0) as TextView
        title.text = "Unchecked\nitems\nremaining"
        relayout(list)
        assertEquals(3, title.lineCount)
        assertEquals(136, header.height) // (2 × .83em + 3 × 1.6em) × 21 px
        assertEquals(listOf(54, 88, 121), (0..2).map {
            top(title) + title.baseline + title.layout.getLineBaseline(it) - title.layout.getLineBaseline(0)
        })
        val row = descendants(list).filterIsInstance<TodoItemRow>().first()
        assertEquals(top(header) + header.height, top(row))
        title.text = "Active"
        relayout(list)
        assertEquals(68, header.height)
    }

    @Test fun sectionTitleWrapsEvenWhenTheMenuKeepsItsHeightFixed() {
        val list = card(false, scale = 0.625f, features = 8)
        val header = descendants(list).filterIsInstance<TodoHeaderRow>().first()
        val title = header.getChildAt(0) as TextView
        assertEquals(View.VISIBLE, header.getChildAt(1).visibility)
        assertEquals(1, title.lineCount)
        assertEquals(72, header.height)
        title.text = "Unchecked\nitems"
        relayout(list, 486)
        assertEquals(72, header.height)
        assertEquals(2, title.lineCount)
        // 14 CSS px × 1.5 density × 0.625 scale × 1.6 line height.
        assertEquals(21, title.layout.getLineBaseline(1) - title.layout.getLineBaseline(0))
    }

    @Test fun anUnformattableDueStillGivesTheSummaryRoomToWrap() {
        val list = card(true)
        val summary = (1..10).joinToString("\n")
        list.setItemsForTest(listOf(
            TodoItem("a", summary, false, due = "2026-13-40T00:00:00Z"),
            TodoItem("b", summary, false),
        ))
        relayout(list, 486)
        val rows = descendants(list).filterIsInstance<TodoItemRow>().toList()
        assertTrue(rows.first().due == null)
        assertEquals(10, rows.first().summary.lineCount)
        // Ten summary lines and the multiline column's padding, with no phantom date.
        assertEquals(396, rows.first().height)
        // Explicit newlines remain in Android’s layout behind the single-line clip.
        assertEquals(1, rows.last().summary.maxLines)
        assertEquals(70, rows.last().height)
    }

    @Test fun scaledWrappedDescriptionUsesTheFractionalBlockOrigin() {
        val list = card(true, scale = 1.3f)
        list.setItemsForTest(listOf(
            TodoItem("a", "Previous", false),
            TodoItem("b", "A\nB\nC", false, description = "First<br>Second"),
        ))
        relayout(list)
        val block = descendants(list).filterIsInstance<TextView>().single { it.text.toString() == "First\nSecond" }
        // 13 px origin + 88.998 header + 79.68 previous + 30 inset + 3 × 43.68 summary.
        // Round the description top (342.718) and its baselines independently.
        assertEquals(343, top(block))
        assertEquals(listOf(369, 407), (0..1).map {
            top(block) + block.baseline + block.layout.getLineBaseline(it) - block.layout.getLineBaseline(0)
        })
    }

    @Test fun novemberChoresKeepTheirFractionForTheNextSection() {
        // Run 50730315896, b057: two such rows leave 0.4 px for the timer below.
        val list = card(dark = false, version = "2026.11.0")
        for (width in listOf(1008, 486, 747, 225)) {
            relayout(list, width)
            assertEquals(697, list.measuredHeight)
            assertEquals(697.2, ExactHeight.of(list, list.measuredHeight), 0.01)
        }
    }

    /**
     * The device run's `ha2611-todo-list-markdown` (324 CSS px at 1.5x): GeckoView's boxes for each line, down from the
     * card's top, as the run read them on the emulator (#4008).
     */
    @Test fun novemberDescriptionsSitWhereGeckoViewSnapsThem() {
        val list = card(dark = true, version = "2026.11.3")
        list.setItemsForTest(listOf(
            TodoItem("1", "Order filters", false, description = "Ask for the **F7** ones: [spec](https://homeassistant.local/filters)"),
            TodoItem("2", "Pack for the lake", false, description = "- Towels\n- Sunscreen\n- *Games*"),
            TodoItem("3", "Paint the shed", false, due = "2030-01-15", description = "Sand it.\n\nPaint it.\n\nLet it dry.\n\nPaint again."),
            TodoItem("4", "Call the plumber", false, description = "About the kitchen tap, mornings only"),
        ))
        relayout(list, 486)
        fun box(start: String): Int {
            val t = descendants(list).filterIsInstance<TextView>().first { it.visibility == View.VISIBLE && it.text.toString().trimStart().startsWith(start) }
            val fm = t.paint.fontMetrics
            return GeckoSnap.topIn(t, list) + t.baseline - CssLineBoxSpan.geckoAscentDescent(-fm.ascent, fm.descent, t.textSize)[0]
        }
        val gecko = linkedMapOf("Order" to 106, "Pack" to 193, "Towels" to 246, "Sunscreen" to 278, "Games" to 311, "Paint the" to 382,
            "Sand" to 416, "Paint it" to 447, "Call" to 564, "About" to 597)
        assertEquals(gecko.toString(), gecko.keys.associateWith(::box).toString())
    }

    @Test fun theAddFieldAndWrappedRowsMoveTheExactBottom() {
        val list = card(dark = false, features = 1, hideCreate = false)
        list.setItemsForTest(listOf(TodoItem("1", "Replace the hallway bulb", false, description = "Today")))
        relayout(list, 747)
        // Two border pixels, 80 CSS px for the field, 8 above the list, an h2 and an 81.6 px item.
        val wide = 2.0 + 1.5 * (80 + 8 + 45.0 + 38.0 / 60 + 81.6)
        assertEquals(wide, ExactHeight.of(list, list.measuredHeight), 0.01)
        relayout(list, 225)
        val row = descendants(list).filterIsInstance<TodoItemRow>().single()
        val extra = row.summary.lineCount - 1
        assertTrue(extra > 0)
        assertEquals(wide + extra * 33.6, ExactHeight.of(list, list.measuredHeight), 0.01)
        list.setItemsForTest(emptyList())
        relayout(list, 747)
        assertTrue(ExactHeight.of(list, list.measuredHeight).isNaN())
    }

    @Test fun novemberKeepsTheLegacyBoxAndAndroidStrike() {
        val list = card(true, version = "2026.11.3")
        val views = descendants(list).toList()
        val boxes = views.filter { it.width == 30 && it.height == 30 }
        assertEquals(6, boxes.size)
        assertTrue(boxes.all { it is FrameLayout })
        val label = views.filterIsInstance<TextView>().single { it.text.toString() == "Clean the dryer filter" }
        assertTrue(label.paint.isStrikeThruText)
    }

    @Test fun itemsUseTheSameCheckboxAsTheSourcesListInBothThemes() {
        for (dark in listOf(false, true)) {
            val boxes = descendants(card(dark)).filter { it.width == 30 && it.height == 30 }.toList()
            assertEquals(6, boxes.size)
            for (checked in listOf(false, true)) {
                val expected = HaCheckbox(testContext(activity, theme = testTheme(dark)), checked, false)
                expected.layout(0, 0, 30, 30)
                assertTrue("checked=$checked dark=$dark", bitmap(expected).sameAs(bitmap(boxes[if (checked) 4 else 0])))
            }
        }
    }

    @Test fun checkedMarksSnapToTheRowBeforeItsBoxIsRounded() {
        // The first completed box starts at 594.82 device px. Its 21 px icon starts
        // at 599.32, which rounds to 599, one pixel above round(595 + 4.5).
        val boxes = descendants(card(true)).filter { it.width == 30 && it.height == 30 }.toList()
        val marks = boxes.takeLast(3).map { box ->
            val image = bitmap(box)
            val ink = (0 until image.height).filter { y ->
                (0 until image.width).any { x -> Color.red(image.getPixel(x, y)) > 120 }
            }
            ink.first()..ink.last()
        }
        assertEquals(listOf(7..22, 8..23, 8..23), marks)
    }

    @Test fun controlsAndLinesSnapFromTheirFractionalPositions() {
        val views = descendants(card(true)).toList()
        val labels = views.filterIsInstance<TextView>().filter { it.height > 0 && it.text.isNotEmpty() }
        val baselines = labels.map { top(it) + it.baseline }
        // 81.6 CSS px per row. The due lines and summaries do not all round in the same direction.
        assertEquals(listOf(135, 165, 258, 288, 380, 410, 602, 633, 725, 755, 835),
            baselines.filterIndexed { i, _ -> i != 0 && i != 7 })
        assertEquals(listOf(128, 250, 372, 595, 717, 813), views.filter { it.width == 30 && it.height == 30 }.map(::top))
    }

    @Test fun dueClocksAreCenteredOnTheExactTimeBlock() {
        val clocks = descendants(card(true)).filter { it.width == 21 && it.height == 21 }
        // A 21 px clock centered on a 28.8 px line. The last origin is 738.52 px.
        assertEquals(listOf(149, 271, 394, 616, 739), clocks.map(::top).toList())
    }

    @Test fun wrappedSummaryLinesDoNotEachGainAPixel() {
        // Force the same four lines as the 150 CSS px crop independently of host line breaking.
        val first = "Replace\nthe\nhallway\nbulb"
        val label = descendants(card(true, first)).filterIsInstance<TextView>().single { it.text.toString() == first }
        val line0 = top(label) + label.baseline
        assertEquals(listOf(135, 169, 202, 236), (0 until label.lineCount).map {
            line0 + label.layout.getLineBaseline(it) - label.layout.getLineBaseline(0)
        })
    }

    @Test fun aWrappedSecondLineUsesTheFractionLeftByPreviousItems() {
        val list = card(true)
        // Line counts from the narrow capture. Force the breaks (`<br>` in Markdown, which joins plain newlines) so the host's font and
        // relative time formatting cannot change the starting position of the completed section.
        list.setItemsForTest(listOf(
            TodoItem("a", "Replace\nthe\nhallway\nbulb", false, description = "In 2<br>days"),
            TodoItem("b", "Descale\nthe kettle", false, description = "Today"),
            TodoItem("c", "Test the\nsmoke\nalarms", false, description = "In 2<br>weeks"),
            TodoItem("d", "Clean the\ndryer filter", true, description = "3 days<br>ago"),
        ))
        list.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        list.layout(0, 0, list.measuredWidth, list.measuredHeight)
        val labels = descendants(list).filterIsInstance<TextView>().filter { it.height > 0 && it.text.isNotEmpty() }.toList()
        val baselines = labels.slice(6..8).flatMap { label ->
            (0 until label.lineCount).map {
                top(label) + label.baseline + label.layout.getLineBaseline(it) - label.layout.getLineBaseline(0)
            }
        }
        assertEquals(listOf(641, 669, 781, 862, 895), baselines)
    }

    // Solid rows above the H baseline in GeckoView, at 14, 16, 17.5 and 20 CSS px.
    private fun checkStrikes(vararg expected: IntRange) {
        val list = card(true)
        list.setItemsForTest(listOf(TodoItem("one", "HHH HHH HHH", true)))
        val row = descendants(list).filterIsInstance<TodoItemRow>().single()
        val text = row.summary
        for ((i, size) in listOf(14f, 16f, 17.5f, 20f).withIndex()) {
            text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size)
            relayout(list)
            val image = bitmap(row)
            val box = android.graphics.Rect()
            row.offsetDescendantRectToMyCoords(text, box)
            val baseline = box.top + text.baseline
            val end = box.left + text.layout.getLineRight(0).toInt() - 1
            val solid = (1..16).filter { rise ->
                (box.left + 1..end).all { x -> image.getPixel(x, baseline - rise) == text.currentTextColor }
            }
            assertEquals("size=$size at ${text.resources.displayMetrics.density}", expected[i].toList(), solid)
        }
    }

    @Test @Config(qualifiers = "mdpi")
    fun strikeAtOne() = checkStrikes(4..4, 4..4, 4..4, 5..5)

    @Test @Config(qualifiers = "tvdpi")
    fun strikeAtOneAndAThird() = checkStrikes(5..5, 5..5, 6..6, 7..7)

    @Test @Config(qualifiers = "hdpi")
    fun strikeAtOneAndAHalf() = checkStrikes(5..5, 6..6, 6..6, 7..7)

    @Test @Config(qualifiers = "xhdpi")
    fun strikeAtTwo() = checkStrikes(7..7, 7..8, 8..9, 9..10)

    @Test @Config(qualifiers = "420dpi")
    fun strikeAt420Dpi() = checkStrikes(8..9, 9..10, 10..11, 11..13)

    @Test fun fallbackGlyphsKeepTheSameOnePixelStrikeAsLatin() {
        val list = card(true)
        val ink = testTheme(true).primaryTextColor
        for (labels in listOf(listOf("HH HH HH", "清洁 滤网 清洁"), listOf("清洁 滤网 清洁", "HH HH HH"))) {
            val names = labels + "HH 清洁 HH"
            list.setItemsForTest((names + names).mapIndexed { i, name -> TodoItem(i.toString(), name, i >= 3) })
            relayout(list, 486)
            val image = bitmap(list)
            // GeckoView at 1.5×, 324 CSS px. Swapping the scripts changed the text bounds
            // but left the decoration five device pixels above each baseline.
            for (strike in listOf(427, 497, 566)) {
                val solid = (strike - 4..strike + 4).filter { y -> (103..174).all { x -> image.getPixel(x, y) == ink } }
                assertEquals(listOf(strike), solid)
            }
        }
    }

    private fun hebrewSummary(item: TodoItem, check: (TodoItemRow) -> Unit) {
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(language = "he"), notify = false)
            val list = card(true)
            list.setItemsForTest(listOf(item))
            relayout(list, 225)
            check(descendants(list).filterIsInstance<TodoItemRow>().single())
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test fun theStrikeCoversTheVisiblePartOfAClippedHebrewSummary() {
        hebrewSummary(TodoItem("a", "לנקות את מסנן המייבש", true)) { row ->
            val summary = row.summary
            // Manual layout skips the pre-draw pass where TextView scrolls to the start of the RTL line.
            summary.onPreDraw()
            assertTrue("the line scrolls to its right end", summary.scrollX != 0)
            val image = bitmap(row)
            val y = summary.top + summary.baseline - 5
            val ink = summary.currentTextColor
            assertTrue("strike through the visible text", (summary.left + 1 until summary.right - 1).all { image.getPixel(it, y) == ink })
        }
    }

    @Test fun theEmptyParagraphLeavesRoomAboveTheCompletedList() {
        val list = card(true)
        list.setItemsForTest(listOf(TodoItem("a", "Done", true)))
        relayout(list)
        val row = descendants(list).filterIsInstance<TodoItemRow>().single()
        // The empty paragraph (82.4), divider with margins (21) and completed header (45.64).
        assertEquals(149.04f * 1.5f, top(row).toFloat(), 2f)
    }

    @Test fun aHebrewSummaryKeepsEveryWordThatFitsOnTheFirstLine() {
        hebrewSummary(TodoItem("a", "לנקות את מסנן המייבש", true, due = "2030-01-15")) { row ->
            val layout = row.summary.layout
            val lines = (0 until layout.lineCount).map { layout.text.subSequence(layout.getLineStart(it), layout.getLineEnd(it)).toString().trim().trim('\u200f') }
            assertEquals(listOf("לנקות את", "מסנן", "המייבש"), lines)
        }
    }

    @Test fun completedSummaryHasOneSolidStrikeAtTheGeckoPosition() {
        val list = card(true)
        val image = bitmap(list)
        val ink = testTheme(true).primaryTextColor
        val lines = (582..606).filter { y -> (110..250).all { x -> image.getPixel(x, y) == ink } }
        assertEquals(listOf(597), lines)
    }
}
