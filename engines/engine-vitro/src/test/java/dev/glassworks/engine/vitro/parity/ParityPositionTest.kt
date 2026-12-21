/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Slot-relative positions of HA text ranges, including the copies a slot shows twice (#1863). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ParityPositionTest {
    private val slot = FrameLayout(RuntimeEnvironment.getApplication())

    private fun label(value: String, top: Int, width: Int = 240, height: Int = 40, setup: TextView.() -> Unit = {}) {
        val view = TextView(slot.context).apply {
            text = value
            textSize = 14f
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            setup()
        }
        slot.addView(view, FrameLayout.LayoutParams(width, height).apply { topMargin = top })
    }

    private fun ha(text: String, center: Int, left: Int = 0, clipped: Boolean = false) = JSONObject()
        .put("slot", 0).put("text", text).put("size", 14).put("clipped", clipped)
        .put("x", left).put("y", center - 8).put("w", 100).put("h", 16)

    private fun measure(vararg texts: JSONObject): ParityMeasure {
        slot.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
        slot.layout(0, 0, 240, 1200)
        val rect = CssRect(0.0, 0.0, 240.0, 1200.0)
        val ref = ParityReference(File("none.png"), JSONObject()
            .put("slots", JSONArray().put(JSONObject("""{"x":0,"y":0,"w":240,"h":1200}""")))
            .put("texts", JSONArray(texts.toList())))
        val case = ParityCase.parse("position", JSONObject("""{"card":{"type":"tile"}}"""))
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            val render = VitroRender(bitmap, 1f, listOf(rect), listOf(slot), slot, emptyList(), emptyList(), emptyList())
            return ParityCompare.measureStructure(case, ref, render)
        } finally {
            bitmap.recycle()
        }
    }

    private fun editor(value: String, left: Int, type: Int = InputType.TYPE_CLASS_NUMBER, align: Int = Gravity.END) {
        val view = EditText(slot.context).apply {
            inputType = type or if (type == InputType.TYPE_CLASS_NUMBER) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0
            gravity = align or Gravity.CENTER_VERTICAL
            textSize = 14f
            setPadding(0, 0, 0, 0)
            setHorizontallyScrolling(false)
            setText(value)
        }
        slot.addView(view, FrameLayout.LayoutParams(80, 40).apply { leftMargin = left })
    }

    @Test
    fun translationsPastEightCssPixelsFailOnEitherAxisEvenWithKnownDrift() {
        label("Moved", 0)
        val stable = measure(ha("Moved", 20))
        val known = JSONObject().put("bounds", 1)
        for ((dx, dy) in listOf(8.0 to -8.0, -8.01 to 0.0, 0.0 to 8.01)) {
            val m = stable.copy(texts = listOf(stable.texts.single().copy(dx = dx, dy = dy)))
            val fails = m.positionDelta > 8
            assertEquals(fails, m.over(Threshold()).any { "position" in it })
            assertEquals(fails, ParityBaseline.worseThan(known, m).any { "position" in it })
        }
    }

    @Test
    fun aRightAlignedLabelKeepsItsRightEdgeWhenFallbackAdvancesChange() {
        label("آبان", 0) {
            textDirection = View.TEXT_DIRECTION_RTL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        val still = measure(ha("آبان", 20, left = 140))
        assertTrue(still.positionDelta > 8)
        assertEquals(0.0, still.texts.single().anchorDx!!, 1.0)
        assertEquals(emptyList<String>(), still.over(Threshold()))
        val shifted = measure(ha("آبان", 20, left = 112))
        assertEquals(28.0, shifted.placementDelta, 1.0)
        assertTrue(shifted.over(Threshold()).any { "position" in it })
    }

    @Test
    fun aSuffixTracksTheGapAfterTheWordButAnIndependentUnitDoesNot() {
        label("Kitchen °C", 0)
        val view = slot.getChildAt(0) as TextView
        val word = ha("Kitchen", 20).put("w", view.paint.measureText("Kitchen") + 20)
        val x = view.paint.measureText("Kitchen ").toInt() + 20
        val still = measure(word, ha("°C", 20, x))
        assertTrue(still.positionDelta > 18)
        assertEquals(0.0, still.texts.last().anchorDx!!, 1.0)
        assertEquals(emptyList<String>(), still.over(Threshold()))
        assertEquals(28.0, measure(word, ha("°C", 20, x + 28)).placementDelta, 1.0)
        slot.removeAllViews()
        label("Kitchen", 0)
        label("°C", 0) { translationX = x - 20f }
        val independent = measure(word, ha("°C", 20, x))
        assertEquals(20.0, independent.placementDelta, 1.0)
    }

    @Test
    fun aSuffixKeepsTheWordsTranslationAsWellAsItsOwnExtraGap() {
        label("Kitchen °C", 0) { translationX = -6f }
        val paint = (slot.getChildAt(0) as TextView).paint
        val word = ha("Kitchen", 20).put("w", paint.measureText("Kitchen") - 20)
        val x = paint.measureText("Kitchen ").toInt() - 20
        // The word is 20 px wider and the whole line moved 6 px left. The unit moved another 5.
        val m = measure(word, ha("°C", 20, x + 5))
        assertEquals(-11.0, m.texts.last().anchorDx!!, 1.0)
        assertTrue(m.over(Threshold()).any { "position" in it })
        // Even a raw shift under the limit can represent a translation past the advance difference.
        assertEquals(26.0, measure(word, ha("°C", 20, x + 20)).placementDelta, 1.0)
    }

    @Test
    fun aUnitFollowsItsArabicWordToTheLeftOnAnRtlLine() {
        label("المطبخ °C", 0) { textDirection = View.TEXT_DIRECTION_RTL }
        val paint = (slot.getChildAt(0) as TextView).paint
        val width = paint.measureText("المطبخ") + 20
        val word = ha("المطبخ", 20).put("x", 240 - width).put("w", width)
        val x = (240 - width - paint.measureText(" °C")).toInt()
        fun unit(left: Int) = ha("°C", 20, left).put("w", paint.measureText("°C"))
        val m = measure(word, unit(x))
        assertTrue(m.texts.last().dx!! > 18)
        assertEquals(0.0, m.texts.last().anchorDx!!, 1.0)
        assertEquals(emptyList<String>(), m.over(Threshold()))
        assertEquals(28.0, measure(word, unit(x - 28)).placementDelta, 1.0)
    }

    @Test
    fun centeredWeekdaysKeepTheirCenterWhenTheirAdvancesChange() {
        label("چهارشنبه", 0) { gravity = Gravity.CENTER }
        val width = (slot.getChildAt(0) as TextView).paint.measureText("چهارشنبه") + 12
        fun weekday(center: Int) = ha("چهارشنبه", 20).put("x", center - width / 2).put("w", width)
        val still = measure(weekday(120))
        assertEquals(6.0, still.positionDelta, 1.0)
        assertEquals(0.0, still.placementDelta, 1.0)
        assertEquals(28.0, measure(weekday(92)).placementDelta, 1.0)
    }

    @Test
    fun aStartAlignedWeekdayCanBeCenteredByItsCell() {
        // CalendarCard places its start-aligned weekday at the exact center of its column.
        label("چهارشنبه", 0) {
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                translationX = (width - layout.getLineWidth(0)) / 2 - layout.getLineLeft(0)
            }
        }
        val width = (slot.getChildAt(0) as TextView).paint.measureText("چهارشنبه") + 12
        val m = measure(ha("چهارشنبه", 20).put("x", 120 - width / 2).put("w", width))
        assertEquals(6.0, m.texts.single().dx!!, 1.0)
        assertEquals(0.0, m.placementDelta, 1.0)
    }

    @Test
    fun aRowThatReflowsDoesNotMaskMovementElsewhereInTheSameSlot() {
        label("Title", 0)
        label("First", 80)
        label("Second", 80) { translationX = 120f }
        val m = measure(ha("Title", 20), ha("First", 100, 60), ha("Second", 132, 60))
        assertTrue(m.over(Threshold()).any { "position" in it })
        val reflow = m.copy(bounds = 32.0, vitroSlots = listOf(m.vitroSlots.single().copy(h = 1168.0)))
        assertTrue(reflow.over(Threshold()).single().startsWith("bounds"))
        val known = JSONObject().put("bounds", 32)
        // Two centered rows joined. Leaving the second label at its old x or translating it
        // after the join must still fail, even though its vertical shift matches the resize.
        for (x in listOf(0.0, 88.0)) {
            val shifted = reflow.copy(texts = m.texts.dropLast(1) + m.texts.last().copy(dx = x))
            assertTrue(ParityBaseline.worseThan(known, shifted).any { "position" in it })
        }
        for ((x, y) in listOf(28.0 to 0.0, 0.0 to -28.0)) {
            val moved = reflow.copy(texts = listOf(m.texts.first().copy(dx = x, dy = y)) + m.texts.drop(1))
            assertTrue(ParityBaseline.worseThan(known, moved).any { "position" in it })
        }
    }

    @Test
    fun aLegendLabelMustKeepItsValueBesideItWhenRowsJoin() {
        label("Hallway", 0)
        label("19°C", 0) { translationX = 80f }
        label("Fridge", 0) { translationX = 120f }
        label("4°C", 0) { translationX = 200f }
        val m = measure(ha("Hallway", 20, 60).put("w", 60), ha("19°C", 20, 140).put("w", 20),
            ha("Fridge", 52, 60).put("w", 60), ha("4°C", 52, 140).put("w", 20))
        val joined = m.copy(vitroSlots = listOf(m.vitroSlots.single().copy(h = 1168.0)))
        assertEquals(emptyList<String>(), joined.over(Threshold()))
        val moved = joined.copy(texts = m.texts.map { if (it.text == "Fridge") it.copy(dx = 0.0) else it })
        assertTrue(moved.over(Threshold()).any { "position" in it })
    }

    private fun joinedLegend(): ParityMeasure {
        // Three 60 px labels with 20 px gaps, centered at 120 before and after the join.
        label("Kitchen", 0) { translationX = 10f }
        label("Office", 0) { translationX = 90f }
        label("Garage", 0) { translationX = 170f }
        val m = measure(ha("Kitchen", 20, 50).put("w", 60), ha("Office", 20, 130).put("w", 60),
            ha("Garage", 52, 90).put("w", 60))
        return m.copy(vitroSlots = listOf(m.vitroSlots.single().copy(h = 1168.0)))
    }

    @Test
    fun joiningAtTheOldPositionsOverlapsEvenWhenTheCenterIsRight() {
        val m = joinedLegend()
        val overlap = m.copy(texts = m.texts.map { it.copy(dx = 0.0) })
        assertTrue(overlap.over(Threshold()).any { "position" in it })
    }

    @Test
    fun aSmallOverlapStillFailsWhenTheGapErrorIsWithinEightPixels() {
        // Two 60 px labels with a 4 px gap. The third joins, overlapping the second by 4 px.
        label("Kitchen", 0) { translationX = 30f }
        label("Office", 0) { translationX = 94f }
        label("Garage", 0) { translationX = 150f }
        val m = measure(ha("Kitchen", 20, 58).put("w", 60), ha("Office", 20, 122).put("w", 60),
            ha("Garage", 52, 90).put("w", 60))
        val joined = m.copy(vitroSlots = listOf(m.vitroSlots.single().copy(h = 1168.0)))
        assertTrue(joined.over(Threshold()).any { "overlap" in it })
    }

    @Test
    fun aCenteredJoinMustKeepTheMeasuredGaps() {
        val m = joinedLegend()
        assertEquals(emptyList<String>(), m.over(Threshold()))
        val wide = m.copy(texts = m.texts.mapIndexed { i, run -> run.copy(dx = run.dx!! + if (i < 2) -10 else 10) })
        assertTrue(wide.over(Threshold()).any { "position" in it })
    }

    @Test
    fun reflowUsesTheSameAlignedEdgesAsAnUnchangedRow() {
        val m = joinedLegend()
        val anchored = m.copy(texts = m.texts.map { it.copy(dx = it.dx!! * 2, anchorDx = it.dx) })
        assertEquals(emptyList<String>(), anchored.over(Threshold()))
    }

    @Test
    fun splittingAStartAlignedRowKeepsItsStartAndGaps() {
        label("Kitchen", 0) { translationX = 10f }
        label("Office", 0) { translationX = 80f }
        label("Garage", 32) { translationX = 10f }
        val m = measure(ha("Kitchen", 20, 10).put("w", 50), ha("Office", 20, 80).put("w", 50),
            ha("Garage", 20, 150).put("w", 50))
        val split = m.copy(vitroSlots = listOf(m.vitroSlots.single().copy(h = 1232.0)))
        assertEquals(emptyList<String>(), split.over(Threshold()))
        // The top labels each stay within 8 px, but their gap changes by 12 px.
        val loose = split.copy(texts = listOf(m.texts[0].copy(dx = -6.0), m.texts[1].copy(dx = 6.0), m.texts[2]))
        assertTrue(loose.over(Threshold()).any { "position" in it })
        val shifted = split.copy(texts = split.texts.map { it.copy(dx = it.dx!! + 12) })
        assertTrue(shifted.over(Threshold()).any { "position" in it })
    }

    @Test
    fun singletonRowsUseTheAdjacentLegendRowsGapAndStart() {
        label("Bedroom", 0) { translationX = 10f }
        label("Hall", 0) { translationX = 90f }
        label("Kitchen", 32) { translationX = 10f }
        label("Office", 32) { translationX = 90f }
        val m = measure(ha("Bedroom", 20, 10).put("w", 60), ha("Hall", 20, 90).put("w", 60),
            ha("Kitchen", 52, 10).put("w", 60), ha("Office", 84, 10).put("w", 60))
        val join = m.copy(vitroSlots = listOf(m.vitroSlots.single().copy(h = 1168.0)))
        assertEquals(emptyList<String>(), join.over(Threshold()))
        val loose = join.copy(texts = m.texts.dropLast(1) + m.texts.last().copy(dx = 100.0))
        assertTrue(loose.over(Threshold()).any { "position" in it })
    }

    @Test
    fun splittingALegendRowStillChecksHorizontalPosition() {
        label("First", 0) { translationX = 60f }
        label("Second", 32) { translationX = 60f }
        val m = measure(ha("First", 20), ha("Second", 20, 120))
        val split = m.copy(vitroSlots = listOf(m.vitroSlots.single().copy(h = 1232.0)))
        assertEquals(emptyList<String>(), split.over(Threshold()))
        val moved = split.copy(texts = listOf(m.texts.first(), m.texts.last().copy(dx = -32.0)))
        assertTrue(moved.over(Threshold()).any { "position" in it })
    }

    @Test
    fun numberFieldPositionUsesTheUnitBoundaryEvenWhenTheEditorMoves() {
        // Like entities-controls-light: the value ends 27 px before the unit, which starts at x=150.
        val value = ha("16.5", 20, 95).put("w", 28)
        val unit = ha("kg", 20, 150).put("w", 16)
        for (shift in listOf(60, -60, 0)) {
            slot.removeAllViews()
            editor("16.5", 70 + shift)
            label("kg", 0, width = 30) { translationX = 150f }
            val m = measure(value, unit)
            assertEquals(kotlin.math.abs(shift.toDouble()), m.positionDelta, 1.0)
            assertEquals(shift != 0, m.over(Threshold()).any { "position" in it })
            assertEquals(shift.toDouble(), m.texts.first().dx!!, 0.001)
            assertTrue(m.texts.first().nativeInputDx!! > shift + 15)
            assertEquals(0.0, m.texts.last().dx!!, 0.001)
        }
    }

    @Test
    fun unitlessNumberCorrectsOnlyTheSpinnerAndKeepsBothAxes() {
        editor("250", 70)
        // HA's value ends at 111, so the field ends at 126. Vitro ends at 150.
        val value = ha("250", 20, 87).put("w", 24)
        val m = measure(value)
        assertEquals(24.0, m.positionDelta, 0.001)
        assertEquals(24.0, m.texts.single().dx!!, 0.001)
        val high = measure(ha("250", 50, 111).put("w", 24))
        assertEquals(0.0, high.texts.single().dx!!, 0.001)
        assertEquals(30.0, high.positionDelta, 1.0)
        assertNull(measure(value.put("clipped", true)).texts.single().dx)
    }

    @Test
    fun centeredTimersAndEndAlignedNamesKeepTheirTextOffsets() {
        editor("05", 0, align = Gravity.CENTER)
        editor("Office", 100, type = InputType.TYPE_CLASS_TEXT)
        val m = measure(ha("05", 20), ha("Office", 20))
        for (run in m.texts) {
            assertNull(run.nativeInputDx)
            assertTrue(run.dx!! > 20)
        }
    }

    @Test
    fun aWrappedRangeStartsAtItsLeftmostLineAndCentersAcrossItsLines() {
        label("Hi\nKitchen Pendant", 0, height = 80) { gravity = Gravity.CENTER }
        val view = slot.getChildAt(0) as TextView
        val left = ((240 - view.paint.measureText("Kitchen Pendant")) / 2).toInt()
        val m = measure(ha("Hi Kitchen Pendant", 40, left).put("y", 22).put("h", 36))
        assertEquals(0.0, m.texts.single().dx!!, 1.0)
        assertEquals(0.0, m.texts.single().dy!!, 1.0)
    }

    @Test
    fun aWrappedHebrewRangeStartsAtItsPhysicalLeftEdge() {
        label("שלום\nירושלים", 0, height = 80) {
            gravity = Gravity.CENTER
            textDirection = View.TEXT_DIRECTION_RTL
        }
        val result = measure(ha("שלום ירושלים", 40))
        val layout = (slot.getChildAt(0) as TextView).layout
        assertEquals(layout.getLineLeft(1).toDouble(), result.texts.single().dx!!, 1.0)
    }

    @Test
    fun aRangeStartingInsideAnRtlRunExcludesTheLtrPrefix() {
        label("ID אבגדהוזחטיכלמנסע\nOK", 0, height = 80) { gravity = Gravity.CENTER }
        // The last Hebrew letter is physically next to the prefix. The match starts two letters into the RTL run.
        val result = measure(ha("גדהוזחטיכלמנסע OK", 40))
        val view = slot.getChildAt(0) as TextView
        val expected = view.layout.getLineLeft(0) + view.paint.measureText("ID ")
        assertEquals(expected.toDouble(), result.texts.single().dx!!, 1.0)
    }

    @Test
    fun repeatedLabelsMinimizeTotalDisplacementAcrossTheSlot() {
        label("Today", 0)
        label("Today", 100)
        // The first reference is closer to the lower copy, but taking it costs 40 + 100 instead of 60 + 0.
        val m = measure(ha("Today", 80), ha("Today", 120))
        assertEquals(-60.0, m.texts.first().dy!!, 1.0)
        assertEquals(0.0, m.texts.last().dy!!, 1.0)
    }

    @Test
    fun anElidedCopyDoesNotTakeTheVisibleCopyFartherDown() {
        label("Kitchen Pendant", 0, width = 55) { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        label("Kitchen Pendant", 80)
        val m = measure(ha("Kitchen Pendant", 20), ha("Kitchen Pendant", 100))
        assertTrue(m.texts.first().elided)
        assertEquals(0.0, m.texts.last().dy!!, 1.0)
        assertEquals(emptyList<String>(), m.extraTexts)
    }

    @Test
    fun anInlineAndAFloatingDateCanBeInReverseViewOrder() {
        label("Today", 8)
        label("Today", 0)
        val m = measure(ha("Today", 20), ha("Today", 28))
        assertEquals(0.0, m.positionDelta, 1.0)
    }

    @Test
    fun aClippedOriginsHorizontalOffsetIsUnknownButItsHeightStillCounts() {
        label("Thursday November 12", 20)
        val m = measure(ha("Thursday November 12", 20, left = -19, clipped = true))
        assertNull(m.texts.single().dx)
        assertEquals(20.0, m.positionDelta, 1.0)
        assertTrue(m.over(Threshold()).any { "position" in it })
    }

    @Test
    fun uniqueActionsKeepTheirFullDisplacementEvenBesideRepeatedValues() {
        label("0", 160)
        label("0", 200)
        label("Pause", 260)
        label("Start cleaning", 1160)
        val m = measure(ha("0", 180), ha("0", 220), ha("Pause", 722), ha("Start cleaning", 438))
        assertEquals(-442.0, m.texts[2].dy!!, 1.0)
        assertEquals(742.0, m.texts[3].dy!!, 1.0)
        assertEquals(742.0, m.positionDelta, 1.0)
    }

    @Test
    fun aRightToLeftTitleShownBehindADirectionMarkIsReadFromItsLeftEdge() {
        // #3033: a Hebrew title in a left-to-right page. GeckoCutText lays it out behind U+200E, which its getText()
        // leaves out. The reader matched HA's text against the layout one char early, so it left out the last
        // letter, the leftmost one, and read the title about a letter's width right of where it's drawn.
        val title = dev.glassworks.engine.vitro.ui.GeckoCutText(slot.context).apply {
            text = "\u05d4\u05d1\u05d9\u05ea"
            textSize = 24f
            includeFontPadding = false
        }
        slot.addView(title, FrameLayout.LayoutParams(240, 40))
        slot.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
        slot.layout(0, 0, 240, 1200)
        assertEquals("the layout holds the mark", '\u200e', title.layout.text[0])
        val left = (title.totalPaddingLeft + title.layout.getLineLeft(0)).toDouble()
        val m = measure(ha("\u05d4\u05d1\u05d9\u05ea", 20, left.toInt()))
        assertEquals(left - left.toInt(), m.texts.single().dx!!, 0.5)
    }

    @Test
    fun repeatedRightToLeftLabelsBehindADirectionMarkPairByPosition() {
        // #3076 review: the mark GeckoCutText lays the text out behind isn't part of the text the reader compares, so
        // two equal Hebrew labels in reverse view order still pair by where they are, as two English ones do.
        for (top in listOf(8, 0)) {
            slot.addView(dev.glassworks.engine.vitro.ui.GeckoCutText(slot.context).apply {
                text = "\u05d4\u05d1\u05d9\u05ea"
                textSize = 14f
                includeFontPadding = false
                gravity = Gravity.CENTER_VERTICAL
            }, FrameLayout.LayoutParams(240, 40).apply { topMargin = top })
        }
        val m = measure(ha("\u05d4\u05d1\u05d9\u05ea", 20), ha("\u05d4\u05d1\u05d9\u05ea", 28))
        assertEquals(0.0, m.texts.maxOf { kotlin.math.abs(it.dy ?: 0.0) }, 1.0)
    }
}
