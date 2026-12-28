/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.DeviceBars
import dev.glassworks.engine.vitro.cards.DevicePie
import dev.glassworks.engine.vitro.cards.DeviceSlice
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceChartLabelsTest {
    // HA 20261125.5, Firefox 159 with Android Roboto. ECharts leaves one px inside the
    // name cap. The grid starts five px after the right-aligned label.
    private fun bar(dpi: Int, name: String, mobile: Boolean, expected: String, left: Float) {
        RuntimeEnvironment.setQualifiers("w1000dp-h900dp-${dpi}dpi")
        val ctx = testContext(RuntimeEnvironment.getApplication())
        assertEquals(dpi / 160f, ctx.dp, 0f)
        val slice = DeviceSlice(name, 0, 1.0, null, "sensor.device")
        val label = DeviceBars.scene(listOf(slice), false, 466f, 200f, mobile, ctx).scene.texts.first()
        assertEquals("$dpi dpi", expected, label.text)
        assertEquals("$dpi dpi", left, label.x + 5f, 0.001f)
    }

    @Test fun phoneNameAtOne() = bar(160, "Coffee heater attic", true, "Coffee heater at...", 108.41667f)
    @Test fun phoneNameAtOneAndAHalf() = bar(240, "Coffee heater attic", true, "Coffee heater attic", 112f)

    private val pump = "Wärmepumpe Obergeschoss (hinten)"
    private val coffee = "Kaffeemaschine Küchenzeile (rechts)"

    @Test fun longNameAtOne() = bar(160, pump, false, pump, 212f)
    @Test fun longNameAtOneAndAHalf() = bar(240, pump, false, "Wärmepumpe Obergeschoss (hinte...", 210.775f)
    @Test fun oppositeRoundingAtOne() = bar(160, coffee, false, "Kaffeemaschine Küchenzeile (rech...", 207.2f)
    @Test fun oppositeRoundingAtOneAndAHalf() = bar(240, coffee, false, coffee, 211.95f)

    @Test
    fun aTotalNearBothNamesFitsOnlyAtOneTimesDensity() {
        // Two larger slices with names just outside the total. In HA's 450 × 85 chart,
        // 114.91 px fit between them. The bold total takes 114.90 px at 1× and 115.55 at 1.5×.
        val slices = listOf(DeviceSlice("A", 0, 4577.0, null, null), DeviceSlice("B", 0, 5423.0, null, null))
        val total = listOf("Total", "1.234.567,89 kWh")
        val pie = DevicePie(slices, false, total, mobile = false)
        for (dpi in listOf(160, 240)) {
            RuntimeEnvironment.setQualifiers("w1000dp-h900dp-${dpi}dpi")
            val ctx = testContext(RuntimeEnvironment.getApplication())
            fun labels(h: Float) = pie.scene(450f, h, ctx).scene.texts.map { it.text }.toSet()
            val names = setOf("A", "B")
            assertEquals(names, labels(83f))
            assertEquals("$dpi dpi", if (dpi == 160) names + total else names, labels(85f))
            assertEquals(names + total, labels(86f))
        }
    }
}
