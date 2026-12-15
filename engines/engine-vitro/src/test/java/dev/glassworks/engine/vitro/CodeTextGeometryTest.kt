/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EnterCodeView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** GeckoView's dialog-code fixtures at 1.5×, measured relative to each control (#2562). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CodeTextGeometryTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun dialog(numeric: Boolean, dark: Boolean, rtl: Boolean = false): EnterCodeView {
        val ctx = testContext(activity, theme = testTheme(dark))
        val view = EnterCodeView(ctx, numeric, "Unlock", "Unlock", {}, {})
        view.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        val screen = activity.resources.displayMetrics
        view.measure(exactSize(screen.widthPixels), exactSize(screen.heightPixels))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    @Test fun digitsShareTheGeckoBaselineWithoutMovingTheKeys() {
        for (dark in listOf(false, true)) {
            val view = dialog(true, dark)
            for (number in 0..9) {
                val key = view.keys.getValue(number.toString()) as ViewGroup
                val digit = key.getChildAt(0) as TextView
                assertEquals(84, key.height)
                assertEquals(55, digit.top + digit.baseline)
            }
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun restingCodeLabelSitsOnTheCompactBaseline() {
        val view = dialog(true, true)
        val field = view.codeInput.parent as ViewGroup
        val label = field.getChildAt(0) as TextView
        assertEquals("Code", label.text.toString())
        assertEquals(50, label.top + label.baseline)
        view.keys.getValue("2").performClick()
        field.measure(exactSize(field.width), exactSize(field.height))
        field.layout(0, 0, field.width, field.height)
        assertEquals(32, label.top + label.baseline)
    }

    private fun exactSize(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)

    private fun footer(dark: Boolean, rtl: Boolean) {
        val info = activity.applicationInfo
        val flags = info.flags
        try {
            info.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            val view = dialog(false, dark, rtl)
            val width = view.footerChromeView!!.width
            assertEquals(480, width)
            fun origin(button: View): Float {
                val label = (button as ViewGroup).getChildAt(0) as TextView
                assertEquals(android.view.Gravity.START, label.gravity and android.view.Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
                return button.left + label.x + label.layout.getPrimaryHorizontal(0)
            }
            assertEquals(if (rtl) 49f else 366.35f, origin(view.submitButton!!), 0.06f)
            assertEquals(if (rtl) 181.65f else 233.95f, origin(view.cancelButton!!), 0.06f)
        } finally {
            info.flags = flags
        }
    }

    @Test fun lightFooter() = footer(false, false)
    @Test fun darkFooter() = footer(true, false)
    @Test fun rtlFooter() = footer(false, true)
}
