/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.view.View
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.cards.plotted

/** A case's `card_zoom` (`tools/vitro-parity/lib/cardtap.mjs`): its charts show 40 to 60 % of their time, as the page's do. */
object CardZoomStep {
    private fun charts(root: View) = VitroDump.all(root).filterIsInstance<ZoomableChart>().filter { it.isShown }.toList()

    /** Whether every chart under [root] is drawn, and there is one. */
    fun drawn(root: View): Boolean = charts(root).let { all -> all.isNotEmpty() && all.all { it.chart.plotted } }

    /** Zooms them. False without one. */
    fun zoom(root: View): Boolean = charts(root).onEach { it.show(40.0, 60.0) }.isNotEmpty()

    /** Whether they all show it still: a view drawn again (its language's words came) has new charts, not zoomed. */
    fun shows(root: View): Boolean = charts(root).let { all -> all.isNotEmpty() && all.all { it.zoom == ChartZoom(40.0, 60.0) } }
}
