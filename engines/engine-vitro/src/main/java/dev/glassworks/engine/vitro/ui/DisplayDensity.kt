/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.panels.rebuildDeferredNativePanel
import kotlin.math.roundToInt

/**
 * Android's Display size changed under the open page, or it moved to a display with another density: everything is made
 * again at the new one, the header and the kept views too, at the same place. With a Zoom of its own the page stays as it is.
 */
internal fun VitroView.followDensity() {
    val now = resources.displayMetrics.density
    if (now == dp) return
    val scrolledTo = ((currentScroll()?.scrollY ?: 0) * now / dp).roundToInt()
    dp = now
    header.clear()
    header.menu.close()
    sidebar.refresh()
    // A web card's page was laid out at the old one too.
    dropBuiltViews(keepIslands = false, rebuilding = true)
    if (webViewIndex == null) renderView(currentViewIndex, forceRebuild = true, pushHistory = false, inPlace = true)
    if (scrolledTo > 0) currentScroll()?.let { scrollOnLayout(it, scrolledTo) }
    // The open panel and More Info, over the page.
    val reopen = moreInfoEntityId?.takeIf { openSheet != null }
    if (!rebuildDeferredNativePanel(this) && reopen != null) openMoreInfo(reopen, null)
}
