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
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.StatisticValue
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.floor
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

    private fun config(type: String, title: String = "") =
        LovelaceParser.parseCard(JSONObject().put("type", type).put("title", title))

    private fun measure(card: EnergyCardView, width: Int, label: String, cssHeight: () -> Float) {
        card.show(home)
        card.size(width)
        val exact = (card as ExactHeight).exactHeightPx
        val expected = cssHeight() + card.paddingTop + card.paddingBottom
        val message = "$label ${card.javaClass.simpleName} exact=$exact"
        assertTrue(message, exact.isFinite() && exact > 0f)
        assertEquals(message, expected, exact, 0.002f)
        assertEquals(message, expected.roundToInt(), card.measuredHeight)
    }

    private val scales = (densities + listOf(280, 360, 480, 520, 560).map { it / 160f }).distinct()

    private val themed by lazy {
        val custom = ThemeCatalog.ThemeDefinition(base = mapOf("ha-card-header-font-size" to "21.25px", "ha-font-size-m" to "16px"))
        testTheme(catalog = ThemeCatalog(themes = mapOf("large" to custom)), name = "large")
    }

    @Test fun titlePaddingFlowAndBalanceUseUnroundedCssSizes() {
        for (dp in scales) for (theme in listOf(testTheme(), themed)) {
            val ctx = testContext(at(dp), theme = theme)
            val label = "density=$dp fontScale=${theme.fontScale}"
            val titleSize = if (theme === themed) 21.25f else 24f
            val width = (310 * dp).roundToInt()
            for ((title, lines) in listOf(" " to 0, "Energy" to 1, "Electricity distribution and production" to 2)) {
                val distribution = EnergyDistributionCardView(ctx, config("energy-distribution", title))
                measure(distribution, width, "$label lines=$lines") {
                    // Header padding, title, solar and home rows, then the flow's lower padding.
                    (20 + 16 + lines * 1.2f * titleSize + 130 + 100 + 16) * dp
                }
            }
            measure(EnergyGridBalanceCardView(ctx, config("energy-grid-balance")), width, label) {
                (24 + (14 * 1.6f + 12 * 1.2f) * theme.fontScale + 42 + 16) * dp
            }
        }
    }

    @Test fun gaugesUseTheFullPaddingAndGapAndKeepEveryLineInTheCard() {
        val original = HaLocale.current
        try {
            for (language in listOf("en", "he")) {
                HaLocale.set(original.copy(language = language), notify = false)
                val counts = mutableSetOf<Int>()
                for (dp in scales) for (css in listOf(228, 165, 130, 118)) {
                    val ctx = testContext(at(dp), theme = if (css == 130) themed else testTheme())
                    val width = (css * dp).roundToInt()
                    val label = "$language ${css}px at $dp"
                    val card = EnergyGaugeCardView(ctx, config("energy-solar-consumed-gauge"), EnergyGaugeCardView.Kind.SOLAR)
                    measure(card, width, label) {
                        val name = card.children().filterIsInstance<TextView>().single()
                        val available = (width - card.paddingLeft - card.paddingRight) / dp - 32
                        val svg = floor(available * 0.55 * 60 + 0.001).toFloat() / 60
                        val ascent = (1900f / 2048 * 14 * dp).roundToInt()
                        val descent = (500f / 2048 * 14 * dp).roundToInt()
                        val leading = (22.4f * dp - ascent - descent) / 2
                        (32 + 8 + svg) * dp + leading + descent + name.layout.height
                    }
                    // The shorter label stretches to share its row with the wrapped name.
                    val other = EnergyGaugeCardView(ctx, config("energy-self-sufficiency-gauge"), EnergyGaugeCardView.Kind.SUFFICIENCY)
                    other.show(home)
                    val gap = (8 * dp).roundToInt()
                    val pair = HaGridLayout(ctx.context, 2, gap, gap, stretch = true)
                    pair.addView(card, HaGridLayout.LayoutParams(1))
                    pair.addView(other, HaGridLayout.LayoutParams(1))
                    pair.size(2 * width + gap)
                    assertEquals(label, language == "he", pageRtl(pair))
                    assertEquals(label, language == "he", card.left > other.left)
                    assertEquals(label, card.height, other.height)
                    val dial = card.children().filterIsInstance<GaugeCanvasView>().single()
                    val name = card.children().filterIsInstance<TextView>().single()
                    counts += name.lineCount
                    assertTrue(label, name.text.isNotBlank() && (0 until name.lineCount).all { name.layout.getEllipsisCount(it) == 0 })
                    assertTrue(label, dial.top >= 0 && dial.bottom <= name.top && name.bottom <= (dial.parent as View).height)
                    assertTrue(label, name.layout.height <= name.height && name.layout.getLineEnd(name.lineCount - 1) == name.text.length)
                    dial.readValue()
                    dial.update(0.75, "0,75 kWh", 0, null)
                    dial.readValue()
                }
                if (language == "en") assertTrue("wrapped names $counts", counts.containsAll(listOf(2, 3)))
            }
        } finally {
            HaLocale.set(original, notify = false)
        }
    }

    // GeckoView API 29, HA 20261125.5, energy-panel-battery at six zooms. The SVG starts with 16 CSS px
    // Roboto. Read its viewBox, getScreenCTM and the difference between middle and alphabetic getBBox tops.
    // The two runs fit by height (60%) and width (0.75 kWh). All lengths below are device pixels.
    private class Reading(val width: Int, val height: Int, val percent: Pair<Float, Float>, val amount: Pair<Float, Float>)

    @Test fun valueSizeAndBaselineFollowGeckoAtEveryZoom() {
        val readings = listOf(
            Reading(145, 86, 29.02f to 70.31f, 17.43f to 72.56f),
            Reading(192, 114, 37.34f to 91.94f, 23.12f to 96.46f),
            Reading(313, 182, 60.22f to 148.72f, 37.78f to 153.78f),
            Reading(281, 167, 56.39f to 136.63f, 33.90f to 141.74f),
            // 2.625x gives Gecko 23 app units per device pixel, an effective 60/23 CSS scale.
            Reading(629, 362, 121.00f to 294.37f, 75.89f to 307.30f),
            Reading(672, 389, 131.05f to 317.52f, 81.10f to 330.29f),
        )
        for ((dp, reading) in densities.zip(readings)) {
            val dial = GaugeCanvasView(at(dp), 0, 0, 0)
            dial.layout(0, 0, reading.width, reading.height)
            for ((text, expected) in listOf("60%" to reading.percent, "0.75 kWh" to reading.amount)) {
                dial.update(60.0, text, 0, null)
                val (size, baseline) = dial.readValue()
                // The Android view has whole edges. A half pixel changes the size by up to 0.17 px and the
                // baseline by 0.45 px, plus Gecko's rounding of the SVG and the font to app units.
                assertEquals("$dp $text size", expected.first, size, 0.25f)
                assertEquals("$dp $text baseline", expected.second, baseline, 0.55f)
            }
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
