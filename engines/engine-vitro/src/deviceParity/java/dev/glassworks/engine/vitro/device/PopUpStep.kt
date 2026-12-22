/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.view.View

/**
 * Vitro's side of a pop-up screen (a case's `popup`, #3362). The run asks here, and not in DeviceParityRun, so that
 * drawing pop-ups natively changes no file the web cache's key holds (lib/webcache.mjs, `GLOBAL_INPUTS`).
 *
 * Vitro draws no pop-up yet: a view with one goes to a web card or to Home Assistant's frontend, so there's nothing to
 * open and no surface, and the report says that Vitro shows no pop-up.
 */
object PopUpStep {
    /** Follows the link [hash] (`#kitchen`) on the view drawn in [root]. Main thread. */
    @Suppress("UNUSED_PARAMETER")
    fun open(root: View, hash: String) = Unit

    /** The open pop-up's surface in [root], once it no longer moves, or null. Main thread. */
    @Suppress("UNUSED_PARAMETER")
    fun surface(root: View): View? = null
}
