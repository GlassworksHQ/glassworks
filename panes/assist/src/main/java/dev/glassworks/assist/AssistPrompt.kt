/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.assist.VoiceTexts.assistText
import android.app.Activity
import android.app.AlertDialog
import dev.glassworks.platform.Platform

/** HA's web default opens Assist with the microphone idle. A tap starts the pane's normal voice UI. */
internal class AssistPrompt {
    private var dialog: AlertDialog? = null

    fun close() {
        dialog?.dismiss()
        dialog = null
    }

    fun open(
        activity: Activity,
        startListening: Boolean,
        ready: () -> Boolean,
        typeInstead: () -> Unit,
        listen: () -> Boolean,
    ): Boolean {
        if (dialog?.isShowing == true) return true
        if (!ready()) return false
        if (startListening) {
            // A busy controller may still own the microphone. Falling through would start HA's mic too.
            if (!listen()) typeInstead()
            return true
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle(assistText("assist.dialog.title"))
            .setIcon(android.R.drawable.ic_btn_speak_now)
            .setPositiveButton(assistText("assist.dialog.listen")) { source, _ ->
                if (source === dialog && (!ready() || !listen())) typeInstead()
            }
            .setNeutralButton(assistText("assist.dialog.type")) { source, _ -> if (source === dialog) typeInstead() }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { if (dialog === it) dialog = null }
            .show().apply { window?.let(Platform::guardAutofill) }
        return true
    }
}
