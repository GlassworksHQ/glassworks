/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.ConfirmView
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.KeypadGrid
import dev.glassworks.engine.vitro.data.HaLocale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h900dp-384dpi")
class SmallDialogGeometryTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val ctx by lazy { testContext(activity) }
    private fun px(css: Int) = Math.round(css * ctx.dp)
    private fun px(css: Float) = Math.round(css * ctx.dp)
    private fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
    private fun place(view: View, w: Int = px(1080), h: Int = px(900)) {
        view.measure(exact(w), exact(h))
        view.layout(0, 0, w, h)
    }

    private fun confirm() = ConfirmView(ctx, HaConfirmDialog.Words("Are you sure?", "Turn the hall lamp off?", "Cancel", "OK"), {}, {})

    @Test @Config(qualifiers = "w864dp-h1536dp-200dpi")
    fun confirmationKeepsBothHalfPixelsOfHeaderPaddingAtZoom() {
        val view = confirm()
        // zoom-dialog-confirm-dark on the narrow viewport, measured in device pixels (#4339).
        for (height in listOf(1920, 1921, 1920)) {
            place(view, 1080, height)
            assertEquals(85, view.headerChromeView.height)
            assertEquals(223, view.panel.height)
            assertEquals((height - 223 + 1) / 2, view.panel.top)
            assertEquals(138, view.footerChromeView.top)
            assertEquals(153, view.footerChromeView.top + view.confirmButton.top)
        }
    }

    @Test fun theConfirmationAndCodeFooterKeepTheirInsetsAndGap() {
        val confirm = confirm()
        val code = EnterCodeView(ctx, false, "Unlock", "Unlock", {}, {})
        place(confirm)
        place(code)
        for (footer in listOf(confirm.footerChromeView, requireNotNull(code.footerChromeView))) {
            val row = footer as ViewGroup
            val start = if (footer === confirm.footerChromeView) 92 else 156
            assertEquals(px(start + 68) - px(start), row.height)
            assertEquals(px(start + 12) - px(start), row.getChildAt(1).top)
            assertEquals(px(start + 52) - px(start), row.getChildAt(1).bottom)
            assertEquals(px(16), row.width - row.getChildAt(1).right)
            assertEquals(px(12), row.getChildAt(1).left - row.getChildAt(0).right)
        }
    }

    @Test fun aTwentyFourPixelTitleStartsTwentyTwoPixelsInsideTheHeader() {
        val confirm = confirm()
        val code = EnterCodeView(ctx, false, "Unlock", "Unlock", {}, {})
        place(confirm)
        place(code)
        assertEquals(px(22), confirm.titleView.top)
        assertEquals(px(22), (code.headerChromeView as ViewGroup).getChildAt(1).top)
    }

    @Test fun theEndOfTheFooterFollowsThePageDirection() {
        val before = HaLocale.current
        try {
            for (rtl in listOf(false, true)) {
                HaLocale.set(before.copy(language = if (rtl) "he" else "en"), notify = false)
                val view = confirm()
                place(view)
                val button = view.confirmButton
                val end = if (rtl) button.left else view.footerChromeView.width - button.right
                assertEquals(px(16), end)
            }
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    @Test fun keypadButtonsStayOnTheSameEightyPixelPitchToTheLastRow() = checkKeypad(3, 900)

    @Test @Config(qualifiers = "w1080dp-h900dp-213dpi")
    fun theThreeColumnKeypadRoundsEachEdgeFromThePanelTop() = checkKeypad(3, 900)

    @Test @Config(qualifiers = "w1080dp-h420dp-213dpi")
    fun theShortSheetRoundsBothRowsFromThePanelTop() = checkKeypad(6, 420)

    @Test @Config(qualifiers = "w1080dp-h900dp-213dpi")
    fun aTallerTitleChangesWhereTheKeypadRounds() {
        // The title now takes 24 * 2.2 = 52.8 CSS px, 4.8 more than the minimum.
        checkKeypad(3, 900, scale = 2.2f, gridStart = 148.8f)
    }

    private fun checkKeypad(columns: Int, height: Int, scale: Float = 1f, gridStart: Float = 144f) {
        val context = testContext(activity, theme = testTheme().copy(fontScale = scale))
        val code = EnterCodeView(context, true, "Arm", "Arm", {}, {})
        assertEquals(columns, code.columns)
        val body = (code.panel.getChildAt(1) as ViewGroup).getChildAt(0) as ViewGroup
        val grid = body.getChildAt(1) as KeypadGrid
        assertEquals(12, grid.childCount)
        // At normal text size the header, field, hint and margin take 68 + 56 + 8 + 12 CSS px. At 213 dpi that is 191.7 device px.
        // Rounding the grid separately adds a device pixel to the bottom of the first row.
        for (h in listOf(px(height), px(height) - 1, px(height))) {
            place(code, px(1080), h)
            val gridTop = code.headerChromeView.height + grid.top
            assertEquals(px(gridStart), gridTop)
            for (i in 0 until grid.childCount) {
                val button = grid.getChildAt(i)
                val x = 12 + (i % columns) * 80
                val y = gridStart + 12 + (i / columns) * 80
                assertEquals("key $i left", px(x), button.left)
                assertEquals("key $i right", px(x + 56), button.right)
                assertEquals("key $i top", px(y), gridTop + button.top)
                assertEquals("key $i bottom", px(y + 56), gridTop + button.bottom)
            }
            assertEquals(px(gridStart + 12 / columns * 80 + 24), code.panel.height)
        }
    }
}
