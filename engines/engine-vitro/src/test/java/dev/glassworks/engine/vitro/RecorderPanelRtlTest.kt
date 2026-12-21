/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Insets
import android.graphics.Rect
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.HorizontalScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.LogbookPanelView
import dev.glassworks.engine.vitro.panels.SourcesPaneView
import dev.glassworks.engine.vitro.panels.sourcesChip
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** History and Activity share the same toolbar and sources pane, including the page direction (#3027). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecorderPanelRtlTest {
    private val previous = HaLocale.current
    private val now = 1700000000000L
    private val name = "2. Front Door"
    private val missing = "sensor.missing_meter"
    private val path = "/logbook?back=1&entity_id=binary_sensor.front_door%2C$missing"
    private val moves = mutableListOf<String>()
    private lateinit var root: LogbookPanelView

    @After fun restore() = HaLocale.set(previous, notify = false)

    private fun panel(language: String = "he", width: Int = 1440) {
        HaLocale.set(FrontendLocale(language = language), notify = false)
        val store = EntityStore().apply {
            putLocal(EntityState("binary_sensor.front_door", "off", mapOf("friendly_name" to name)))
            markSnapshot(emptySet())
        }
        val ctx = testContext(Robolectric.buildActivity(Activity::class.java).setup().get(), store)
        root = LogbookPanelView(ctx, HistoryQuery.of(path, now), {}, { moves.add(it) }, {}, width > 1080)
        layout(width)
    }

    private fun layout(width: Int) {
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, 1080)
    }

    private fun views(view: View = root): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
    }

    private fun icon(id: String) = views().filterIsInstance<MdiIconView>().single { it.icon == "mdi:$id" }
    private fun text(value: String) = views().filterIsInstance<TextView>().single { it.text.toString() == value }
    private fun View.bounds() = Rect(0, 0, width, height).also { root.offsetDescendantRectToMyCoords(this, it) }

    @Test fun numberedLatinNameAndMissingIdStartAtTheRightAboveTheirContext() {
        panel()
        for (value in listOf(name, missing, HaText.ui("ui.components.target-picker.entity_not_found"))) {
            val line = text(value).layout
            assertEquals(value, Layout.DIR_RIGHT_TO_LEFT, line.getParagraphDirection(0))
            assertEquals(value, line.width.toFloat(), line.getLineRight(0), 1f)
        }
    }

    @Test fun widePanePutsItsIconsAtInlineStartAndRemoveAtTheOtherEnd() {
        panel()
        val pane = views().filterIsInstance<SourcesPaneView>().single().bounds()
        assertEquals(root.width, pane.right)
        assertTrue(icon("calendar").bounds().right < pane.left)
        assertTrue(icon("tune-variant").bounds().left > icon("filter-variant-remove").bounds().right)
        val nameBox = text(name).bounds()
        val remove = views().filterIsInstance<MdiIconView>().first { it.icon == "mdi:close" }
        assertTrue(remove.bounds().right <= nameBox.left)
        assertTrue(icon("arrow-right").bounds().left > text(HaText.ui("panel.logbook")).bounds().right)
    }

    @Test fun asymmetricSystemInsetsStayOnTheirPhysicalSides() {
        panel()
        val arrow = icon("arrow-right").bounds()
        val menu = icon("dots-vertical").bounds()
        root.dispatchApplyWindowInsets(WindowInsets.Builder()
            .setInsets(WindowInsets.Type.systemBars(), Insets.of(24, 0, 56, 0)).build())
        layout(1440)
        assertEquals(root.width - 56, views().filterIsInstance<SourcesPaneView>().single().bounds().right)
        assertEquals(arrow.right - 56, icon("arrow-right").bounds().right)
        assertEquals(menu.left + 24, icon("dots-vertical").bounds().left)
    }

    @Test fun countBadgeOverhangsTheEndOfTheSourcesChip() {
        val ctx = testContext(Robolectric.buildActivity(Activity::class.java).setup().get())
        for (language in listOf("he", "en")) {
            HaLocale.set(FrontendLocale(language = language), notify = false)
            val chip = sourcesChip(ctx, "Sources", active = true, count = 2) {}
            chip.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(ctx.px(32f), View.MeasureSpec.EXACTLY))
            chip.layout(0, 0, chip.measuredWidth, chip.measuredHeight)
            val badge = views(chip).filterIsInstance<TextView>().single { it.text.toString() == "2" }
            assertEquals(ctx.px(4f), if (language == "he") -badge.left else badge.right - chip.width)
        }
    }

    @Test fun addTargetStartsOnTheRightWithItsIconBeforeItsLabel() {
        panel()
        val label = text(HaText.ui("ui.components.target-picker.add_target"))
        val glyph = icon("playlist-plus").bounds()
        assertTrue(glyph.left > label.bounds().right)
        assertTrue(root.width - glyph.right < 48)
    }

    @Test fun previousOnTheRightStillStepsBackAndNextRestoresTheRange() {
        panel(width = 1080)
        val start = HistoryQuery.of(path, now).startMs
        val prev = views().single { it.contentDescription == HaText.ui("ui.common.previous") }
        val next = views().single { it.contentDescription == HaText.ui("ui.common.next") }
        assertTrue(prev.bounds().left > next.bounds().right)
        assertEquals("mdi:chevron-right", views(prev).filterIsInstance<MdiIconView>().single().icon)
        assertEquals("mdi:chevron-left", views(next).filterIsInstance<MdiIconView>().single().icon)
        prev.performClick()
        assertTrue(HistoryQuery.of(moves.last(), now).startMs < start)
        next.performClick()
        assertEquals(start, HistoryQuery.of(moves.last(), now).startMs)
    }

    @Test fun aScrollingToolbarOpensAtTheSourcesEndInEitherLanguage() {
        for (language in listOf("en", "he")) {
            panel(language, width = 420)
            val bar = views().filterIsInstance<HorizontalScrollView>().single()
            val overflow = bar.getChildAt(0).width - bar.width
            assertTrue(overflow > 0)
            assertEquals(if (language == "he") overflow else 0, bar.scrollX)
            val chipIcon = icon("tune-variant").bounds()
            assertTrue(chipIcon.left >= 0 && chipIcon.right <= bar.width)
        }
    }
}
