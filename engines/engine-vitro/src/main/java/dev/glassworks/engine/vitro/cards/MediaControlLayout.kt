/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * `.icon-name`'s height in GeckoView: an off player is 57.5 CSS px, its 16 px padding twice and its 1 px borders each
 * one device px (0.667 CSS px at 1.5x) around a 24.167 px row (1450 app units), on the device run (#3007).
 */
private const val NAME_ROW_GECKO_CSS = 1450f / 60f

/** `.media-info` in GeckoView, app units (1/60 CSS px): the marquee's 20.16 px line (1210), 4 px, the 22.4 px line (1344). */
private val TITLE_BLOCK_GECKO_CSS =
    (Math.round(MediaControlCardView.MARQUEE_CSS * 60f) + 240 + Math.round(MediaControlCardView.DESCRIPTION_LINE_CSS * 60f)) / 60f

/**
 * A media control card's exact height, device px ([dev.glassworks.engine.vitro.ui.ExactHeight], #3007): its [measured]
 * height less what its whole-px rows round. The name row ([nameRow], at least [nameRowMin]) is GeckoView's 24.167 CSS
 * px, 36.25 device px at 1.5x where its view is 37; the title block ([mediaInfo], when [titleShown]) is GeckoView's
 * 46.567 (69.85 px: its lines in whole app units, the 20.16 px marquee 1210 of them) where its view is 70. HA's paused player is 240.1 px tall, an off one 86.25 (#2203). NaN with a name on more than one
 * line, whose lines are whole px.
 */
internal fun mediaControlExactHeightPx(measured: Int, nameRow: Int, nameRowMin: Int, titleShown: Boolean, mediaInfo: Int, dp: Float): Float {
    if (nameRow != nameRowMin) return Float.NaN
    var h = measured - nameRow + NAME_ROW_GECKO_CSS * dp
    if (titleShown) {
        h += TITLE_BLOCK_GECKO_CSS * dp - mediaInfo
    }
    return h
}

/**
 * A FrameLayout whose centered children land where GeckoView draws a centered box: on the device px nearest its exact
 * place, a half px going down and right. Android's FrameLayout drops the half: a narrow card's 36 px play icon in its
 * 50 px button sits 10.5 px in at 1.5x, and the device run (2026-12-02, `media-control` at w324) had HA's a px further
 * right and down than Vitro's.
 */
internal class GeckoCenterFrame(context: android.content.Context) : FrameLayout(context) {
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as LayoutParams
            if (lp.gravity != Gravity.CENTER) continue
            val dx = geckoCenter(paddingLeft, width - paddingRight, c.measuredWidth, lp.leftMargin, lp.rightMargin) - c.left
            val dy = geckoCenter(paddingTop, height - paddingBottom, c.measuredHeight, lp.topMargin, lp.bottomMargin) - c.top
            if (dx != 0) c.offsetLeftAndRight(dx)
            if (dy != 0) c.offsetTopAndBottom(dy)
        }
    }
}

/**
 * A horizontal LinearLayout whose children are centered on its height as GeckoView centers flex items
 * (`align-items: center`): a 40 px button in a narrow card's 50 px row is 7.5 px down at 1.5x, drawn at 8, where
 * `Gravity.CENTER_VERTICAL` puts it at 7.
 */
internal class GeckoCenterRow(context: android.content.Context) : LinearLayout(context) {
    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as android.view.ViewGroup.MarginLayoutParams
            val dy = geckoCenter(paddingTop, height - paddingBottom, c.measuredHeight, lp.topMargin, lp.bottomMargin) - c.top
            if (dy != 0) c.offsetTopAndBottom(dy)
        }
    }
}

/**
 * Where a box [size] px long goes centered between [from] and [to], rounded as GeckoView snaps it (half up). A box with
 * margins is centered with them, its margin box ([before] and [after]), and sits [before] in from that.
 */
internal fun geckoCenter(from: Int, to: Int, size: Int, before: Int = 0, after: Int = 0): Int =
    from + before + Math.round((to - from - size - before - after) / 2f)
