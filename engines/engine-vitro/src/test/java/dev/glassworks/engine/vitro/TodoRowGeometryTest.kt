/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaCheckbox
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    private fun card(dark: Boolean, first: String = "Replace"): TodoListCardView {
        val store = EntityStore()
        store.putLocal(EntityState("todo.chores", "3", mapOf("supported_features" to 4)))
        val session = testSession(store = store, haConfig = { JSONObject().put("version", "2026.12.0") })
        val ctx = testContext(activity, theme = testTheme(dark), session = session)
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"todo-list","entity":"todo.chores","hide_create":true}"""))
        return TodoListCardView(ctx, config).apply {
            activity.setContentView(this)
            setItemsForTest(listOf(first, "Descale", "Test", "Clean the dryer filter", "Water", "Wipe").mapIndexed { i, title ->
                TodoItem(i.toString(), title, i >= 3, due = if (i < 5) "2030-01-15" else null)
            })
            measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            layout(0, 0, measuredWidth, measuredHeight)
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
        // Line counts from the narrow capture. Force the breaks so the host's font and
        // relative time formatting cannot change the starting position of the completed section.
        list.setItemsForTest(listOf(
            TodoItem("a", "Replace\nthe\nhallway\nbulb", false, description = "In 2\ndays"),
            TodoItem("b", "Descale\nthe kettle", false, description = "Today"),
            TodoItem("c", "Test the\nsmoke\nalarms", false, description = "In 2\nweeks"),
            TodoItem("d", "Clean the\ndryer filter", true, description = "3 days\nago"),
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

    @Test fun completedSummaryHasOneSolidStrikeAtTheGeckoPosition() {
        val list = card(true)
        val image = bitmap(list)
        val ink = testTheme(true).primaryTextColor
        val lines = (582..606).filter { y -> (110..250).all { x -> image.getPixel(x, y) == ink } }
        assertEquals(listOf(597), lines)
    }
}
