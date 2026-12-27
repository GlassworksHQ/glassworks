/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EnergyCardView
import dev.glassworks.engine.vitro.cards.EnergyDistributionCardView
import dev.glassworks.engine.vitro.cards.EnergyGaugeCardView
import dev.glassworks.engine.vitro.cards.EnergyGridBalanceCardView
import dev.glassworks.engine.vitro.cards.GaugeCanvasView
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.StatisticValue
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.ExactHeight
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class EnergyGaugeDensityTest {
    private val densities = listOf(1f, 4f / 3, 1.5f, 2f, 2.625f, 3f)
    private val home = EnergyData(
        0, null, EnergyPrefs.parse(JSONObject("""{"energy_sources":[
            {"type":"grid","stat_energy_from":"s.in","stat_energy_to":"s.out"},
            {"type":"solar","stat_energy_from":"s.sun"}]}""")), EnergyInfo.EMPTY,
        mapOf("s.in" to 1.95, "s.out" to 2.7, "s.sun" to 8.5).mapValues { listOf(StatisticValue(0, 3600000L, it.value)) },
        emptyMap(),
    )

    private fun at(dp: Float): Context {
        val config = Configuration().apply { densityDpi = (dp * 160).roundToInt() }
        val context = RuntimeEnvironment.getApplication().createConfigurationContext(config)
        // App zoom can be exactly 4/3, between Android's integer density settings.
        context.resources.displayMetrics.density = dp
        return context
    }

    private fun View.size(width: Int) {
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun View.children(): List<View> = if (this !is ViewGroup) emptyList() else
        (0 until childCount).map(::getChildAt).filter { it.visibility == View.VISIBLE }.flatMap { listOf(it) + it.children() }

    private fun measure(card: EnergyCardView, width: Int, label: String) {
        card.show(home)
        card.size(width)
        val exact = (card as ExactHeight).exactHeightPx
        val message = "$label ${card.javaClass.simpleName} exact=$exact"
        assertTrue(message, exact.isFinite() && exact > 0f)
        assertEquals(message, exact.roundToInt(), card.measuredHeight)
    }

    @Test fun naturalHeightsAndTheVisibleGaugeFollowDensityAndTheme() {
        val custom = ThemeCatalog.ThemeDefinition(base = mapOf("ha-card-header-font-size" to "21.25px", "ha-font-size-m" to "16px"))
        val themed = testTheme(catalog = ThemeCatalog(themes = mapOf("large" to custom)), name = "large")
        for (dp in densities) for (theme in listOf(testTheme(), themed)) {
            val ctx = testContext(at(dp), theme = theme)
            assertEquals(dp, ctx.dp, 0f)
            val label = "density=$dp fontScale=${theme.fontScale}"
            fun config(type: String, title: String = "") = LovelaceParser.parseCard(JSONObject().put("type", type).put("title", title))
            for (title in listOf("Energy", "Electricity distribution and production")) {
                val distribution = EnergyDistributionCardView(ctx, config("energy-distribution", title))
                measure(distribution, (310 * dp).roundToInt(), label)
                val text = distribution.children().filterIsInstance<TextView>().first { it.text.startsWith("Electricity") || it.text.startsWith("Energy") }
                assertEquals(label, if (title == "Energy") 1 else 2, text.lineCount)
            }
            measure(EnergyGridBalanceCardView(ctx, config("energy-grid-balance")), (310 * dp).roundToInt(), label)
            val card = EnergyGaugeCardView(ctx, config("energy-solar-consumed-gauge"), EnergyGaugeCardView.Kind.SOLAR)
            measure(card, (228 * dp).roundToInt(), label)
            val dial = card.children().filterIsInstance<GaugeCanvasView>().single()
            val name = card.children().filterIsInstance<TextView>().single()
            assertTrue(label, name.text.isNotBlank() && name.layout.getEllipsisCount(0) == 0)
            assertTrue(label, dial.top >= 0 && dial.bottom <= name.top && name.bottom <= (dial.parent as View).height)
            assertTrue(label, name.layout.height <= name.height && name.layout.getLineEnd(name.lineCount - 1) == name.text.length)
            dial.readValue()
        }
    }

    private fun GaugeCanvasView.readValue(): Pair<Float, Float> {
        var value: Pair<Float, Float>? = null
        draw(object : Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)) {
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                val bounds = Rect()
                paint.getTextBounds(text, 0, text.length, bounds)
                assertTrue("$text $bounds at $y in $height", y + bounds.top >= 0 && y + bounds.bottom <= height)
                assertTrue("$text at $x in $width", paint.measureText(text) / 2 <= minOf(x, width - x))
                value = paint.textSize to y
            }
        })
        return requireNotNull(value)
    }
}
