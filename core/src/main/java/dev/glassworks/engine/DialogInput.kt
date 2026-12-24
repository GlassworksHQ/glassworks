/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

/**
 * The activity an engine's page is in, told about input to a dialog the engine opened. A dialog is a window of its own:
 * its touches and keys never reach the activity, which would turn the screen off, or go back to the start page, while
 * somebody uses the dialog (#4119).
 */
interface DialogInput {
    /** A finger went down in a dialog, or a key. Main thread. */
    fun onDialogInput()
}
