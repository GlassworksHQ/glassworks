/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.os.Build
import android.view.View

/** From now on a scroller around this view stays where it is as the view takes the focus. False before Android 7.1, where it always shows it. */
fun View.focusesInPlace(): Boolean {
    if (Build.VERSION.SDK_INT < 25) return false
    revealOnFocusHint = false
    return true
}
