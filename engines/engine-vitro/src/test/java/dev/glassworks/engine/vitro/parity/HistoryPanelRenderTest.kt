/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What the host harness can't see of HA's History panel (#1736): its timeline draws each name in the chart, under the
 * bar, in 64 px rows (`inside-labels`), and its four charts are the door's timeline, the temperature, and the humidity
 * and the battery split apart (`splitDeviceClasses`), from the committed case and its reference.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryPanelRenderTest {
    @Test
    fun pickerDrawsThePrimaryIntegrationsIconInEachTheme() {
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val cases = ParityCase.loadAll(root)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val renderer = ParityRenderer(activity, frame, root, ParityShared.load(root))
        for ((mode, sky) in listOf("dark" to 0xFF212B48.toInt(), "light" to 0xFFD1EFFA.toInt())) {
            val case = cases.first { it.id == "history-panel-picker-brand-$mode" }
            val render = renderer.render(case, ParityReference.find(root, frame, case))
            val picker = ParityViews.all(render.root).filterIsInstance<dev.glassworks.engine.vitro.panels.TargetPickerView>().single()
            val icon = ParityViews.all(picker).filterIsInstance<android.widget.ImageView>().single()
            assertEquals(32f, icon.width / frame.density, 0.01f)
            assertEquals(icon.width, icon.height)
            // The synthetic sunrise has a different sky in each theme. Text and slot counts miss a blank icon.
            val (x, y) = ParityViews.offsetIn(render.root, icon)
            assertEquals(mode, sky, render.bitmap.getPixel(x.toInt() + 4, y.toInt() + 4))
        }
    }

    @Test
    fun theNarrowPanelDrawsHasChartsInItsModes() {
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "mirror" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val case = ParityCase.loadAll(root).first { it.id == "history-panel-narrow" }
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val render = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ParityReference.find(root, frame, case))
        val charts = ParityViews.all(render.root).filterIsInstance<ChartView>().toList()
        assertEquals("a timeline and three line charts", 4, charts.size)
        val timeline = charts.first()
        assertEquals("one row with its name under the bar", HaTimelineChart.height(1, insideLabels = true), timeline.heightCss, 0.01f)
        // The door's name in the plot, left-aligned under its bar: not right-aligned in a column before the axis.
        val name = timeline.builtScene?.texts?.single { it.text == "Front Door" } ?: throw AssertionError("the timeline drew no scene")
        assertEquals(android.graphics.Paint.Align.LEFT, name.align)
    }
}
