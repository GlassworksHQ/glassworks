/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.useTestSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The harness's own checks: the diff measures what it claims, and the committed fixtures hold nothing private. */
/**
 * The end of a MAC as device names and hostnames carry it ("AirDot 4c83f8", "AirDot_a1b2c3d4e5f6"): a 6- or
 * 12-hex-digit run mixing digits and letters, set off by anything but a letter or digit (so `_` and `-` too), and
 * not a CSS colour. tools/vitro-parity/lib/scrub.mjs's MAC_FRAGMENT is the same pattern.
 */
internal val MAC_FRAGMENT = Regex("""(?<![#0-9A-Za-z])(?=[0-9a-fA-F]*\d)(?=[0-9a-fA-F]*[a-fA-F])(?:[0-9a-fA-F]{12}|[0-9a-fA-F]{6})(?![0-9A-Za-z])""")

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ParityHarnessSelfTest {
    private fun box(w: Int, h: Int, density: Int, dx: Int = 0, color: Int = Color.WHITE): Bitmap {
        val b = Bitmap.createBitmap(w * density, h * density, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.rgb(20, 20, 24))
        c.drawRect(((10 + dx) * density).toFloat(), (10 * density).toFloat(), ((30 + dx) * density).toFloat(), (30 * density).toFloat(), Paint().apply { this.color = color })
        return b
    }

    @Test fun aHalfDevicePixelIsRoundedAsThePageDrawsIt() {
        assertEquals("a centered dialog, as GeckoView says it", 682, WebPx.of(454.33331298828125, 1.5))
        assertEquals(3772, WebPx.of(2514.333251953125, 1.5))
        assertEquals("under a half stays", 681, WebPx.of(454.3, 1.5))
        assertEquals("over it goes up", 682, WebPx.of(454.35, 1.5))
        assertEquals("over the page's top", -10, WebPx.of(-7.0, 1.5))
        for (css in listOf(24.0, 161.3333282470703, 526.933349609375)) assertEquals("$css", (css * 1.5 + 0.5).toInt(), WebPx.of(css, 1.5))
    }

    /**
     * A text run that only touches its slot is the next card's: the tablet's dense Mushroom view kept an ellipsized
     * name under the card beside it, its box ending 0.11 px past that card's left edge (x -164, 163.11 wide).
     */
    @Test
    fun aTextThatOnlyTouchesItsSlotIsTheNextCards() {
        val slot = CssRect(0.0, 0.0, 188.0, 120.0)
        assertTrue(ParityReference.touchesOnly(CssRect(-164.0, 12.0, 163.11, 16.0), slot))
        assertTrue(ParityReference.touchesOnly(CssRect(187.5, 12.0, 40.0, 16.0), slot))
        assertTrue(ParityReference.touchesOnly(CssRect(10.0, 119.2, 40.0, 16.0), slot))
        assertFalse(ParityReference.touchesOnly(CssRect(56.0, 17.0, 123.77, 16.0), slot))
        // Cut at the card's edge but inside it by more than a pixel: still the card's.
        assertFalse(ParityReference.touchesOnly(CssRect(150.0, 12.0, 80.0, 16.0), slot))
    }

    /**
     * A text Vitro lays out past its slot's edge is no match for one HA shows: the masonry home's weather forecast, whose
     * fifth day sits at the card's edge. HA's capture keeps only that day's "15.3" and its low, "7" and "°" (the high's
     * "°" shows nowhere), while Vitro's high is one view, "15.3°", its "°" past the edge, cut off by the scroller.
     */
    @Test
    fun aTextPastTheSlotsEdgeIsNoMatch() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        fun label(text: String) = android.widget.TextView(ctx).apply { this.text = text; textSize = 16f; includeFontPadding = false }
        val low = label("7°")
        val high = label("15.3°")
        val row = android.widget.LinearLayout(ctx).apply {
            addView(low, android.widget.LinearLayout.LayoutParams(40, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(android.widget.Space(ctx), android.widget.LinearLayout.LayoutParams(150, 1))
            addView(high, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val scroller = android.widget.HorizontalScrollView(ctx).apply { addView(row) }
        val slot = android.widget.FrameLayout(ctx).apply { addView(scroller, android.widget.FrameLayout.LayoutParams(200, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)) }
        val root = android.widget.FrameLayout(ctx).apply { addView(slot, android.widget.FrameLayout.LayoutParams(200, 60)) }
        root.measure(android.view.View.MeasureSpec.makeMeasureSpec(300, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(100, android.view.View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 300, 100)
        val density = ctx.resources.displayMetrics.density
        val slotCss = CssRect(0.0, 0.0, 200.0 / density, 60.0 / density)
        val render = VitroRender(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), density, listOf(slotCss), listOf(slot), root, emptyList(), emptyList(), emptyList())
        val texts = render.texts(0)
        val lowText = texts.single { it.view === low }
        val highText = texts.single { it.view === high }
        // The high starts 190 px in: "15.3" shows, its "°" lies past the slot's 200 px.
        assertTrue("the setup: the high's \"°\" past the edge", high.left + high.paint.measureText("15.3") > 200)
        assertEquals(0, ParityCompare.shownOccurrence(render, highText, "15.3", 0, slotCss))
        assertEquals(-1, ParityCompare.shownOccurrence(render, highText, "°", 4, slotCss))
        // The low's "°" is in the slot, so HA's lone "°" finds it there, not in the high.
        assertEquals(1, ParityCompare.shownOccurrence(render, lowText, "°", 1, slotCss))
        // Down, as the capture keeps a run: more than a pixel of the line inside the slot. A More Info dialog's last row
        // starts 1.4 px above the dialog's bottom, and HA's reference keeps it.
        val lineBottom = low.layout.getLineBottom(0) / density.toDouble()
        assertEquals(0, ParityCompare.shownOccurrence(render, lowText, "7", 0, CssRect(0.0, 0.0, 200.0, 2.5)))
        assertEquals(-1, ParityCompare.shownOccurrence(render, lowText, "7", 0, CssRect(0.0, 0.0, 200.0, 0.5)))
        assertEquals(0, ParityCompare.shownOccurrence(render, lowText, "7", 0, CssRect(0.0, lineBottom - 1.5, 200.0, 60.0)))
        assertEquals(-1, ParityCompare.shownOccurrence(render, lowText, "7", 0, CssRect(0.0, lineBottom - 0.5, 200.0, 60.0)))
        // Without a slot to check (a slot Vitro lacks) every occurrence counts, as before.
        assertEquals(4, ParityCompare.shownOccurrence(render, highText, "°", 4, null))
        // Scrolled back into view, the high's "°" shows.
        scroller.scrollTo(100, 0)
        assertEquals(4, ParityCompare.shownOccurrence(render, highText, "°", 4, slotCss))
        assertEquals(-1, ParityCompare.shownOccurrence(render, lowText, "7", 0, slotCss))
    }

    @Test
    fun identicalRendersDontDiffer() {
        val d = ParityDiff.compare(box(40, 40, 2), box(40, 40, 2), 40, 40)
        assertEquals(0.0, d.strict, 0.0)
        assertEquals(0.0, d.tolerant, 0.0)
    }

    @Test
    fun aOnePixelShiftIsToleratedButCountedAsStrict() {
        val d = ParityDiff.compare(box(40, 40, 2), box(40, 40, 2, dx = 1), 40, 40)
        assertTrue("strict sees the shift: ${d.strict}", d.strict > 0.0)
        assertEquals(0.0, d.tolerant, 0.0)
    }

    @Test
    fun aMissingOrRecolouredShapeDiffers() {
        val gone = ParityDiff.compare(box(40, 40, 2), box(40, 40, 2, color = Color.rgb(20, 20, 24)), 40, 40)
        // The 20x20 box is a quarter of the image; only its 1 px rim is forgiven as a shift.
        assertTrue("tolerant ${gone.tolerant}", gone.tolerant > 0.15)
        val red = ParityDiff.compare(box(40, 40, 2), box(40, 40, 2, color = Color.RED), 40, 40)
        assertTrue("tolerant ${red.tolerant}", red.tolerant > 0.15)
    }

    @Test
    fun aRecolouredBackgroundDiffers() {
        // pixelmatch compares its squared YIQ distance with 0.1²: black against dark grey is a difference.
        val black = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        val grey = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(64, 64, 64)) }
        val d = ParityDiff.compare(black, grey, 20, 20)
        assertEquals(1.0, d.strict, 0.0)
        assertEquals(1.0, d.tolerant, 0.0)
        // A step pixelmatch calls the same stays the same.
        val near = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(8, 8, 8)) }
        assertEquals(0.0, ParityDiff.compare(black, near, 20, 20).strict, 0.0)
    }

    @Test
    fun masksLeaveTheirRegionOut() {
        val d = ParityDiff.compare(box(40, 40, 2), box(40, 40, 2, color = Color.RED), 40, 40, listOf(android.graphics.Rect(5, 5, 35, 35)))
        assertEquals(0.0, d.tolerant, 0.0)
    }

    @Test
    fun aMaskedStripNeverExcusesAnUnmaskedRegion() {
        // 18 x 16: HA all grey; Vitro's first two columns red. The last two columns are masked. Vitro's square shifted
        // two px right would match HA's, but it reaches into the mask: it may not excuse the red.
        val w = 18
        val h = 16
        val grey = Color.rgb(128, 128, 128)
        val a = IntArray(w * h) { grey }
        val b = IntArray(w * h) { i -> if (i % w < 2) Color.RED else grey }
        val (unmasked, _) = ParityDiff.worstRegion(a, b, w, h)
        val (masked, _) = ParityDiff.worstRegion(a, b, w, h, listOf(android.graphics.Rect(16, 0, 18, 16)))
        assertTrue("the red still counts: $masked", masked > 0.0)
        assertEquals("unmasked, the shift excuses it", 0.0, unmasked, 0.0)
    }

    @Test
    fun cropOutsideTheRenderIsFilledNotStretched() {
        val b = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val c = ParityDiff.crop(b, 5, 5, 10, 10)
        assertEquals(Color.BLUE, c.getPixel(0, 0))
        assertEquals(Color.MAGENTA, c.getPixel(9, 9))
    }

    @Test
    fun aCasesOwnThemeIsItsThemeVarsOverItsNamedTheme() {
        // #3438: capture.mjs has the fake HA serve the case's own theme (lib/batches.mjs caseTheme); the host render adds
        // the same one to the shared themes, and the case's view names it.
        val shared = JSONObject("""{"themes": {"Glass": {"primary-color": "red", "ha-section-grid-row-gap": "4px"}}, "default_theme": "default"}""")
        val vars = JSONObject("""{"ha-section-grid-row-height": "64px", "ha-section-grid-row-gap": "12px"}""")
        val plain = case("c")
        assertTrue("no theme of its own: the shared themes as they are", plain.themesFor(shared) === shared)
        assertFalse(plain.dashboardJson(File(".")).getJSONArray("views").getJSONObject(0).has("theme"))
        val own = plain.copy(themeVars = vars)
        val themes = own.themesFor(shared)
        assertEquals("""{"ha-section-grid-row-height":"64px","ha-section-grid-row-gap":"12px"}""", themes.getJSONObject("themes").getJSONObject("Parity case c").toString())
        assertEquals("default", themes.getString("default_theme"))
        assertFalse("the shared themes are a copy", shared.getJSONObject("themes").has("Parity case c"))
        assertEquals("Parity case c", own.dashboardJson(File(".")).getJSONArray("views").getJSONObject(0).getString("theme"))
        // Over a named theme's variables: the case's win, the rest stay.
        val over = own.copy(theme = "Glass").themesFor(shared).getJSONObject("themes").getJSONObject("Parity case c")
        assertEquals("red", over.getString("primary-color"))
        assertEquals("12px", over.getString("ha-section-grid-row-gap"))
        assertEquals("Parity case c", own.copy(theme = "Glass").viewTheme)
        assertEquals("Glass", plain.copy(theme = "Glass").viewTheme)
    }

    // ---- verdicts and the baseline ----

    private val frame = ParityFrame("s1", "S1", 960, 480, 1.5f, "w960dp-h480dp-land-hdpi")

    private fun case(id: String = "c") = ParityCase(id, id, JSONObject().put("type", "tile"), null, null, null, true, null, 1, Threshold(), emptyList())

    private val slot = CssRect(0.0, 0.0, 100.0, 50.0)

    private fun measure(pixel: Double = 0.0, bounds: Double = 0.0, ha: Int = 1, vitro: Int = 1) = ParityMeasure(
        PixelDiff(pixel, pixel, 0.0, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)), bounds,
        List(ha) { slot }, List(vitro) { slot }, emptyList(),
    )

    private fun result(status: ParityStatus, m: ParityMeasure?, c: ParityCase = case()) =
        ParityResult("committed", frame, c, status, m, emptyList(), emptyList(), null)

    private fun entry(pixel: Double, bounds: Any, reason: String? = null) = JSONObject().put("pixel", pixel).put("bounds", bounds)
        .put("font", 0).put("missingText", 0).apply { reason?.let { put("reason", it) } }

    @Test
    fun theHostJudgesStructureNeverPixels() {
        // How a card looks is the device run's to judge: on the host, a picture that differs everywhere isn't a failure.
        assertTrue(measure(pixel = 0.9).over(Threshold()).isEmpty())
        assertTrue(ParityBaseline.worseThan(entry(0.0, 0), measure(pixel = 0.9)).isEmpty())
        assertTrue(measure(bounds = 3.5).over(Threshold()).isNotEmpty())
        assertTrue(runCatching { Threshold.parse(JSONObject().put("pixel", 0.05)) }.isFailure)
    }

    @Test
    fun theHostBoundsLimitIsThreeCssPxInclusive() {
        // 3 CSS px (#3086): a Chromium reference's per-line rounding drifts a long dialog past 2. Up to 3 passes, past
        // it fails; the device run keeps its own limits.
        assertEquals(3.0, Threshold().bounds, 0.0)
        assertTrue(measure(bounds = 2.5).over(Threshold()).isEmpty())
        assertTrue(measure(bounds = 3.0).over(Threshold()).isEmpty())
        assertEquals(listOf("bounds Δ3.1 px > 3.0"), measure(bounds = 3.1).over(Threshold()))
        assertEquals(3.0, Threshold.parse(JSONObject()).bounds, 0.0)
    }

    @Test
    fun cornersOnlyOneSideSaysAreAStructuralFailure() {
        val pill = slot.copy(corners = List(4) { 18.0 })
        fun over(ha: List<CssRect>, vitro: List<CssRect>) = measure().copy(haSlots = ha, vitroSlots = vitro).over(Threshold())
        assertEquals("cards, whose corners nobody says", emptyList<String>(), over(listOf(slot, slot), listOf(slot, slot)))
        assertEquals(emptyList<String>(), over(listOf(slot, pill), listOf(slot, pill)))
        // A reference captured from a release where the reader no longer finds the badge's element.
        assertEquals(listOf("only Vitro says the corners of 1 slot(s): the page's reader didn't find HA's"), over(listOf(slot, slot), listOf(slot, pill)))
        assertEquals(listOf("only HA says the corners of 1 slot(s)"), over(listOf(slot, pill), listOf(slot, slot)))
    }

    @Test
    fun aDifferentNumberOfCardsIsAStructuralFailure() {
        assertTrue(measure(ha = 3, vitro = 3).over(Threshold()).isEmpty())
        val over = measure(ha = 3, vitro = 4).over(Threshold())
        assertTrue(over.toString(), over.any { "card slot" in it })
    }

    @Test
    fun anUnmeasuredCaseKeepsItsBaselineEntry() {
        val f = File.createTempFile("baseline", ".json")
        f.writeText(JSONObject().put("s1/c", entry(0.5, 3, "known")).toString())
        ParityBaseline(f).write(listOf(result(ParityStatus.ERROR, null), result(ParityStatus.MATCH, measure(), case("other"))))
        val kept = JSONObject(f.readText()).getJSONObject("s1/c")
        assertEquals("known", kept.getString("reason"))
        assertEquals(0.5, kept.getDouble("pixel"), 0.0)
    }

    @Test
    fun aMissingCardStaysKnownDriftAcrossABaselineRoundTrip() {
        val f = File.createTempFile("baseline", ".json")
        val gone = measure(pixel = 0.5, bounds = Double.POSITIVE_INFINITY)
        ParityBaseline(f).write(listOf(result(ParityStatus.REGRESSION, gone)))
        assertEquals(ParityBaseline.UNBOUNDED, JSONObject(f.readText()).getJSONObject("s1/c").getString("bounds"))
        assertTrue(ParityBaseline(f).worse("s1/c", gone).isEmpty())
        // Older files wrote 1e9 for the same thing.
        f.writeText(JSONObject().put("s1/c", entry(0.5, 1e9)).toString())
        assertTrue(ParityBaseline(f).worse("s1/c", gone).isEmpty())
        // A finite baseline still catches a card that disappears.
        f.writeText(JSONObject().put("s1/c", entry(0.5, 3)).toString())
        assertTrue(ParityBaseline(f).worse("s1/c", gone).isNotEmpty())
    }

    @Test
    fun anOpenBugIsReportedNotFailedAndFailsOnceItMatches() {
        val f = File.createTempFile("open", ".json")
        f.writeText(JSONObject().put("s1/c", JSONObject().put("owner", "#928").put("issue", "#927").put("bounds", 6.0).put("reason", "the brightness bar is a row too tall")).toString())
        val open = ParityOpen(f)
        assertEquals(null, open.judge("s1/other", listOf("bounds Δ6.0 px > 3.0"), false))
        val (still, why) = open.judge("s1/c", listOf("bounds Δ6.0 px > 3.0"), false)!!
        assertEquals(ParityStatus.OPEN, still)
        assertTrue(why.toString(), why.any { "#928" in it && "too tall" in it })
        assertTrue(fatalResults(listOf(result(still, measure(bounds = 6.0))), acceptDrift = false).isEmpty())
        // Fixed: the entry must go, so the case guards the fix from then on.
        assertEquals(ParityStatus.ERROR, open.judge("s1/c", emptyList(), false)!!.first)
        // An open bug is never drift as well.
        assertEquals(ParityStatus.ERROR, open.judge("s1/c", listOf("bounds Δ6.0 px > 3.0"), true)!!.first)
        // On a case HA's frontend draws, nothing checks the bug: an error, never an ordinary match.
        assertEquals(null, open.judgeFrontend("s1/other"))
        val (frontend, frontendWhy) = open.judgeFrontend("s1/c")!!
        assertEquals(ParityStatus.ERROR, frontend)
        assertTrue(frontendWhy.toString(), frontendWhy.any { "frontend" in it && "#928" in it })
        assertEquals(listOf("c"), fatalResults(listOf(result(frontend, null)), acceptDrift = true).map { it.case.id })
    }

    @Test
    fun aBaselineUpdateNeverRecordsAnOpenBugAsDrift() {
        val f = File.createTempFile("baseline", ".json")
        f.writeText("{}")
        ParityBaseline(f).write(listOf(result(ParityStatus.OPEN, measure(bounds = 6.0))))
        assertFalse(JSONObject(f.readText()).has("s1/c"))
    }

    @Test
    fun anOpenEntryNamesItsOwnerPr() {
        val f = File.createTempFile("open", ".json")
        f.writeText(JSONObject().put("s1/c", JSONObject().put("owner", "someone").put("issue", "#1").put("pixel", 0.1).put("reason", "x")).toString())
        assertTrue(runCatching { ParityOpen(f).judge("s1/c", listOf("x"), false) }.isFailure)
    }

    @Test
    fun anOpenEntryLinksItsIssue() {
        // A known difference is a tracked issue, never only a note (#799's 11-26 run noted one that nothing tracked).
        val f = File.createTempFile("open", ".json")
        f.writeText(JSONObject().put("s1/c", JSONObject().put("owner", "#799").put("pixel", 0.1).put("reason", "x")).toString())
        assertTrue(runCatching { ParityOpen(f).judge("s1/c", listOf("x"), false) }.isFailure)
    }

    @Test
    fun anOpenCaseThatGetsWorseIsARegression() {
        // An open bug can't hide a new one in the same card: the entry's measures are what it was when written.
        val f = File.createTempFile("open", ".json")
        f.writeText(JSONObject().put("s1/c", JSONObject().put("owner", "#799").put("issue", "#1").put("bounds", 4.0)
            .put("font", 0.0).put("missingText", 0).put("reason", "the badge row is taller")).toString())
        val open = ParityOpen(f)
        assertEquals(ParityStatus.OPEN, open.judge("s1/c", listOf("bounds Δ4.5 px > 3.0"), false, measure(bounds = 4.5))!!.first)
        val (worse, why) = open.judge("s1/c", listOf("bounds Δ12.0 px > 3.0"), false, measure(bounds = 12.0))!!
        assertEquals(ParityStatus.REGRESSION, worse)
        assertTrue(why.toString(), why.any { "open.json" in it })
    }

    @Test
    fun everyCommittedOpenEntryLinksAnIssue() {
        val open = ParityOpen(File(ParityFiles.committed, "open.json"))
        val bad = open.keys.filter { runCatching { open.entry(it) }.isFailure }
        assertTrue("open.json entries without an owner PR or an issue: $bad", bad.isEmpty())
    }

    @Test
    fun aBaselineUpdateCannotRecordAPlacementFailure() {
        val moved = TextCheck("Room", 14.0, 14.0, 0.0, 0.0, anchorDx = 12.0)
        val m = measure().copy(texts = listOf(moved))
        val regression = result(ParityStatus.REGRESSION, m)
        assertEquals(listOf(regression), fatalResults(listOf(regression), acceptDrift = true))

        val root = java.nio.file.Files.createTempDirectory("placement").toFile()
        try {
            val first = File(root, "first.json").apply { writeText("{}") }
            val second = File(root, "second.json")
            val drift = ParityBaseline(first) to listOf(result(ParityStatus.REGRESSION, measure(bounds = 12.0)))
            ParityBaseline.writeStaged(listOf(drift, ParityBaseline(second) to listOf(regression)))
            assertEquals("{}", first.readText())
            assertFalse(second.exists())

            ParityBaseline.writeStaged(listOf(drift))
            assertEquals(12.0, ParityBaseline(first).entry("s1/c")!!.getDouble("bounds"), 0.0)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aBaselineUpdateStillFailsOnErrorsAndMissingReferences() {
        val results = listOf(
            result(ParityStatus.REGRESSION, measure(bounds = 5.0)),
            result(ParityStatus.ERROR, null, case("e")),
            result(ParityStatus.NO_REFERENCE, null, case("n")),
            result(ParityStatus.MATCH, measure(), case("m")),
        )
        assertEquals(listOf("c", "e", "n"), fatalResults(results, acceptDrift = false).map { it.case.id })
        assertEquals(listOf("e", "n"), fatalResults(results, acceptDrift = true).map { it.case.id })
    }

    @Test
    fun textCutByAnEllipsisIsTold() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        fun tv(width: Int) = android.widget.TextView(activity).apply {
            text = "Kitchen Blind Position"
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            textSize = 14f
            measure(android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
            layout(0, 0, width, measuredHeight)
        }
        val narrow = tv(80)
        assertTrue("the end is cut", ParityViews.elided(narrow, 0, narrow.text.length))
        assertTrue("its first word isn't", !ParityViews.elided(narrow, 0, 3))
        val wide = tv(2000)
        assertTrue(!ParityViews.elided(wide, 0, wide.text.length))
    }

    /**
     * A one-line TextView that scrolls horizontally (button-card's names, centered) lays its text out on a line a
     * million px wide and scrolls itself to where its gravity puts it: the text is where the view draws it, its own
     * scroll taken off, not half that line to the right of its slot (all ten census button-card names went missing so).
     */
    @Test
    fun aCenteredScrollingTextIsWhereItsViewDrawsIt() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val root = android.widget.FrameLayout(activity)
        val tv = android.widget.TextView(activity).apply {
            text = "Washer: Washing"
            textSize = 14f
            maxLines = 1
            setHorizontallyScrolling(true)
            gravity = android.view.Gravity.CENTER_HORIZONTAL
        }
        root.addView(tv, android.widget.FrameLayout.LayoutParams(500, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root, android.view.ViewGroup.LayoutParams(500, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val left = tv.layout.getPrimaryHorizontal(0)
        assertTrue("the view scrolls its wide line back (scrollX ${tv.scrollX})", tv.scrollX > 1000)
        assertTrue("its own top-left alone puts the text past the slot", ParityViews.offsetIn(root, tv).first + left > 500)
        val x = ParityViews.contentOrigin(root, tv).first + left
        val w = tv.paint.measureText(tv.text.toString())
        assertEquals("centered in its 500 px", (500 - w) / 2, x, 1.5f)
    }

    @Test
    fun aTextDrawnOnACanvasCountsWhenItsViewDescribesIt() {
        // A dial's "Off" lives in its content description: present, with no size or position to compare.
        val described = TextCheck("Off", 36.0, null, null, null, described = true)
        val missing = TextCheck("17.5 °C", 16.0, null, null, null)
        val pixels = PixelDiff(0.0, 0.0, 0.0, android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888))
        val m = ParityMeasure(pixels, 0.0, emptyList(), emptyList(), listOf(described, missing))
        assertEquals(listOf("17.5 °C"), m.missingTexts)
        assertEquals(0.0, m.fontDelta, 0.0)
    }

    @Test
    fun textOnlyVitroShowsFailsTheCaseUnlessAKnownEntryRecordsIt() {
        // #1814: the device run's `text-extra`, on the host. "12 ms" where HA shows "12": no HA text is missing.
        val pixels = PixelDiff(0.0, 0.0, 0.0, android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888))
        val twelve = TextCheck("12", 28.0, 28.0, 0.0, 0.0)
        val m = ParityMeasure(pixels, 0.0, emptyList(), emptyList(), listOf(twelve), extraTexts = listOf("ms"))
        assertEquals(emptyList<String>(), m.missingTexts)
        assertEquals(listOf("1 Vitro text(s) HA doesn't show: “ms”"), m.over(Threshold()))
        assertEquals("a case's threshold can allow it", emptyList<String>(), m.over(Threshold(extraText = 1)))
        assertEquals("a known entry without it doesn't hide it", listOf("1 extra Vitro texts > baseline 0"),
            ParityBaseline.worseThan(JSONObject().put("bounds", 0).put("font", 0).put("missingText", 0), m))
        assertEquals(emptyList<String>(), ParityBaseline.worseThan(JSONObject().put("bounds", 0).put("font", 0).put("missingText", 0).put("extraText", 1), m))
        assertEquals("and none is none", emptyList<String>(), m.copy(extraTexts = emptyList()).over(Threshold()))
    }

    @Test
    fun aTextHaCutsItselfIsNotChargedToVitro() {
        val slot = CssRect(0.0, 0.0, 246.0, 120.0)
        fun t(w: Double, clipped: Boolean? = null) = RefText(0, "Entryway Ceiling Light", CssRect(56.0, 17.0, w, 16.0), 14.0, 500, "none", clipped)
        assertTrue("runs past HA's card", ParityCompare.haCuts(t(282.0), slot))
        assertTrue("fits HA's card", !ParityCompare.haCuts(t(140.0), slot))
        assertTrue("the capture's own flag wins", ParityCompare.haCuts(t(140.0, clipped = true), slot))
        assertTrue(!ParityCompare.haCuts(t(282.0, clipped = false), slot))
    }

    @Test
    fun savedRecorderTargetsDecideTheInitialPanelRoute() {
        val root = ParityFiles.committed
        val mirror = ParityFrame.load().first { it.id == "mirror" }
        fun route(path: String, key: String, picked: JSONObject) = ParityRoute.of(ParityCase.parse("p",
            JSONObject().put("panel", path).put("route", "native").put("recorder", JSONObject().put(key, picked))), root, mirror)?.first
        val week = "/logbook?start_date=2026-12-01&end_date=2026-12-08"
        assertEquals(ParityRoute.NATIVE, route(week, "logbookPickedValue", JSONObject().put("entity_id", "light.desk")))
        assertEquals(ParityRoute.FRONTEND, route("/history", "historyPickedValue", JSONObject().put("area_id", "kitchen")))
        assertEquals(ParityRoute.NATIVE, route("/history?entity_id=light.desk", "historyPickedValue", JSONObject().put("area_id", "kitchen")))
    }

    @Test
    fun energyUsesItsGeneratorToDecideTheRoute() {
        val root = ParityFiles.committed
        val panels = java.io.File(root, "corpus").listFiles()!!.filter { it.name.startsWith("energy-panel-") && it.extension == "json" }
        for (file in panels) {
            val panel = ParityCase.parse(file.nameWithoutExtension, JSONObject(file.readText()))
            assertEquals(file.name, panel.route, ParityRoute.of(panel, root)?.first)
        }
        val id = "energy-panel-grid-wide"
        val raw = JSONObject(java.io.File(root, "corpus/$id.json").readText())
        val case = ParityCase.parse(id, raw)
        assertEquals(ParityRoute.NATIVE, ParityRoute.of(case, root)?.first)
        for (release in listOf("2026.10", "2026.11", "2026.12")) {
            val expected = if (release == "2026.12") ParityRoute.NATIVE else ParityRoute.FRONTEND
            val pinned = ParityCase.parse(id, raw.put("ha", release))
            assertEquals(release, expected, ParityRoute.of(pinned, root)?.first)
        }
        assertEquals(ParityRoute.NATIVE, ParityRoute.of(case.copy(panel = "/energy"), root)?.first)
        assertEquals(ParityRoute.FRONTEND, ParityRoute.of(case.copy(frontendFixture = JSONObject()), root)?.first)
    }

    /** A `panel` case (#1736): a page of HA's frontend by its URL, which Vitro hands to HA's frontend for now. */
    @Test
    fun aPanelCaseIsRoutedWhereVitroDrawsIt() {
        val root = ParityFiles.committed
        val ok = ParityCase.parse("p", JSONObject().put("panel", "/history?entity_id=sensor.a").put("route", "frontend"))
        assertEquals("/history?entity_id=sensor.a", ok.panel)
        // Native where Vitro draws it, entity targets: HA's narrow layout (the Mirror, 720 px) and its wide one beside
        // the sources pane (the S1, 960 px; no frame: the widest).
        val mirror = ParityFrame.load().first { it.id == "mirror" }
        val s1 = ParityFrame.load().first { it.id == "s1" }
        assertEquals(ParityRoute.NATIVE, ParityRoute.of(ok, root, mirror)?.first)
        assertEquals(ParityRoute.NATIVE, ParityRoute.of(ok, root, s1)?.first)
        assertEquals(ParityRoute.NATIVE, ParityRoute.of(ok, root)?.first)
        // HA's frontend for what it doesn't draw: a device target, with why.
        val device = ParityCase.parse("d", JSONObject().put("panel", "/history?device_id=d1").put("route", "frontend"))
        assertEquals(ParityRoute.FRONTEND, ParityRoute.of(device, root, s1)?.first)
        assertTrue(ParityRoute.of(device, root, s1)?.second.orEmpty().contains("history panel"))
        val narrowOnly = ParityCase.parse("n", JSONObject().put("panel", "/history?entity_id=sensor.a").put("route", "native").put("frames", org.json.JSONArray().put("mirror")))
        assertEquals("by its narrowest frame", ParityRoute.NATIVE, ParityRoute.of(narrowOnly, root)?.first)
        fun refused(o: JSONObject) = runCatching { ParityCase.parse("p", o) }.isFailure
        assertTrue("a path on HA", refused(JSONObject().put("panel", "history").put("route", "frontend")))
        assertTrue("native or HA's frontend, never an island", refused(JSONObject().put("panel", "/history").put("route", "island")))
        assertTrue("a page of its own", refused(JSONObject().put("panel", "/history").put("route", "frontend").put("card", JSONObject().put("type", "tile"))))
        assertTrue("compared as HA draws it", refused(JSONObject().put("panel", "/history").put("route", "frontend").put("compare", "route")))
        assertTrue("no dashboard to build", runCatching { ok.dashboardJson(root) }.isFailure)
    }

    @Test
    fun aCaseWithAMistypedFrameIsCaught() {
        val ids = setOf("s1", "tablet", "mirror")
        assertEquals(listOf("sl"), ParityCase.parse("x", JSONObject().put("frames", org.json.JSONArray().put("sl").put("tablet"))).unknownFrames(ids))
        assertTrue(ParityCase.parse("x", JSONObject()).unknownFrames(ids).isEmpty())
    }

    @Test
    fun themeVarsValidationMatchesBatchesJs() {
        // #3466 review: absent theme_vars is valid, while a present non-object (such as []), non-string value, empty
        // object or key starting with `--` must be rejected just as batches.mjs does.
        val card = JSONObject().put("type", "tile").put("entity", "sensor.a")
        assertEquals(null, ParityCase.parse("plain", JSONObject().put("card", card)).themeVars)
        assertEquals(
            "64px",
            ParityCase.parse("ok", JSONObject().put("card", card).put("theme_vars", JSONObject().put("ha-section-grid-row-height", "64px")))
                .themeVars?.getString("ha-section-grid-row-height"),
        )
        fun refused(o: JSONObject) = runCatching { ParityCase.parse("bad", o) }.isFailure
        assertTrue("array", refused(JSONObject().put("card", card).put("theme_vars", org.json.JSONArray())))
        assertTrue("string", refused(JSONObject().put("card", card).put("theme_vars", "red")))
        assertTrue("empty object", refused(JSONObject().put("card", card).put("theme_vars", JSONObject())))
        assertTrue("leading --", refused(JSONObject().put("card", card).put("theme_vars", JSONObject().put("--primary-color", "red"))))
        assertTrue("non-string value", refused(JSONObject().put("card", card).put("theme_vars", JSONObject().put("primary-color", 42))))
        assertTrue("boolean value", refused(JSONObject().put("card", card).put("theme_vars", JSONObject().put("primary-color", true))))
        val viewCase = ParityCase.parse(
            "wide",
            JSONObject()
                .put("view_config", JSONObject().put("type", "sections").put("sections", org.json.JSONArray()))
                .put("theme_vars", JSONObject().put("ha-view-sections-column-min-width", "150px")),
        )
        assertEquals("150px", viewCase.themeVars?.getString("ha-view-sections-column-min-width"))
        assertEquals("Parity case wide", viewCase.dashboardJson(File(".")).getJSONArray("views").getJSONObject(0).getString("theme"))
        assertTrue("panel case", refused(JSONObject().put("panel", "/history").put("theme_vars", JSONObject().put("primary-color", "red"))))
    }

    @Test
    fun anUnknownCaseOrFrameIsRejected() {
        assertTrue(ParityFiles.unknownSelections(setOf("clock"), setOf("clock", "tile-light"), setOf("s1"), setOf("s1", "tablet")).isEmpty())
        assertTrue(ParityFiles.unknownSelections(null, setOf("clock"), null, setOf("s1")).isEmpty())
        assertEquals(1, ParityFiles.unknownSelections(setOf("clokc"), setOf("clock"), null, setOf("s1")).size)
        assertEquals(1, ParityFiles.unknownSelections(null, setOf("clock"), setOf("s2"), setOf("s1")).size)
    }

    @Test
    fun caseInsensitiveSearchKeepsIndicesInTheOriginalText() {
        // "İ".lowercase() is two chars: a folded copy would shift every index after it.
        assertEquals(1, ParityCompare.indexOfFolded("İX", "x"))
        assertEquals(3, ParityCompare.indexOfFolded("İ  Open", "open"))
        assertEquals(-1, ParityCompare.indexOfFolded("İX", "y"))
        assertEquals(5, ParityCompare.indexOfFolded("open open", "OPEN", 1))
    }

    @Test
    fun anAvatarInitialIsNotFoundInsideATime() {
        // The logbook's user avatar "A" next to "9:48:00 AM": only a standalone "A" is the avatar.
        assertTrue(ParityCompare.standalone("A") && ParityCompare.standalone("12") && !ParityCompare.standalone("On ·"))
        assertEquals(-1, ParityCompare.indexOfFolded("9:48:00 AM", "A", whole = true))
        assertEquals(11, ParityCompare.indexOfFolded("9:48:00 AM A", "a", whole = true))
        assertEquals(8, ParityCompare.indexOfFolded("9:48:00 AM", "A"))
    }

    @Test
    fun aPlayingSpeakerAdvancesFromItsLastPositionUpdate() {
        // The fixture's speaker reported 92 s of 245 a minute before the pinned instant: Vitro shows 152 s, as HA does.
        val ref = JSONObject(File(ParityFiles.committed, "refs/s1/media-control-playing.json").readText())
        val st = ref.getJSONObject("states").getJSONObject("media_player.living_room_speaker")
        val a = st.getJSONObject("a")
        val attrs = a.keys().asSequence().associateWith { k -> a.get(k).takeIf { it != JSONObject.NULL } }
        val state = dev.glassworks.engine.vitro.data.EntityState("media_player.living_room_speaker", st.getString("s"), attrs)
        val f = dev.glassworks.engine.vitro.cards.mediaProgressFraction(state, ref.getLong("now"))
        assertEquals(152.0 / 245.0, f!!.toDouble(), 1e-4)
    }

    @Test
    fun aKnownCardCountMismatchIsAcceptedButAChangedOneIsNot() {
        val f = File.createTempFile("baseline", ".json")
        val extra = measure(pixel = 0.5, ha = 3, vitro = 4)
        ParityBaseline(f).write(listOf(result(ParityStatus.REGRESSION, extra)))
        assertEquals(1, JSONObject(f.readText()).getJSONObject("s1/c").getInt("slotDelta"))
        assertTrue(ParityBaseline(f).worse("s1/c", extra).isEmpty())
        assertTrue(ParityBaseline(f).worse("s1/c", measure(pixel = 0.5, ha = 3, vitro = 5)).isNotEmpty())
        // An entry without a mismatch rejects a new one, even when nothing else moved.
        f.writeText(JSONObject().put("s1/c", entry(0.5, 0)).toString())
        assertTrue(ParityBaseline(f).worse("s1/c", extra).isNotEmpty())
        assertTrue(ParityBaseline(f).worse("s1/c", measure(pixel = 0.5, ha = 3, vitro = 3)).isEmpty())
    }

    @Test
    fun aCasesButtonCardTemplatesSitAtTheTopOfItsDashboard() {
        val root = java.nio.file.Files.createTempDirectory("parity").toFile()
        val card = JSONObject().put("type", "custom:button-card").put("template", "row").put("entity", "sensor.x")
        val templates = JSONObject().put("row", JSONObject().put("show_icon", false).put("color_type", "card"))
        val with = ParityCase.parse("t", JSONObject().put("card", card).put("button_card_templates", templates))
        assertEquals(templates.toString(), with.dashboardJson(root).getJSONObject("button_card_templates").toString())
        // Vitro merges them when it parses the dashboard: the card is drawn natively. Without them its template is
        // missing, and it goes to an island, where button-card shows its error as in HA.
        assertEquals(ParityRoute.NATIVE, ParityRoute.of(with, root)!!.first)
        val without = ParityCase.parse("t", JSONObject().put("card", card))
        assertFalse(without.dashboardJson(root).has("button_card_templates"))
        assertEquals(ParityRoute.ISLAND, ParityRoute.of(without, root)!!.first)
    }

    @Test
    fun aCaseReadsAKeyLeftEmptyAsAPanelDoes() {
        // #1866: `name:` is JSON null, which Android's org.json reads as the text "null" and the host JVM's org.json:json
        // as left out. The harness runs under Robolectric, whose sandbox gives Vitro Android's org.json, so a case's
        // null reaches the cards as on a panel (as the sweep's null cases need). Read the host's way, every one would
        // pass whatever Vitro does with it: this pins that, should the harness or its dependencies ever change it.
        val root = java.nio.file.Files.createTempDirectory("parity").toFile()
        val row = JSONObject().put("entity", "light.x").put("name", JSONObject.NULL)
        val card = JSONObject().put("type", "entities").put("title", JSONObject.NULL).put("entities", org.json.JSONArray().put(row))
        val dash = ParityCase.parse("t", JSONObject(JSONObject().put("card", card).toString())).dashboardJson(root)
        val read = dash.getJSONArray("views").getJSONObject(0).getJSONArray("sections").getJSONObject(0)
            .getJSONArray("cards").getJSONObject(0)
        assertEquals("null", read.optString("title"))
        assertEquals("null", read.optString("title", "fallback"))
        assertEquals("null", read.getJSONArray("entities").getJSONObject(0).optString("name"))
        assertEquals("a key it has", "light.x", read.getJSONArray("entities").getJSONObject(0).optString("entity"))
        assertEquals("a key it lacks", "fallback", read.optString("icon", "fallback"))
        // and the views a case gives whole, too
        val view = JSONObject().put("type", "panel")
            .put("cards", org.json.JSONArray().put(JSONObject().put("type", "tile").put("name", JSONObject.NULL)))
        val v = ParityCase.parse("v", JSONObject().put("view_config", view)).dashboardJson(root).getJSONArray("views").getJSONObject(0)
        assertEquals("null", v.getJSONArray("cards").getJSONObject(0).optString("name"))
    }

    @Test
    fun theReferencesDisplayDataReachesTheCardsAndIsDroppedAfter() {
        org.robolectric.RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val root = java.nio.file.Files.createTempDirectory("parity").toFile()
        val tile = ParityCase.parse("t", JSONObject().put("card", JSONObject().put("type", "tile").put("entity", "sensor.fridge")))
        val state = JSONObject().put("sensor.fridge", JSONObject().put("s", "1.11111111")
            .put("a", JSONObject().put("friendly_name", "Fridge").put("unit_of_measurement", "°C").put("device_class", "temperature")))
        fun ref(display: JSONObject?) = ParityReference(File(root, "none.png"), JSONObject().put("now", 0L).put("states", state)
            .apply { display?.let { put("display", it) } })
        fun shown(r: ParityReference) = ParityRenderer(activity, frame, root, null).render(tile, r).texts(0).joinToString(" | ") { it.normalized }
        val display = JSONObject()
            .put("entities", org.json.JSONArray().put(JSONObject().put("ei", "sensor.fridge").put("pl", "demo").put("dp", 1)))
            .put("requested", JSONObject().put("domains", org.json.JSONArray().put("sensor")).put("platforms", org.json.JSONArray()))
        // Without the registry Vitro shows the raw state; with it, HA's display precision.
        assertTrue(shown(ref(null)), "1.11111111" in shown(ref(null)))
        assertTrue(shown(ref(display)), "1.1 °C" in shown(ref(display)) && "1.11" !in shown(ref(display)))
        // HaDisplay is process-wide: nothing of the case is left for the next one.
        assertTrue(dev.glassworks.engine.vitro.data.HaDisplay.registry.isEmpty())
    }

    @Test
    fun aPictureLoadAnEarlierTestLeftBehindDoesntHoldUpARender() {
        // An earlier test's load whose answer Robolectric dropped with that test's looper: the shared count stays one up.
        val count = dev.glassworks.engine.vitro.ui.VitroCardContext.pendingImageLoads
        val landing = ParityRenderer.landingMs
        ParityRenderer.landingMs = 3_000
        count.incrementAndGet()
        try {
            // The first render waits the landing time for it, then counts it lost; the next doesn't wait again.
            val t1 = System.nanoTime()
            tileRender()
            assertTrue("the first render waited for it to land", (System.nanoTime() - t1) / 1_000_000 >= 3_000)
            assertEquals(count.get(), ParityRenderer.lostImageLoads)
            val t0 = System.nanoTime()
            tileRender()
            assertTrue("a lost load is waited for once", (System.nanoTime() - t0) / 1_000_000 < 3_000)
        } finally {
            count.decrementAndGet()
            ParityRenderer.landingMs = landing
        }
    }

    @Test
    fun aPictureLoadStillInFlightWhenARenderStartsLandsBeforeItsFloorIsTaken() {
        // A load an earlier case started, still on the image pool: it lands through this render's main looper. The floor
        // is taken after it lands, so its count-down can't stand in for one of this render's own pictures.
        val count = dev.glassworks.engine.vitro.ui.VitroCardContext.pendingImageLoads
        // Loads earlier tests in this process left that will never land: the floor this test expects back.
        tileRender()
        val lost = ParityRenderer.lostImageLoads
        count.incrementAndGet()
        val landed = java.util.concurrent.atomic.AtomicBoolean(false)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val pool = Thread { Thread.sleep(400); main.post { if (landed.compareAndSet(false, true)) count.decrementAndGet() } }.apply { start() }
        try {
            val t0 = System.nanoTime()
            tileRender()
            assertTrue("the render waited for the load to land", (System.nanoTime() - t0) / 1_000_000 >= 400)
            assertEquals("nothing more counted lost", lost, ParityRenderer.lostImageLoads)
        } finally {
            // A render that threw before the load landed: its answer would be dropped with this test's looper.
            pool.join()
            if (landed.compareAndSet(false, true)) count.decrementAndGet()
        }
    }

    @Test
    fun aSettleThatGivesUpNamesThePictureItWaitedForWithoutItsToken() {
        // The CI failures (#2199) timed out in a render's own settle: say which picture, from where, since when.
        val release = java.util.concurrent.CountDownLatch(1)
        val held = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                release.await(60, java.util.concurrent.TimeUnit.SECONDS)
                ex.sendResponseHeaders(404, -1)
                ex.close()
            }
            executor = java.util.concurrent.Executors.newCachedThreadPool()
            start()
        }
        val url = "http://127.0.0.1:${held.address.port}/local/held.png"
        val pending = dev.glassworks.engine.vitro.ui.VitroCardContext.pendingImageLoads.get()
        val named = dev.glassworks.engine.vitro.ui.ImageLoads.size
        val timeout = ParityRenderer.settleTimeoutMs
        ParityRenderer.settleTimeoutMs = 1_500
        try {
            org.robolectric.RuntimeEnvironment.setQualifiers(frame.qualifiers)
            val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
            val root = java.nio.file.Files.createTempDirectory("parity").toFile()
            val picture = ParityCase.parse("held", JSONObject().put("card", JSONObject().put("type", "picture").put("image", "$url?authSig=fixture-signature#frag")))
            val e = org.junit.Assert.assertThrows(IllegalStateException::class.java) { ParityRenderer(activity, frame, root, null).render(picture, null) }
            val message = e.message.orEmpty()
            val age = Regex("image ${Regex.escape(url)} started at [0-9:.]+, (\\d+) ms ago").find(message)?.groupValues?.get(1)
            org.junit.Assert.assertNotNull(message, age)
            assertTrue(message, age!!.toLong() >= 1_500)
            for (secret in listOf("fixture-signature", "authSig", "#frag")) assertFalse("$secret in: $message", secret in message)
        } finally {
            ParityRenderer.settleTimeoutMs = timeout
            // HA answers at last (a 404): the failed load counts out, and its entry goes with it.
            release.countDown()
            dev.glassworks.engine.vitro.awaitImageLoads(pending, timeoutMs = 30_000)
            held.stop(0)
        }
        assertEquals("the load's entry went with its count", named, dev.glassworks.engine.vitro.ui.ImageLoads.size)
    }

    @Test
    fun aDrainThatGivesUpNamesAHeldLoad() {
        // A More Info sheet's drain (A11yWalk) gives up the same way: a load that never ends is named, with its age.
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val renderer = ParityRenderer(activity, frame, java.nio.file.Files.createTempDirectory("parity").toFile(), null)
        val held = dev.glassworks.engine.vitro.ui.ImageLoads.start("image", "http://192.0.2.10:8123/api/camera_proxy/camera.front?token=fixture-token")
        try {
            val e = org.junit.Assert.assertThrows(IllegalStateException::class.java) { renderer.drainPending(android.view.View(activity), 200) }
            val message = e.message.orEmpty()
            val age = Regex("image http://192\\.0\\.2\\.10:8123/api/camera_proxy/camera\\.front started at [0-9:.]+, (\\d+) ms ago").find(message)?.groupValues?.get(1)
            org.junit.Assert.assertNotNull(message, age)
            assertTrue(message, age!!.toLong() >= 200)
            assertFalse(message, "fixture-token" in message)
        } finally {
            dev.glassworks.engine.vitro.ui.ImageLoads.end(held)
        }
    }

    @Test
    fun aFontJobAnEarlierTestLeftBehindDoesntHoldUpARender() {
        // #4889: an earlier test whose WebFonts job posted its result to a dropped Robolectric looper leaves
        // WebFonts.pending up by 1; the next parity render must still settle.
        val count = dev.glassworks.engine.vitro.fonts.WebFonts.pending
        val known = dev.glassworks.engine.vitro.fontJobsLost
        val timeout = ParityRenderer.settleTimeoutMs
        ParityRenderer.settleTimeoutMs = 1_500
        count.incrementAndGet()
        try {
            tileRender()
        } finally {
            ParityRenderer.settleTimeoutMs = timeout
            count.decrementAndGet()
            dev.glassworks.engine.vitro.fontJobsLost = known
        }
    }

    @Test
    fun aFontJobStillInFlightWhenARenderStartsLandsBeforeItsFloorIsTaken() {
        // #4889: a font job still on WebFonts' worker when the next render starts lands before that render takes its
        // floor, rather than racing into the render's display/locale.
        val realFetcher = dev.glassworks.engine.vitro.fonts.WebFonts.fetcher
        val before = dev.glassworks.engine.vitro.fontWorkLeft()
        val cache = java.nio.file.Files.createTempDirectory("parity-fonts-inflight").toFile()
        dev.glassworks.engine.vitro.fonts.WebFonts.reset()
        dev.glassworks.engine.vitro.fonts.WebFonts.fetcher = dev.glassworks.engine.vitro.fonts.WebFonts.Fetcher { _, _, _ ->
            Thread.sleep(300)
            null
        }
        try {
            dev.glassworks.engine.vitro.fonts.WebFonts.configure(
                "http://192.0.2.10:8123",
                listOf(dev.glassworks.engine.vitro.model.LovelaceResource("/local/slow.css", "css")),
                cache,
            )
            dev.glassworks.engine.vitro.fonts.WebFonts.lookup("SlowFace", 400, false)
            val t0 = System.nanoTime()
            tileRender()
            assertTrue("the render waited for the in-flight font job to land", (System.nanoTime() - t0) / 1_000_000 >= 250)
            assertEquals("no in-flight font job left after landing", before, dev.glassworks.engine.vitro.fonts.WebFonts.pending.get())
        } finally {
            dev.glassworks.engine.vitro.fonts.WebFonts.fetcher = realFetcher
            dev.glassworks.engine.vitro.fonts.WebFonts.reset()
            dev.glassworks.engine.vitro.awaitWebFontJobs(before)
            cache.deleteRecursively()
        }
    }

    @Test
    fun aRenderStillFailsWhenItsOwnFontJobDoesNotFinish() {
        // #4889: even with a leftover font count from an earlier test in place, a render's own unfinished font job
        // still times out and reports only its own count.
        val count = dev.glassworks.engine.vitro.fonts.WebFonts.pending
        val known = dev.glassworks.engine.vitro.fontJobsLost
        val release = java.util.concurrent.CountDownLatch(1)
        val realFetcher = dev.glassworks.engine.vitro.fonts.WebFonts.fetcher
        val timeout = ParityRenderer.settleTimeoutMs
        val before = dev.glassworks.engine.vitro.fontWorkLeft()
        ParityRenderer.settleTimeoutMs = 500
        dev.glassworks.engine.vitro.fonts.WebFonts.reset()
        dev.glassworks.engine.vitro.fonts.WebFonts.fetcher = dev.glassworks.engine.vitro.fonts.WebFonts.Fetcher { _, _, _ ->
            release.await(60, java.util.concurrent.TimeUnit.SECONDS)
            null
        }
        count.incrementAndGet()
        try {
            org.robolectric.RuntimeEnvironment.setQualifiers(frame.qualifiers)
            val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
            val root = java.nio.file.Files.createTempDirectory("parity").toFile()
            val fontCase = ParityCase.parse(
                "held-font",
                JSONObject()
                    .put("card", JSONObject().put("type", "tile").put("entity", "sensor.x"))
                    .put("resources", org.json.JSONArray().put(JSONObject().put("type", "css").put("url", "${ParityCase.FIXTURE_PREFIX}fonts/held.css"))),
            )
            val e = org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                ParityRenderer(activity, frame, root, null).render(fontCase, null)
            }
            val message = e.message.orEmpty()
            assertTrue(message, "0 image, 1 font and 0 graph job(s) still pending" in message)
            assertTrue(message, "; fonts: " in message)
        } finally {
            ParityRenderer.settleTimeoutMs = timeout
            dev.glassworks.engine.vitro.fonts.WebFonts.fetcher = realFetcher
            release.countDown()
            dev.glassworks.engine.vitro.fonts.WebFonts.reset()
            dev.glassworks.engine.vitro.awaitWebFontJobs(before + 1)
            count.decrementAndGet()
            dev.glassworks.engine.vitro.fontJobsLost = known
        }
    }

    @Test
    fun aDrainThatGivesUpCountsOnlyItsOwnFontJobs() {
        // A drain without a render first (A11yCorpusRetentionTest) ignores an earlier test's leftover font count, and
        // still fails on a font job started after the renderer was constructed.
        val count = dev.glassworks.engine.vitro.fonts.WebFonts.pending
        val known = dev.glassworks.engine.vitro.fontJobsLost
        count.incrementAndGet()
        try {
            val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
            val renderer = ParityRenderer(activity, frame, java.nio.file.Files.createTempDirectory("parity").toFile(), null)
            renderer.drainPending(android.view.View(activity), 200)
            count.incrementAndGet()
            try {
                val e = org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                    renderer.drainPending(android.view.View(activity), 200)
                }
                val message = e.message.orEmpty()
                assertTrue(message, "0 image, 1 font and 0 graph job(s) still pending" in message)
                assertTrue(message, "; fonts: " in message)
            } finally {
                count.decrementAndGet()
            }
        } finally {
            count.decrementAndGet()
            dev.glassworks.engine.vitro.fontJobsLost = known
        }
    }

    @Test fun aTickDuringCaptureKeepsTheReferenceMinute() {
        org.robolectric.RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val root = java.nio.file.Files.createTempDirectory("parity").toFile()
        val case = ParityCase.parse("clock", JSONObject().put("card", JSONObject().put("type", "clock").put("time_zone", "UTC")))
        val ref = ParityReference(File(root, "none.png"), JSONObject().put("now", 539_900L))
        org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().use { controller ->
            val renderer = ParityRenderer(controller.get(), frame, root, null)
            var checked = false
            renderer.afterLayout = { view ->
                val clock = ParityViews.all(view).filterIsInstance<ClockCardView>().single()
                clock.renderAt(java.util.Date(ref.now))
                val pinned = clock.renderedTime
                // Both instants are 100 ms from a minute. Let the attached card's own tick run.
                org.robolectric.shadows.ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                assertEquals(pinned, clock.renderedTime)
                checked = true
                renderer.afterLayout = null
            }
            VitroClock.freeze(59_900L)
            try {
                renderer.render(case, ref)
                assertTrue(checked)
                assertFalse(VitroClock.isFrozen)
            } finally {
                VitroClock.reset()
            }
        }
    }

    private fun tileRender(): VitroRender {
        org.robolectric.RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val root = java.nio.file.Files.createTempDirectory("parity").toFile()
        val tile = ParityCase.parse("t", JSONObject().put("card", JSONObject().put("type", "tile").put("entity", "sensor.x")))
        return ParityRenderer(activity, frame, root, null).render(tile, null).also { assertTrue(it.slots.isNotEmpty()) }
    }

    @Test
    fun aPageThePanelsHeightIsDrawnToItsBottom() {
        // The activity's window is the panel less Robolectric's status and navigation bars; the kiosk has none.
        org.robolectric.RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val root = java.nio.file.Files.createTempDirectory("parity").toFile()
        File(root, "dashboards").mkdirs()
        val view = JSONObject().put("path", "home").put("type", "sections").put("sections", org.json.JSONArray().put(
            JSONObject().put("type", "grid").put("cards", org.json.JSONArray().put(JSONObject().put("type", "tile").put("entity", "sensor.x"))),
        ))
        File(root, "dashboards/short.json").writeText(JSONObject().put("views", org.json.JSONArray().put(view)).toString())
        val dash = ParityCase("short", "short", null, "short", "home", null, true, null, 1, Threshold(), emptyList())
        val ref = ParityReference(File(root, "none.png"), JSONObject().put("now", 0L).put("docSize", JSONObject().put("height", frame.height)))
        val render = ParityRenderer(activity, frame, root, null).render(dash, ref)
        assertEquals(frame.pxHeight, render.bitmap.height)
        assertEquals("Vitro laid out to the panel's bottom, not the window's", frame.pxHeight, render.root.height)
        val black = android.graphics.Color.BLACK
        assertTrue("the bottom row is the dashboard's, not the bitmap's black", render.bitmap.getPixel(frame.pxWidth / 2, frame.pxHeight - 2) != black)
    }

    @Test
    fun aPinnedCardStaysAtThePanelsEdgeWhenThePageIsTaller() {
        org.robolectric.RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val root = java.nio.file.Files.createTempDirectory("parity").toFile()
        File(root, "dashboards").mkdirs()
        val pinned = JSONObject().put("type", "tile").put("entity", "sensor.x")
            .put("card_mod", JSONObject().put("style", "ha-card { position: fixed; left: 16px; bottom: 16px; width: 200px; }"))
        val view = JSONObject().put("path", "home").put("type", "sections").put("sections", org.json.JSONArray().put(
            JSONObject().put("type", "grid").put("cards", org.json.JSONArray().put(JSONObject().put("type", "tile").put("entity", "sensor.x")).put(pinned)),
        ))
        File(root, "dashboards/tall.json").writeText(JSONObject().put("views", org.json.JSONArray().put(view)).toString())
        val dash = ParityCase("tall", "tall", null, "tall", "home", null, true, null, 1, Threshold(), emptyList())
        // HA's page is 1500 CSS px tall, so the render grows to 1500 while the panel is 480.
        val ref = ParityReference(File(root, "none.png"), JSONObject().put("now", 0L).put("docSize", JSONObject().put("height", 1500)))
        val render = ParityRenderer(activity, frame, root, null).render(dash, ref)
        assertEquals((1500 * frame.density).toInt(), render.bitmap.height)
        assertEquals("Vitro drawn as tall as the bitmap", render.bitmap.height, render.root.height)
        val card = render.slots.last()
        assertEquals("anchored 16 px above the panel's bottom: $card", 480.0 - 16.0, card.bottom, 1.5)
    }

    @Test
    fun theFixtureServerWithholdsAnImageHaCouldntLoad() {
        val dir = java.nio.file.Files.createTempDirectory("assets").toFile()
        File(dir, "static").mkdirs()
        File(dir, "static/stale.png").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, "static/ok.png").writeBytes(byteArrayOf(4, 5))
        fun get(http: FixtureHttp, path: String) = (java.net.URL(http.base + path).openConnection() as java.net.HttpURLConnection).run {
            try { responseCode } finally { disconnect() }
        }
        FixtureHttp(dir, setOf("/static/stale.png")).use { http ->
            // A file left from an earlier capture is never handed to Vitro once HA can't load that path.
            assertEquals(404, get(http, "/static/stale.png"))
            assertEquals(200, get(http, "/static/ok.png"))
            assertEquals(listOf("/static/stale.png"), http.missing.toList())
        }
        // An image entity's address is its fixture's, which is there; the capture saved the address HA asked for.
        FixtureHttp(dir, setOf("/api/image_proxy/image.gone"), imageAt = { "/static/ok.png" }).use { http ->
            assertEquals(404, get(http, "/api/image_proxy/image.gone"))
            assertEquals(200, get(http, "/api/image_proxy/image.door"))
            assertEquals("named as HA's page asked for it", listOf("/api/image_proxy/image.gone"), http.missing.toList())
        }
    }

    @Test
    fun aRestHistoryUrlReadsAsTheCaptureReadsHas() {
        // The same URLs lib.test.mjs holds the capture's restHistoryRequest to: an island's URL is read as HA's was.
        val vectors = JSONObject(File(dev.glassworks.testing.RepoFiles.root, "tools/vitro-parity/test/rest-history-urls.json").readText()).getJSONArray("cases")
        assertTrue(vectors.length() > 0)
        for (i in 0 until vectors.length()) {
            val v = vectors.getJSONObject(i)
            val url = v.getString("url")
            val q = url.indexOf('?')
            val got = ParityWs.restHistoryRequest(if (q < 0) url else url.substring(0, q), if (q < 0) null else url.substring(q + 1))
            val want = v.optJSONObject("request")
            assertEquals(url, want?.let(ParityWs::canonical), got?.let(ParityWs::canonical))
        }
    }

    @Test
    fun anIslandsRestHistoryGetsHasAnswerForTheSameUrlOnly() {
        fun request(start: String) = JSONObject().put("type", "rest/history/period").put("entity_ids", org.json.JSONArray().put("sensor.power"))
            .put("start_time", start).put("end_time", "2026-11-12T16:08:00.000Z").put("minimal_response", false).put("no_attributes", false)
            .put("significant_changes_only", false).put("skip_initial_state", false)
        val rows = org.json.JSONArray().put(org.json.JSONArray().put(JSONObject().put("entity_id", "sensor.power").put("state", "1.5")
            .put("last_changed", "2026-11-12T10:08:00.000Z")))
        val ws = ParityWs(org.json.JSONArray()
            .put(JSONObject().put("request", request("2026-11-12T10:08:00.000Z")).put("result", rows).put("events", org.json.JSONArray()))
            .put(JSONObject().put("request", request("2026-11-11T16:08:00.000Z")).put("error", JSONObject().put("code", "http_500")).put("events", org.json.JSONArray())))
        fun get(http: FixtureHttp, path: String) = (java.net.URL(http.base + path).openConnection() as java.net.HttpURLConnection).run {
            try { responseCode to (if (responseCode == 200) inputStream.readBytes().toString(Charsets.UTF_8) else "") } finally { disconnect() }
        }
        val query = "?filter_entity_id=sensor.power&end_time=2026-11-12T16%3A08%3A00.000Z&significant_changes_only=0"
        val dir = java.nio.file.Files.createTempDirectory("assets").toFile()
        FixtureHttp(dir, restHistory = ws::restHistoryHttp).use { http ->
            // HA's answer to the same URL, whichever way the page encoded its times.
            val (code, body) = get(http, "/api/history/period/2026-11-12T10:08:00.000Z$query")
            assertEquals(200, code)
            assertEquals(ParityWs.canonical(JSONObject().put("r", rows)), ParityWs.canonical(JSONObject().put("r", org.json.JSONArray(body))))
            assertEquals(200, get(http, "/api/history/period/2026-11-12T10%3A08%3A00.000Z$query").first)
            // HA's page got an error for this one: so does the island.
            assertEquals(500, get(http, "/api/history/period/2026-11-11T16:08:00.000Z$query").first)
            assertEquals(emptyList<String>(), ws.unmatched.toList())
            assertEquals(emptyList<String>(), http.missing.toList())
            // Another window than HA's page read: a call HA never made, which fails the case.
            assertEquals(404, get(http, "/api/history/period/2026-11-12T10:09:00.000Z$query").first)
            assertEquals(1, ws.unmatched.size)
            assertTrue(ws.unmatched[0], "10:09:00" in ws.unmatched[0])
        }
        // Without a history answer (no ParityWs), the same path is a missing file.
        FixtureHttp(dir).use { http ->
            assertEquals(404, get(http, "/api/history/period/2026-11-12T10:08:00.000Z$query").first)
            assertEquals(listOf("/api/history/period/2026-11-12T10:08:00.000Z"), http.missing.toList())
        }
    }

    @Test
    fun aLogbooksEntitiesAreASetAndAHistorysAreNot() {
        fun msg(type: String, vararg ids: String) = JSONObject().put("type", type).put("entity_ids", org.json.JSONArray(ids.toList()))
        fun ws(type: String) = ParityWs(org.json.JSONArray().put(JSONObject().put("request", msg(type, "light.b", "light.a"))))
        assertNotNull(ws("logbook/event_stream").find(msg("logbook/event_stream", "light.a", "light.b")))
        assertNull("another entity", ws("logbook/event_stream").find(msg("logbook/event_stream", "light.a", "light.c")))
        assertNull("one more", ws("logbook/event_stream").find(msg("logbook/event_stream", "light.a", "light.b", "light.c")))
        assertNull(ws("history/stream").find(msg("history/stream", "light.a", "light.b")))
    }

    @Test
    fun onlyHasOwnPageSubscriptionsPassWithoutARecordedCall() {
        val ws = ParityWs(null)
        val events = mutableListOf<JSONObject>()
        for (event in listOf("service_registered", "service_removed")) {
            ws.subscribe(JSONObject().put("id", 7).put("type", "subscribe_events").put("event_type", event), { it.run() }, { events += it })
        }
        assertEquals(emptyList<String>(), ws.unmatched.toList())
        assertEquals("accepted with no events", emptyList<JSONObject>(), events)
        // Any other subscription, and the same event type in another shape, still has to match the reference.
        ws.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "state_changed"), { it.run() }, { events += it })
        ws.subscribe(JSONObject().put("type", "subscribe_events"), { it.run() }, { events += it })
        ws.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", "service_registered").put("extra", 1), { it.run() }, { events += it })
        assertEquals(3, ws.unmatched.size)
        // A one-shot command never passes as one.
        ws.call(JSONObject().put("type", "subscribe_events").put("event_type", "service_registered")) { _, _, _ -> }
        assertEquals(4, ws.unmatched.size)
    }

    @Test
    fun theFixtureServerFindsAFileByTheCapturesEncodedName() {
        val dir = java.nio.file.Files.createTempDirectory("assets").toFile()
        File(dir, "local").mkdirs()
        File(dir, "local/floor%20plan.png").writeBytes(byteArrayOf(1, 2))
        FixtureHttp(dir).use { http ->
            val code = (java.net.URL(http.base + "/local/floor%20plan.png").openConnection() as java.net.HttpURLConnection).run {
                try { responseCode } finally { disconnect() }
            }
            assertEquals(200, code)
        }
    }

    @Test
    fun aReferenceTextWithoutASizeFailsItsOwnCase() {
        val ref = ParityReference(File("none.png"), JSONObject().put("texts", org.json.JSONArray()
            .put(JSONObject().put("slot", 0).put("text", "x").put("x", 1).put("y", 1).put("w", 1).put("h", 1))))
        try {
            ref.texts
            org.junit.Assert.fail("a text without a size is refused")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty(), "size" in e.message.orEmpty())
        }
    }

    @Test
    fun aHiddenSectionsPinnedCardKeepsTheNextSectionsPinPaired() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        fun section(visible: Boolean) = android.widget.FrameLayout(activity).apply {
            addView(dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 12, 8, 8, stretch = false).apply { addView(android.view.View(activity)) })
            visibility = if (visible) android.view.View.VISIBLE else android.view.View.GONE
        }
        val sections = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 1, 0, 0, stretch = false).apply {
            addView(section(visible = false))
            addView(section(visible = true))
        }
        val pinA = android.view.View(activity).apply { layout(0, 0, 10, 10) }
        val pinB = android.view.View(activity).apply { layout(0, 0, 20, 20) }
        // Section 1 (hidden) holds pin A; section 2 holds pin B, which is the one reported.
        assertEquals(listOf(pinB), ParityViews.cardSlots(sections, listOf(pinA, pinB)))
    }

    @Test
    fun anImageTheCaptureDidntSaveIsAnInputGapUnlessHaMissedItToo() {
        val ref = ParityReference(File("none.png"), JSONObject().put("imagesHaMissing", org.json.JSONArray().put("/None")))
        val (gaps, haToo) = ParityInputs.missingImages(listOf("/static/x.png", "/None", "/static/x.png"), ref)
        assertEquals(listOf("/static/x.png"), gaps)
        assertEquals(listOf("/None"), haToo)
        assertEquals(emptyList<String>() to emptyList<String>(), ParityInputs.missingImages(emptyList(), ref))
        // A reference without the field (nothing HA missed): every missing image is a gap.
        assertEquals(listOf("/None"), ParityInputs.missingImages(listOf("/None"), ParityReference(File("none.png"), JSONObject())).first)
    }

    @Test
    fun aMacFragmentIsCaughtWhateverSetsItOff() {
        for (bad in listOf("AirDot 4c83f8", "airdot-4c83f8", "AirDot_a1b2c3d4e5f6", "esp_4C83F8.local", "(a1b2c3)")) {
            assertTrue(bad, MAC_FRAGMENT.containsMatchIn(bad))
        }
        for (ok in listOf("#34d399", "color: #a1b2c3", "TS0501B", "_TZB210_gumjktrw", "abcdef", "123456", "1795504930.063075", "Fog 9.1 °C")) {
            assertTrue(ok, !MAC_FRAGMENT.containsMatchIn(ok))
        }
    }

    @Test
    fun onlyTheDemoPlayersExactChoicesBelongInFixturesAndFakeReferences() {
        fun fixture(attrs: String) =
            """{"fixture":{"states":{"media_player.lounge":{"attributes":{$attrs}}}}}"""
        fun reference(source: String, attrs: String) =
            """{"source":"$source","states":{"media_player.lounge":{"a":{$attrs}}}}"""
        val sources = """"source_list":["Demo Radio","Demo Line in"]"""
        val modes = """"sound_mode_list":["Demo Live","Demo Stereo"]"""
        assertEquals(null, FixtureScan.privateAttribute(fixture("$sources,$modes")))
        assertEquals(null, FixtureScan.privateAttribute(reference("fakeha", "$sources,$modes")))
        assertEquals("source_list", FixtureScan.privateAttribute(reference("ha", sources)))
        assertEquals("source_list", FixtureScan.privateAttribute(fixture(sources.replace("Demo Radio", "Office speaker"))))
        assertEquals("sound_mode_list", FixtureScan.privateAttribute(fixture("$sources," + modes.replace("Demo Live", "Living room"))))
        assertEquals("source_list", FixtureScan.privateAttribute(fixture(""""source_list":"Demo Radio"""")))
        assertEquals("media_playlist", FixtureScan.privateAttribute(fixture("""$sources,"media_playlist":"Morning mix"""")))
        assertEquals("source_list", FixtureScan.privateAttribute(fixture("""$sources,"other":{$sources}""")))
        // Transitions carry media_player.lounge in both before and after states (fixture+transition, states+statesBefore).
        val transCorpus = """{"fixture":{"states":{"media_player.lounge":{"attributes":{$sources,$modes}}}},"transition":{"states":{"media_player.lounge":{"attributes":{$sources,$modes}}}}}"""
        val transRef = """{"source":"fakeha","states":{"media_player.lounge":{"a":{$sources,$modes}}},"statesBefore":{"media_player.lounge":{"a":{$sources,$modes}}}}"""
        assertEquals(null, FixtureScan.privateAttribute(transCorpus))
        assertEquals(null, FixtureScan.privateAttribute(transRef))
        assertEquals("source_list", FixtureScan.privateAttribute(transCorpus.replaceFirst("Demo Radio", "Office speaker")))
        assertEquals("sound_mode_list", FixtureScan.privateAttribute(transRef.replaceFirst("Demo Live", "Living room")))
    }

    /** CLAUDE.md hard rule 2: no tokens, addresses, MACs or serials in fixtures, references or reports. */
    @Test
    fun committedFixturesHoldNothingPrivate() {
        val root = ParityFiles.committed
        val files = root.walkTopDown().filter { it.isFile && it.extension == "json" }.toList()
        assertTrue("the corpus has fixtures", files.size > 10)
        val ipv4 = Regex("""\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b""")
        val mac = Regex("""\b[0-9a-fA-F]{2}([:-])[0-9a-fA-F]{2}(\1[0-9a-fA-F]{2}){4}\b""")
        val jwt = Regex("""eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}""")
        val problems = ArrayList<String>()
        for (f in files) {
            val text = f.readText()
            val rel = f.relativeTo(root).path
            ipv4.findAll(text).filter { m -> m.groupValues.drop(1).all { it.toInt() <= 255 } }
                .filterNot { it.value.startsWith("192.0.2.") || it.value.startsWith("198.51.100.") || it.value.startsWith("203.0.113.") }
                .forEach { problems += "$rel: an IPv4 address outside RFC 5737 (${it.value.take(4)}…)" }
            if (mac.containsMatchIn(text.replace("00:00:5e:00:53:00", ""))) problems += "$rel: a MAC address"
            if (jwt.containsMatchIn(text)) problems += "$rel: a token"
            // HA's device and config-entry ids: 32 hex chars, unique to one HA (the fixtures use device-1, ...).
            if (Regex("""\b[0-9a-f]{32}\b""").containsMatchIn(text)) problems += "$rel: an HA registry id"
            // The end of a MAC in a device name or hostname; a CSS colour (#34d399) is fine.
            if (MAC_FRAGMENT.containsMatchIn(text)) problems += "$rel: a MAC fragment"
            if (FixtureScan.tokenParameter(text)) problems += "$rel: a token parameter"
            FixtureScan.privateAttribute(text)?.let { problems += "$rel: a private attribute ($it)" }
            if (FixtureScan.externalHost(text)) problems += "$rel: an absolute URL to a host"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun aMaskedNeighborDoesntExcuseADifference() {
        // One unmasked pixel differs; its masked neighbor happens to hold the other image's colour.
        val ha = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888).apply { setPixel(0, 0, Color.WHITE); setPixel(1, 0, Color.BLACK) }
        val vitro = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888).apply { setPixel(0, 0, Color.BLACK); setPixel(1, 0, Color.WHITE) }
        val d = ParityDiff.compare(ha, vitro, 2, 1, listOf(android.graphics.Rect(1, 0, 2, 1)))
        assertEquals(1.0, d.tolerant, 0.0)
    }

    @Test
    fun theFixtureScanReadsWholeValuesAndWholeHostnames() {
        // Only the exact placeholder passes; one that merely starts with it is a value.
        assertFalse(FixtureScan.tokenParameter("/api/camera_proxy/camera.a?token=redacted&x=1"))
        assertTrue(FixtureScan.tokenParameter("/api/camera_proxy/camera.a?token=redactedExtra"))
        assertTrue(FixtureScan.tokenParameter("?authSig=abc"))
        // The whole hostname: a longer name that starts with an allowed one is another host, and a bare origin at the
        // end of a JSON string counts.
        assertFalse(FixtureScan.externalHost("""{"u": "http://homeassistant.local:8123/x", "v": "http://127.0.0.1/y"}"""))
        assertFalse(FixtureScan.externalHost("http://localhost:0/local/vitro-harness-fixtures/frame.html"))
        assertTrue(FixtureScan.externalHost("http://localhost.example.com:0/x"))
        assertTrue(FixtureScan.externalHost("http://evil-localhost:0/x"))
        assertTrue(FixtureScan.externalHost("""{"u": "http://homeassistant.local.example.test/x"}"""))
        assertTrue(FixtureScan.externalHost("""{"u": "https://example.test"}"""))
        // An IPv6 origin, which the IPv4 check can't see.
        assertTrue(FixtureScan.externalHost("""{"u": "https://[2001:db8::1]/image"}"""))
        assertTrue(FixtureScan.externalHost("""{"u": "http://user@[::1]:8123/x"}"""))
        // The whole authority, not a prefix of it; schemes in any case.
        assertTrue(FixtureScan.externalHost("""{"u": "http://homeassistant.local_private.example.test/x"}"""))
        assertTrue(FixtureScan.externalHost("""{"u": "HTTPS://private.example.test/x"}"""))
        // Credentials in the URL fail it even for an allowed host.
        assertTrue(FixtureScan.externalHost("""{"u": "https://fixture-user:pw@homeassistant.local/x"}"""))
        assertFalse(FixtureScan.externalHost("""{"u": "HTTP://homeassistant.local:8123/x?y=1"}"""))
    }

    @Test
    fun fixtureTimeOffsetsMatchTheFakeHomeClock() {
        assertEquals(-480.0, fixtureOffsetSeconds("-480"), 0.0)
        assertEquals(-3900.0, fixtureOffsetSeconds("-1h5m"), 0.0)
        assertEquals(-90.0, fixtureOffsetSeconds("1.5m"), 0.0)
        assertEquals(86401.0, fixtureOffsetSeconds("+1d1s"), 0.0)
        assertEquals(-86400.0, fixtureOffsetSeconds("1d"), 0.0)
        assertTrue(runCatching { fixtureOffsetSeconds("1h?") }.isFailure)
    }

    @Test
    fun aFrontendCaptureTakesPrecedenceOverItsFixture() {
        org.robolectric.RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val root = ParityFiles.committed
        val tile = ParityCase.parse("captured", JSONObject("""{
            "route":"frontend","card":{"type":"tile","entity":"sensor.fridge"},
            "fixture":{"states":{"sensor.fridge":{"state":"99"}},"entities":[{"ei":"sensor.fridge","dp":2}]}
        }"""))
        val ref = ParityReference(File(root, "none.png"), JSONObject("""{
            "now":1234567890000,
            "states":{"sensor.fridge":{"s":"1.1234","a":{"device_class":"temperature","unit_of_measurement":"°C"}}},
            "display":{"entities":[{"ei":"sensor.fridge","pl":"demo","dp":1}]}
        }"""))
        val controller = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        try {
            val render = ParityRenderer(controller.get(), frame, root, null).render(tile, ref)
            val view = render.root as dev.glassworks.engine.vitro.ui.VitroView
            assertEquals("1.1234", view.store["sensor.fridge"]?.state)
            assertEquals(ref.now, requireNotNull(view.session).now())
            assertTrue(render.texts(0).any { it.normalized == "1.1 °C" })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun frontendFixtureTimesReachTheStore() {
        val (root, shared, frame) = A11yWalk.setUp()
        org.robolectric.RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val id = "s-media-control-entity-empty"
        val doc = JSONObject(File(root, "corpus/$id.json").readText())
        val states = doc.getJSONObject("fixture").getJSONObject("states")
        states.put("sensor.start", JSONObject("""{"state":"@-2h","attributes":{
            "schedule":["@D+1",{"at":"@D+1 14:30"},"@D+200 14:30","@D-1 03:04:05","@+0.25s"]}}"""))
        states.put("sensor.mode", JSONObject().put("state", "@standby"))
        var opened = false
        // fakehome.py resolve() uses UTC for offsets and the home's zone on the requested calendar day.
        A11yWalk.case(root, frame, shared, ParityCase.parse(id, doc)) { view ->
            val player = requireNotNull(view.store["media_player.media_player_playing"])
            assertEquals("2026-11-12T16:07:00+00:00", player.attributes["media_position_updated_at"])
            val start = requireNotNull(view.store["sensor.start"])
            assertEquals("2026-11-12T14:08:00+00:00", start.state)
            assertEquals(listOf("2026-11-13", mapOf("at" to "2026-11-13T14:30:00-06:00"),
                "2027-05-31T14:30:00-05:00", "2026-11-11T03:04:05-06:00", "2026-11-12T16:08:00.250000+00:00"),
                start.attributes["schedule"])
            assertEquals("@standby", view.store["sensor.mode"]?.state)
            opened = true
        }
        assertTrue(opened)
    }

    @Test
    fun frontendEntitySweepsStillWalkTheSensorSheetWithoutCaptures() {
        val (root, shared, frame) = A11yWalk.setUp()
        org.robolectric.RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val ids = listOf("s-entity-color-empty", "s-entity-color-red")
        val cases = A11yWalk.corpus(root, frame, selected = false).filter { it.id in ids }
        assertEquals(ids, cases.map { it.id })
        val opened = mutableListOf<String>()
        for (case in cases) {
            assertEquals(ParityRoute.FRONTEND, ParityRoute.of(case, root, frame)?.first)
            assertEquals(null, ParityReference.find(root, frame, case))
            val walk = A11yWalk.case(root, frame, shared, case) { view ->
                val sensor = requireNotNull(view.store["sensor.sensor_temperature"])
                assertEquals("21.42", sensor.state)
                assertEquals("°C", sensor.attributes["unit_of_measurement"])
                // The same two minutes before home.json's fixed clock as in the original S1 capture.
                assertEquals(1794499560.0, sensor.lastChanged, 0.0)
                assertEquals(sensor.lastChanged, sensor.lastUpdated, 0.0)
                val sheet = requireNotNull(view.openSheet)
                assertTrue(ParityViews.all(sheet).filterIsInstance<android.widget.TextView>().any {
                    it.text.contains("Living Room Temperature")
                })
                opened += case.id
            }
            assertEquals(emptyList<String>(), walk.problems)
        }
        assertEquals(ids, opened)
    }

    @Test
    fun everyCaseHasAReferenceOnEachOfItsFrames() {
        val root = ParityFiles.committed
        val frameIds = ParityFrame.load().map { it.id }.toSet()
        val typos = ParityCase.loadAll(root).associate { it.id to it.unknownFrames(frameIds) }.filterValues { it.isNotEmpty() }
        assertTrue("cases list frames frames.json doesn't have: $typos", typos.isEmpty())
        val missing = ParityCase.loadAll(root).flatMap { c ->
            // A case Vitro hands off (HA's frontend draws it, or only its route is checked) is compared with nothing, and
            // one with `panel_words` with GeckoView alone.
            val handedOff = c.route == ParityRoute.FRONTEND || c.compareRouteOnly || c.panelWords != null
            ParityFrame.load().filter { c.runsOn(it) && !handedOff && ParityReference.find(root, it, c) == null }.map { "${it.id}/${c.id}" }
        }
        assertTrue("no reference for: $missing (run tools/vitro-parity/run.sh)", missing.isEmpty())
        assertTrue(File(root, "refs/shared.json").isFile)
        assertTrue(JSONObject(File(root, "refs/shared.json").readText()).has("themes"))
    }

    /**
     * #3441: host parity's [ParityViews.drawnTexts] reads canvas-drawn text sources beyond TextView and EntityRowView
     * (such as `PictureStateBadge` since #3414), so a cut badge name ("Temperat…") is measured as a drawn text rather
     * than falling back to `describedViews` (its uncut contentDescription).
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun hostDrawnTextsReadsACutStateBadgeName() {
        org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().use { activity ->
            val store = dev.glassworks.engine.vitro.data.EntityStore().apply {
                putLocal(dev.glassworks.engine.vitro.data.EntityState("sensor.temp", "21.4", mapOf("friendly_name" to "Temperature", "unit_of_measurement" to "°C")))
            }
            val view = dev.glassworks.engine.vitro.ui.VitroView(activity.get(), store, 0xFF000000.toInt())
            view.useTestSession(accessToken = { dev.glassworks.engine.vitro.FakeHaServer.TOKEN })
            activity.get().setContentView(view)
            view.holdFirstBuildForStatesMs = 0
            val card = JSONObject("""{"type": "picture-elements", "image": "/x.png",
                "elements": [{"type": "state-badge", "entity": "sensor.temp", "style": {"left": "50%", "top": "50%"}}]}""")
            view.setDashboard(dev.glassworks.engine.vitro.model.LovelaceParser.parseDashboard(
                JSONObject().put("views", org.json.JSONArray().put(JSONObject().put("type", "panel").put("cards", org.json.JSONArray().put(card))))
            ), null)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            view.measure(android.view.View.MeasureSpec.makeMeasureSpec(960, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(480, android.view.View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 480)
            val d = view.resources.displayMetrics.density
            val slotView = ParityViews.all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.PictureElementsCardView>().single()
            val slotCss = CssRect(0.0, 0.0, slotView.width / d.toDouble(), slotView.height / d.toDouble())
            val render = VitroRender(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), d, listOf(slotCss), listOf(slotView), view, emptyList(), emptyList(), emptyList())
            val runs = render.texts(0)
            assertTrue("host drawnTexts reads the badge's cut name: ${runs.map { it.normalized }}", runs.any { it.normalized == "Temperat…" })
            val badgeText = runs.single { it.normalized == "Temperat…" }
            val (_, centerY, size) = render.rangeMetrics(badgeText, 0, badgeText.offsets.last())
            val yCss = centerY - slotCss.y - size / 2.0
            val pCase = ParityCase.parse("badge-cut", JSONObject().put("card", card))
            fun ref(y: Double, cut: Int? = null): ParityReference {
                val text = JSONObject().put("slot", 0).put("text", "Temperature").put("clipped", true)
                    .put("x", 200.0).put("y", y).put("w", 71.0).put("h", size).put("size", 12.6).put("weight", 400).put("transform", "none")
                if (cut != null) text.put("cut", cut)
                return ParityReference(File("x.png"), JSONObject().put("textRev", ParityReference.TEXT_REV_ONE_LINE_CUT)
                    .put("slots", org.json.JSONArray().put(JSONObject().put("x", slotCss.x).put("y", slotCss.y).put("w", slotCss.w).put("h", slotCss.h)))
                    .put("texts", org.json.JSONArray().put(text)))
            }
            val ok = ParityCompare.measureStructure(pCase, ref(yCss, cut = 8), render)
            assertEquals("matched as drawn text, not described fallback", false, ok.texts.single().described)
            assertEquals("no false extra text for the cut badge name", emptyList<String>(), ok.extraTexts)
            assertEquals("no wrap/cut diff when HA cuts at the same spot", null, ok.texts.single().wrap)
            assertTrue("actual y offset measured: ${ok.texts.single().dy}", kotlin.math.abs(ok.texts.single().dy!!) < 2.0)
            val shifted = ParityCompare.measureStructure(pCase, ref(yCss + 40.0, cut = 8), render)
            assertTrue("a misplaced badge name is caught instead of falling back to description: ${shifted.texts.single().dy}",
                kotlin.math.abs(shifted.texts.single().dy!!) > 30.0)
            val wrongCut = ParityCompare.measureStructure(pCase, ref(yCss, cut = 4), render)
            assertTrue("a differently cut badge name is caught: ${wrongCut.texts.single().wrap}", wrongCut.texts.single().wrap != null)
        }
    }

    /** #3441: any custom [dev.glassworks.engine.vitro.cards.DrawnTextSource] is read by both host and device readers. */
    @Test
    fun hostAndDeviceReadersShareOneDrawnTextSourceContract() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f }
        val custom = object : android.view.View(ctx), dev.glassworks.engine.vitro.cards.DrawnTextSource {
            override fun drawnTexts(): List<dev.glassworks.engine.vitro.cards.EntityRowView.DrawnText> {
                val layout = android.text.StaticLayout.Builder.obtain("Canvas run", 0, 10, paint, 120).build()
                return listOf(dev.glassworks.engine.vitro.cards.EntityRowView.DrawnText("Canvas run", layout, 4, 2, paint, 120, 24))
            }
        }
        val slot = android.widget.FrameLayout(ctx).apply { addView(custom, android.widget.FrameLayout.LayoutParams(140, 40)) }
        slot.measure(android.view.View.MeasureSpec.makeMeasureSpec(140, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(40, android.view.View.MeasureSpec.EXACTLY))
        slot.layout(0, 0, 140, 40)
        assertEquals(listOf("Canvas run"), ParityViews.drawnTexts(slot).map { it.second.text.toString() })
        assertEquals(listOf("Canvas run"), dev.glassworks.engine.vitro.device.VitroDump.drawnTextStrings(slot))
    }
}

/** The committed-fixture checks for private attributes, token parameters and external URLs. */
internal object FixtureScan {
    private val privateKeys = Regex("""\"(ip_address|mac_address|serial_number|latitude|longitude|access_token|ssid|bssid|source_list|sound_mode_list|media_playlist)\"\s*:""")

    // Complete arrays, not a prefix or a list of words that could be mixed with someone's own choices.
    private val demoChoices = mapOf(
        "source_list" to setOf("""["Demo Radio","Demo Line in"]""", """["Demo TV","Demo Radio","Demo HDMI","Demo USB","Demo Line in"]"""),
        "sound_mode_list" to setOf("""["Demo Live","Demo Stereo"]""", """["Demo Stereo","Demo Sports","Demo Game","Demo Cinema","Demo Music"]"""),
    )

    /** Check every occurrence. One allowed array must never hide a second list elsewhere in the document. */
    fun privateAttribute(text: String): String? {
        val keys = privateKeys.findAll(text).map { it.groupValues[1] }.toList()
        if (keys.isEmpty()) return null
        keys.firstOrNull { it !in demoChoices }?.let { return it }
        val doc = JSONObject(text)
        val attrsList = when {
            !doc.has("source") -> listOfNotNull(
                doc.optJSONObject("fixture")?.optJSONObject("states")?.optJSONObject("media_player.lounge")?.optJSONObject("attributes"),
                doc.optJSONObject("transition")?.optJSONObject("states")?.optJSONObject("media_player.lounge")?.optJSONObject("attributes"),
            )
            doc.optString("source") == "fakeha" -> listOfNotNull(
                doc.optJSONObject("states")?.optJSONObject("media_player.lounge")?.optJSONObject("a"),
                doc.optJSONObject("statesBefore")?.optJSONObject("media_player.lounge")?.optJSONObject("a"),
            )
            else -> emptyList()
        }
        val expectedCounts = HashMap<String, Int>()
        for (attrs in attrsList) {
            for (key in demoChoices.keys) {
                if (!attrs.has(key)) continue
                if (attrs.optJSONArray(key)?.toString() !in demoChoices.getValue(key)) return key
                expectedCounts[key] = (expectedCounts[key] ?: 0) + 1
            }
        }
        val actualCounts = keys.groupingBy { it }.eachCount()
        return actualCounts.entries.firstOrNull { (key, count) -> expectedCounts[key] != count }?.key
    }

    private val TOKEN_PARAM = Regex("""[?&](token|access_token|authSig)=([^&"'\s#]*)""")
    // The whole authority, up to the path, query, fragment or the end of the string (schemes in any case).
    private val URL_AUTHORITY = Regex("""(?i)https?://([^/\s"'?#\\]*)""")
    // The Webpage fixture uses localhost and 127.0.0.1 for two origins on the same loopback server.
    private val ALLOWED_HOSTS = setOf("127.0.0.1", "localhost", "homeassistant.local")

    /** A token parameter with any value but exactly `redacted`. */
    fun tokenParameter(text: String): Boolean = TOKEN_PARAM.findAll(text).any { it.groupValues[2] != "redacted" }

    /** An absolute URL whose whole hostname isn't one the fixtures may name. */
    fun externalHost(text: String): Boolean = URL_AUTHORITY.findAll(text).any { m ->
        // The host is what's left of the authority without its user info and port; a bracketed IPv6 one is never
        // allowed. Anything that doesn't read as one of the allowed names counts as external.
        // User info is a credential in a fixture whatever the host: never allowed.
        if ('@' in m.groupValues[1]) return@any true
        val hostPort = m.groupValues[1]
        val host = if (hostPort.startsWith("[")) hostPort else hostPort.substringBefore(':')
        host.lowercase().trimEnd('.') !in ALLOWED_HOSTS
    }
}
