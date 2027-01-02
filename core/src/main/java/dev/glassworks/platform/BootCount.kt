/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings

/** How many times this device has started, which tells one start's `elapsedRealtime` from another's. */
object BootCount {
    /** Null where Android doesn't count (before 7.0) or won't say. */
    @SuppressLint("InlinedApi") // the setting's name is a plain text, and an older Android has no value under it
    fun of(context: Context): Int? = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }
    }.getOrNull()
}
