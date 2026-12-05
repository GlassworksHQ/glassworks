/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

/**
 * The sender behind what plays, when it isn't Home Assistant: a phone that cast it over FCast ([FcastSource]), and a
 * DLNA controller next. The controller holds the one that goes with the current item and tells it how playback goes,
 * so the sender's progress bar and buttons keep up. Home Assistant's items have none: its sensor follows the phase.
 *
 * Both calls come on the main thread.
 */
interface VideoSession {
    /**
     * Where playback is: on every change to [state], and once a second ([VideoController.REPORT_MS]) while it plays.
     * [positionMs] is how far into the item it is.
     */
    fun onState(state: VideoState, positionMs: Long)

    /**
     * The item is gone: Close on the panel, its end, an error that closed, the pane stopping, or something else that
     * replaced it (Home Assistant, or another sender). The last call this session gets; tell the sender it stopped.
     */
    fun onClosed()
}

/**
 * What a cast source asks of the player ([VideoController.cast]). Any thread: each call runs on the main thread, and
 * does nothing once [VideoSession]'s item no longer plays, so a sender controls only what it cast.
 */
interface VideoCast {
    /**
     * Plays [item] for [session], in place of whatever plays (whose session hears [VideoSession.onClosed]). [volume] is
     * the stream's own level, 0 to 1; [speed] how fast it plays. If the player can't take it (the pane stopped),
     * [session] hears [VideoSession.onClosed] at once.
     */
    fun play(item: VideoItem, session: VideoSession, volume: Float = 1f, speed: Float = 1f)
    fun pause(session: VideoSession)
    fun resume(session: VideoSession)
    fun seekTo(session: VideoSession, ms: Long)
    /** Within the dock's speeds (0.5× to 2×). Not for a live stream. */
    fun setSpeed(session: VideoSession, speed: Float)
    /** The stream's own level, 0 to 1, under the panel's volume; never the panel's volume itself. */
    fun setVolume(session: VideoSession, volume: Float)
    /** The sender stopped it: the player closes, as Close does. */
    fun stop(session: VideoSession)
}
