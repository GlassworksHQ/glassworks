/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.FakeHaServer
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.MdSizeSpan
import dev.glassworks.engine.vitro.cards.MdTypefaceSpan
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.applyElegantRuns
import dev.glassworks.engine.vitro.useTestSession
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroDumpTest {
    /** A card's box is its cell's when it runs out of it, as HA's element is, and its own else, a px of rounding included. */
    @Test
    fun aCardWiderThanItsCellReportsTheCellsWidth() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val grid = dev.glassworks.engine.vitro.ui.HaGridLayout(context, 2, 0, 0, stretch = false)
        class Card(val over: Int) : android.view.View(context) {
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w) + over, 40)
        }
        val cards = listOf(0, 1, 90).map { Card(it).also { c -> grid.addView(c, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(1)) } }
        grid.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, 400, grid.measuredHeight)
        assertEquals(listOf(200, 201, 290), cards.map { it.width })
        assertEquals(listOf(200, 201, 200), cards.map(VitroDump::slotWidth))
        assertEquals("outside a grid, its own", 290, VitroDump.slotWidth(cards[2].also { it.layoutParams = android.view.ViewGroup.LayoutParams(290, 40) }))
    }

    private fun markdownRuns(content: String) = markdownDump(content).map {
        assertMetrics(it, 14, 400)
        it.getString("visible") to it.getString("color")
    }

    private fun assertMetrics(run: JSONObject, size: Int, weight: Int) {
        assertEquals(run.toString(), size.toDouble(), run.getDouble("size"), 0.01)
        assertEquals(run.toString(), weight, run.getInt("weight"))
    }

    private fun markdownDump(content: String, css: String? = null, width: Int = 600): List<JSONObject> =
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = VitroView(activity.get(), EntityStore(), Color.BLACK)
            view.useTestSession(accessToken = { FakeHaServer.TOKEN })
            view.darkMode = true
            activity.get().setContentView(view)
            view.holdFirstBuildForStatesMs = 0
            val dashboard = """{"views":[{"type":"panel","cards":[{"type":"markdown","content":${JSONObject.quote(content)}}]}]}"""
            val config = JSONObject(dashboard)
            if (css != null) {
                val card = config.getJSONArray("views").getJSONObject(0).getJSONArray("cards").getJSONObject(0)
                card.put("text_only", true).put("card_mod", JSONObject().put("style", JSONObject().put("ha-markdown$", css)))
            }
            view.setDashboard(LovelaceParser.parseDashboard(config), null)
            ShadowLooper.idleMainLooper()
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
            view.layout(0, 0, width, 480)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val at = IntArray(2).also { view.getLocationOnScreen(it) }
            val texts = VitroDump.dump(view, view.resources.displayMetrics.density).getJSONArray("texts")
            (0 until texts.length()).map { i ->
                val run = texts.getJSONObject(i)
                val text = run.getString("visible")
                val color = run.getString("color")
                val box = run.getJSONObject("box")
                val x = box.getInt("x") - at[0]
                val y = box.getInt("y") - at[1]
                val ink = Color.parseColor(color)
                assertTrue("No $color ink for $text", (y until y + box.getInt("h")).any { row ->
                    (x until x + box.getInt("w")).any { bitmap.getPixel(it, row) == ink }
                })
                run
            }
        }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun markdownLinkReportsItsDrawnColor() {
        assertEquals(listOf("Open settings" to "#ff009ac7"), markdownRuns("[Open settings](/config)"))
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun inlineLinkKeepsTheSurroundingTextInItsOwnColor() {
        assertEquals(
            listOf("Go to" to "#ffe1e1e1", "Open settings" to "#ff009ac7", "now" to "#ffe1e1e1"),
            markdownRuns("Go to [Open settings](/config) now"),
        )
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun arabicFallbackStaysInOneRunInEitherOrder() {
        assertEquals(listOf("Kitchen يومي" to "#ffe1e1e1"), markdownRuns("Kitchen يومي"))
        assertEquals(listOf("يومي Kitchen" to "#ffe1e1e1"), markdownRuns("يومي Kitchen"))
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thaiFallbackKeepsTheEnglishPrefixInTheSameRun() {
        assertEquals(listOf("Boost ไฟห้องครัว" to "#ffe1e1e1"), markdownRuns("Boost ไฟห้องครัว"))
    }

    @Test
    @Config(sdk = [29, 34])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun mixedRunKeepsFallbackForMeasurementOnlyWithinItsStyle() {
        for (phrase in listOf("Kitchen يومي", "يومي Kitchen", "Boost ไฟห้องครัว")) {
            val label = SpannableString("$phrase next")
            val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            label.setSpan(MdSizeSpan(28f), 0, phrase.length, flags)
            label.setSpan(MdSizeSpan(18f), phrase.length, label.length, flags)
            label.applyElegantRuns()
            val runs = RunColor.ranges(label, TextPaint())
            assertEquals(listOf(0, phrase.length), runs.map { it.start })
            assertTrue(runs.first().paint.isElegantTextHeight)
            assertFalse(runs.last().paint.isElegantTextHeight)
        }
    }

    @Test
    // At 2x even the isolated period has a fully covered pixel for the color check.
    @Config(sdk = [29, 34], qualifiers = "xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun italicWordKeepsItsOwnInkMeasurement() {
        val runs = markdownDump("The lights dim at **sunset** and the blinds close at *ten*.", width = 1344)
        assertEquals(
            listOf("The lights dim at", "sunset", "and the blinds close at", "ten", "."),
            runs.map { it.getString("visible") },
        )
        assertMetrics(runs[3], 14, 400)
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun letterSpacingAloneSeparatesTheRun() {
        val css = "ha-markdown-element em { font-style:normal; letter-spacing:2px; }"
        val runs = markdownDump("Wait *ten* minutes", css)
        assertEquals(listOf("Wait", "ten", "minutes"), runs.map { it.getString("visible") })
        runs.forEach { assertMetrics(it, 14, 400) }
    }

    @Test
    fun aDirectionMarkAloneDoesNotAddALineToTheTextBeforeALink() {
        for (label in listOf("Write", "כתבו אל")) {
            val lines = VitroDump.Lines()
            assertTrue(lines.add(label, label, label))
            assertFalse(lines.add(" \u200E", " \u200E", " \u200E"))
            assertEquals(1, lines.lines)
            assertEquals(label, VitroDump.readable(lines.visible))
            assertTrue(lines.add("\u200E.", "\u200E.", "\u200E."))
            assertEquals(2, lines.lines)
            assertEquals("$label .", VitroDump.readable(lines.visible))
        }
    }

    @Test
    fun ellipsisPaddingDoesNotCountAsADrawnLine() {
        val lines = VitroDump.Lines()
        for (blank in listOf("\uFEFF", "\t\u00A0\uFEFF ", "\u2028\u2029")) {
            assertFalse(lines.add(blank, blank, blank))
        }
        assertTrue(lines.add("…\uFEFF", "", ""))
        assertEquals(1, lines.lines)
        assertEquals("…", VitroDump.readable(lines.visible))
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wrappedAndRtlLinksKeepTheirStyledMetrics() {
        val css = "ha-markdown-element a { font-size:28px; font-weight:700; }"
        val label = "Open settings for the living room"
        val wrapped = markdownDump("Before [$label](/config) after", css, width = 420)
        val link = wrapped.single { it.getString("visible") == label }
        assertTrue(link.toString(), link.getInt("lines") > 1)
        assertMetrics(link, 28, 700)
        val rtl = markdownDump("בית [הגדרות](/config)", css)
        assertMetrics(rtl.single { it.getString("visible") == "הגדרות" }, 28, 700)
    }

    private fun clockSheet(extra: String = "") =
        "ha-markdown-element p{margin:0;font-size:18px;font-weight:500;color:#8a95a8;$extra}" +
            " ha-markdown-element strong{font-size:28px;font-weight:700;color:#ffffff;}"

    private fun checkClock(cut: String = "", tail: String = "", width: Int = 150, expected: String = "10:08") {
        val clock = markdownDump("**10:08**$tail", clockSheet(cut), width).first()
        assertEquals(clock.toString(), expected, clock.getString("visible"))
        assertMetrics(clock, 28, 700)
        assertEquals(50, clock.getJSONObject("box").getInt("h"))
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wholeClockKeepsItsMetrics() = checkClock()

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun clampedClockKeepsItsMetrics() {
        val clamp = "display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:1;overflow:hidden;"
        checkClock(clamp, " Thursday 12 November · 21°", 175, "10:08…")
        checkClock(clamp, " · Thursday 12 November · 21°")
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun nowrapClockKeepsItsMetrics() {
        val nowrap = "white-space:nowrap;overflow:hidden;text-overflow:ellipsis;"
        checkClock(nowrap, " · Thursday 12 November · 21°", 140, "10:0…")
        checkClock(nowrap, " · Thursday 12 November · 21°")
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun equalColorsDoNotMergeAcrossSizeOrWeightChanges() {
        val runs = markdownDump("At **10:08** [settings](/config)", clockSheet("color:#ffffff;"))
        assertEquals(listOf("At", "10:08", "settings"), runs.map { it.getString("visible") })
        assertMetrics(runs[0], 18, 500)
        assertMetrics(runs[1], 28, 700)
        val bold = markdownDump("Go **to** [settings](/config)")
        assertEquals(listOf("Go", "to", "settings"), bold.map { it.getString("visible") })
        assertMetrics(bold[1], 14, 700)
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun styledClockUsesTheStrongRunsMetrics() {
        // mod-card-panel-shape has a 28 px clock inside an 18 px paragraph.
        val runs = markdownDump(
            "**10:08** · Thursday 12 November · 21°",
            clockSheet(),
        )
        val clock = runs.first()
        assertEquals("10:08", clock.getString("visible"))
        assertEquals("#ffffffff", clock.getString("color"))
        assertEquals(28.0, clock.getDouble("size"), 0.01)
        assertEquals(700, clock.getInt("weight"))
        assertEquals(50, clock.getJSONObject("box").getInt("h"))
        assertEquals(18.0, runs.last().getDouble("size"), 0.01)
        assertEquals(500, runs.last().getInt("weight"))
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun ellipsisInsideALinkStaysWithTheLink() {
        val runs = markdownDump(
            "[Open settings for the living room and select a different dashboard on this device](/config)",
            "ha-markdown-element p { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; margin: 0 }",
        )
        val link = runs.single()
        assertMetrics(link, 14, 400)
        assertTrue(link.getString("visible").endsWith("…"))
        assertEquals("#ff009ac7", link.getString("color"))
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun clampedLinkKeepsItsMarker() {
        val runs = markdownDump(
            "[Open settings for the living room and select a different dashboard on this device](/config)",
            "ha-markdown-element p { display: -webkit-box; -webkit-box-orient: vertical; " +
                "-webkit-line-clamp: 1; overflow: hidden; margin: 0 }",
        )
        val link = runs.single()
        assertMetrics(link, 14, 400)
        assertTrue(link.getString("visible").endsWith("…"))
        assertEquals("#ff009ac7", link.getString("color"))
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun rtlLinkUsesItsOwnInk() {
        assertEquals(listOf("בית" to "#ffe1e1e1", "הגדרות" to "#ff009ac7"), markdownRuns("בית [הגדרות](/config)"))
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wrappedLinkIsOneRunAcrossLines() {
        val label = "Open settings for the living room and select a different dashboard"
        assertEquals(
            listOf("Before" to "#ffe1e1e1", label to "#ff009ac7", "after" to "#ffe1e1e1"),
            markdownRuns("Before [$label](/config) after"),
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun overlappingForegroundsFollowAndroidDrawOrder() {
        val label = SpannableString("Link after")
        val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        label.setSpan(MdTypefaceSpan(Typeface.DEFAULT_BOLD), 0, 4, flags)
        label.setSpan(MdSizeSpan(21f), 0, label.length, flags)
        label.setSpan(ForegroundColorSpan(Color.BLUE), 0, 4, flags)
        // Android applies the higher priority first, even when it was added last.
        label.setSpan(ForegroundColorSpan(Color.GRAY), 0, label.length, flags or (1 shl Spanned.SPAN_PRIORITY_SHIFT))
        val ranges = RunColor.ranges(label, TextPaint())
        assertEquals(listOf(0 to Color.BLUE, 4 to Color.GRAY), ranges.map { it.start to it.color })
        val paint = ranges.first().paint
        assertEquals(21f, paint.textSize, 0f)
        assertTrue(paint.typeface.isBold)
    }

    @Test
    fun otherCompositeLabelsKeepTheirSingleRun() {
        val label = SpannableString("One label")
        label.setSpan(ForegroundColorSpan(Color.BLUE), 0, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val base = TextPaint().apply { color = Color.WHITE }
        assertEquals(RunColor(0, label.length, Color.WHITE, base), RunColor.ranges(label, base).single())
    }

    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fallbackBoxesContainTheDrawnDotsAndVowels() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val store = EntityStore()
            val names = mapOf("script.daily" to "يومي", "sensor.lamp" to "ไฟห้องครัว")
            names.forEach { (id, name) ->
                store.putLocal(EntityState(id, "off", mapOf("friendly_name" to name)))
            }
            val view = VitroView(activity.get(), store, 0xFF000000.toInt())
            view.useTestSession(accessToken = { FakeHaServer.TOKEN })
            activity.get().setContentView(view)
            view.holdFirstBuildForStatesMs = 0
            val dashboard = """{"views":[{"type":"panel","cards":[
                {"type":"entities","entities":["script.daily","sensor.lamp"]}
            ]}]}"""
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
            ShadowLooper.idleMainLooper()
            view.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
            view.layout(0, 0, 600, 480)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val at = IntArray(2).also { view.getLocationOnScreen(it) }
            val texts = VitroDump.dump(view, 1.5f).getJSONArray("texts")
            val missed = names.values.associateWith { name ->
                val run = (0 until texts.length()).map { texts.getJSONObject(it) }.single { it.getString("visible") == name }
                val box = run.getJSONObject("box")
                val x = box.getInt("x") - at[0]
                val top = box.getInt("y") - at[1]
                val bottom = top + box.getInt("h")
                // Both rows have clear space around the label. Read the screen independently of the reported box.
                val bg = Color.red(bitmap.getPixel(x, top - 8))
                val ink = (top - 8 until bottom + 8).filter { y ->
                    (x until x + box.getInt("w")).any { abs(Color.red(bitmap.getPixel(it, y)) - bg) > 32 }
                }
                assertTrue("no ink for $name", ink.isNotEmpty())
                ink.filter { it !in top until bottom }
            }
            assertTrue("ink rows outside the dump: $missed", missed.values.all { it.isEmpty() })
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun captureReadsTheExistingStatisticsSceneWithoutAssumingTheTickMargin() = captureReadsTheStatisticsScene()

    /**
     * #2980: the font loader's count ([WebFonts.pending]) is one for the whole test JVM, and an earlier test can leave it
     * up: work whose result was posted to that test's main looper never comes back (FontViewsTest). This test's own
     * `fontsReady` reads don't depend on it, and the count is left as the earlier test left it.
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fontWorkLeftByAnEarlierTestDoesntChangeWhatThisOneReads() {
        // Whatever this JVM's earlier tests left, plus one more as a leaking test leaves it.
        val left = WebFonts.pending.incrementAndGet()
        try {
            captureReadsTheStatisticsScene()
            assertEquals("the earlier tests' count is left as it was", left, WebFonts.pending.get())
        } finally {
            WebFonts.pending.decrementAndGet()
        }
    }

    private fun captureReadsTheStatisticsScene() {
        // Its fontsReady reads count only this test's font work: a count another test left up is set aside meanwhile.
        val leftover = WebFonts.pending.getAndSet(0)
        try {
            readStatisticsScene()
        } finally {
            WebFonts.pending.addAndGet(leftover)
        }
    }

    private fun readStatisticsScene() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = VitroView(activity.get(), EntityStore(), 0xFF000000.toInt())
            view.useTestSession(accessToken = { FakeHaServer.TOKEN })
            activity.get().setContentView(view)
            view.holdFirstBuildForStatesMs = 0
            val dashboard = """{"views":[{"type":"sections","sections":[{"type":"grid","cards":[
                {"type":"statistics-graph","entities":["sensor.temperature"]}
            ]}]}]}"""
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
            ShadowLooper.idleMainLooper()
            view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 720)
            val chart = VitroDump.all(view).filterIsInstance<ChartView>().single()
            var builds = 0
            chart.setScene {
                builds++
                ChartScene().apply {
                    val grid = Path().apply { moveTo(25.5f, 60f); lineTo(205f, 60f) }
                    stroke(ChartScene.Stroke(grid, 0, 1f, null))
                    text(ChartScene.Text("first", 17.5f, 60f, Paint.Align.RIGHT, 0, false))
                    text(ChartScene.Text("unit", 25.5f, 10f, Paint.Align.LEFT, 0, false))
                    text(ChartScene.Text("second", 25.5f, 30f, Paint.Align.RIGHT, 0, false))
                }
            }
            fun sample(capture: Boolean = true) = VitroDump.dump(view, 1f, captureStatistics = capture).getJSONArray("charts").getJSONObject(0)
            assertFalse(sample(capture = false).has("axis"))
            val entry = sample()
            assertEquals(0, entry.getInt("section"))
            assertEquals(chart.width, entry.getInt("w"))
            val axis = entry.getJSONObject("axis")
            assertEquals(25.5, axis.getDouble("gridLeftCss"), 0.001)
            assertEquals("[17.5,25.5]", axis.getJSONArray("tickXCss").toString())
            assertTrue(axis.getBoolean("fontsReady"))
            WebFonts.pending.incrementAndGet()
            try {
                assertFalse(sample().getJSONObject("axis").getBoolean("fontsReady"))
            } finally {
                WebFonts.pending.decrementAndGet()
            }
            assertEquals(1, builds)
            chart.setScene {
                ChartScene().apply {
                    val axisOnly = Path().apply { moveTo(1.5f, 15f); lineTo(1.5f, 200f) }
                    stroke(ChartScene.Stroke(axisOnly, 0, 1f, null))
                }
            }
            assertTrue(sample().getJSONObject("axis").isNull("gridLeftCss"))
        }
    }

    @Test
    fun connectingDoesNotSatisfyTheSlotCountBeforeTheDashboardArrives() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = VitroView(activity.get(), EntityStore(), 0xFF000000.toInt())
            view.useTestSession(accessToken = { FakeHaServer.TOKEN })
            activity.get().setContentView(view)
            fun dump(): JSONObject {
                ShadowLooper.idleMainLooper()
                view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
                view.layout(0, 0, 960, 480)
                return VitroDump.dump(view, view.resources.displayMetrics.density)
            }

            // Both #2047 captures counted the loading screen as four panels before the two stacks routed to HA.
            view.showStatus("Connecting to Home Assistant…")
            val connecting = dump()
            assertTrue(connecting.getBoolean("native"))
            val count = connecting.getJSONArray("slots").length()
            assertFalse(ScreenReadiness.ready(count, expect = 2, waitedMs = 9_000, loaded = false, otherSlots = 2))
            assertEquals(0, count)
            assertEquals(0, connecting.getJSONArray("texts").length())

            view.hideStatus()
            view.holdFirstBuildForStatesMs = 0
            val dashboard = """{"views":[{"type":"panel","cards":[{"type":"markdown","content":"Hello"}]}]}"""
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
            val cards = dump().getJSONArray("slots").length()
            assertEquals(1, cards)
            assertTrue(ScreenReadiness.ready(cards, expect = 1, waitedMs = 500, loaded = true, otherSlots = 1))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aStateBadgesNameIsReadAsDrawnEllipsisIncluded() {
        // #3414's device run, picture-elements-state-badge at every width: "not in Vitro: Temperat…". The state badge
        // draws its name on its canvas, so the dump read no text of it, and HA's cut "Temperat…" had nothing to match.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val store = EntityStore().apply {
                putLocal(EntityState("sensor.temp", "21.4", mapOf("friendly_name" to "Temperature", "unit_of_measurement" to "°C")))
            }
            val view = VitroView(activity.get(), store, 0xFF000000.toInt())
            view.useTestSession(accessToken = { FakeHaServer.TOKEN })
            activity.get().setContentView(view)
            view.holdFirstBuildForStatesMs = 0
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "panel", "cards": [{"type": "picture-elements",
                "image": "/x.png", "elements": [{"type": "state-badge", "entity": "sensor.temp", "style": {"left": "50%", "top": "50%"}}]}]}]}""")), null)
            ShadowLooper.idleMainLooper()
            view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 480)
            // Drawn once, as on the device before the dump: the card's outline, which clips the badge, takes the
            // background's bounds as it draws, and is empty before.
            view.draw(Canvas(Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888)))
            val texts = VitroDump.dump(view, view.resources.displayMetrics.density).getJSONArray("texts")
            val runs = (0 until texts.length()).map { texts.getJSONObject(it) }
            // The name as drawn, cut where CSS cuts it ("Temperat…" in the 63 px title), as the web probe reads HA's.
            assertTrue("the badge's name in the dump: $runs", runs.any { it.optString("visible") == "Temperat…" })
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun rtlEllipsizedLineBoxIncludesLeftSideEllipsis() {
        val prev = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
                val host = android.widget.FrameLayout(activity.get())
                val tv = dev.glassworks.engine.vitro.ui.GeckoCutText(activity.get()).apply {
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f)
                    setTextColor(0xFFE1E1E1.toInt())
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    includeFontPadding = false
                    // Without pageParagraph, GeckoCutText hands RTL text to Android's own END ellipsis (like dateView on device).
                    text = "12 בנובמבר 2026"
                }
                host.addView(tv, android.widget.FrameLayout.LayoutParams(72, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
                activity.get().setContentView(host)
                host.measure(MeasureSpec.makeMeasureSpec(72, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY))
                host.layout(0, 0, 72, 100)
                val layout = tv.layout
                val es = layout.getLineStart(0) + layout.getEllipsisStart(0)
                assertTrue("Hebrew date is ellipsized in 72 px", layout.getEllipsisCount(0) > 0)
                assertEquals(android.text.Layout.DIR_RIGHT_TO_LEFT, layout.getParagraphDirection(0))
                val caret = tv.compoundPaddingLeft + layout.getPrimaryHorizontal(es)
                val ew = tv.paint.measureText("…")
                val texts = org.json.JSONArray()
                VitroDump.appendTextsAndDescribed(host, 0, 1.5f, texts, org.json.JSONArray())
                val run = texts.getJSONObject(0)
                assertTrue("dump reports ellipsized ($run)", run.getBoolean("ellipsized"))
                val box = run.getJSONObject("box")
                assertTrue("RTL ellipsis widens box left of caret (box.x=${box.getInt("x")}, caret=$caret, ew=$ew)", box.getInt("x") <= (caret - ew + 1f).toInt())
                assertTrue("RTL ellipsis box does not overshoot right past caret (box.r=${box.getInt("x") + box.getInt("w")}, caret=$caret)", box.getInt("x") + box.getInt("w") >= caret.toInt())
            }
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(prev, notify = false)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
    fun rtlMushroomMediaHorizontalW150ReadsSecondaryMem() {
        val prev = dev.glassworks.engine.vitro.data.HaLocale.current
        try {
            dev.glassworks.engine.vitro.data.HaLocale.set(
                dev.glassworks.engine.vitro.data.FrontendLocale(language = "he", timeFormat = "24"),
                notify = false,
            )
            Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
                val store = EntityStore().apply {
                    putLocal(
                        dev.glassworks.engine.vitro.data.EntityState(
                            "media_player.living_room_speaker", "idle",
                            mapOf(
                                "volume_level" to 0.31,
                                "is_volume_muted" to false,
                                "media_content_type" to "music",
                                "device_class" to "speaker",
                                "friendly_name" to "Living Room Speaker",
                                "supported_features" to 8323007,
                            ),
                        ),
                    )
                }
                val view = VitroView(activity.get(), store, 0xFF000000.toInt())
                view.useTestSession(accessToken = { FakeHaServer.TOKEN })
                activity.get().setContentView(view)
                view.holdFirstBuildForStatesMs = 0
                val dashboard = """{"views":[{"type":"sections","sections":[{"type":"grid","cards":[
                    {"type":"custom:mushroom-media-player-card","entity":"media_player.living_room_speaker",
                     "layout":"horizontal","show_volume_level":true,"volume_controls":["volume_set","volume_mute"]}
                ]}]}]}"""
                view.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
                ShadowLooper.idleMainLooper()
                val card = VitroDump.all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.MushroomMediaPlayerCardView>().single()
                val primary = VitroDump.all(card).filterIsInstance<android.widget.TextView>().single { it.text.toString() == "Living Room Speaker" }
                val tv = VitroDump.all(card).filterIsInstance<android.widget.TextView>().single { it.text.toString().contains("Idle") }
                tv.text = "מצב סרק ⸱ 31%"
                val host = android.widget.FrameLayout(activity.get())
                (card.parent as? android.view.ViewGroup)?.removeView(card)
                activity.get().setContentView(host)
                host.addView(card, android.widget.FrameLayout.LayoutParams(225, 84))
                ShadowLooper.idleMainLooper()
                tv.text = "מצב סרק ⸱ 31%"
                host.measure(MeasureSpec.makeMeasureSpec(225, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(84, MeasureSpec.EXACTLY))
                host.layout(0, 0, 225, 84)
                val bmp = android.graphics.Bitmap.createBitmap(225, 84, android.graphics.Bitmap.Config.ARGB_8888)
                host.draw(android.graphics.Canvas(bmp))
                // Hebrew text already starts RTL, so bare-cut CLIP must not prepend a redundant U+200F (letterSpacing widens it by ~0.6 px).
                assertFalse("Hebrew secondary must not prepend redundant U+200F", tv.layout.text.startsWith('\u200f'))
                // English title in Hebrew RTL still needs U+200F to clip from the left.
                assertTrue("English primary in RTL still gets U+200F", primary.layout.text.startsWith('\u200f'))
                val l = tv.layout
                val at = IntArray(2).also { tv.getLocationOnScreen(it) }
                val clip = dev.glassworks.engine.vitro.device.SlotClip.visibleRect(tv, card)!!
                val contentW = tv.width - tv.compoundPaddingLeft - tv.compoundPaddingRight
                // Android aligns a right-to-left unbounded line to the right edge of its content box when scrolling.
                val scrollX = if (tv.scrollX != 0) tv.scrollX else (l.width - contentW).coerceAtLeast(0)
                val ox = (at[0] + tv.totalPaddingLeft - scrollX).toFloat()
                // Without the redundant U+200F, 'מ' sits at the right edge so its midpoint stays within SLACK of clip.left.
                val mem = ShownChars.span(l, 0, 0, ox, at[0].toFloat(), tv as? dev.glassworks.engine.vitro.ui.ExactTextClip)
                val edges = ShownChars.Edges(clip.left, clip.right, null)
                assertTrue("expected 'מ' ($mem, mid=${(mem.first + mem.second) / 2f}) to show in $clip (scrollX=$scrollX)", edges.shows(mem.first, mem.second))
                assertFalse("expected 'מ' to sit on the edge (inner empty)", edges.sure(mem.first, mem.second))
                assertTrue("expected 'מ' in outer", edges.may(mem.first, mem.second))
            }
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(prev, notify = false)
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun dumpReadsOnlyShownViewWhenHiddenPreparedSiblingsStandInFront() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val store = EntityStore()
            store.putLocal(EntityState("light.shown_1", "on", mapOf("friendly_name" to "Shown One")))
            store.putLocal(EntityState("light.shown_2", "on", mapOf("friendly_name" to "Shown Two")))
            store.putLocal(EntityState("light.hidden_sec", "on", mapOf("friendly_name" to "Hidden Section")))
            val view = VitroView(activity.get(), store, Color.BLACK)
            view.useTestSession(accessToken = { FakeHaServer.TOKEN })
            view.resourcesList = emptyList()
            view.idlePreparer.memoryInfo = {
                dev.glassworks.engine.vitro.ui.IdleViewPreparer.MemorySnapshot(
                    availMem = 2_048L shl 20,
                    threshold = 256L shl 20,
                    totalMem = 4_096L shl 20,
                    lowMemory = false,
                )
            }
            view.darkMode = true
            view.holdFirstBuildForStatesMs = 0
            activity.get().setContentView(view)
            val dashboard = """{
                "views": [
                    {"title": "Empty Masonry", "path": "empty-masonry", "cards": []},
                    {"title": "Hidden Sections", "path": "hidden-sec", "type": "sections", "sections": [{"type": "grid", "cards": [{"type": "tile", "entity": "light.hidden_sec"}]}]},
                    {"title": "Shown Sections", "path": "shown-sec", "type": "sections", "sections": [{"type": "grid", "cards": [
                        {"type": "tile", "entity": "light.shown_1",
                         "tap_action": {"action": "navigate", "navigation_path": "/lovelace/hidden-sec"}},
                        {"type": "tile", "entity": "light.shown_2"}
                    ]}]}
                ]
            }"""
            val cfg = LovelaceParser.parseDashboard(JSONObject(dashboard))
            view.setDashboard(cfg, "empty-masonry")
            view.navigateToView("shown-sec")
            ShadowLooper.idleMainLooper()
            view.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
            view.layout(0, 0, 1080, 800)

            // The visited masonry view and one prepared link are both attached and hidden.
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(dev.glassworks.engine.vitro.ui.IdleViewPreparer.IDLE_DELAY_MS + 1_000L))
            val hiddenMasonry = view.viewCache[0]!!
            val hiddenSections = view.viewCache[1]!!
            val shownSections = view.viewCache[2]!!
            assertEquals(View.GONE, hiddenMasonry.visibility)
            assertEquals(View.GONE, hiddenSections.visibility)
            assertEquals(setOf(1), view.viewCache.preparedViews)

            // Put both hidden views before the shown view in contentHost to cover both sibling orders.
            view.contentHost.removeView(hiddenMasonry)
            view.contentHost.removeView(hiddenSections)
            view.contentHost.addView(hiddenMasonry, 0)
            view.contentHost.addView(hiddenSections, 1)
            assertTrue(view.contentHost.indexOfChild(hiddenMasonry) < view.contentHost.indexOfChild(shownSections))
            assertTrue(view.contentHost.indexOfChild(hiddenSections) < view.contentHost.indexOfChild(shownSections))

            view.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
            view.layout(0, 0, 1080, 800)
            view.draw(Canvas(Bitmap.createBitmap(1080, 800, Bitmap.Config.ARGB_8888)))

            val slots = VitroDump.slots(view)
            assertEquals("VitroDump.slots must read the 2 shown cards, not hidden prepared views", 2, slots.size)
            val dump = VitroDump.dump(view, view.resources.displayMetrics.density)
            assertEquals(2, dump.getJSONArray("slots").length())
            val texts = (0 until dump.getJSONArray("texts").length()).map { dump.getJSONArray("texts").getJSONObject(it).getString("visible") }
            assertTrue("Expected Shown One in $texts", texts.any { "Shown One" in it })
            assertTrue("Expected Shown Two in $texts", texts.any { "Shown Two" in it })
            assertFalse("Hidden Section must not appear in $texts", texts.any { "Hidden Section" in it })
        }
    }

    @Test
    @Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun vitroDumpReportsVerticalCutAmountAndClipsAndCoversEnergyStyleOverlays() {
        // #4675 + #4767: a vertically clipped one-line TextView emits cut/cutTop; windowClip drops off-screen texts;
        // overlayHost/overlayRect drops texts centered behind it and marks top-straddling lines as cutBottom.
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val root = android.widget.FrameLayout(activity.get()).apply { clipChildren = true }
            val scroller = android.widget.FrameLayout(activity.get()).apply { clipChildren = true }
            val clipped = android.widget.TextView(activity.get()).apply {
                text = "7"
                textSize = 20f
                includeFontPadding = false
            }
            val offScreen = android.widget.TextView(activity.get()).apply {
                text = "Below"
                textSize = 14f
            }
            val behind = android.widget.TextView(activity.get()).apply {
                text = "Grid export"
                textSize = 14f
            }
            val footer = android.widget.FrameLayout(activity.get())
            val footerLabel = android.widget.TextView(activity.get()).apply {
                text = "Today"
                textSize = 14f
            }
            footer.addView(footerLabel)
            scroller.addView(clipped, android.widget.FrameLayout.LayoutParams(100, 40).apply { topMargin = -8 })
            root.addView(scroller, android.widget.FrameLayout.LayoutParams(200, 100).apply { topMargin = 20 })
            root.addView(behind, android.widget.FrameLayout.LayoutParams(200, 30).apply { topMargin = 140 })
            root.addView(footer, android.widget.FrameLayout.LayoutParams(200, 60).apply { topMargin = 130 })
            root.addView(offScreen, android.widget.FrameLayout.LayoutParams(200, 30).apply { topMargin = 260 })
            activity.get().setContentView(root)
            root.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY))
            root.layout(0, 0, 300, 300)
            val at = IntArray(2).also(root::getLocationOnScreen)
            val fa = IntArray(2).also(footer::getLocationOnScreen)
            val footerRect = android.graphics.Rect(fa[0], fa[1], fa[0] + footer.width, fa[1] + footer.height)
            val viewport = android.graphics.Rect(at[0], at[1], at[0] + 300, at[1] + 220)
            val texts = org.json.JSONArray()
            val described = org.json.JSONArray()
            VitroDump.appendTextsAndDescribed(root, 0, 1.5f, texts, described, footer, footerRect, windowClip = viewport)
            val list = (0 until texts.length()).map { texts.getJSONObject(it) }
            assertEquals(listOf("7", "Today"), list.map { it.getString("visible") })
            val seven = list.first()
            assertTrue("expected cut=true on $seven", seven.optBoolean("cut"))
            assertTrue("expected positive cutTop on $seven", seven.optInt("cutTop", 0) >= 6)
        }
    }
}
