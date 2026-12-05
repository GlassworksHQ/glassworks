/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.ui.setCssText
import dev.glassworks.ui.Inter
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Inter's advances as Android measures them on this device (docs/research/vitro-device-parity.md, "Inter at 15 px"):
 * each string of [STRINGS] at each CSS size and weight, at density 1.5, with Vitro's paint ([setCssText]) on the typeface
 * Vitro builds ([Inter.typeface]), and the variants that tell a cause apart: the text size rounded to a whole pixel,
 * Android's default (hinted) paint, the run advance, and another order of building the faces. Prints one line per
 * measure to the instrumentation's status (`am instrument -r`) and the log (tag InterAdvanceProbe).
 *
 *   adb shell am instrument -w -r -e interProbe 1 [-e order 600-first] \
 *       -e class dev.glassworks.engine.vitro.device.InterAdvanceProbe \
 *       dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Emulator only; it touches nothing but its own process (no window, no network). Skipped without `interProbe`, so the
 * device parity run (which names its own test class) never runs it.
 */
class InterAdvanceProbe {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun out(line: String) {
        Log.i("InterAdvanceProbe", line)
        instrumentation.sendStatus(0, Bundle().apply { putString("row", line) })
    }

    @Test
    fun measure() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("no interProbe argument", args.getString("interProbe") != null)
        val ctx = instrumentation.targetContext
        // The order the faces are first built in: Inter caches one face per weight and optical size for the process.
        if (args.getString("order") == "600-first") Inter.typeface(ctx, 600, 12f)
        val density = 1.5f
        for (w in WEIGHTS) for (sz in SIZES) {
            val tf = Inter.typeface(ctx, w, sz)
            for (s in STRINGS) {
                fun paint(css: Boolean, size: Float = sz * density, face: Typeface = tf) =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textSize = size; if (css) setCssText() }
                val css = paint(true)
                val run = css.getRunAdvance(s, 0, s.length, 0, s.length, false, s.length)
                val widths = FloatArray(s.length).also { css.getTextWidths(s, it) }
                out(
                    "w=$w sz=$sz s=\"$s\" css=${css.measureText(s)} run=$run " +
                        "cssRound=${paint(true, Math.round(sz * density).toFloat()).measureText(s)} " +
                        "cssMinus=${paint(true, sz * density - 0.01f).measureText(s)} " +
                        "cssPlus=${paint(true, sz * density + 0.01f).measureText(s)} " +
                        "hinted=${paint(false).measureText(s)} " +
                        "widths=${widths.joinToString(",") { "%.3f".format(it) }}",
                )
            }
        }
    }

    private companion object {
        val STRINGS = listOf("Living Room", "Fridge", "Humidity 47%", "INSIDE", "nnnnnnnnnn", "Kitchen Pendant")
        val SIZES = listOf(12f, 13f, 14f, 15f, 16f, 17f, 24f)
        val WEIGHTS = listOf(400, 600)
    }
}
