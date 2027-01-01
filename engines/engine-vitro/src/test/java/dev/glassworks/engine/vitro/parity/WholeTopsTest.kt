/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.device.WholeTops
import dev.glassworks.engine.vitro.useTestSession
import org.json.JSONArray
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

/**
 * The device run's alignment ([WholeTops]) after every layout pass from a screen's first one, through its data arriving
 * and its entities changing: it never feeds back into what the view does. A card 83.6 px down ends as it does at the top
 * of a screen with no alignment at all, and a whole dashboard keeps every card where the view put it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WholeTopsTest {
    private val root = ParityFiles.committed
    private val frame = ParityFrame.load().first { it.id == "s1" }

    // Each failed in #3501's device run: a card with nothing yet to be exact about, or in a slot, was marked for layout and
    // never measured, so its next request was lost.
    @Test fun aGraphDrawnOnceItsHistoryArrives() = same("ignored-keys-history-graph", "history-graph-legend-more", "s-statistics-graph-base", "mini-graph-card")
    @Test fun aPlayerThatBecomesUnavailable() = same("t-media-control-available-to-unavailable", "t-media-control-unavailable-to-available", "t-media-control-added-to-removed", "t-media-control-removed-to-added")
    @Test fun aListsLinesFollow() = same("rtl-he-markdown-list", "markdown-basic", "markdown-list-cell", "s-markdown-title-living-room")
    @Test fun aCardInNoRowsKeepsItsBorders() = same("s-mushroom-template-primary-empty", "s-mushroom-template-primary-null", "s-mushroom-template-primary-unset")
    @Test fun othersThatChange() = same("t-stack-in-added-to-removed", "t-vertical-stack-added-to-removed", "t-logbook-added-to-removed", "t-todo-list-added-to-removed", "t-light-available-to-unavailable", "t-thermostat-available-to-unavailable")

    private fun same(vararg ids: String) {
        val off = ArrayList<String>()
        for (id in ids.filter { root.resolve("corpus/$it.json").isFile }) {
            val alone = render(id, spacer = false, aligned = false)
            val moved = render(id, spacer = true, aligned = true)
            if (alone != moved) off += "$id\n--- at a whole top\n${alone.take(1500)}\n--- aligned\n${moved.take(1500)}"
        }
        assertEquals("${off.size} differ:\n${off.joinToString("\n\n")}", 0, off.size)
    }

    /** [id]'s card as drawn: under a Markdown card 83.6 px tall with [spacer], aligned as HA's page has it with [aligned]. */
    private fun render(id: String, spacer: Boolean, aligned: Boolean): String {
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val json = JSONObject(root.resolve("corpus/$id.json").readText())
        val cards = listOfNotNull(JSONObject("""{"type":"markdown","content":"One line"}""").takeIf { spacer }, json.getJSONObject("card"))
        json.remove("card")
        json.put("view_config", JSONObject().put("type", "sections").put("max_columns", 1)
            .put("sections", JSONArray(cards.map { JSONObject().put("type", "grid").put("cards", JSONArray().put(it)) })))
        val case = ParityCase.parse(id, json)
        val ref = ParityReference.find(root, frame, case)
        return Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val web = WholeTops.Web(cards.indices.map { it == cards.lastIndex })
            val renderer = ParityRenderer(activity.get(), frame, root, ParityShared.load(root))
            if (aligned) renderer.afterLayout = { view -> WholeTops(view, web).onGlobalLayout() }
            val drawn = renderer.render(case, ref, drawBitmap = false, probeDisabledTaps = false)
            val card = drawn.slotViews.lastOrNull() ?: return@use "no card"
            assertTrue("$id is drawn", card.height > 0)
            drawnAs(card)
        }
    }

    @Test fun aCachedScreensAnswerReplacesTheLastDrawnOnes() {
        fun read(w: WholeTops.Web) = w.count to (0..3).map(w::whole)
        val drawn = JSONObject("""{"slots":[{"wholeTop":true},{},{"wholeTop":true}]}""")
        assertEquals(3 to listOf(true, false, true, false), read(WholeTops.Web.of(drawn)))
        // The next screen is a hit with other slots, then one with none: nothing of the drawn one is left.
        assertEquals(2 to listOf(false, true, false, false), read(WholeTops.Web.cached(JSONObject("""{"skipWeb":true,"webWholeTops":[false,true]}"""))))
        assertEquals(0 to listOf(false, false, false, false), read(WholeTops.Web.cached(JSONObject("""{"skipWeb":true}"""))))
    }

    @Test fun aHomesCardsStayWhereTheViewPutsThem() {
        // `view/d-sections-home`: its second row of sections starts right on 806.5 px, under a player 300.1 px tall.
        val case = ParityCase.parse("d-sections-home", JSONObject(root.resolve("corpus/d-sections-home.json").readText()))
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        fun tops(aligned: Boolean): List<Pair<Int, Boolean>> = Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val renderer = ParityRenderer(activity.get(), frame, root, ParityShared.load(root))
            if (aligned) renderer.afterLayout = { view ->
                val slots = VitroDump.vitroView(view)?.let(VitroDump::slots).orEmpty()
                WholeTops(view, WholeTops.Web(slots.map { (v, _) -> v !is TileCardView })).onGlobalLayout()
            }
            renderer.render(case, ParityReference.find(root, frame, case), drawBitmap = false, probeDisabledTaps = false)
                .slotViews.map { v -> IntArray(2).also(v::getLocationInWindow)[1] to (v.height > 0) }
        }
        val own = tops(aligned = false)
        assertTrue("cards at a fraction", own.size > 10)
        assertEquals(own, tops(aligned = true))
    }

    private fun drawnAs(card: View): String = ParityViews.all(card).joinToString("\n") { v ->
        val at = if (v === card) "${v.width}x${v.height}" else "${v.left},${v.top} ${v.width}x${v.height} ${v.translationY}"
        "${v.javaClass.simpleName} $at ${(v as? TextView)?.baseline ?: ""}${if (v.isShown) "" else " hidden"}"
    }

    @Test fun alignedCenteredSectionsZeroHorizontalOriginAndReroundWidth() {
        // Draw 12 #4795 regressions: devicepage.mjs `align` shifts centered non-tile cells to whole device pixels,
        // so WholeTops must zero originFraction and re-round exactWidthCss from 0 on aligned slots only.
        fun withCentered(qualifiers: String, widthPx: Int, maxColumns: Int, spans: List<Int>, check: (View, List<View>) -> Unit) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            val sections = JSONArray(spans.map { span ->
                JSONObject().put("type", "grid").put("column_span", span)
                    .put("cards", JSONArray().put(JSONObject("""{"type":"markdown","content":"Hi","grid_options":{"columns":"full"}}""")))
            })
            val view = JSONObject().put("type", "sections").put("max_columns", maxColumns).put("theme", "Device parity grid").put("sections", sections)
            val theme = dev.glassworks.engine.vitro.theme.ThemeCatalog(
                defaultTheme = "Device parity grid",
                defaultDarkTheme = "Device parity grid",
                themes = mapOf("Device parity grid" to dev.glassworks.engine.vitro.theme.ThemeCatalog.ThemeDefinition(base = mapOf(
                    "ha-view-sections-column-min-width" to "150px",
                    "ha-view-sections-column-max-width" to "150px",
                    "ha-view-sections-column-gap" to "24px",
                ))),
            )
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, dev.glassworks.engine.vitro.data.EntityStore(), 0).apply {
                    useTestSession()
                    holdFirstBuildForStatesMs = 0
                    applyKiosk(JSONObject().put("hideHeader", true).put("hideSidebar", true))
                    setThemes(theme)
                    setDashboard(dev.glassworks.engine.vitro.model.LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
                }
                activity.setContentView(vv)
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                repeat(2) {
                    vv.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY))
                    vv.layout(0, 0, widthPx, 2400)
                    org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
                val slots = VitroDump.slots(vv).map { it.first }
                assertEquals(spans.size, slots.size)
                check(vv, slots)
            }
        }

        // 1) Single-column centered at 1.5x odd leftover (1620 px, start=697.5 -> f=-0.5, w=225).
        withCentered("w1080dp-h1600dp-hdpi", 1620, 1, listOf(1)) { v1, s1 ->
            assertEquals(-0.5f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(s1[0]), 1e-4f)
            assertEquals(225, s1[0].width)
            WholeTops(v1, WholeTops.Web(listOf(true))).onGlobalLayout()
            assertEquals(0f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(s1[0]), 1e-4f)
            assertEquals(225, s1[0].width)
        }

        // 2) Three-column centered at 1.5x odd leftover (1620 px, start=436.5 -> f=-0.5, 497.8 CSS px -> 746 unaligned, 747 aligned).
        withCentered("w1080dp-h1600dp-hdpi", 1620, 3, listOf(3)) { v3, s3 ->
            assertEquals(-0.5f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(s3[0]), 1e-4f)
            assertEquals(746, s3[0].width)
            WholeTops(v3, WholeTops.Web(listOf(true))).onGlobalLayout()
            assertEquals(0f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(s3[0]), 1e-4f)
            assertEquals(747, s3[0].width)
            assertTrue("aligned ExactHeight card keeps positive height", s3[0].height > 0)
        }

        // 2b) Non-ExactHeight card (e.g. energy-usage-graph) whose width changes 746 -> 747 must keep its measured height, not 0.
        RuntimeEnvironment.setQualifiers("w1080dp-h1600dp-hdpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val grid = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 36, 12f, 12f, stretch = true)
            grid.sectionBounds(436.5, 747.0)
            val card = object : View(activity) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 550)
                }
            }
            grid.addView(card, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(36, full = true))
            grid.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST))
            grid.layout(0, 0, 747, 1000)
            assertEquals(-0.5f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(card), 1e-4f)
            assertEquals(746, card.width)
            assertEquals(550, card.height)
            WholeTops(grid, WholeTops.Web.NONE).align(card)
            assertEquals(0f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(card), 1e-4f)
            assertEquals(747, card.width)
            assertEquals(550, card.height)
        }

        // 2c) RTL ChartView in a 150 CSS px cell at 1.5x (originFraction -0.5 -> 0, unchanged 225 px width):
        // canvasLeft flips -1 -> 0 and sx flips to 1.0, so ensureScene() must still invalidate() the view.
        RuntimeEnvironment.setQualifiers("w1080dp-h1600dp-hdpi")
        val savedLocale = dev.glassworks.engine.vitro.data.HaLocale.current
        try {
            dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val grid = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 12, 12f, 12f, stretch = true)
                grid.sectionBounds(697.5, 225.0)
                var invalidates = 0
                val chart = dev.glassworks.engine.vitro.cards.ChartView(activity, 1.5f)
                chart.setScene {
                    dev.glassworks.engine.vitro.cards.ChartScene().apply {
                        rect(dev.glassworks.engine.vitro.cards.ChartScene.Rect(android.graphics.RectF(0f, 0f, 10f, 10f), android.graphics.Color.RED))
                    }
                }
                val card = object : android.widget.FrameLayout(activity) {
                    override fun onDescendantInvalidated(child: View, target: View) {
                        if (target === chart) invalidates++
                        super.onDescendantInvalidated(child, target)
                    }
                }.apply {
                    setPadding(25, 0, 25, 0)
                    addView(chart, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 150))
                }
                grid.addView(card, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(12, full = true))
                activity.setContentView(grid)
                grid.measure(View.MeasureSpec.makeMeasureSpec(225, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
                grid.layout(0, 0, 225, 400)
                assertEquals(-0.5f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(card), 1e-4f)
                assertEquals(175, chart.width)
                fun pixel14(): Int = android.graphics.Bitmap.createBitmap(175, 20, android.graphics.Bitmap.Config.ARGB_8888)
                    .also { chart.draw(android.graphics.Canvas(it)) }.getPixel(14, 5)
                assertTrue("canvasLeft=-1 leaves px 14 mostly clear (edge at 14.09)", android.graphics.Color.alpha(pixel14()) < 32)
                invalidates = 0
                WholeTops(grid, WholeTops.Web.NONE).align(card)
                assertEquals(0f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(card), 1e-4f)
                assertTrue("RTL ChartView invalidated when originFraction changed at unchanged width", invalidates > 0)
                assertEquals("canvasLeft=0 draws red at px 14", android.graphics.Color.RED, pixel14())
            }
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(savedLocale, notify = false)
        }

        // 3) 1.25x zoom at 1620 px (6 cols, start=172.5): slot 3 (w150) starts at whole 825.0 and keeps width 188,
        // while aligned slot 2 (w498, start=172.5) zeroes originFraction to 0.
        withCentered("w1296dp-h1600dp-200dpi", 1620, 6, listOf(4, 2, 3, 1)) { vz, sz ->
            assertEquals(-0.5f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(sz[2]), 1e-4f)
            assertEquals(0f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(sz[3]), 1e-4f)
            assertEquals(188, sz[3].width)
            WholeTops(vz, WholeTops.Web(listOf(true, true, true, false))).onGlobalLayout()
            assertEquals(0f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(sz[2]), 1e-4f)
            assertEquals(622, sz[2].width)
            assertEquals(0f, dev.glassworks.engine.vitro.ui.ExactOrigin.of(sz[3]), 1e-4f)
            assertEquals(188, sz[3].width)
        }
    }
}
