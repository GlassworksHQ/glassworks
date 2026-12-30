/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * Where GeckoView draws the lines of the weather card's `.info` (hui-weather-forecast-card.ts:820-866). Its lines are
 * `--ha-line-height-condensed` (1.2): 43.2 device px for a 24 px state at 1.5x over 25.2 for the name, and the block is
 * centered on the icon at a fraction of a px. Views as tall as the rounded lines lose up to a px at each step, which put
 * the state and the temperature 1 or 2 device px too high (#4004): each baseline is snapped once, from the exact boxes.
 */
internal class WeatherCardLines(
    private val ctx: VitroCardContext,
    private val card: View,
    private val icon: View,
    private val state: TextView,
    private val name: TextView,
    private val temp: TextView,
    private val unit: TextView,
    private val metric: TextView,
) {
    private val dp get() = ctx.dp

    private fun line(text: TextView): Int = GeckoSnap.au(1.2f * text.textSize, dp)

    /**
     * The line under the temperature, and how far down it the text's line is: [icon]'s line box holds a 20 px
     * `vertical-align: middle` icon, centered half the font's x-height over the baseline.
     */
    private fun metricLine(icon: View?): Pair<Int, Int> {
        val own = line(metric)
        if (icon == null) return own to 0
        val above = GeckoSnap.baselineInLine(metric.paint, own, dp)
        val half = GeckoSnap.au(10f * dp, dp)
        val mid = GeckoSnap.au(xHeightPx(metric) / 2f, dp)
        val top = maxOf(above, half + mid)
        return top + maxOf(own - above, half - mid) to top - above
    }

    /**
     * Snaps the lines once the card is laid out. [content] is `.content`, where it's laid out, or centered in the card
     * when it's [alone] there. [column]: the state over the temperature (`very-narrow`), no name and no line under it.
     * [stacked]: under the icon (`very-very-narrow`), `padding-top: 4px`.
     */
    fun place(content: View, alone: Boolean, metricIcon: View?, metricShown: Boolean, column: Boolean, stacked: Boolean) {
        val big = line(state)
        val (metricH, metricDown) = if (metricShown) metricLine(metricIcon) else 0 to 0
        val info = if (column) big * 2 else big + maxOf(line(name), metricH)
        val iconH = GeckoSnap.au(icon.height.toFloat(), dp)
        val before = if (stacked) iconH + GeckoSnap.au(4f * dp, dp) else (maxOf(iconH, info) - info) / 2
        val tall = if (stacked) before + info else maxOf(iconH, info)
        val inner = GeckoSnap.au((card.height - card.paddingTop - card.paddingBottom).toFloat(), dp)
        val from = if (alone) GeckoSnap.au(card.paddingTop.toFloat(), dp) + (inner - tall) / 2
        else GeckoSnap.au(GeckoSnap.topIn(content, card).toFloat(), dp)
        val top = from + before
        val tempTop = if (column) top + big else top
        put(state, top)
        if (!column) put(name, top + big)
        put(temp, tempTop)
        // January's inline unit has vertical-align: top. Both it and the earlier absolute unit have top: 1px.
        put(unit, tempTop + GeckoSnap.au(dp, dp))
        if (metricShown) put(metric, tempTop + big + metricDown)
    }

    /** Puts [text]'s baseline where a line of its own at [topAu] has it. */
    private fun put(text: TextView, topAu: Int) {
        if (text.visibility != View.VISIBLE || text.layout == null) return
        val baseline = GeckoSnap.snap(topAu + GeckoSnap.baselineInLine(text.paint, line(text), dp), dp)
        text.baselineAt(baseline - GeckoSnap.topIn(text.parent as View, card))
    }
}
