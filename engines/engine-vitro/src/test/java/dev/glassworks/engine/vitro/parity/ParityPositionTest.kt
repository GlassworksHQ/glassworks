/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MdMail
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

    private fun measure(vararg texts: JSONObject) = measure(texts.asList())

    private fun measure(texts: List<JSONObject>): ParityMeasure {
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

    /** The capture reads no text from a password's box either (`lib/texts.mjs`). */
    @Test
    fun aPasswordsBoxHasNoTextToCompare() {
        editor("4821", 0, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, Gravity.START)
        editor("Hello", 90, InputType.TYPE_CLASS_TEXT, Gravity.START)
        assertEquals(listOf("Hello"), measure().extraTexts)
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
    fun matchingLeftEdgesDoNotHideMovementOfTheCenterOrRightEdge() {
        for ((gravity, expected) in listOf(Gravity.CENTER to 12.0, Gravity.END to 24.0)) {
            slot.removeAllViews()
            label("Room", 0) { this.gravity = gravity or Gravity.CENTER_VERTICAL }
            val width = (slot.getChildAt(0) as TextView).paint.measureText("Room")
            val x = if (gravity == Gravity.CENTER) 120 - width / 2 else 240 - width
            val m = measure(ha("Room", 20).put("x", x).put("w", width + 24))
            assertEquals(0.0, m.positionDelta, 1.0)
            assertEquals(expected, m.placementDelta, 1.0)
            assertTrue(m.over(Threshold()).any { "position" in it })
        }
    }

    @Test
    fun aDialsCanvasTextsLeaveTheSameWordsToTheLabelUnderIt() {
        // A thermostat's dial draws "22.0 °C" on its canvas, over a target's "22.0 °C" in a view of its own (#3338).
        slot.addView(View(slot.context).apply { contentDescription = "Cooling, 22.0 °C" }, FrameLayout.LayoutParams(240, 200))
        label("22.0 °C", 220)
        val view = slot.getChildAt(1) as TextView
        val unit = view.paint.measureText("22.0 ").toInt()
        val dial = listOf(ha("22", 100).put("size", 44), ha(".0", 110, 60).put("size", 18.48), ha("°C", 90, 60).put("size", 14.52))
        val still = measure(dial + ha("22.0", 240) + ha("°C", 240, unit))
        assertEquals(emptyList<String>(), still.over(Threshold()))
        assertEquals(listOf(true, true, true, false, false), still.texts.map { it.described })
        // The label moved off its row is still a failure, and so is one HA doesn't have.
        view.translationY = 20f
        assertTrue(measure(dial + ha("22.0", 240) + ha("°C", 240, unit)).over(Threshold()).isNotEmpty())
        view.translationY = 0f
        assertTrue(measure(dial).over(Threshold()).isNotEmpty())
    }

    @Test
    fun aDialsDescriptionExcusesEachOfItsTextsOnce() {
        slot.addView(View(slot.context).apply { contentDescription = "Cooling, 22.0 °C, 24.5 °C" }, FrameLayout.LayoutParams(240, 200))
        label("22.0 °C", 280)
        val view = slot.getChildAt(1) as TextView
        val unit = view.paint.measureText("22.0 ").toInt()
        val dial = listOf(ha("22", 100).put("size", 44), ha(".0", 110, 60).put("size", 18.48), ha("°C", 90, 60).put("size", 14.52), ha("24.5 °C", 140))
        val second = listOf(ha("22.0", 300), ha("°C", 300, unit))
        assertEquals(emptyList<String>(), measure(dial + second).over(Threshold()))
        // HA has two "22.0 °C" labels under the dial and Vitro only the second: the dial's own texts used its words up.
        assertTrue(measure(dial + ha("22.0", 240) + ha("°C", 240, unit) + second).over(Threshold()).isNotEmpty())
        // The only label missing: nothing left in the description for it either.
        slot.removeView(view)
        assertTrue(measure(dial + second).over(Threshold()).isNotEmpty())
    }

    @Test
    fun aSuffixInheritsAdvanceChangesAcrossTheEntireContiguousPrefix() {
        label("Kitchen room °C", 0)
        val view = slot.getChildAt(0) as TextView
        val paint = view.paint
        val kitchen = ha("Kitchen", 20).put("w", paint.measureText("Kitchen") + 20)
        val room = ha("room", 20).put("x", paint.measureText("Kitchen ") + 20).put("w", paint.measureText("room"))
        val unit = ha("°C", 20).put("x", paint.measureText("Kitchen room ") + 20).put("w", paint.measureText("°C"))
        val still = measure(kitchen, room, unit)
        assertEquals(0.0, still.texts.last().anchorDx!!, 1.0)
        assertEquals(emptyList<String>(), still.over(Threshold()))
        view.translationX = 12f
        val shifted = measure(kitchen, room, unit)
        assertEquals(12.0, shifted.texts.last().anchorDx!!, 1.0)
        assertTrue(shifted.over(Threshold()).any { "position" in it })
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
    fun aUnitToTheLeftOfTwoArabicWordsKeepsTheLineTranslation() {
        label("حرارة المطبخ °C", 0) { textDirection = View.TEXT_DIRECTION_RTL }
        val view = slot.getChildAt(0) as TextView
        val paint = view.paint
        val first = paint.measureText("حرارة") + 14
        val second = paint.measureText("المطبخ") + 6
        val space = paint.measureText(" ")
        val word = ha("حرارة", 20).put("x", 240 - first).put("w", first)
        val left = 240 - first - space - second
        val kitchen = ha("المطبخ", 20).put("x", left).put("w", second)
        val unit = ha("°C", 20).put("x", left - space - paint.measureText("°C")).put("w", paint.measureText("°C"))
        val still = measure(word, kitchen, unit)
        assertEquals(20.0, still.texts.last().dx!!, 1.0)
        assertEquals(0.0, still.texts.last().anchorDx!!, 1.0)
        assertTrue(still.over(Threshold()).isEmpty())
        view.translationX = -12f
        val shifted = measure(word, kitchen, unit)
        assertEquals(-12.0, shifted.texts.last().anchorDx!!, 1.0)
        assertTrue(shifted.over(Threshold()).any { "position" in it })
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
    fun theJoinedMirrorLegendRetainsRawOffsetsAndCatchesADisplacedFridgeLabel() {
        val root = ParityFiles.committed
        val frame = ParityFrame.load().single { it.id == "mirror" }
        val id = "history-graph-legend-expanded"
        val case = ParityCase.parse(id, JSONObject(root.resolve("corpus/$id.json").readText()))
        val ref = requireNotNull(ParityReference.find(root, frame, case))
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        ParityActivity.use(frame) { activity ->
            val render = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ref, drawBitmap = false)
            fun measureLegend() = ParityCompare.measureStructure(case, ref, render)
            val joined = measureLegend()
            assertTrue(joined.positionDelta > 250)
            assertEquals(9, joined.texts.count { it.reflowDelta != null })
            assertNull(joined.positionFailure())
            val label = render.texts(0).single { it.normalized.startsWith("Fridge") }
            label.view.translationX += 24f * render.density
            assertTrue(measureLegend().positionFailure() != null)
        }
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
        val shifted = reflow.copy(texts = m.texts.dropLast(1) + m.texts.last().copy(dx = 88.0))
        assertTrue(ParityBaseline.worseThan(known, shifted).isEmpty())
        assertEquals(88.0, shifted.positionDelta, 0.01)
        assertTrue(shifted.placementDelta <= 8.0)
        checkReflowReport(shifted)
        for ((x, y) in listOf(28.0 to 0.0, 0.0 to -28.0)) {
            val moved = reflow.copy(texts = listOf(m.texts.first().copy(dx = x, dy = y)) + m.texts.drop(1))
            assertTrue(ParityBaseline.worseThan(known, moved).any { "position" in it })
        }
    }

    private fun checkReflowReport(measure: ParityMeasure) {
        val frame = ParityFrame("s1", "S1", 960, 480, 1.5f, "w960dp-h480dp-land-hdpi")
        val case = ParityCase.parse("position", JSONObject("""{"card":{"type":"tile"}}"""))
        val result = ParityResult("committed", frame, case, ParityStatus.DRIFT, measure, emptyList(), emptyList(), null)
        val dir = java.nio.file.Files.createTempDirectory("position-report").toFile()
        try {
            ParityReportWriter.write(dir, listOf(result), "test")
            val message = "not judged (row reflowed)"
            val texts = JSONObject(File(dir, "report.json").readText()).getJSONArray("results")
                .getJSONObject(0).getJSONArray("texts")
            assertTrue(!texts.getJSONObject(0).has("position"))
            for (i in 1..2) assertEquals(message, texts.getJSONObject(i).getString("position"))
            for (name in listOf("report.md", "index.html")) assertTrue(message in File(dir, name).readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun splitRowsRetainTheirRawOffsetsAndReportWhyTheyAreNotJudged() {
        label("Title", 0)
        label("First", 80)
        label("Second", 112)
        val m = measure(ha("Title", 20), ha("First", 100), ha("Second", 100, 120))
        val split = m.copy(vitroSlots = listOf(m.vitroSlots.single().copy(h = 1232.0)))
        assertTrue(split.positionDelta > 8.0)
        assertNull(split.positionFailure())
        checkReflowReport(split)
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
    fun punctuationAfterEachMailLinkUsesItsDrawnPosition() {
        val source = SpannableString("To a@b.co, c@d.co. End")
        for (start in listOf(3, 11)) source.setSpan(MdMail(), start, start + 6, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        label("", 0) {
            transformationMethod = MdMail
            text = source
        }
        val result = measure(ha(",", 20), ha(". End", 20))
        val layout = (slot.getChildAt(0) as TextView).layout
        assertEquals("To \u200ea@b.co, \u200ec@d.co. End", layout.text.toString())
        for ((i, offset) in listOf(10, 19).withIndex()) {
            assertEquals(layout.getPrimaryHorizontal(offset).toDouble(), result.texts[i].dx!!, 0.5)
        }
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
