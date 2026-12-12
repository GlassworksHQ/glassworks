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
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The host's `extraText` rule (#1814): text Vitro shows that no HA text accounts for, judged as the capture judges HA's
 * runs (`lib/texts.mjs`): a run whole, through the ancestors that clip it, more than a pixel of it inside the slot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ParityExtraTextTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun label(text: String) = TextView(ctx).apply { this.text = text; textSize = 14f; includeFontPadding = false }

    /** [content] in a slot [slotW] px wide, laid out; the render's one slot is that view. */
    private fun render(content: View, slotW: Int): VitroRender {
        val slot = FrameLayout(ctx).apply { addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        val root = FrameLayout(ctx).apply { addView(slot, FrameLayout.LayoutParams(slotW, 80)) }
        root.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 600, 100)
        val d = ctx.resources.displayMetrics.density
        return VitroRender(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), d, listOf(CssRect(0.0, 0.0, slotW / d.toDouble(), 80 / d.toDouble())), listOf(slot), root, emptyList(), emptyList(), emptyList())
    }

    @Test
    fun numberFieldsKeepTheirHorizontalAndVerticalPlacementErrors() {
        val value = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setText("16.5")
        }
        val timer = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
            setText("05")
        }
        val name = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            gravity = Gravity.END
            setText("Office")
        }
        // Measure within the field. An unattached single-line EditText has no pre-draw to scroll
        // its end-aligned text back into view from the end of Android's very wide layout.
        for (field in listOf(value, timer, name)) {
            field.setHorizontallyScrolling(false)
            field.setPadding(0, 0, 0, 0)
        }
        val row = LinearLayout(ctx).apply {
            for (v in listOf(label("Target"), value, label("kg"), timer, name)) addView(v, 100, 60)
        }
        val render = render(row, slotW = 500)
        val offsets = mapOf("Target" to 2, "16.5" to 28, "kg" to 3, "05" to 4, "Office" to 5)
        // The reference unit starts at the field's end. The value itself ends 27 CSS px earlier
        // in entities-controls-light, with a further pixel of font width difference.
        val fieldEnd = value.right / render.density.toDouble() - offsets.getValue("kg")
        val ref = ParityReference(java.io.File("none.png"), org.json.JSONObject()
            .put("slots", org.json.JSONArray().put(org.json.JSONObject().put("x", 0).put("y", 0).put("w", 500).put("h", 80)))
            .put("texts", org.json.JSONArray().apply {
                for (run in render.texts(0)) {
                    val (x, center, size) = render.textMetrics(run, 0)
                    val left = x - offsets.getValue(run.normalized)
                    val width = if (run.view === value) fieldEnd - 27 - left else 40.0
                    val y = if (run.view === value) center - 11 else center
                    put(org.json.JSONObject().put("slot", 0).put("text", run.normalized).put("size", size)
                        .put("x", left).put("y", y - 8).put("w", width).put("h", 16))
                }
            }))
        val case = ParityCase.parse("c", org.json.JSONObject().put("card", org.json.JSONObject().put("type", "entities")))
        val m = ParityCompare.measureStructure(case, ref, render)
        assertEquals(emptyList<String>(), m.missingTexts)
        assertEquals(offsets.keys, m.texts.map { it.text }.toSet())
        val originalLeft = value.left
        for (shift in listOf(60, -60)) {
            value.offsetLeftAndRight(originalLeft - value.left + (shift * render.density).toInt())
            val moved = ParityCompare.measureStructure(case, ref, render)
            assertEquals(kotlin.math.abs(shift + 3.0), moved.positionDelta, 0.001)
            assertEquals(shift + 3.0, moved.texts.single { it.text == "16.5" }.dx!!, 0.001)
        }
        assertEquals(11.0, m.positionDelta, 0.001)
        for (check in m.texts) {
            if (check.text == "16.5") {
                assertEquals(3.0, check.dx!!, 0.001)
                assertEquals(28.0, check.nativeInputDx!!, 0.001)
                assertEquals(11.0, check.dy!!, 0.001)
            } else assertEquals(offsets.getValue(check.text).toDouble(), check.dx!!, 0.001)
        }
    }

    private fun claimAll(vt: VitroText) = BooleanArray(vt.normalized.length) { true }

    /**
     * `more-info-weather-hourly`: the forecast scrolls inside a dialog wider than it. HA's capture keeps a column only
     * where its scroller lets it show, and so must the rule: a column laid out past the scroller's edge, inside the
     * dialog, is no text Vitro shows. One the edge cuts is a whole text, as HA's run is ("9:00 PM", not "9:0").
     */
    @Test
    fun aTextPastAScrollersEdgeIsNoExtraTextAndOneItCutsIsWhole() {
        val cols = listOf("11:00 AM", "12:00 PM", "9:00 PM", "10:00 PM").map(::label)
        val row = LinearLayout(ctx).apply { cols.forEach { addView(it, LinearLayout.LayoutParams(90, ViewGroup.LayoutParams.WRAP_CONTENT)) } }
        val scroller = HorizontalScrollView(ctx).apply { addView(row) }
        val content = FrameLayout(ctx).apply { addView(scroller, FrameLayout.LayoutParams(200, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        val render = render(content, slotW = 400)
        val runs = render.texts(0)
        // HA shows the first two columns, and the edge of the third: "9:00 PM" starts 180 px in, 20 px before the edge.
        val claimed = runs.filter { it.view === cols[0] || it.view === cols[1] }.associateWith(::claimAll)
        assertEquals(listOf("9:00 PM"), ParityCompare.extraTexts(render, 0, runs, claimed))
        // Scrolled to its end, the last column shows too and the first two are past the scroller's start.
        scroller.scrollTo(160, 0)
        assertEquals(listOf("9:00 PM", "10:00 PM"), ParityCompare.extraTexts(render, 0, runs, claimed))
    }

    /**
     * On s1 the dialog's own edge cuts the forecast's next column. HA's capture keeps a run whole when more than a pixel
     * of it shows, so Vitro's is the whole "9:00 PM" too, not the "9:0" left of the edge.
     */
    @Test
    fun aTextTheSlotsEdgeCutsIsWhole() {
        val cols = listOf("11:00 AM", "12:00 PM", "9:00 PM").map(::label)
        val row = LinearLayout(ctx).apply { cols.forEach { addView(it, LinearLayout.LayoutParams(90, ViewGroup.LayoutParams.WRAP_CONTENT)) } }
        val render = render(row, slotW = 196)
        val runs = render.texts(0)
        val claimed = runs.filter { it.view !== cols[2] }.associateWith(::claimAll)
        assertEquals(listOf("9:00 PM"), ParityCompare.extraTexts(render, 0, runs, claimed))
        val past = render(LinearLayout(ctx).apply { addView(View(ctx), LinearLayout.LayoutParams(200, 1)); addView(label("9:00 PM"), LinearLayout.LayoutParams(90, ViewGroup.LayoutParams.WRAP_CONTENT)) }, slotW = 196)
        assertEquals("the setup: one run", 1, past.texts(0).size)
        assertEquals("nothing shows of a column wholly past the edge", emptyList<String>(), ParityCompare.extraTexts(past, 0, past.texts(0), emptyMap()))
    }

    /** "12 ms" where HA shows "12": what's left of a run HA claimed in part is a text of its own. */
    @Test
    fun whatAClaimedRunLeavesIsAText() {
        val ms = label("12 ms")
        val render = render(ms, slotW = 300)
        val vt = render.texts(0).single()
        val twelve = BooleanArray(vt.normalized.length) { it < 2 }
        assertEquals(listOf("ms"), ParityCompare.extraTexts(render, 0, listOf(vt), mapOf(vt to twelve)))
        assertEquals("a single letter isn't a word", emptyList<String>(), ParityCompare.extraTexts(render, 0, listOf(vt), mapOf(vt to BooleanArray(vt.normalized.length) { it != 3 })))
    }

    /**
     * `markdown-cardmod-line-clamp`: `-webkit-line-clamp: 1` on "Now playing: Track one<br>Up next: Track two". The
     * layout ends after its first line; the second is no text Vitro shows (and has no place to ask the layout for).
     */
    @Test
    fun textPastALineClampIsNotShown() {
        val clamped = label("Now playing: Track one\nUp next: Track two").apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val render = render(clamped, slotW = 300)
        val vt = render.texts(0).single()
        val extra = ParityCompare.extraTexts(render, 0, listOf(vt), emptyMap())
        assertEquals(1, extra.size)
        assertEquals("the second line isn't there: $extra", false, extra.single().contains("Up next"))
        assertEquals("the first line is", true, extra.single().startsWith("Now playing"))
        // MarkdownLineText shows the clamped text cut ("Now playing: Track one…", a TransformationMethod): its layout
        // holds 23 chars of the view's 41, and none of the rest is drawn.
        val full = clamped.text.toString()
        val cut = "Now playing: Track one…"
        val layout = android.text.StaticLayout.Builder.obtain(cut, 0, cut.length, clamped.paint, 300).build()
        val shown = VitroText(clamped, full, layout, 0f, 0f, clamped.paint, full.replace('\n', ' '), IntArray(full.length) { it })
        assertEquals(listOf("Now playing: Track one"), ParityCompare.extraTexts(render, 0, listOf(shown), emptyMap()))
    }

    /**
     * A wrapped text whose first line its clipping box hides and whose second it shows (a button-card label placed
     * partly above its card) shows: every laid-out line of a piece is looked at, and the piece is one text.
     */
    @Test
    fun aWrappedTextShowsWhenALaterLineDoes() {
        val tv = label("alpha beta")
        val box = FrameLayout(ctx).apply { addView(tv, FrameLayout.LayoutParams(50, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        val content = FrameLayout(ctx).apply { addView(box, FrameLayout.LayoutParams(200, 40).apply { topMargin = 20 }) }
        val render = render(content, slotW = 300)
        assertEquals("the setup: two lines", 2, tv.layout.lineCount)
        val vt = render.texts(0).single()
        assertEquals("the box shows both lines", listOf("alpha beta"), ParityCompare.extraTexts(render, 0, listOf(vt), emptyMap()))
        // The first line ends a pixel above the box's top, the second shows in it.
        tv.translationY = -tv.layout.getLineBottom(0) - 1f
        assertEquals(listOf("alpha beta"), ParityCompare.extraTexts(render, 0, listOf(vt), emptyMap()))
        // Both above it: nothing shows.
        tv.translationY = -tv.layout.getLineBottom(1) - 1f
        assertEquals(emptyList<String>(), ParityCompare.extraTexts(render, 0, listOf(vt), emptyMap()))
    }

    /**
     * A vertical scroller inside the slot (a More Info dialog's body): [ParityViews.offsetIn] leaves a ScrollView's
     * scroll in its content, but the viewport stays where it is laid out, and the views around it (here a 40 px box)
     * see the content moved up by scrollY. A text below the fold shows once scrolled to, and one at the top no longer does.
     */
    @Test
    fun aVerticalScrollersViewportFollowsItsScroll() {
        val top = label("Top line")
        val below = label("Below the fold")
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(top)
            addView(View(ctx), LinearLayout.LayoutParams(1, 60))
            addView(below)
        }
        val scroller = android.widget.ScrollView(ctx).apply { addView(column) }
        val content = FrameLayout(ctx).apply { addView(scroller, FrameLayout.LayoutParams(200, 40)) }
        val render = render(content, slotW = 300)
        val runs = render.texts(0)
        assertEquals("the setup: below the fold", true, below.top >= 40)
        assertEquals(listOf("Top line"), ParityCompare.extraTexts(render, 0, runs, emptyMap()))
        // To its end: the viewport is the column's last 40 px, which hold "Below the fold" and not "Top line".
        val end = column.height - 40
        scroller.scrollTo(0, end)
        assertEquals("the setup: scrolled", end, scroller.scrollY)
        assertEquals("the setup: the top line is above the viewport", true, top.bottom <= end)
        assertEquals(listOf("Below the fold"), ParityCompare.extraTexts(render, 0, runs, emptyMap()))
    }

    /**
     * HA's "Entities" chip and the sentence "Select entities or labels" behind it: the chip's text is Vitro's chip, a run
     * that is the whole text, even when a run holding the word comes first, so the sentence is whole for its own.
     */
    /**
     * `tile-feature-climate-hvac-dropdown`: HA's state line "Heat", "·", "20.5 °C" and its dropdown's "Heat"; Vitro's
     * state line is one run. The first "Heat" is the state line's (the views' order), not the dropdown's whole run, so
     * the dropdown's is left for HA's second.
     */
    @Test
    fun aSameCaseWordKeepsTheViewsOrder() {
        val state = label("Heat · 20.5 °C")
        val dropdown = label("Heat")
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(state)
            addView(dropdown)
        }
        val render = render(content, slotW = 400)
        val d = ctx.resources.displayMetrics.density.toDouble()
        val ref = ParityReference(java.io.File("none.png"), org.json.JSONObject()
            .put("slots", org.json.JSONArray().put(org.json.JSONObject().put("x", 0).put("y", 0).put("w", 400 / d).put("h", 80 / d)))
            .put("texts", org.json.JSONArray().apply {
                for (t in listOf("Heat", "·", "20.5 °C", "Heat")) {
                    put(org.json.JSONObject().put("slot", 0).put("text", t).put("x", 0).put("y", 0).put("w", 40).put("h", 16).put("size", 14))
                }
            }))
        val case = ParityCase.parse("c", org.json.JSONObject().put("card", org.json.JSONObject().put("type", "tile")))
        val m = ParityCompare.measureStructure(case, ref, render)
        assertEquals(emptyList<String>(), m.missingTexts)
        assertEquals(emptyList<String>(), m.extraTexts)
    }

    @Test
    fun aTextIsAWholeRunBeforeAWordInAnother() {
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("Select entities or labels"))
            addView(label("Entities"))
        }
        val render = render(content, slotW = 400)
        val d = ctx.resources.displayMetrics.density.toDouble()
        val ref = ParityReference(java.io.File("none.png"), org.json.JSONObject()
            .put("slots", org.json.JSONArray().put(org.json.JSONObject().put("x", 0).put("y", 0).put("w", 400 / d).put("h", 80 / d)))
            .put("texts", org.json.JSONArray().apply {
                for (t in listOf("Entities", "Select entities or labels")) {
                    put(org.json.JSONObject().put("slot", 0).put("text", t).put("x", 0).put("y", 0).put("w", 100).put("h", 16).put("size", 14))
                }
            }))
        val case = ParityCase.parse("c", org.json.JSONObject().put("card", org.json.JSONObject().put("type", "tile")))
        val m = ParityCompare.measureStructure(case, ref, render)
        assertEquals(emptyList<String>(), m.missingTexts)
        assertEquals(emptyList<String>(), m.extraTexts)
    }

    /**
     * The capture keeps at most [ParityReference.TEXT_CAP] runs (`lib/texts.mjs`). A reference that holds that many may
     * lack texts HA shows, so what Vitro shows beyond them isn't judged (and the harness says so), rather than failed.
     */
    @Test
    fun aReferenceTheCaptureCutShortJudgesNoExtraText() {
        val render = render(label("12 ms"), slotW = 300)
        val d = ctx.resources.displayMetrics.density.toDouble()
        fun ref(n: Int) = ParityReference(java.io.File("none.png"), org.json.JSONObject()
            .put("slots", org.json.JSONArray().put(org.json.JSONObject().put("x", 0).put("y", 0).put("w", 300 / d).put("h", 80 / d)))
            .put("texts", org.json.JSONArray().apply {
                repeat(n) { put(org.json.JSONObject().put("slot", 0).put("text", "12").put("x", 0).put("y", 0).put("w", 14).put("h", 16).put("size", 14)) }
            }))
        val case = ParityCase.parse("c", org.json.JSONObject().put("card", org.json.JSONObject().put("type", "tile")))
        val under = ParityCompare.measureStructure(case, ref(ParityReference.TEXT_CAP - 1), render)
        assertEquals(listOf("ms"), under.extraTexts)
        assertEquals(false, under.extraUnjudged)
        val at = ParityCompare.measureStructure(case, ref(ParityReference.TEXT_CAP), render)
        assertEquals(emptyList<String>(), at.extraTexts)
        assertEquals(true, at.extraUnjudged)
    }

    @Test
    fun theCapIsTheCapturesOwn() {
        val texts = java.io.File(dev.glassworks.testing.RepoFiles.root, "tools/vitro-parity/lib/texts.mjs").readText()
        val cap = Regex("""return out\.slice\(0, (\d+)\);""").find(texts)?.groupValues?.get(1)?.toInt()
        assertEquals("lib/texts.mjs's cap", ParityReference.TEXT_CAP, cap)
    }
}
