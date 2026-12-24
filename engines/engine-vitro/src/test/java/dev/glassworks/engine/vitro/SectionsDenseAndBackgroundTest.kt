/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.SectionBackground
import dev.glassworks.engine.vitro.model.SectionConfig
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaCssGrid
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.sectionsNeedingBackgroundAlignment
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        haVersion: String? = null,
        read: (VitroView) -> T,
    ): T {
        HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
        return try {
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val vitro = VitroView(controller.get(), store, 0xFF000000.toInt()).apply {
                    useTestSession(haConfig = { haVersion?.let { JSONObject().put("version", it) } ?: JSONObject() })
                    holdFirstBuildForStatesMs = 0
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
                read(vitro)
            }
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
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

    @Test fun sectionBackgroundAlignmentMatchesHaAlgorithm() {
        fun sec(span: Int, bg: Boolean) = SectionConfig("grid", null, span, emptyList(), emptyList(), false, if (bg) SectionBackground() else null)
        val sections = listOf(
            sec(1, true),  // row 0: has bg
            sec(1, false), // row 0: needs align
            sec(1, false), // row 1: no bg in row
            sec(1, false), // row 1: no bg in row
            sec(2, false), // row 2: full width, no bg
        )
        assertEquals(setOf(1), sectionsNeedingBackgroundAlignment(sections, BooleanArray(5), 2))
        // Single column never aligns.
        assertEquals(emptySet<Int>(), sectionsNeedingBackgroundAlignment(sections, BooleanArray(5), 1))
        // Hiding section 0 removes alignment from section 1.
        assertEquals(emptySet<Int>(), sectionsNeedingBackgroundAlignment(sections, booleanArrayOf(true, false, false, false, false), 2))
    }

    @Test fun sectionBackgroundAppliesColorOpacityPaddingRadiusAndAlignsSibling() {
        val viewJson = """
            {
              "type": "sections",
              "max_columns": 2,
              "sections": [
                {"type":"grid","background":{"color":"#ff0000","opacity":40},"cards":[{"type":"heading","heading":"WithBg"}]},
                {"type":"grid","cards":[{"type":"heading","heading":"Sibling"}]},
                {"type":"grid","cards":[{"type":"heading","heading":"PlainA"}]},
                {"type":"grid","cards":[{"type":"heading","heading":"PlainB"}]}
              ]
            }
        """.trimIndent()
        laidOut(viewJson, widthPx = 900) { vitro ->
            val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().first()
            val grids = frame.sectionsInDocumentOrder().map { it as HaGridLayout }
            assertEquals(4, grids.size)
            // Section 0: 8 dp padding on all sides, rounded red background at 40% opacity (102/255).
            val bg = grids[0].background as? GradientDrawable
            assertNotNull("background section draws GradientDrawable", bg)
            assertEquals(Color.argb(102, 255, 0, 0), bg!!.color!!.defaultColor)
            assertEquals(16f, bg.cornerRadius, 0.5f)
            assertEquals(8, grids[0].paddingLeft)
            assertEquals(8, grids[0].paddingTop)
            assertEquals(8, grids[0].paddingRight)
            assertEquals(8, grids[0].paddingBottom)
            // Section 1: sibling without background gets top/bottom 8 dp alignment margin, no side padding, no fill.
            assertNull(grids[1].background)
            assertEquals(0, grids[1].paddingLeft)
            assertEquals(8, grids[1].paddingTop)
            assertEquals(0, grids[1].paddingRight)
            assertEquals(8, grids[1].paddingBottom)
            // Row 0 headings align vertically at the exact same Y.
            val rects = headingRects(vitro).associate { it.first to it.third }
            assertEquals(rects.getValue("WithBg"), rects.getValue("Sibling"))
            // Row 1 sections have no background in their row: 0 padding.
            assertEquals(0, grids[2].paddingTop)
            assertEquals(0, grids[3].paddingTop)
        }
    }

    @Test fun sectionBackgroundSidebarAndDynamicVisibilityUpdateAlignment() {
        val st = store()
        val viewJson = """
            {
              "type": "sections",
              "max_columns": 3,
              "sidebar": {
                "sections": [
                  {"type":"grid","background":true,"cards":[{"type":"heading","heading":"SideBg"}]}
                ]
              },
              "sections": [
                {
                  "type":"grid",
                  "background":true,
                  "visibility":[{"condition":"state","entity":"light.hall","state":"on"}],
                  "cards":[{"type":"heading","heading":"CondBg"}]
                },
                {
                  "type":"grid",
                  "cards":[{"type":"heading","heading":"Peer"}]
                }
              ]
            }
        """.trimIndent()
        laidOut(viewJson, store = st, widthPx = 1100) { vitro ->
            val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().first()
            val grids = frame.sectionsInDocumentOrder().map { it as HaGridLayout }
            val condBg = grids[0]
            val peer = grids[1]
            val sideBg = grids[2]
            // Sidebar section draws its background too.
            assertNotNull("sidebar section with background: true draws GradientDrawable", sideBg.background as? GradientDrawable)
            assertEquals(8, sideBg.paddingTop)
            // While light.hall is on, CondBg is visible and Peer is aligned.
            assertEquals(View.VISIBLE, condBg.visibility)
            assertEquals(8, peer.paddingTop)
            // Turn light.hall off -> CondBg hides -> Peer drops its alignment margin!
            st.putLocal(EntityState("light.hall", "off", mapOf("friendly_name" to "Hall")))
            ShadowLooper.idleMainLooper()
            assertEquals(View.GONE, condBg.visibility)
            assertEquals(0, peer.paddingTop)
            assertEquals(0, peer.paddingBottom)
        }
    }

    @Test fun sidebarSectionBackgroundIsGatedToHa202611AndLater() {
        val viewJson = """
            {
              "type": "sections",
              "max_columns": 3,
              "sidebar": {
                "sections": [
                  {"type":"grid","background":true,"cards":[{"type":"heading","heading":"SideBg"}]}
                ]
              },
              "sections": [
                {"type":"grid","background":true,"cards":[{"type":"heading","heading":"MainBg"}]}
              ]
            }
        """.trimIndent()
        // HA 2026.10: main section draws background, sidebar section does not.
        laidOut(viewJson, haVersion = "2026.10.5") { vitro ->
            val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().first()
            val grids = frame.sectionsInDocumentOrder().map { it as HaGridLayout }
            assertNotNull(grids[0].background as? GradientDrawable)
            assertEquals(8, grids[0].paddingTop)
            assertNull("2026.10 sidebar section draws no background", grids[1].background)
            assertEquals(0, grids[1].paddingTop)
        }
        // HA 2026.11: sidebar section draws background.
        laidOut(viewJson, haVersion = "2026.11.0") { vitro ->
            val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().first()
            val grids = frame.sectionsInDocumentOrder().map { it as HaGridLayout }
            assertNotNull(grids[0].background as? GradientDrawable)
            assertNotNull("2026.11 sidebar section draws background", grids[1].background as? GradientDrawable)
            assertEquals(8, grids[1].paddingTop)
        }
    }

    @Test fun blankNullBackgroundDrawsDefaultAndThemeSwitchRebuildsSectionBackground() {
        val viewJson = """
            {
              "type": "sections",
              "max_columns": 2,
              "sections": [
                {"type":"grid","background":null,"cards":[{"type":"heading","heading":"BlankBg"}]},
                {"type":"grid","background":false,"cards":[{"type":"heading","heading":"FalseBg"}]}
              ]
            }
        """.trimIndent()
        val catalog = ThemeCatalog(
            themes = mapOf(
                "custom" to ThemeCatalog.ThemeDefinition(
                    base = emptyMap(),
                    light = mapOf("ha-section-background-color" to "#00ff00"),
                    dark = mapOf("ha-section-background-color" to "#0000ff"),
                ),
            ),
        )
        laidOut(viewJson, widthPx = 900) { vitro ->
            vitro.setThemes(catalog)
            vitro.setUserTheme(ProfileTheme("custom", dark = false))
            ShadowLooper.idleMainLooper()
            val gridsLight = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().first()
                .sectionsInDocumentOrder().map { it as HaGridLayout }
            val bgLight = gridsLight[0].background as? GradientDrawable
            assertNotNull("background: null draws default section background as HA does", bgLight)
            assertEquals(Color.argb(128, 0, 255, 0), bgLight!!.color!!.defaultColor)
            assertNull("background: false draws no background", gridsLight[1].background)
            assertEquals("sibling of background: null gets alignment padding", 8, gridsLight[1].paddingTop)

            // Switching dark mode rebuilds the sections view with the dark theme's section background color.
            vitro.setUserTheme(ProfileTheme("custom", dark = true))
            ShadowLooper.idleMainLooper()
            val gridsDark = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().first()
                .sectionsInDocumentOrder().map { it as HaGridLayout }
            val bgDark = gridsDark[0].background as? GradientDrawable
            assertNotNull(bgDark)
            assertEquals(Color.argb(128, 0, 0, 255), bgDark!!.color!!.defaultColor)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-hdpi")
    fun paddedBackgroundSectionAtFractionalDensityPreservesExactHeightOriginAndViewportCull() {
        val cards = (1..20).joinToString(",") { i -> """{"type":"tile","entity":"light.hall","name":"Card $i"}""" }
        val viewJson = """
            {
              "type": "sections",
              "max_columns": 1,
              "sections": [
                {"type":"grid","background":true,"cards":[$cards]}
              ]
            }
        """.trimIndent()
        laidOut(viewJson, widthPx = 600, heightPx = 300) { vitro ->
            val frame = ParityViews.all(vitro).filterIsInstance<SectionsViewLayout>().first()
            val grid = frame.sectionsInDocumentOrder().single() as HaGridLayout
            // 8 dp at 1.5x hdpi = 12 px on all sides.
            assertEquals(12, grid.paddingLeft)
            assertEquals(12, grid.paddingTop)
            assertEquals(12, grid.paddingRight)
            assertEquals(12, grid.paddingBottom)
            // First child sits at paddingTop/paddingLeft inside the section grid.
            val first = grid.getChildAt(0)
            assertEquals(12, first.top)
            assertEquals(12, first.left)
            // ExactHeight includes top and bottom section padding.
            val exactH = ExactHeight.of(grid, grid.measuredHeight)
            assertTrue("exactHeightPx must be finite, got $exactH", exactH.isFinite())
            assertEquals("exactHeightPx must match grid.measuredHeight within 1 px", grid.measuredHeight.toDouble(), exactH, 1.0)
            assertEquals(ExactOrigin.ofY(grid), (first.layoutParams as HaGridLayout.LayoutParams).originFractionY, 1e-4f)
            // ViewportCull accounts for padded card positions: first card is drawn, last card far below 300 px viewport is culled.
            val scroller = ParityViews.all(vitro).filterIsInstance<ViewportCull.Scroller>().firstOrNull()
            assertNotNull("ViewportCull.Scroller must be present", scroller)
            val cull = scroller!!.cull
            assertNotNull("ViewportCull must be installed on the scroller", cull)
            cull!!.update()
            assertTrue("first card in padded section is visible", !cull.skips(first))
            assertTrue("far-below card in padded section is culled", cull.skips(grid.getChildAt(grid.childCount - 1)))
        }
    }
}
