/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.junit.Assert.assertEquals
import org.junit.Test

/** The Gecko prefs the device parity run adds, on both sides (ParityGeckoPrefs). */
class ParityGeckoPrefsTest {
    @Test
    fun haPageDrawsItsCanvasesInSoftware() {
        assertEquals(false, ParityGeckoPrefs.PREFS["gfx.canvas.accelerated"])
    }

    @Test
    fun aRefusedPlayReachesThePageAsABlockedEvent() {
        // #2884: Gecko fires `blocked` where GeckoView's no-controls widget gets its button (Firefox 159.0.1,
        // HTMLMediaElement::DispatchEventsWhenPlayWasNotAllowed), so the probe can say when the button is up.
        assertEquals(true, ParityGeckoPrefs.PREFS["media.autoplay.block-event.enabled"])
    }

    @Test
    fun nothingElse() {
        // Each pref is on both sides, but any other one changes what HA's page does for the run only: it needs its reason here.
        assertEquals(setOf("gfx.canvas.accelerated", "media.autoplay.block-event.enabled"), ParityGeckoPrefs.PREFS.keys)
    }
}
