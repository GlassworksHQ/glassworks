/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui.halo

import dev.glassworks.i18n.Catalog

private val T = Catalog("ui")

/** What a screen reader calls a player's controls: the audio card's, and the full-screen video's. */
object PlayerWords {
    val play: String get() = T("ui.halo.play")
    val pause: String get() = T("ui.halo.pause")
    val mute: String get() = T("ui.halo.mute")
    val unmute: String get() = T("ui.halo.unmute")
    val volume: String get() = T("ui.halo.volume")
    val closeControls: String get() = T("ui.halo.close_controls")
    fun openControls(title: String): String = T("ui.halo.tab", "title" to title)
    fun back(ms: Long): String = T("ui.halo.back", "seconds" to ms / 1000)
    fun forward(ms: Long): String = T("ui.halo.forward", "seconds" to ms / 1000)
    fun position(ms: Long, lengthMs: Long): String =
        T("ui.halo.position.at", "at" to AudioHalo.time(ms), "length" to AudioHalo.time(lengthMs))
}
