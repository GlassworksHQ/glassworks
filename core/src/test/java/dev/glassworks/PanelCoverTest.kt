/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What counts as in front of the dashboard, for a shard's controls (#2489). */
class PanelCoverTest {
    @Test fun aPanelAsleepOnItsOwnHasNothingInFrontThoughItsWindowLostFocus() {
        // Android stops the activity when the display goes dark: no window focus, and nothing in front of the dashboard.
        assertFalse(PanelCover.covered(screenOn = false, windowFocus = false, panelLayer = false))
    }

    @Test fun anotherAppOrASystemDialogOnALitScreenIsInFront() {
        assertTrue(PanelCover.covered(screenOn = true, windowFocus = false, panelLayer = false))
    }

    @Test fun thePanelsOwnLayersAreInFrontWhetherTheScreenIsOnOrNot() {
        assertTrue(PanelCover.covered(screenOn = true, windowFocus = true, panelLayer = true))
        assertTrue(PanelCover.covered(screenOn = false, windowFocus = false, panelLayer = true))
    }

    @Test fun theDashboardItselfIsNotCovered() {
        assertFalse(PanelCover.covered(screenOn = true, windowFocus = true, panelLayer = false))
    }
}
