/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.view.View

/**
 * Vitro's side of a pop-up screen (a case's `popup`, #3362). The run asks here, and not in DeviceParityRun, so that
 * drawing pop-ups natively changes no file the web cache's key holds (lib/webcache.mjs, `GLOBAL_INPUTS`).
 */
object PopUpStep {
    /** Follows the link [hash] (`#kitchen`) on the view drawn in [root]. Main thread. */
    fun open(root: View, hash: String) {
        val v = VitroDump.vitroView(root) ?: return
        val view = v.dashboard?.views?.getOrNull(v.currentViewIndex) ?: return
        // One Vitro doesn't draw has nothing to show, and the report says so.
        if (v.popUps.draws(view, hash)) v.popUps.follow(view, hash)
    }

    /** The open pop-up's surface in [root], once it no longer moves, or null. Main thread. */
    fun surface(root: View): View? = VitroDump.vitroView(root)?.popUps?.sheet?.takeUnless { it.dismissed }?.shell?.takeIf { it.isLaidOut && it.translationY == 0f }
}
