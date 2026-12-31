/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.DueRow
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoItemRow
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.dashboardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import kotlin.math.floor
import kotlin.math.roundToInt

/** A to-do item's name and date wrap at the width GeckoView gives them, to a fraction of a px (#4293). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodoExactWidthTest {
    private val store = EntityStore().apply { putLocal(EntityState("todo.chores", "2", mapOf("supported_features" to 4))) }

    private fun page(qualifiers: String): Context {
        RuntimeEnvironment.setQualifiers("+$qualifiers")
        return dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null)
    }

    /** The card in a cell of a sections grid [w] device px wide, which GeckoView has to a fraction and Vitro in whole px. */
    private fun rows(page: Context, w: Double, items: List<TodoItem>): List<TodoItemRow> {
        val session = testSession(store = store, haConfig = { JSONObject().put("version", "2026.12.0") })
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "todo-list", "entity": "todo.chores", "hide_create": true}"""))
        val card = TodoListCardView(testContext(page, store, theme = testTheme(), session = session), config).apply { setItemsForTest(items) }
        val px = w.roundToInt()
        card.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = (w / page.resources.displayMetrics.density).toFloat() }
        repeat(2) {
            card.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            card.layout(0, 0, px, card.measuredHeight)
        }
        return all(card).filterIsInstance<TodoItemRow>()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** What GeckoView drew on an emulator with Home Assistant 2026.12, 12-31: a card's exact width in device px and its texts' lines. */
    @Test fun theLinesAreGeckoViews() {
        val measured = listOf(
            Triple("213dpi", 201.0, "Water the plants=2 Clean dryer filter=2 In 2 days=2 Test smoke alarm=3 Next week=2 Replace hallway bulb=3 In 3 weeks=2 Buy oat milk=2 3 days ago=2 2 weeks ago=2"),
            Triple("213dpi", 215.3333, "Clean dryer filter=2 In 2 days=1 Test smoke alarm=2 Next week=1 Replace hallway bulb=3 In 3 weeks=1 Buy oat milk=2 3 days ago=1 2 weeks ago=2"),
            Triple("213dpi", 216.5556, "Clean dryer filter=2 In 2 days=1 Test smoke alarm=2 Next week=1 Replace hallway bulb=3 In 3 weeks=1 Buy oat milk=1 3 days ago=1 2 weeks ago=2"),
            Triple("213dpi", 262.0, "Clean dryer filter=1 In 2 days=1 Test smoke alarm=2 Replace hallway bulb=2 Order more filters=1 2 weeks ago=1"),
            Triple("213dpi", 285.6667, "Clean dryer filter=1 Test smoke alarm=1 Replace hallway bulb=2 Order more filters=1"),
            Triple("420dpi", 334.7826, "Water the plants=3 In 2 days=2 Buy oat milk=3 3 days ago=3 Call the plumber=3 Oil the hinges=2"),
            Triple("420dpi", 393.2609, "Water the plants=2 Clean dryer filter=2 In 2 days=2 Test smoke alarm=3 Next week=2 Replace hallway bulb=3 In 3 weeks=2 Buy oat milk=2 3 days ago=2 2 weeks ago=2"),
            Triple("420dpi", 421.3043, "In 2 days=1 Test smoke alarm=2 Next week=1 Replace hallway bulb=3 In 3 weeks=1 Buy oat milk=2 3 days ago=1 2 weeks ago=2"),
            Triple("420dpi", 476.087, "Replace hallway bulb=2 Call the plumber=2 2 weeks ago=1 Sweep the patio=2 Oil the hinges=1"),
            Triple("420dpi", 558.913, "Test smoke alarm=1 Replace hallway bulb=2 Order more filters=1"),
        )
        val today = LocalDate.now()
        val items = listOf("Water the plants" to 1, "Clean dryer filter" to 2, "Test smoke alarm" to 7, "Replace hallway bulb" to 21, "Buy oat milk" to 0, "Call the plumber" to -3,
            "Order more filters" to -14, "Sweep the patio" to -3, "Oil the hinges" to 2).mapIndexed { i, (name, days) -> TodoItem("$i", name, false, due = today.plusDays(days.toLong()).toString()) }
        val wrong = ArrayList<String>()
        var dates = 0
        for ((qualifiers, w, lines) in measured) {
            val want = Regex("""(\S[^=]*)=(\d)""").findAll(lines).associate { it.groupValues[1].trim() to it.groupValues[2].toInt() }
            val shown = rows(page(qualifiers), w, items).flatMap { listOf(it.summary, it.due!!) }.associateBy { it.text.toString() }
            for ((text, n) in want) {
                val view = shown[text] ?: continue // A label that today's date doesn't give.
                if (view.parent is DueRow) dates++
                if (view.lineCount != n) wrong += "$qualifiers, $w px, “$text”: ${view.lineCount} lines, $n in GeckoView"
            }
            assertTrue("the names are there", items.count { it.summary in shown } == items.size)
        }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
        assertTrue("dates were compared: $dates", dates >= 10)
    }

    /** At every density: a text on one line up to the very app unit it needs, on two with one less. The view's whole px don't decide. */
    @Test fun theLastAppUnitDecides() {
        for (qualifiers in listOf("mdpi", "tvdpi", "hdpi", "xhdpi", "420dpi")) {
            val page = page(qualifiers)
            val dp = page.resources.displayMetrics.density
            val au = GeckoTextCut.appUnitsPerDevPx(dp)
            val item = listOf(TodoItem("1", "Buy oat milk", false, due = LocalDate.now().plusDays(2).toString()))
            val wide = rows(page, 600.0 * dp, item).single()
            fun need(t: TextView) = GeckoTextCut.advances(t.text, t.paint, au).sum()
            val border = 2 * floor(dp.toDouble())
            for ((what, text, around) in listOf(Triple("the name", wide.summary, 84.0), Triple("the date", wide.due!!, 84.0 + 18.0))) {
                for ((spare, lines) in listOf(1 to 1, -1 to 2)) {
                    val w = border + around * dp + (need(text) + spare).toDouble() / au
                    val row = rows(page, w, item).single()
                    // A clock and a date that don't fit share what's missing: the date's part of an app unit is still one.
                    val view = if (what == "the name") row.summary else row.due!!
                    assertEquals("$qualifiers: $what, $spare app units to spare", lines, view.lineCount)
                }
            }
        }
    }
}
