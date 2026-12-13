/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import android.app.AlertDialog

/** HA's web default opens Assist with the microphone idle. A tap starts the pane's normal voice UI. */
internal class AssistPrompt {
    fun close() {}
    fun open(
    activity: Activity,
    startListening: Boolean,
    ready: () -> Boolean,
    typeInstead: () -> Unit,
    listen: () -> Boolean,
): Boolean {
    if (!ready()) return false
    if (startListening) {
        listen()
    } else {
        AlertDialog.Builder(activity)
            .setTitle("Assist")
            .setIcon(android.R.drawable.ic_btn_speak_now)
            .setPositiveButton("Start listening") { _, _ -> if (ready()) listen() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
    return true
}
}
