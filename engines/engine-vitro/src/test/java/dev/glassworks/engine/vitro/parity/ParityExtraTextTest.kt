/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
     * A box that clips by its clip bounds, with clipChildren off (Markdown's MdBox for `overflow: hidden`, #2987): a text
     * past its clip bounds doesn't show, as one past a clipping box's edge doesn't.
     */
    @Test
    fun aTextPastABoxsClipBoundsDoesntShow() {
        val tv = label("alpha beta")
        val box = FrameLayout(ctx).apply { clipChildren = false; addView(tv, FrameLayout.LayoutParams(200, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 30 }) }
        val content = FrameLayout(ctx).apply { addView(box, FrameLayout.LayoutParams(200, 60).apply { topMargin = 10 }) }
        val render = render(content, slotW = 300)
        val vt = render.texts(0).single()
        assertEquals("the setup: no clip bounds, it shows", listOf("alpha beta"), ParityCompare.extraTexts(render, 0, listOf(vt), emptyMap()))
        box.clipBounds = android.graphics.Rect(0, 0, 200, 20)
        assertEquals(emptyList<String>(), ParityCompare.extraTexts(render, 0, listOf(vt), emptyMap()))
    }

    /**
     * A vertical scroller inside the slot keeps its viewport fixed while its content moves up by scrollY.
     * A text below the fold shows once scrolled to, and one at the top no longer does.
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
        val scroller = ScrollView(ctx).apply { addView(column) }
        val content = FrameLayout(ctx).apply { addView(scroller, FrameLayout.LayoutParams(200, 40)) }
        val render = render(content, slotW = 300)
        val runs = render.texts(0)
        assertEquals("the setup: below the fold", true, below.top >= 40)
        assertEquals(listOf("Top line"), ParityCompare.extraTexts(render, 0, runs, emptyMap()))
        // To its end: the viewport is the column's last 40 px, which hold "Below the fold" and not "Top line".
        val end = column.height - 40
        scroller.scrollTo(0, end)
        assertEquals("the setup: scrolled", end, scroller.scrollY)
        assertEquals("the line is measured where it appears in the viewport",
            (below.top - end).toFloat(), ParityViews.offsetIn(content, below).second)
        assertEquals("the setup: the top line is above the viewport", true, top.bottom <= end)
        assertEquals(listOf("Below the fold"), ParityCompare.extraTexts(render, 0, runs, emptyMap()))
    }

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
        checkChip("Entities", "Select entities or labels")
    }

    @Test
    fun aChipInALanguageWithoutCaseLeavesTheSameWordInTheSentenceBehindIt() {
        checkChip("תוויות", "בחירת ישויות או תוויות")
    }

    private fun checkChip(chip: String, sentence: String) {
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(sentence))
            addView(label(chip).apply { textSize = 12f })
        }
        val m = measure(content, chip to 12, sentence to 14)
        assertEquals(emptyList<String>(), m.missingTexts)
        assertEquals(emptyList<String>(), m.extraTexts)
        assertEquals(0.0, m.fontDelta, 0.01)
    }

    @Test
    fun anEnglishLabelInARightToLeftParagraphShowsInsideItsOwnClip() {
        val kitchen = "\u200fKitchen"
        val view = label(kitchen)
        val render = render(view, slotW = 400)
        val run = render.texts(0).single()
        val layout = view.layout
        val d = render.density.toDouble()
        val left = layout.getLineLeft(0) / d
        val right = layout.getLineRight(0) / d
        val half = (right - left) / 2
        // The primary caret at the bidi boundary points at the right edge. Both halves contain ink.
        fun shows(x: Double) = render.showsIn(run, run.offsets.first(), run.offsets.last() + 1,
            CssRect(x, 0.0, half, 80.0), render.slotViews.single())
        assertEquals(true, shows(left))
        assertEquals(true, shows(left + half))
        assertEquals(false, shows(right))
        assertEquals(emptyList<String>(), measure(label(kitchen), "Kitchen" to 14).missingTexts)
    }

    private fun clippedHeat() = FrameLayout(ctx).apply {
        addView(label("Heat").apply { textSize = 12f }, FrameLayout.LayoutParams(80, 24).apply { leftMargin = 100 })
    }

    @Test
    fun aClippedLabelCannotClaimAWordFromAVisibleLine() {
        val content = FrameLayout(ctx).apply {
            addView(label("Heat · 20.5 °C"))
            addView(clippedHeat(), FrameLayout.LayoutParams(90, 24))
        }
        val m = measure(content, "Heat" to 12, "20.5 °C" to 14)
        assertEquals(emptyList<String>(), m.extraTexts)
        assertEquals(2.0, m.fontDelta, 0.01)
    }

    @Test
    fun aLabelOnlyPresentBehindAClipIsMissing() {
        val content = FrameLayout(ctx).apply { addView(clippedHeat(), FrameLayout.LayoutParams(90, 24)) }
        assertEquals(listOf("Heat"), measure(content, "Heat" to 12).missingTexts)
    }

    @Test
    fun aWholeLabelIsStillAvailableToALaterSplitParagraph() = checkSplit(chipFirst = false)

    @Test
    fun aChipBeforeTheLongerLabelStillMatchesTheSplitParagraph() = checkSplit(chipFirst = true)

    private fun checkSplit(chipFirst: Boolean) {
        val chip = label("Kitchen lights").apply { textSize = 12f }
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("Kitchen lights On"))
            addView(chip, if (chipFirst) 0 else 1)
        }
        val m = measure(content, "Kitchen lights" to 14, "On" to 14, "Kitchen" to 12, "lights" to 12)
        assertEquals(emptyList<String>(), m.missingTexts)
        assertEquals(emptyList<String>(), m.extraTexts)
        assertEquals(0.0, m.fontDelta, 0.01)
    }

    @Test
    fun aSplitParagraphStillMatchesAlongsideAnIconDescription() {
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("Kitchen lights On"))
            addView(label("Kitchen lights"))
            addView(View(ctx).apply { contentDescription = "Details" }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 20))
        }
        val m = measure(content, "Kitchen lights" to 14, "On" to 14, "Kitchen" to 14, "lights" to 14, "Details" to 14)
        assertEquals(emptyList<String>(), m.missingTexts)
        assertEquals(emptyList<String>(), m.extraTexts)
        assertEquals(true, m.texts.last().described)
    }

    private fun scrolledLabel(text: String, top: Int): View {
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(View(ctx), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, top))
            addView(label(text))
        }
        val scroller = ScrollView(ctx).apply { addView(body) }
        return FrameLayout(ctx).apply { addView(scroller, FrameLayout.LayoutParams(200, 40)) }
    }

    @Test
    fun textBelowAScrollViewportCannotReplaceAVisibleLabel() {
        assertEquals(listOf("Thanks"), measure(scrolledLabel("Thanks", 50), "Thanks" to 14).missingTexts)
        // HA's visible sibling in the same 80 px slot is outside the 40 px scroller.
        assertEquals(listOf("Thanks"), measure(scrolledLabel("Thanks", 50), "Thanks" to 14, y = 50.0).missingTexts)
        val scroll = org.json.JSONObject().put("x", 0).put("y", 0).put("w", 200).put("h", 40)
        fun missing(top: Int, y: Double, x: Double = 0.0) =
            measure(scrolledLabel("Thanks", top), "Thanks" to 14, x = x, y = y, scroll = scroll).missingTexts
        assertEquals(listOf("Thanks"), missing(50, 50.0))
        assertEquals(listOf("Thanks"), missing(40, 39.27, x = 210.0))
        assertEquals(listOf("Thanks"), missing(50, 39.27))
        assertEquals(listOf("Thanks"), missing(40, 38.9))
        // Another scroller overlaps the same line but starts farther right.
        scroll.put("x", 20)
        assertEquals(listOf("Thanks"), missing(40, 39.27, x = 30.0))
    }

    @Test
    fun aWrapperAroundTheUpdateNotesScrollerKeepsTheSameFooterEdge() {
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        val case = ParityCase.loadAll(root).first { it.id == "more-info-update-notes" }
        val dir = root.resolve("refs/s1")
        val ref = ParityReference(dir.resolve("${case.id}.png"), org.json.JSONObject(dir.resolve("${case.id}.json").readText()))
        val thanks = ref.texts.single { it.text == "Thanks" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        ParityActivity.use(frame) { activity ->
            val render = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ref)
            val runs = render.texts(thanks.slot)
            fun paired() = matchTexts(render, ref.slots, listOf(thanks), listOf(thanks.text), mapOf(thanks.slot to runs)).isNotEmpty()
            assertTrue("The last line scrolls behind the sticky footer", paired())
            val label = runs.first { "Thanks" in it.normalized }
            val scroll = ParityViews.ancestors(label.view).filterIsInstance<ScrollView>().first()
            val panel = scroll.parent as ViewGroup
            val index = panel.indexOfChild(scroll)
            val wrapper = FrameLayout(activity)
            panel.removeView(scroll)
            panel.addView(wrapper, index, scroll.layoutParams)
            wrapper.layout(scroll.left, scroll.top, scroll.right, scroll.bottom)
            wrapper.addView(scroll)
            scroll.layout(0, 0, wrapper.width, wrapper.height)
            assertTrue("Same scrollport in a wrapper", paired())
            val sheet = ParityViews.ancestors(scroll).filterIsInstance<MoreInfoSheet>().first()
            val footer = checkNotNull(sheet.footerChromeView)
            val left = footer.left
            val right = footer.right
            fun resizeFooter(l: Int, r: Int) = footer.layout(l, footer.top, r, footer.bottom)
            resizeFooter(left - 8, right + 8)
            assertTrue("A wider footer covers the whole bottom edge", paired())
            resizeFooter(left + 1, right + 8)
            assertFalse("The footer misses the left edge", paired())
            resizeFooter(left - 8, right - 1)
            assertFalse("The footer misses the right edge", paired())
            resizeFooter(left, right)
            // A gap before the footer cannot explain a missing line.
            scroll.offsetTopAndBottom(-1)
            assertFalse("The footer must touch the scrollport", paired())
        }
    }

    @Test
    fun onlyTheVacuumOrderHintScrollsBehindStartCleaningOnTheS1() {
        for (selection in listOf("all", "some", "none")) for (theme in listOf("", "-light")) {
            val name = "more-info-vacuum-clean-areas-$selection$theme"
            val dir = java.io.File(ParityFiles.committed, "refs/s1")
            val ref = ParityReference(dir.resolve("$name.png"), org.json.JSONObject(dir.resolve("$name.json").readText()))
            val hint = ref.texts.single { it.text.startsWith("The order in which areas") }
            val action = ref.texts.single { it.text == "Start cleaning" }
            // Their text boxes overlap vertically. Only the hint belongs to the sheet's scrolling body.
            assertTrue(name, hint.box.y < action.box.bottom && action.box.y < hint.box.bottom)
            assertEquals(name, CssRect(0.0, 68.0, 960.0, 364.0), hint.scroll)
            assertNull(name, action.scroll)
        }
    }

    @Test
    fun theActivityClockMustMeetBothScrollEdgesAndTheTwoLineTopsMustAgree() {
        val clock = "9:18:00 PM"
        fun missing(top: Int, y: Double, haBottom: Double = 40.0): List<String> {
            val scroll = org.json.JSONObject().put("x", 0).put("y", 0).put("w", 200).put("h", haBottom)
            return measure(scrolledLabel(clock, top), clock to 14, y = y, scroll = scroll).missingTexts
        }
        // Tablet and mirror, translated from y=553.27 at a 554 CSS px edge.
        assertEquals(emptyList<String>(), missing(40, 39.27))
        assertEquals(emptyList<String>(), missing(40, 40.0))
        assertEquals(listOf(clock), missing(42, 40.0))
        assertEquals(listOf(clock), missing(42, 39.27))
        // The scroll heights can round a pixel apart. Check each line against its own edge.
        assertEquals(emptyList<String>(), missing(40, 40.27, 41.0))
        assertEquals(listOf(clock), missing(40, 39.75, 41.0))
        assertEquals(listOf(clock), missing(42, 40.75, 41.0))
        assertEquals(listOf(clock), missing(41, 40.5, 41.0))
        assertEquals(listOf(clock), missing(40, 40.5, 40.0))
        assertEquals(listOf(clock), missing(40, 38.75, 39.5))
    }

    private fun measure(
        content: View, vararg labels: Pair<String, Int>, x: Double = 0.0, y: Double = 0.0, scroll: org.json.JSONObject? = null,
    ): ParityMeasure {
        val render = render(content, slotW = 400)
        val d = ctx.resources.displayMetrics.density.toDouble()
        val ref = ParityReference(java.io.File("none.png"), org.json.JSONObject()
            .put("slots", org.json.JSONArray().put(org.json.JSONObject().put("x", 0).put("y", 0).put("w", 400 / d).put("h", 80 / d)))
            .put("texts", org.json.JSONArray().apply {
                for ((t, size) in labels) {
                    put(org.json.JSONObject().put("slot", 0).put("text", t).put("scroll", scroll)
                        .put("x", x).put("y", y).put("w", 100).put("h", 16).put("size", size))
                }
            }))
        val case = ParityCase.parse("c", org.json.JSONObject().put("card", org.json.JSONObject().put("type", "tile")))
        return ParityCompare.measureStructure(case, ref, render)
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
