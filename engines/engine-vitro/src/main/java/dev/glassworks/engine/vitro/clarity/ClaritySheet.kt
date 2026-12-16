/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.clarity

import android.view.View
import dev.glassworks.engine.vitro.cards.MoreInfoSheet

/** What one sheet did, as [MoreInfoSheet] tells it (main thread). */
internal class ClaritySheet : MoreInfoSheet.Trace {
    @Volatile var opened = false
    @Volatile var shown = false
    @Volatile var closed = false
    @Volatile var chart: View? = null
    @Volatile var wide: Boolean? = null
    @Volatile var showMs: Long? = null

    override fun entered(wide: Boolean, durationMs: Long) {
        opened = true
        this.wide = wide
        showMs = durationMs
    }

    override fun shown() {
        shown = true
    }

    override fun graph(chart: View) {
        this.chart = chart
    }

    override fun closed() {
        closed = true
    }

    /** The history graph laid out with its data. Main thread. */
    fun graphDrawn(): Boolean = chart?.let { it.height > 0 && it.isShown } == true
}
