/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity

/** Optional capability of the frame's Assist pane. False requests HA's own dialog. */
interface AssistLauncher {
    fun openAssist(activity: Activity, startListening: Boolean): Boolean
}
