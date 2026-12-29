/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** The 1x draw's wider text gates ([ParityGates.weightTolerance]), and what they still have to catch. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "mdpi")
class LowDensityGatesTest {
    private val texts = listOf("Kitchen", "Living room lamp", "Heating", "21.5 °C", "Unavailable", "Tomorrow", "Playing")

    private fun profile(text: String, size: Float, weight: Int): ParityGates.Profile {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            color = INK
            typeface = VitroFonts.typeface(RuntimeEnvironment.getApplication(), weight, size)
        }
        val b = Bitmap.createBitmap(200, 30, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(PAPER); drawText(text, 4f, 20f, paint) }
        val px = IntArray(200 * 30).also { b.getPixels(it, 0, 200, 0, 0, 200, 30) }
        return requireNotNull(ParityGates.inkProfile(px, 200, 30, intArrayOf(0, 0, 200, 30), INK))
    }

    private fun heavier(text: String, size: Float, weight: Int) = profile(text, size, weight).weight / profile(text, size, 400).weight - 1

    @Test
    fun boldForRegularStillFailsAtOneX() {
        for (size in listOf(12f, 13f, 14f, 15f, 16f, 18f, 20f, 24f, 28f)) for (text in texts) {
            val off = heavier(text, size, 700)
            assertTrue("$text at $size px: $off", off > ParityGates.weightTolerance(text, 1f))
        }
        for (size in listOf(12f, 14f)) assertTrue("74% at $size px", heavier("74%", size, 700) > ParityGates.weightTolerance("74%", 1f))
    }

    /** What 1x can't tell from two engines' rounding, the 1.5x run does: medium for regular, and a bold run of a few characters. */
    @Test
    fun whatPassesAtOneXFailsAtOneAndAHalf() {
        for ((text, size, weight) in listOf(Triple("Heating", 12f, 500), Triple("Heating", 14f, 500), Triple("Heating", 16f, 500), Triple("°C", 12f, 700), Triple("74%", 15f, 700))) {
            val low = heavier(text, size, weight)
            assertTrue("$text at 1x: $low", low < ParityGates.weightTolerance(text, 1f))
            val high = heavier(text, size * 1.5f, weight)
            assertTrue("$text at 1.5x: $high", high > ParityGates.weightTolerance(text, 1.5f))
        }
    }

    /** A "°C" without its degree sign is a third narrower: its width fails, whatever its weight does. */
    @Test
    fun aLostGlyphStillFailsAtOneX() {
        for (size in listOf(12f, 14f, 24f)) {
            val whole = profile("°C", size, 400).width
            val lost = whole - profile("C", size, 400).width
            assertTrue("$size px: $lost of $whole", lost > ParityGates.widthSlackCss(1f) && lost.toDouble() / whole > ParityGates.widthTolerance(1f))
        }
    }

    @Test
    fun theGatesByDensity() {
        fun weight(text: String, density: Float) = ParityGates.weightTolerance(text, density)
        assertEquals(0.24, weight("Kitchen", 1f), 1e-9)
        assertEquals(0.32, weight("74%", 1f), 1e-9)
        assertEquals("a short run's is capped", 0.40, weight("°C", 1f), 1e-9)
        assertEquals(0.07, ParityGates.widthTolerance(1f), 0.0)
        assertEquals(2.5, ParityGates.widthSlackCss(1f), 0.0)
        // From 1.25x on, and in every pull request's run, they are what they were.
        for (density in listOf(1.25f, 1.5f, 2f)) {
            assertEquals(ParityGates.MAX_WEIGHT, weight("Kitchen", density), 0.0)
            assertEquals(0.24, weight("3", density), 1e-9)
            assertEquals(ParityGates.MAX_WIDTH, ParityGates.widthTolerance(density), 0.0)
            assertEquals(ParityGates.MIN_WIDTH_SLACK_CSS, ParityGates.widthSlackCss(density), 0.0)
        }
    }

    @Test
    fun aCardIsJudgedByItsOwnWidthGate() {
        fun gates(tol: Double) = DeviceParityReportTest.Gates(0.0, 0.0, 0.0, 1.0, null, null, -0.065, "Glance", emptyList(), 0.0, widthTol = tol)
        assertEquals(setOf("width"), gates(ParityGates.widthTolerance(1.5f)).checks())
        assertTrue(gates(ParityGates.widthTolerance(1f)).checks().isEmpty())
        assertTrue(abs(-0.065) > ParityGates.MAX_WIDTH)
    }

    private companion object {
        const val PAPER = 0xff1c1c1c.toInt()
        const val INK = 0xffe1e1e1.toInt()
    }
}
