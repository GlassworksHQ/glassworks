/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

/** Plays audio URLs (TTS responses, announcements) one after another. */
interface UrlPlayer {
    /** Plays [urls] in order; [onDone] runs once (success = all played) when done, failed or stopped. */
    fun play(urls: List<String>, onDone: (Boolean) -> Unit)
    fun stop()
}
