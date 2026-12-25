/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.KeyEvent
import android.view.View

/**
 * Whether [event] ends a key's press that began on this view's window, as Android's own dialogs ask of Back: the release of
 * a key that woke the panel, on a dialog that came back with the light, is no press of it (#3981). For each event of the key.
 */
internal fun View.endsPress(event: KeyEvent): Boolean {
    val keys = keyDispatcherState ?: return false
    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) keys.startTracking(event, this)
    if (event.action != KeyEvent.ACTION_UP) return false
    keys.handleUpEvent(event)
    return event.isTracking && !event.isCanceled
}
