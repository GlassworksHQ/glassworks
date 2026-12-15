/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View.MeasureSpec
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
        fun exactSize(px: Int) = MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY)
        fun checkTile(dark: Boolean, expected: Int, vars: Map<String, String> = emptyMap()) {
            val theme = testTheme(dark)
            val view = EnterCodeView(
                testContext(activity, theme = theme.copy(vars = theme.vars + vars)),
                numeric = false, title = "Unlock", submitText = "Unlock", onSubmit = {}, onCancel = {},
            )
            assertEquals(wide, view.wide)
            val screen = activity.resources.displayMetrics
            view.measure(exactSize(screen.widthPixels), exactSize(screen.heightPixels))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(theme.cardBackgroundColor)
                view.draw(Canvas(bitmap))
                assertEquals("screen corner", expected, bitmap.getPixel(0, 0))
                // The same tile point as the 1.5× GeckoView captures, above both panels.
                assertEquals("dashboard tile", expected, bitmap.getPixel(212, 48))
            } finally {
                bitmap.recycle()
            }
        }

        val light = Color.rgb(173, 173, 173)
        checkTile(dark = false, expected = light)
        checkTile(dark = true, expected = Color.rgb(19, 19, 19))
        // Only the compact prompt should pick up the sheet-specific override.
        val sheet = mapOf("ha-bottom-sheet-scrim-backdrop-filter" to "none")
        checkTile(dark = false, expected = if (wide) light else Color.WHITE, vars = sheet)
    }
}
