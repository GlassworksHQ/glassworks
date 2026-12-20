/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A vertical tile's exact height ([verticalTileExactPx], #2475), at 1.5x. */
class TileExactHeightTest {
    // The view's row: 15 + 15 px of padding, the 54 px icon and its 15 px gap, then the 34 and 22 px line boxes.
    private val pad = 30
    private val icon = 54 + 15
    private val lines = 34 + 22

    @Test fun aVerticalTileInAStackIs153Point2() {
        // GeckoView: 10 + 36 + 10 + 10 CSS px and the 22.4 and 14.4 px lines, 154.2 px; the card is a px less, 153.2.
        assertEquals(153.2f, verticalTileExactPx(154, pad + icon + lines, pad, icon, lines, 22.4f + 14.4f, 1.5f), 1e-3f)
    }

    @Test fun aRowTallerThanItsPartsReportsNothing() {
        // A row 2 px taller than the parts the view lays it out from (a title that wraps, a taller line): its height is one
        // this doesn't know, so it reports none, and the stack under it keeps main's whole px.
        assertTrue(verticalTileExactPx(156, pad + icon + lines + 2, pad, icon, lines, 22.4f + 14.4f, 1.5f).isNaN())
    }
}
