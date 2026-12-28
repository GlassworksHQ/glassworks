/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui.halo

import android.graphics.RectF

/** Keep the entire target clear of a dock, including a wide bottom row of timers. All coordinates in px. */
internal object HaloMath {
    fun bottom(h: Float, gap: Float, x: Float, width: Float, height: Float, dock: RectF?, clearance: Float): Float {
        val bottom = h - gap
        if (dock == null || x >= dock.right + clearance || x + width <= dock.left - clearance ||
            bottom - height >= dock.bottom + clearance || bottom <= dock.top - clearance) return bottom
        return dock.top - clearance
    }
}
