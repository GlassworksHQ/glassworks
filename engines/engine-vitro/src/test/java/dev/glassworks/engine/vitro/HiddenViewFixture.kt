/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildView
import dev.glassworks.engine.vitro.ui.resolveViewTheme

/** Exercise the underlying builder even for layouts excluded from automatic preparation. */
internal fun VitroView.buildHiddenForTest(index: Int) {
    idlePreparer.stop()
    val config = checkNotNull(dashboard).views[index]
    checkNotNull(buildView(index, config, resolveViewTheme(config), sliceAll = true))
    val pending = viewCache.unfinished[index] ?: return
    scheduler.startOffscreenSliced(index, config, pending, deferFirstSlice = true)
}
