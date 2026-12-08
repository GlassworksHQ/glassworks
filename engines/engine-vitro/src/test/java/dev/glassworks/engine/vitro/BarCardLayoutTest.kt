/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BarCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.NO_OPTIONAL_LIGATURES
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * bar-card 3.2.0's flex rows at a narrow card (the device run's w150): the name shrinks (`overflow: hidden`) and is cut
 * with "…", the value (`white-space: nowrap`) never shrinks and runs past its bar, the icon box shrinks to its icon,
 * and a missing entity's warning is as wide as its longest word, past the card. Text keeps Roboto's "ffi" apart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
// Real text measures: what's wide enough depends on them.
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class BarCardLayoutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun build(cardJson: String, widthCss: Int, vararg states: EntityState): BarCardView {
        val store = EntityStore()
        states.forEach { store.putLocal(it) }
        val view = BarCardView(testContext(activity, store), CardConfig("custom:bar-card", JSONObject(cardJson)))
        val dp = activity.resources.displayMetrics.density
        view.measure(View.MeasureSpec.makeMeasureSpec((widthCss * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun sensor(id: String, state: String, unit: String? = "%") =
        EntityState(id, state, buildMap { put("friendly_name", id); unit?.let { put("unit_of_measurement", it) } })

    private fun View.leftIn(root: View): Int {
        var x = left
        var p = parent
        while (p is View && p !== root) { x += p.left; p = p.parent }
        return x
    }

    private fun TextView.textWidth() = kotlin.math.ceil(paint.measureText(text.toString()).toDouble()).toInt()

    @Test
    fun aNarrowBarShrinksTheNameAndLetsTheValueRunPastIt() {
        val view = build(
            """{"type": "custom:bar-card", "positions": {"icon": "inside", "indicator": "inside"}, "columns": 2, "height": "24px",
               "entities": [{"entity": "sensor.a", "name": "Humidity"}, {"entity": "sensor.b", "name": "Door"}]}""",
            150, sensor("sensor.a", "88"), sensor("sensor.b", "41"),
        )
        val row = view.rows.first()
        val value = row.valueView!!
        // nowrap: the whole "88 %", never cut.
        assertEquals("88 %", value.text.toString())
        assertTrue("value ${value.width} < text ${value.textWidth()}", value.width >= value.textWidth())
        assertEquals(1, value.lineCount)
        // The value ends past the bar: what doesn't fit overflows instead of squeezing the value.
        val barRight = row.fill.leftIn(view) + row.fill.width
        assertTrue("value ends ${value.leftIn(view) + value.width} within bar $barRight", value.leftIn(view) + value.width > barRight)
        // The name is one line, cut, never broken into pieces.
        val name = row.nameView!!
        assertTrue(name.lineCount <= 1)
    }

    @Test
    fun aNarrowCardsWarningIsAsWideAsItsLongestWord() {
        val view = build("""{"type": "custom:bar-card", "entities": ["sensor.missing_attic_battery"]}""", 150)
        val warning = view.rows.single().warning
        assertEquals(View.VISIBLE, warning.visibility)
        val word = kotlin.math.ceil(warning.paint.measureText("sensor.missing_attic_battery").toDouble()).toInt()
        assertTrue("warning ${warning.width} < word $word", warning.width >= word + warning.paddingLeft + warning.paddingRight)
        // Its words stay whole: its lines, joined by a space, are its words (a word broken across lines would differ).
        val lines = (0 until warning.lineCount).map { warning.text.subSequence(warning.layout.getLineStart(it), warning.layout.getLineEnd(it)).toString().trim() }
        assertEquals(warning.text.toString().trim().split(Regex("\\s+")).joinToString(" "), lines.filter { it.isNotEmpty() }.joinToString(" "))
    }

    @Test
    fun textKeepsRobotosLigaturesApartAsGeckoViewDoes() {
        val view = build("""{"type": "custom:bar-card", "entities": [{"entity": "sensor.a", "name": "Office"}]}""", 498, sensor("sensor.a", "21.37", "°C"))
        val name = view.rows.single().nameView!!
        assertTrue(name.fontFeatureSettings.orEmpty(), NO_OPTIONAL_LIGATURES in name.fontFeatureSettings.orEmpty())
    }

    @Test
    fun aNarrowNamesWordsWrapWholeAndEachLineIsCut() {
        // The census shape at w150 (x-census-bar-card-split-inside-severity): a three-word name in a bar too narrow for
        // any of its words. GeckoView wraps at the spaces and cuts each line: "Li…", "R…", "T…", never a word broken in
        // two ("Li" over "vi").
        val view = build(
            """{"type": "custom:bar-card", "entity": "sensor.battery_low", "align": "center-split", "title": " ",
               "title_position": "inside", "height": "24px", "padding": "0px",
               "severity": [{"value": 30, "color": "var(--label-badge-red)"}]}""",
            150, EntityState("sensor.battery_low", "12", mapOf("unit_of_measurement" to "%", "device_class" to "battery", "friendly_name" to "Living Room Temperature")),
        )
        val name = view.rows.single().nameView!!
        val words = listOf("Living", "Room", "Temperature")
        val lines = (0 until name.lineCount).map { name.text.subSequence(name.layout.getLineStart(it), name.layout.getLineEnd(it)).toString().trim() }
        assertEquals(lines.toString(), 3, lines.size)
        // Each line its word: whole (fitting, or clipped where not a letter and the "…" fit), or a start of it and "…".
        for ((line, word) in lines.zip(words)) {
            assertTrue("$line cuts $word", line == word || (line.endsWith("…") && word.startsWith(line.removeSuffix("…"))))
        }
    }

    @Test
    fun aNarrowNameIsCutWhereGeckoViewCutsIt() {
        // The device run's w150 bar-card, -severity and -values: "Bl…", "M…" and "H…" where HA cuts them, and a name
        // with no room for a letter and the "…" ("Pump" by "running") clipped at its box, unmarked, never dropped.
        val view = build(
            """{"type": "custom:bar-card", "entities": [{"entity": "sensor.a", "name": "Black"}, {"entity": "sensor.b", "name": "Pump"}, {"entity": "sensor.c", "name": "Humidity"}]}""",
            180, sensor("sensor.a", "74"), sensor("sensor.b", "running", null), sensor("sensor.c", "30"),
        )
        val density = activity.resources.displayMetrics.density
        for (row in view.rows) {
            val name = row.nameView!!
            val full = (row.bar.optString("name"))
            val box = (name.width - name.paddingLeft - name.paddingRight).toFloat()
            val expected = when (val keep = dev.glassworks.engine.vitro.ui.GeckoTextCut.keep(full, name.paint, box, density)) {
                dev.glassworks.engine.vitro.ui.GeckoTextCut.WHOLE, dev.glassworks.engine.vitro.ui.GeckoTextCut.CLIP -> full
                else -> full.substring(0, keep).trimEnd() + "…"
            }
            assertEquals("$full in ${box}px", expected, name.text.toString())
            assertEquals(1, name.lineCount)
        }
        // "Humidity" doesn't fit the room "30 %" leaves it, and is cut, not shown whole.
        assertTrue(view.rows[2].nameView!!.text.toString(), view.rows[2].nameView!!.text.endsWith("…"))
    }

    @Test
    fun aNamesCutSurvivesAnotherMeasureOfItsLine() {
        // The device run's w150 bar-card after b094b6c: "Black" was dumped whole and shown clipped ("Bla") where HA shows
        // "Bl…". The row's next pass measured the name for its max-content width (with no width), which put the whole
        // name back, and the bar's own measure, unchanged, didn't run again to cut it.
        val view = build("""{"type": "custom:bar-card", "entities": [{"entity": "sensor.a", "name": "Humidity"}]}""", 180, sensor("sensor.a", "30"))
        val name = view.rows.single().nameView!!
        val cut = name.text.toString()
        assertTrue(cut, cut.endsWith("…"))
        val dp = activity.resources.displayMetrics.density
        // The line's max-content query, then a layout at the same width with no new measure of the name (as when a
        // parent measures inside its own layout and the name's request to lay out again is deferred): the cut holds.
        val (l, t, r, b) = listOf(name.left, name.top, name.right, name.bottom)
        name.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        name.layout(l, t, r, b)
        assertEquals(cut, name.text.toString())
        assertTrue(dp > 0f)
    }

    @Test
    fun aNarrowRowOfOutsideIconsSharesItsWidthAsGeckoViewDoes() {
        // Two columns of bars with their icons outside, at the device run's w150. Each `bar-card-card` is
        // `flex-basis: 100%`, so the two shrink alike; a card's min-content contribution counts its icon box at its
        // specified `width: 40px` (CSS Flexbox §9.9.3: the larger of its min-content and preferred size, and Gecko's
        // intrinsic size of a specified width), not at the 24 px icon it may shrink to inside the card's own line.
        // The device run's w150 bar-card-positions (a 2-column row with an outside icon) matches HA with this.
        val view = build(
            """{"type": "custom:bar-card", "columns": 2, "entities": [{"entity": "sensor.a", "name": "A"}, {"entity": "sensor.b", "name": "B"}]}""",
            150, sensor("sensor.a", "5"), sensor("sensor.b", "6"),
        )
        val (a, b) = view.rows
        val dp = activity.resources.displayMetrics.density
        // The two cards share the row alike, 8 px apart, and the row doesn't overflow the card's content box.
        assertEquals(a.card.width.toFloat(), b.card.width.toFloat(), 1f)
        assertTrue("${a.card.width + b.card.width} px past ${(150 - 2 - 32 - 8) * dp}", a.card.width + b.card.width <= ((150 - 2 - 32 - 8) * dp).toInt() + 1)
        // And each icon box shrinks to its icon inside its card's line where the line is too narrow for 40 px.
        val icon = (a.iconView!!.parent as View)
        assertTrue("icon box ${icon.width}", icon.width >= (24 * dp).toInt() - 1 && icon.width <= (40 * dp).toInt())
    }
}
