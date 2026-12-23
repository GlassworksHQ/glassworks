/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.HaCssGrid
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SectionsDenseAndBackgroundTest {
    private fun store() = EntityStore().apply {
        putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall")))
        putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk")))
    }

    private fun <T> laidOut(
        viewJson: String,
        store: EntityStore = store(),
        widthPx: Int = 1100,
        heightPx: Int = 1200,
        rtl: Boolean = false,
        read: (VitroView) -> T,
    ): T {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val vitro = VitroView(controller.get(), store, 0xFF000000.toInt()).apply {
                useTestSession()
                holdFirstBuildForStatesMs = 0
                if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
            }
            controller.get().setContentView(vitro)
            vitro.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$viewJson]}""")), null)
            repeat(3) {
                ShadowLooper.idleMainLooper()
                vitro.measure(
                    MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY),
                )
                vitro.layout(0, 0, widthPx, heightPx)
            }
            return read(vitro)
        }
    }

    private fun headingRects(vitro: VitroView): List<Triple<String, Int, Int>> {
        val at = IntArray(2)
        return ParityViews.all(vitro).filterIsInstance<HeadingCardView>().map { h ->
            h.getLocationInWindow(at)
            val label = ParityViews.all(h).filterIsInstance<android.widget.TextView>().firstOrNull()?.text?.toString().orEmpty()
            Triple(label, at[0], at[1])
        }.toList()
    }

    @Test fun cssGridDenseBackfillsEarlierGapsWhileSparseAdvancesMonotonically() {
        // 3 columns: span 2, span 2 (wraps to row 1 leaving (0, 2) free), span 1, span 1.
        val spans = listOf(2 to 1, 2 to 1, 1 to 1, 1 to 1)
        assertEquals(
            listOf(0 to 0, 1 to 0, 1 to 2, 2 to 0),
            HaCssGrid.place(3, spans, dense = false),
        )
        assertEquals(
            listOf(0 to 0, 1 to 0, 0 to 2, 1 to 2),
            HaCssGrid.place(3, spans, dense = true),
        )
    }

    @Test fun denseSectionPlacementBackfillsGapInLtrAndRtl() {
        fun view(dense: Boolean) = """
            {
              "type": "sections",
              "max_columns": 3,
              "dense_section_placement": $dense,
              "sections": [
                {"type":"grid","column_span":2,"cards":[{"type":"heading","heading":"First"}]},
                {"type":"grid","column_span":2,"cards":[{"type":"heading","heading":"Second"}]},
                {"type":"grid","column_span":1,"cards":[{"type":"heading","heading":"Backfill"}]}
              ]
            }
        """.trimIndent()

        val sparseLtr = laidOut(view(false)) { headingRects(it) }.associate { it.first to (it.second to it.third) }
        val denseLtr = laidOut(view(true)) { headingRects(it) }.associate { it.first to (it.second to it.third) }

        // Sparse: Backfill sits on row 1 alongside Second, below First.
        assertEquals(sparseLtr.getValue("Second").second, sparseLtr.getValue("Backfill").second)
        assertTrue(sparseLtr.getValue("Backfill").second > sparseLtr.getValue("First").second)

        // Dense LTR: Backfill moves up to row 0 to the right of First.
        assertEquals(denseLtr.getValue("First").second, denseLtr.getValue("Backfill").second)
        assertTrue(denseLtr.getValue("Backfill").first > denseLtr.getValue("First").first)
        assertTrue(denseLtr.getValue("Second").second > denseLtr.getValue("First").second)

        // Dense RTL: Backfill moves up to row 0 to the left of First.
        val denseRtl = laidOut(view(true), rtl = true) { headingRects(it) }.associate { it.first to (it.second to it.third) }
        assertEquals(denseRtl.getValue("First").second, denseRtl.getValue("Backfill").second)
        assertTrue(denseRtl.getValue("Backfill").first < denseRtl.getValue("First").first)
    }
}
