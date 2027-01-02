/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartTip
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartZoomSlider
import dev.glassworks.engine.vitro.cards.DeviceBars
import dev.glassworks.engine.vitro.cards.DevicePie
import dev.glassworks.engine.vitro.cards.DeviceSlice
import dev.glassworks.engine.vitro.cards.EnergyChart
import dev.glassworks.engine.vitro.cards.EnergyInk
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.LegendItem
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileForecastCommon
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.cards.cameraPlaceholder
import dev.glassworks.engine.vitro.cards.historyEntry
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.energy.EnergyAxis
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergyPoint
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

/** Colors as a stack answers and withdraws its variables, including an already painted chart (#5293). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailInkTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null

    private inline fun <reified T> View.all() = ParityViews.all(this).filterIsInstance<T>().toList()

    private fun probe(local: String = "", entity: String = "light.desk", check: (TileCardView, (Boolean) -> Unit) -> Unit) {
        store.putLocal(EntityState(entity, if (entity == "timer.oven") "idle" else "unavailable", emptyMap()))
        val session = view.useTestSession(testSession(store,
            haConfig = { JSONObject().put("version", "2026.12.1") },
            subscribeTemplate = { _, send -> answer = send; { answer = null } },
        ))
        val stack = JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},
            "cards":[{"type":"tile","entity":"$entity"}]}""")
        if (local.isNotEmpty()) stack.getJSONArray("cards").getJSONObject(0).put("card_mod", JSONObject().put("style", "ha-card { $local }"))
        val root = view.buildCard(LovelaceParser.parseCard(stack), testContext(activity, store, session = session), false)
        try {
            check(root.all<TileCardView>().single()) { styled ->
                val css = if (!styled) "" else """
                    --ha-color-fill-neutral-quiet-resting: lime; --ha-color-on-neutral-normal: cyan;
                    --primary-text-color: red; --secondary-text-color: blue; --white-color: lime; --divider-color: cyan; --card-background-color: lime;
                    --info-color: cyan; --warning-color: lime; --success-color: magenta; --error-color: blue;
                """
                checkNotNull(answer).invoke(":host { $css }")
                shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            releaseBuildListeners(root)
        }
    }

    @Test fun localChartFillAndGridColorsAlsoReachTheCardSurface() = probe { tile, send ->
        fun colors() = tile.cardTheme.run { cardBackgroundColor to cardBorderColor }
        val before = colors()
        send(true)
        assertEquals(Color.GREEN to Color.CYAN, colors())
        send(false)
        assertEquals(before, colors())
    }

    @Test fun aBadgesWhiteAndTheForecastAndCameraSecondaryColorFollowTheStack() = probe { tile, send ->
        val ctx = tile.cardContext
        val label = TileForecastCommon.makeLabelView(ctx, "Mon")
        val camera = checkNotNull(cameraPlaceholder(ctx))
        tile.addView(label)
        tile.addView(camera)
        fun colors() = listOf(tile.all<MdiIconView>().single { it.icon == "mdi:exclamation-thick" }.tintColor,
            label.currentTextColor, camera.all<MdiIconView>().single().tintColor)
        val before = colors()
        repeat(2) {
            send(true)
            assertEquals(listOf(Color.GREEN, Color.BLUE, Color.BLUE), colors())
        }
        send(false)
        assertEquals(before, colors())
    }

    @Test fun alertIconsAndTintsFollowTheirSeverityAndWordsInheritTheCard() = probe("color: magenta;") { tile, send ->
        val alerts = listOf("info", "warning", "success", "error").map { type ->
            HaAlert(tile.cardContext, type).apply { bind("Notice"); tile.addView(this) }
        }
        fun colors() = alerts.map { it.all<MdiIconView>().single().tintColor }
        val before = colors()
        send(true)
        assertEquals(listOf(Color.CYAN, Color.GREEN, Color.MAGENTA, Color.BLUE), colors())
        alerts.forEachIndexed { i, alert ->
            assertEquals(Color.MAGENTA, alert.all<TextView>().single().currentTextColor)
            assertEquals(colors()[i] and 0xffffff, (alert.foreground as GradientDrawable).color!!.defaultColor and 0xffffff)
        }
        send(false)
        assertEquals(before, colors())
    }

    @Test fun aShownChartRepaintsItsUnitAndDividerAndKeepsTheSeriesColor() = probe { tile, send ->
        val ctx = tile.cardContext
        val host = ZoomableChart(ctx)
        val entry = historyEntry(ctx, host, timeline = false, first = false)
        tile.addView(entry)
        val divider = (entry as android.view.ViewGroup).getChildAt(0)
        host.draw(160f) { _, w, h -> HaLineChart.blankStatisticsScene("hPa", w, h, ctx) }
        host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 360, 160)
        val legend = ChartLegendView(ctx)
        tile.addView(legend)
        legend.setItems(listOf(LegendItem("x", "Office", Color.YELLOW, "1017")))
        fun colors(): List<Int> {
            val scene = checkNotNull(host.chart.builtScene)
            fun label(text: String) = legend.all<TextView>().single { it.text.toString() == text }.currentTextColor
            return listOf(scene.texts.single().color, scene.strokes.single().color, label("Office"), label("1017"),
                legend.all<MdiIconView>().single { it.icon == "mdi:check-circle" }.tintColor)
        }
        val before = colors()
        repeat(2) {
            send(true)
            assertEquals(listOf(Color.RED, Color.CYAN, Color.RED, Color.BLUE, Color.YELLOW), colors())
            assertEquals(Color.CYAN, (divider.background as android.graphics.drawable.ColorDrawable).color)
            host.again()
            assertEquals(Color.RED, colors().first())
        }
        send(false)
        assertEquals(before, colors())
    }

    @Test fun energyAxesAndDeviceLabelsFollowTheCard() = probe { tile, send ->
        val ctx = tile.cardContext
        val series = EnergySeries("a", "A", "s", EnergyColor("--energy-solar-color"), false,
            (0..23).map { EnergyPoint(it * 3600000L + 1800000L, 1.0 + it) })
        val layout = EnergyChart(listOf(series), EnergyAxis(0L, 86400000L, null), "kWh").Layout(480f, 240f)
        val devices = listOf(DeviceSlice("Desk", Color.YELLOW, 2.0, null, null))
        fun colors(): List<Int> {
            val chart = layout.scene(EnergyInk(ctx))
            val bars = DeviceBars.scene(devices, false, 480f, 300f, false, ctx).scene
            val pie = DevicePie(devices, false, listOf("Total"), false).scene(480f, 300f, ctx).scene
            return listOf(chart.texts.first { it.text == "kWh" }.color, chart.strokes.first().color,
                layout.pointer(layout.times.first(), ctx).strokes.first().color,
                bars.texts.first().color, bars.strokes.first().color, pie.texts.first { it.text == "Desk" }.color,
                pie.texts.first { it.text == "Total" }.color, pie.order.filterIsInstance<ChartScene.Text>().first { it.border > 0f }.color)
        }
        val before = colors()
        send(true)
        assertEquals(listOf(Color.RED, Color.CYAN, Color.CYAN, Color.RED, Color.CYAN, Color.RED, Color.BLUE, Color.GREEN), colors())
        send(false)
        assertEquals(before, colors())
    }

    /** 2027.1's names beside the bars: the shown and the hidden one, their circles, and the axis next to them. */
    @Test fun theNamesBesideTheBarsFollowTheCard() = probe { tile, send ->
        val ctx = tile.cardContext
        val devices = listOf(DeviceSlice("Desk", Color.YELLOW, 2.0, null, null))
        val legend = ChartLegendView(ctx).apply {
            beside = DeviceBars.BESIDE
            onToggle = { _, _ -> }
            hidden = setOf("lamp")
            setItems(listOf(LegendItem("desk", "Desk", Color.YELLOW, null), LegendItem("lamp", "Lamp", Color.GREEN, null)))
        }
        tile.addView(legend)
        fun colors(): List<Int> {
            fun name(text: String) = legend.all<TextView>().single { it.text.toString() == text }.currentTextColor
            fun circle(icon: String) = checkNotNull(legend.all<MdiIconView>().single { it.icon == icon }.tintColor)
            val bars = DeviceBars.scene(devices, false, 300f, 106f, false, ctx, "L", rows = 2).scene
            return listOf(name("Desk"), name("Lamp"), circle("mdi:check-circle"), circle("mdi:circle-outline"),
                bars.texts.first { it.text == "L" }.color, bars.strokes.first().color)
        }
        val before = colors()
        send(true)
        assertEquals(listOf(Color.RED, Color.BLUE, Color.YELLOW, Color.BLUE, Color.RED, Color.CYAN), colors())
        send(false)
        assertEquals(before, colors())
    }

    @Test fun legendOverflowFillIsComputedAtTheRoot() = probe { tile, send ->
        val legend = ChartLegendView(tile.cardContext)
        tile.addView(legend)
        legend.setItems((1..12).map { LegendItem("$it", "Office $it", Color.YELLOW, null) })
        legend.measure(View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        legend.layout(0, 0, 180, legend.measuredHeight)
        val icon = legend.all<MdiIconView>().single { it.icon == "mdi:chevron-down" }
        val pill = (icon.parent as View).background as GradientDrawable
        val fill = pill.color!!.defaultColor
        send(true)
        assertEquals(Color.RED, icon.tintColor)
        assertEquals(fill, pill.color!!.defaultColor)
    }

    @Test fun blankAxisWithoutZoomAlsoRepaints() = probe { tile, send ->
        val ctx = tile.cardContext
        val host = ZoomableChart(ctx)
        tile.addView(host)
        host.chart.heightCss = 160f
        host.chart.setSizedScene { w, h -> HaLineChart.blankStatisticsScene("hPa", w, h, ctx) }
        host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 360, 160)
        send(true)
        assertEquals(Color.RED, host.chart.builtScene!!.texts.single().color)
    }

    @Test fun invalidTooltipFillIsNeverTheTextColor() {
        val ctx = testContext(activity, store, cardVars = mapOf("card-background-color" to "not-a-color"))
        val tip = ChartTips.Box(ctx, ChartTip(listOf(ChartTip.Part("Office", emptyList()))), 320f)
        assertEquals(Color.TRANSPARENT, (tip.background as GradientDrawable).color!!.defaultColor)
    }

    @Test fun zoomControlsKeepTheirCurrentRangeWhileTheColorsChange() = probe { tile, send ->
        val slider = ChartZoomSlider(tile.cardContext, {}, {}, {})
        tile.addView(slider)
        fun colors() = listOf(slider, slider.getChildAt(0)).map { (it.background as GradientDrawable).color!!.defaultColor }
        val before = colors()
        val zoom = slider.zoom
        send(true)
        assertEquals(listOf(Color.GREEN, Color.CYAN), colors())
        send(false)
        assertEquals(before, colors())
        assertEquals(zoom, slider.zoom)
    }

    @Test fun timerFlashFollowsALateErrorColorAndGivesTheIconBack() = probe(entity = "timer.oven") { tile, send ->
        val icon = tile.all<MdiIconView>().single()
        val before = icon.tintColor
        tile.paintTileIcon(Color.YELLOW)
        send(true)
        assertEquals(Color.BLUE, icon.tintColor)
        tile.paintTileIcon(null)
        send(false)
        assertEquals(before, icon.tintColor)
    }

    // An override on the card wins from the first draw, including the labels of a hidden series.
    private fun firstDraw() {
        val catalog = ThemeCatalog.parse(JSONObject("""{"themes":{"Page":{"modes":{
            "dark":{"primary-text-color":"#aabbee","secondary-text-color":"#bbeeaa","card-background-color":"#223344"},
            "light":{"primary-text-color":"#332255","secondary-text-color":"#447733","card-background-color":"#ffeedd"}
        }}}}"""))
        for (dark in listOf(false, true)) for (local in listOf(false, true)) {
            val theme = testTheme(dark, catalog, "Page")
            val vars = if (local) mapOf("primary-text-color" to "red", "secondary-text-color" to "blue", "card-background-color" to "lime") else emptyMap()
            val ctx = testContext(activity, store, theme, cardVars = vars)
            val legend = ChartLegendView(ctx).apply {
                hidden = setOf("x")
                setItems(listOf(LegendItem("x", "Quiet", Color.YELLOW, null)))
            }
            val main = if (local) Color.RED else Color.parseColor(if (dark) "#aabbee" else "#332255")
            val secondary = if (local) Color.BLUE else Color.parseColor(if (dark) "#bbeeaa" else "#447733")
            assertEquals(main, HaLineChart.blankStatisticsScene("hPa", 360f, 160f, ctx).texts.single().color)
            assertEquals(secondary, legend.all<TextView>().single { it.text.toString() == "Quiet" }.currentTextColor)
            assertEquals(secondary, legend.all<MdiIconView>().single { it.icon == "mdi:circle-outline" }.tintColor)
            val tip = ChartTips.Box(ctx, ChartTip(listOf(ChartTip.Part("Office", emptyList()))), 320f)
            val background = if (local) Color.GREEN else Color.parseColor(if (dark) "#223344" else "#ffeedd")
            assertEquals(background, (tip.background as GradientDrawable).color!!.defaultColor)
        }
    }

    @Test fun firstDrawAtOne() = firstDraw()
    @Test @Config(qualifiers = "213dpi") fun firstDrawAtOneAndAThird() = firstDraw()
    @Test @Config(qualifiers = "hdpi") fun firstDrawAtOneAndAHalf() = firstDraw()
    @Test @Config(qualifiers = "xhdpi") fun firstDrawAtTwo() = firstDraw()
    @Test @Config(qualifiers = "420dpi") fun firstDrawAtTwoAndFiveEighths() = firstDraw()

    @Test fun nearerSecondaryWinsEvenAfterWithdrawal() = probe("--secondary-text-color: magenta;") { tile, send ->
        val label = TileForecastCommon.makeLabelView(tile.cardContext, "Mon")
        tile.addView(label)
        for (active in listOf(false, true, false)) {
            send(active)
            assertEquals(Color.MAGENTA, label.currentTextColor)
        }
    }
}
