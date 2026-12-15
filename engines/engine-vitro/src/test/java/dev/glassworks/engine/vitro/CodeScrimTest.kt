/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.glassworks.engine.vitro.cards.EnterCodeView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** HA 20261125.1 main.globals.ts dims the dashboard to 68% behind both code prompt layouts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CodeScrimTest {
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun compactSheetDimsTheTileInBothThemes() = checkBackdrop(wide = false)

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun wideDialogDimsTheTileInBothThemes() = checkBackdrop(wide = true)

    private fun checkBackdrop(wide: Boolean) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun tile(dark: Boolean, vars: Map<String, String> = emptyMap()): Int {
            val theme = testTheme(dark)
            val view = EnterCodeView(
                testContext(activity, theme = theme.copy(vars = theme.vars + vars)),
                numeric = false, title = "Unlock", submitText = "Unlock", onSubmit = {}, onCancel = {},
            )
            assertEquals(wide, view.wide)
            val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            pixel.eraseColor(theme.cardBackgroundColor)
            view.background.setBounds(0, 0, 1, 1)
            view.background.draw(Canvas(pixel))
            return pixel.getPixel(0, 0).also { pixel.recycle() }
        }

        assertEquals(Color.rgb(173, 173, 173), tile(dark = false))
        assertEquals(Color.rgb(19, 19, 19), tile(dark = true))
        // Only the compact prompt should pick up the sheet-specific override.
        val sheet = mapOf("ha-bottom-sheet-scrim-backdrop-filter" to "none")
        assertEquals(if (wide) Color.rgb(173, 173, 173) else Color.WHITE, tile(dark = false, vars = sheet))
    }
}
