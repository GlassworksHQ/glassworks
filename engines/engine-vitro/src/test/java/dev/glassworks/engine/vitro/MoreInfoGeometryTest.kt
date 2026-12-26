/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MoreInfoFlex
import dev.glassworks.engine.vitro.cards.MoreInfoHistoryView
import dev.glassworks.engine.vitro.cards.MoreInfoLogbookView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoSheetHeader
import dev.glassworks.engine.vitro.cards.MoreInfoStateHeader
import dev.glassworks.engine.vitro.cards.TextControlButton
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.ExactHeight
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** HA lays out the whole column in CSS pixels, then rounds the edges. Exercise fractional lines and odd spare heights. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h900dp-384dpi")
class MoreInfoGeometryTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val ctx by lazy { testContext(activity) }
    private fun px(css: Float) = Math.round(css * ctx.dp)
    private fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
    private fun place(view: View, width: Int, heightSpec: Int = 0) {
        view.measure(exact(width), heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    @Test fun titleStartsAfterTheWholeInsetButtonAndGapInBothDirections() {
        val before = HaLocale.current
        try {
            for (rtl in listOf(false, true)) {
                HaLocale.set(before.copy(language = if (rtl) "he" else "en"), notify = false)
                val header = MoreInfoSheetHeader(ctx, true, { false }, {}, {})
                header.setTitle("sensor.hall", null, "Details")
                val bar = header.bar
                val titles = bar.getChildAt(if (rtl) bar.childCount - 2 else 1) as ViewGroup
                for (wide in listOf(true, false, true)) {
                    header.resize(wide)
                    place(bar, px(580f), exact(px(68f)))
                    assertEquals(px(if (wide) 60f else 56f), if (rtl) bar.width - titles.right else titles.left)
                    assertEquals(px(10f), header.closeButton.top)
                    assertEquals(px(58f), header.closeButton.bottom)
                    assertEquals("Details", (titles.getChildAt(1) as TextView).text.toString())
                }
            }
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    private fun scroll(sheet: MoreInfoSheet) = (sheet.surface as ViewGroup).getChildAt(1) as ScrollView

    @Test fun naturalHeightIncludesTheHeaderAndBothPaddingsBeforeRounding() {
        val sheet = MoreInfoSheet(ctx) {}
        val body = scroll(sheet).getChildAt(0) as LinearLayout
        val row = View(activity)
        body.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, 101))
        repeat(2) {
            place(sheet, px(1080f), exact(px(900f)))
            assertEquals(px(40f), sheet.surface.top)
            assertEquals(px(40f + 68f + 8f), sheet.surface.top + scroll(sheet).top + row.top)
            assertEquals(px(40f + 68f + 8f + 24f) + 101, sheet.surface.bottom)
            body.requestLayout()
        }
        row.visibility = View.GONE
        place(sheet, px(1080f), exact(px(900f)))
        assertEquals(px(40f + 68f + 8f + 24f), sheet.surface.bottom)
    }

    @Test @Config(qualifiers = "w800dp-h900dp-384dpi")
    fun twoGapsShareTheRoomBetweenTheHeaderAndTheBottomInset() {
        val sheet = MoreInfoSheet(ctx) {}
        val scroll = scroll(sheet)
        scroll.isFillViewport = true
        val body = scroll.getChildAt(0) as LinearLayout
        val control = View(activity)
        MoreInfoFlex.addGap(body)
        body.addView(control, LinearLayout.LayoutParams(MATCH_PARENT, 101))
        MoreInfoFlex.addGap(body)
        for (height in listOf(2160, 2161, 2160)) {
            place(sheet, px(800f), exact(height))
            assertEquals(px(48f), sheet.surface.top)
            assertEquals(height, sheet.surface.bottom)
            val top = (48f + 68f + 8f) * ctx.dp
            val bottom = height - 24f * ctx.dp
            assertEquals(Math.round((top + bottom - 101) / 2f), sheet.surface.top + scroll.top + control.top)
        }
    }

    @Test fun aTallBodyStopsAtTheDialogCapAndKeepsItsScrollRange() {
        val sheet = MoreInfoSheet(ctx) {}
        val scroll = scroll(sheet)
        val body = scroll.getChildAt(0) as LinearLayout
        body.addView(View(activity), LinearLayout.LayoutParams(MATCH_PARENT, 3000))
        place(sheet, px(1080f), exact(px(900f)))
        assertEquals(px(900f - 8f), sheet.surface.bottom)
        assertEquals(sheet.surface.height, scroll.bottom)
        assertEquals(3000 + px(40f) - px(8f), body.height)
    }

    @Test fun theStateKeepsBothLineHeightsAndGrowsForATallerTimeAction() {
        val state = MoreInfoStateHeader(ctx)
        place(state, px(500f))
        assertEquals(96.8 * ctx.dp, ExactHeight.of(state, state.measuredHeight), 0.01)
        val action = View(activity).apply { minimumHeight = 137 }
        state.setAfterTime(action)
        place(state, px(500f))
        assertEquals(63.2 * ctx.dp + 137, ExactHeight.of(state, state.measuredHeight), 0.01)
    }

    @Test fun lockActionCentersItsLabelWhenTheSpareHeightIsOdd() {
        val button = TextControlButton(ctx, 24f).apply { setText("Unlock") }
        val label = button.getChildAt(0)
        for (height in listOf(px(60f), px(60f) + 1)) {
            place(button, px(150f), exact(height))
            assertEquals(Math.round((height - label.height) / 2f), label.top)
        }
    }

    @Test fun recorderHeadingsLeaveEightCssPixelsBeforeTheList() {
        val history = MoreInfoHistoryView(ctx, "sensor.hall", {})
        val activity = MoreInfoLogbookView(ctx, "sensor.hall", true, { _, _ -> }, {})
        for (section in listOf<ViewGroup>(history, activity)) {
            place(section, px(500f))
            val content = section.getChildAt(1)
            assertEquals(px(32f + 8f), content.top)
            assertEquals(40.0 * ctx.dp + content.measuredHeight, ExactHeight.of(section, section.measuredHeight), 0.01)
        }
    }
}
