/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.LogbookPanelView
import dev.glassworks.engine.vitro.panels.SourceCheckbox
import dev.glassworks.engine.vitro.panels.filterBadge
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Shared Activity and History chrome against the 1.5x GeckoView crops in #2285. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecorderChromeTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun panel(dark: Boolean = false, vars: Map<String, String> = emptyMap()): LogbookPanelView {
        val ctx = testContext(activity, theme = testTheme(dark).copy(vars = vars))
        val panel = LogbookPanelView(ctx, HistoryQuery.of("/logbook", 1700000000000L), {}, {}, {}, true)
        panel.measure(View.MeasureSpec.makeMeasureSpec(1620, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, 1620, 1080)
        return panel
    }

    @Test fun toolbarUsesTheHeaderSurfaceInBothThemesAndFollowsTheColorChain() {
        fun surface(dark: Boolean, vars: Map<String, String> = emptyMap()) =
            (panel(dark, vars).getChildAt(0).background as ColorDrawable).color
        assertEquals(Color.WHITE, surface(false))
        assertEquals(Color.rgb(28, 28, 28), surface(true))
        val sidebar = mapOf("sidebar-background-color" to "var(--example)", "example" to "#123456")
        assertEquals(Color.rgb(18, 52, 86), surface(true, sidebar))
        assertEquals(Color.BLACK, surface(true, sidebar + ("app-header-background-color" to "#000000")))
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    @Test fun titleAndBothToolbarIconsFollowTheSidebarInkWithHeaderOverride() {
        fun check(vars: Map<String, String>, expected: Int) {
            val header = panel(vars = vars).getChildAt(0)
            val title = descendants(header).filterIsInstance<TextView>().single()
            assertEquals(expected, title.currentTextColor)
            val icons = descendants(header).filterIsInstance<MdiIconView>().map { it.tintColor }.toList()
            assertEquals(listOf(expected, expected), icons)
        }

        val sidebar = mapOf(
            "sidebar-background-color" to "#123456",
            "sidebar-text-color" to "var(--ink)",
            "ink" to "#ffddcc",
        )
        check(sidebar, Color.rgb(255, 221, 204))
        check(sidebar + ("app-header-text-color" to "var(--accent)") + ("accent" to "#abcdef"),
            Color.rgb(171, 205, 239))
        check(emptyMap(), testTheme(false).primaryTextColor)
    }

    private fun baselines(key: String): List<Int> {
        val root = panel()
        val label = descendants(root).filterIsInstance<TextView>().single { it.text.toString() == HaText.ui(key) }
        val box = Rect(0, 0, label.width, label.height)
        root.offsetDescendantRectToMyCoords(label, box)
        return (0 until label.lineCount).map {
            box.top + label.baseline + label.layout.getLineBaseline(it) - label.layout.getLineBaseline(0)
        }
    }

    @Test fun activityTitleAlignsWithTheMenu() {
        assertEquals(listOf(52), baselines("panel.logbook"))
    }

    @Test fun theHintUsesTheInheritedLineHeightAroundItsCenter() {
        assertEquals(listOf(251, 285), baselines("ui.panel.logbook.no_targets"))
    }

    @Test fun theCountIsCenteredInTheBadge() {
        val badge = filterBadge(testContext(activity), 2)
        assertEquals(8, badge.paddingLeft)
    }

    @Test fun theTickIsCenteredInsideTheOddSizedIconBox() {
        val box = SourceCheckbox(testContext(activity), checked = true, mixed = false)
        box.layout(0, 0, 30, 30)
        val bitmap = Bitmap.createBitmap(30, 30, Bitmap.Config.ARGB_8888)
        box.draw(Canvas(bitmap))
        // The fill has no red. Weight by the white mark's coverage, including its antialiased edges.
        var total = 0
        var xSum = 0
        var ySum = 0
        for (y in 3..26) for (x in 3..26) {
            val weight = Color.red(bitmap.getPixel(x, y))
            total += weight
            xSum += x * weight
            ySum += y * weight
        }
        assertEquals(15.28f, xSum.toFloat() / total, 0.3f)
        assertEquals(16.59f, ySum.toFloat() / total, 0.3f)
    }
}
