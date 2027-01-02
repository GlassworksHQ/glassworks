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
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.cards.KeypadFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CodeScrollFadeTest {
    @Test fun compactKeypadMatchesTheGeckoFadeInBothThemes() {
        // HA 20261125.1, x=55, y=704..719 on the 1440 × 720 compact capture: the last 16 rows of the sheet.
        fun check(dark: Boolean, expected: List<Int>) {
            val sheet = prompt(dark)
            val pixels = column(sheet, 55)
            assertEquals(LOW, sheet.panel.bottom)
            expected.zip(pixels.takeLast(expected.size)).forEachIndexed { i, (want, got) ->
                assertEquals("dark=$dark row ${LOW - 16 + i}", want.toDouble(), got.toDouble(), 1.0)
            }
        }
        check(false, listOf(255, 255, 255, 255, 255, 252, 251, 249, 248, 246, 244, 242, 241, 239, 238, 236))
        check(true, listOf(28, 28, 28, 28, 28, 28, 28, 27, 28, 27, 27, 27, 27, 26, 26, 26))
    }

    @Test fun eachEdgeNeedsMoreThanFourCssPixelsHidden() {
        val sheet = prompt()
        val scroll = body(sheet)
        val range = scroll.getChildAt(0).height - scroll.height
        assertTrue(range > 14)
        fun check(y: Int, top: Boolean, bottom: Boolean) {
            scroll.scrollTo(0, y)
            val pixels = column(sheet)
            assertEquals("top at $y", top, pixels.first() < 255)
            assertEquals("bottom at $y", bottom, pixels.last() < 255)
        }
        check(0, false, true)
        check(6, false, true)
        check(7, true, true)
        check(range - 7, true, true)
        check(range - 6, true, false)
        check(range, true, false)
    }

    @Test fun fittingTheWholeKeypadRemovesBothFades() {
        val sheet = prompt()
        body(sheet).scrollTo(0, 12)
        assertTrue(column(sheet).first() < 255)
        size(sheet, 1440)
        assertTrue(column(sheet).all { it == 255 })
    }

    private fun prompt(dark: Boolean = false): EnterCodeView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return EnterCodeView(
            testContext(activity, theme = testTheme(dark)), numeric = true,
            title = "Unlock", submitText = "Unlock", onSubmit = {}, onCancel = {},
        ).also { size(it, LOW) }
    }

    private fun size(sheet: EnterCodeView, height: Int) {
        sheet.measure(MeasureSpec.makeMeasureSpec(1440, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 1440, height)
    }

    private fun body(sheet: EnterCodeView) = sheet.panel.getChildAt(1) as ScrollView

    private fun column(sheet: EnterCodeView, x: Int = 16): List<Int> {
        val body = body(sheet)
        val bitmap = Bitmap.createBitmap(1, body.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.translate(-x.toFloat(), -body.top.toFloat())
        sheet.panel.draw(canvas)
        return List(bitmap.height) { Color.red(bitmap.getPixel(0, it)) }.also { bitmap.recycle() }
    }

    private companion object {
        /** A window so low (330 CSS px, three columns) that the keypad scrolls at its smallest ([KeypadFit]). */
        const val LOW = 495
    }
}
