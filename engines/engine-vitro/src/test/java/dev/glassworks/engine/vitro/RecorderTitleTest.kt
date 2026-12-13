/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.view.View
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.LogbookPanelView
import dev.glassworks.engine.vitro.panels.NativePanels
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class RecorderTitleTest {
    @Test fun bothTitlesUseTheLogicalStartOnEitherSideOfTheNarrowBreakpoint() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val ctx = testContext(activity)
        for (name in listOf("history", "logbook")) {
            for ((width, start) in listOf(870 to 68, 871 to 84)) {
                val wide = width > NativePanels.NARROW_MAX_CSS
                val query = HistoryQuery.of("/$name", 0)
                for (rtl in listOf(false, true)) {
                    val panel = if (query.isLogbook) LogbookPanelView(ctx, query, {}, {}, {}, wide)
                        else HistoryPanelView(ctx, query, {}, {}, {}, wide)
                    panel.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
                    panel.layout(0, 0, width, 640)
                    val matches = ArrayList<View>()
                    panel.findViewsWithText(matches, HaText.ui("panel.$name"), View.FIND_VIEWS_WITH_TEXT)
                    val title = matches.first()
                    assertEquals("$name at $width px, rtl=$rtl", start, if (rtl) width - title.right else title.left)
                }
            }
        }
    }
}
