/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import dev.glassworks.engine.vitro.R
import java.util.Collections
import java.util.IdentityHashMap

/** Who keeps a view from TalkBack, and the `importantForAccessibility` it had before the first of them. */
private class AccessHold(val before: Int) {
    val by: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())
}

/**
 * Hides the view and all in it from TalkBack until [by] lets go ([letAccess]). Several can hide it at once (its grid holds it back,
 * it waits for its data): it comes back with the last of them, in any order. Main thread.
 */
internal fun View.holdAccess(by: Any) {
    val hold = getTag(R.id.vitro_access_hold) as? AccessHold
        ?: AccessHold(importantForAccessibility).also { setTag(R.id.vitro_access_hold, it) }
    hold.by += by
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
}

/** [by] no longer hides the view ([holdAccess]). With the last one it gets back what it had, unless it chose another meanwhile. */
internal fun View.letAccess(by: Any) {
    val hold = getTag(R.id.vitro_access_hold) as? AccessHold ?: return
    if (!hold.by.remove(by) || hold.by.isNotEmpty()) return
    setTag(R.id.vitro_access_hold, null)
    if (importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) importantForAccessibility = hold.before
}
