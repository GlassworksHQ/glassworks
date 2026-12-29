/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Color
import android.graphics.Paint
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.TimelineRow
import dev.glassworks.engine.vitro.cards.TimelineState
import dev.glassworks.engine.vitro.cards.setLabel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChartLigaturesTest {
    private val name = "Occupancy in the large office upstairs"
    private val cut = "Occupancy in the large office up..."

    @Test
    fun chartPaintKeepsTheLettersApartAndRestoresOrdinaryText() {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for (word in listOf("Office", "Off", "floor", "finish", "Off")) {
            p.setLabel(ChartScene.Text(word, 0f, 0f, Paint.Align.LEFT, Color.BLACK, false))
            p.textSize = 2048f
            val separate = word.sumOf { ChartView.width(it.toString()).toDouble() }.toFloat()
            assertEquals(word, separate, p.measureText(word) * 12f / 2048, 0.001f)
            assertEquals(word, separate, ChartView.width(word), 0.001f)
            if (word == "Off") assertEquals(null, p.fontFeatureSettings)
        }
    }

    @Test
    fun wideTimelineLeavesRoomForTheVisibleName() {
        // GeckoView, history-graph-timeline-wide. The last three expectations use the same
        // unligated Roboto advances rounded per glyph to 45, 30 and 23 app units.
        for ((dpi, width) in listOf(160 to 180.78333f, 240 to 180.8f, 213 to 180.68889f, 320 to 180.63333f, 420 to 180.43478f)) {
            RuntimeEnvironment.setQualifiers("w1000dp-h900dp-${dpi}dpi")
            val ctx = testContext(RuntimeEnvironment.getApplication())
            assertEquals("$dpi dpi, canvas", width, ChartView.width(cut, density = ctx.dp), 0.001f)
            val end = 1_794_499_680_000L
            val start = end - 86_400_000L
            val states = listOf(TimelineState("off", "Off", start.toDouble()))
            val row = TimelineRow("binary_sensor.office", name, states)
            val others = List(12) { TimelineRow("binary_sensor.room_$it", "Room $it", states) }
            val longRow = TimelineRow(row.entityId, name.repeat(20), states)
            for (rows in listOf(listOf(row), others + longRow)) {
                val scene = HaTimelineChart.scene(rows, emptyMap(), start, end, 0f, 466f, ctx, narrow = false)
                val label = scene.texts.single { it.text == cut }
                // The timeline lays out in unrounded CSS px. These advances total 180.70898 before rounding.
                assertEquals("$dpi dpi, name", 183.70898f, label.x, 0.001f)
                assertEquals("$dpi dpi, axis", 188.70898f, requireNotNull(scene.plot).left, 0.001f)
            }
        }
    }
}
