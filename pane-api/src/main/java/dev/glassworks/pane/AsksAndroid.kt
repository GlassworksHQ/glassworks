/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import dev.glassworks.platform.PermissionAnswer

/** The panel's activity, for a step of setup whose button asks Android for a permission. Main thread. */
interface AsksAndroid {
    /**
     * Somebody tapped for [permissions]: asks Android, every time. [done] gets null once they're all allowed, else what the
     * denial was. Not at all when Android called the question off, or the activity went meanwhile.
     */
    fun askAndroid(permissions: List<String>, done: (PermissionAnswer?) -> Unit)
}
