/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.content.SharedPreferences

/** The video pane's settings, in the file the frame gives its namespace (`video`). */
class VideoPrefs(private val sp: SharedPreferences) {
    /** The pane's on/off. Off by default: it takes over the screen when Home Assistant sends something. */
    val enabled: Boolean get() = sp.getBoolean(KEY_ENABLED, DEFAULT_ENABLED)

    /** How a picture that doesn't match the screen's shape shows: whole with bars ([FIT]), or cropped to fill ([FILL]). */
    var fit: String
        get() = sp.getString(KEY_FIT, FIT).takeIf { it == FIT || it == FILL } ?: FIT
        // commit(), not apply(): the app can exit right after (#185).
        set(v) { require(v == FIT || v == FILL) { "fit is $FIT or $FILL" }; sp.edit().putString(KEY_FIT, v).commit() }

    companion object {
        /** Panels keep these keys: never rename them. */
        const val KEY_ENABLED = "video_enabled"
        const val KEY_FIT = "video_fit"
        const val DEFAULT_ENABLED = false

        const val FIT = "fit"
        const val FILL = "fill"
    }
}
