/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.Engine
import dev.glassworks.engine.Page

/**
 * Whether Vitro handed the screen to HA's frontend, as its engine says it, not as the views show it (#3454). The native
 * view stays on screen over HA's page until that page can be used, so a [dev.glassworks.engine.vitro.ui.VitroView] still
 * showing says nothing: CI's b772 and b774 (run 50953709248) were kept as native screens that drew no card. Main thread.
 */
internal object HandoffScreen {
    /** HA's frontend has the page, from the moment Vitro sends it there: what Settings → Labs reads. */
    fun handedOff(engine: Engine): Boolean = engine.drawing()?.shown?.frontend != null

    /** And the native view (with its "Opening…" veil) still covers HA's page, or is fading out over it: nothing to capture yet. */
    fun covered(engine: Engine, page: Page): Boolean = handedOff(engine) && page.keepsPageThroughLoad
}
