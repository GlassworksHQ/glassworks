/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Paint
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Roboto's faces as HA's page picks them for a CSS weight: its frontend declares Roboto at 100, 300, 400, 500, 700 and
 * 900, so a weight past bold is Roboto Black, not bold (the census's card_mod `font-weight: bold` around Markdown's
 * `**Humidity**`, `bolder`: 900, drew 10.3% lighter in Vitro on the device run).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class RobotoWeightTest {
    @Test
    fun eachCssWeightDrawsInTheFaceHasPageDrawsItIn() {
        val faces = (1..9).map { VitroFonts.systemFaceWeight(it * 100) }
        assertEquals(listOf(100, 100, 300, 400, 500, 700, 700, 900, 900), faces)
        // Between the hundreds, as before.
        assertEquals(300, VitroFonts.systemFaceWeight(350))
        assertEquals(400, VitroFonts.systemFaceWeight(449))
        assertEquals(500, VitroFonts.systemFaceWeight(549))
        assertEquals(700, VitroFonts.systemFaceWeight(550))
    }

    @Test
    fun aWeightPastBoldIsRobotoBlack() {
        assertEquals(900, VitroFonts.system(900).weight)
        assertEquals(900, VitroFonts.system(800).weight)
        assertEquals(700, VitroFonts.system(700).weight)
        assertEquals(100, VitroFonts.system(100).weight)
        // A face of its own, not bold again: its glyphs are wider (Roboto Black's "Humidity" at 13 px).
        fun width(weight: Int) = Paint().apply { typeface = VitroFonts.system(weight); textSize = 19.5f }.measureText("Humidity")
        assertNotEquals(width(700), width(900), 0.01f)
    }
}
