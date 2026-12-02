/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Rect
import dev.glassworks.engine.vitro.device.RunBox
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A one-line run's box on the device run: the glyph box, or the line box when that's well under it (lib/devicepage.mjs). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RunBoxTest {
    @Test
    fun theCalendarsLinkIsReadInItsLineBox() {
        // "+1": 11 px Roboto at 1.5x, its glyph box 16 + 5 = 21 device px, drawn in an 18 px view (its 12 px line):
        // 18 <= 0.9 * 21, so the box is the 18 px about the glyph box's middle, as the web reads HA's (12 CSS px).
        val cut = RunBox.cut(Rect(10, 100, 29, 121), 18f)
        assertEquals(18f, cut.height().toFloat(), 1f)
        assertEquals(110.5f, (cut.top + cut.bottom) / 2f, 0.5f)
        assertEquals(10 to 29, cut.left to cut.right)
    }

    @Test
    fun aLineBoxNearTheGlyphBoxLeavesIt() {
        // 14 px text on its usual 1.5 line: the line box is taller than the glyph box, and a box a tenth under it stays.
        val glyph = Rect(0, 0, 50, 26)
        assertEquals(glyph, RunBox.cut(glyph, 33.6f))
        assertEquals(glyph, RunBox.cut(glyph, 23.5f))
        assertEquals(glyph, RunBox.cut(glyph, 0f))
    }
}
