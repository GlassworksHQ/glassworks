/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.ViewGroup

/**
 * A [row] of buttons that can be too many for its card: those past its end are drawn there ([CardSpill]) and take
 * their taps there ([SpillTouch]). The row says what it found on each measure ([set]), and when it comes and goes.
 */
internal class RowSpill(private val row: ViewGroup) {
    private val drawn = CardSpill(row)
    private val touch = SpillTouch(row)
    private var overflows = false

    fun set(overflows: Boolean) {
        this.overflows = overflows
        if (overflows) {
            drawn.spill()
            touch.start()
        } else {
            drawn.unspill()
            touch.stop()
        }
    }

    /** A cached view comes back at the same size, with nothing in it measured again. */
    fun attached() {
        // Measured before it was here, it knew only the boxes round it then.
        touch.stop()
        set(overflows)
    }

    fun detached() {
        drawn.unspill()
        touch.stop()
    }
}
