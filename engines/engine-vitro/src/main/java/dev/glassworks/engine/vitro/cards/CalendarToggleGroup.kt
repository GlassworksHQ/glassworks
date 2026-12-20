/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.ViewGroup
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.roundToInt

/**
 * HA's `ha-button-toggle-group` for the calendar card's Month / Day / List view buttons. Each button is `44` CSS px
 * of content plus a `1` CSS px border each side, snapped via [CardSurface.borderPx] to match GeckoView's device-pixel
 * border floor (`1` px at `1.5x` -> `45.33` CSS px buttons, `68 | 2 | 68 | 1 | 68` = `207` px total; `2` px at `2x` ->
 * `46` CSS px buttons, `92 | 2 | 92 | 2 | 92` = `280` px total). Cumulative CSS edges avoid the `209` px overflow from
 * per-button rounded widths that caused `w150/rtl-he-calendar-month` shape SSIM 0.21 on #3180.
 */
internal class CalendarToggleGroup(context: Context, private val dp: Float) : ViewGroup(context) {
    private val btnCss = CONTENT_CSS + 2f * (CardSurface.borderPx(1f, dp) / dp)

    private fun groupCss(count: Int): Float = if (count > 0) count * btnCss + (count - 1) * GAP_CSS else 0f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val count = childCount
        val widthPx = (groupCss(count) * dp).roundToInt()
        val heightPx = (HEIGHT_CSS * dp).roundToInt()
        for (i in 0 until count) {
            val slot = slotOf(i, count)
            val left = (slot * (btnCss + GAP_CSS) * dp).roundToInt()
            val right = ((slot * (btnCss + GAP_CSS) + btnCss) * dp).roundToInt()
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec((right - left).coerceAtLeast(0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(widthPx, heightPx)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val count = childCount
        val heightPx = (HEIGHT_CSS * dp).roundToInt()
        for (i in 0 until count) {
            val slot = slotOf(i, count)
            val left = (slot * (btnCss + GAP_CSS) * dp).roundToInt()
            val right = ((slot * (btnCss + GAP_CSS) + btnCss) * dp).roundToInt()
            getChildAt(i).layout(left, 0, right, heightPx)
        }
    }

    private fun slotOf(index: Int, count: Int): Int = if (pageRtl(this)) count - 1 - index else index

    internal companion object {
        const val CONTENT_CSS = 44f
        const val GAP_CSS = 1f
        const val HEIGHT_CSS = 32f
    }
}
