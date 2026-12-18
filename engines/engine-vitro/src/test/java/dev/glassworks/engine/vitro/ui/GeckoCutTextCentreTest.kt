/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View.MeasureSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [GeckoCutText.centreExactly] moves only a line that fits its box (#3002 review): a centred line cut short by its
 * ellipsis keeps Android's place, as GeckoView starts an overflowing line at its box's start, not at a centre.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class GeckoCutTextCentreTest {
    @Test fun aCentredLineWiderThanItsBoxKeepsAndroidsPlace() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val line = GeckoCutText(activity.get()).apply {
                // As a parent gives it: a text change relays it out against them.
                layoutParams = android.view.ViewGroup.LayoutParams(90, 40)
                centreExactly = true
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setHorizontallyScrolling(false)
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                // The font the sidebar's labels draw in (SidebarRows.label), which GeckoTextCut measures.
                cssTypeface = VitroFonts.typeface(activity.get(), 400, 14f)
                text = "The current temperature in the living room"
            }
            line.measure(MeasureSpec.makeMeasureSpec(90, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, 90, 40)
            val au = GeckoTextCut.appUnitsPerDevPx(activity.get().resources.displayMetrics.density)
            val advance = GeckoTextCut.advances(line.text, line.paint, au).sum().toFloat() / au
            assertTrue("the text is wider than the box ($advance px in 90)", advance > 90f)
            assertEquals("a cut line isn't moved (its ellipsized line ${line.layout.getLineMax(0)} px in 90)", 0f, line.textOriginPx, 0f)
        }
    }
}
