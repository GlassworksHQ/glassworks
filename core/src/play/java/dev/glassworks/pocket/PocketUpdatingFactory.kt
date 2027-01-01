/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import dev.glassworks.GlassworksRuntime

/** Google Play installs this build's updates (#1499), so it has none of its own. The GitHub builds' is in src/selfUpdate. */
internal object PocketUpdatingFactory {
    @Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
    fun of(context: Context, runtime: GlassworksRuntime): PocketUpdating? = null
}
