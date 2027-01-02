/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

/** Where the player is. */
enum class Phase(val word: String) {
    IDLE("idle"), LOADING("loading"), PLAYING("playing"), PAUSED("paused"), ERROR("error");

    /** Whether the player shows: everything but [IDLE]. */
    val shown: Boolean get() = this != IDLE
}

/**
 * What the player shows. [generation] counts the items started, so the overlay knows a new one (its toast, its info on
 * the Mirror) from a change to the same one.
 *
 * @property durationMs The item's length, or -1 while it isn't known (and for live streams).
 * @property live A stream with no end: no scrubber, no speed, the Live tag.
 * @property hasVideo False once the stream turns out to carry no picture: Now playing shows instead.
 * @property stalled Waiting for data while it should play: the spinner.
 * @property videoWidth The picture's width in pixels, times its pixel aspect ratio; 0 while unknown.
 * @property volume The stream's own level, 0 to 1, as its sender set it ([VideoCast.setVolume]); under the panel's
 *   volume, which it never changes. 1 for what Home Assistant plays.
 */
data class VideoState(
    val item: VideoItem? = null,
    val phase: Phase = Phase.IDLE,
    val generation: Int = 0,
    val durationMs: Long = -1,
    val live: Boolean = false,
    val seekable: Boolean = false,
    val hasVideo: Boolean = true,
    val stalled: Boolean = false,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val error: String? = null,
    val errorDetail: String? = null,
    val problem: VideoProblem? = null,
) {
    val displayError: String? get() = problem?.label?.invoke() ?: error
}

/** FCast gets the same English error even if the panel switches languages during playback. */
enum class VideoProblem(val english: String, val label: () -> String) {
    UNSUPPORTED("This panel plays video and audio files and HLS streams, not this kind of link yet.", { videoText("video.unsupported") }),
    UNREACHABLE("The panel couldn't reach the link.", { videoText("video.unreachable") }),
    REFUSED("The server refused the link.", { videoText("video.refused") }),
    MISSING("There's nothing at that link.", { videoText("video.missing") }),
    SERVER("The server couldn't send it.", { videoText("video.server") }),
    HTTPS("The panel only plays this over https.", { videoText("video.https") }),
    FORMAT("That link isn't a video or audio file the panel can play.", { videoText("video.format") }),
    DECODE("This panel can't decode it. A smaller H.264 video may play.", { videoText("video.decode") }),
    STOPPED("It stopped with an error.", { videoText("video.stoppedError") })
}

/**
 * What the player does: the overlay's buttons, and the action's play and stop. [VideoController] is the one there is;
 * the overlay holds this so a test can stand in for it.
 */
interface VideoControls {
    fun toggle()
    /** Pauses a picture that plays or loads, from the player's own state; does nothing otherwise (audio plays on). */
    fun pausePicture()
    /**
     * Something over the picture has to be seen and heard ([on]: a call, a notification's view), or is gone again. A picture
     * pauses meanwhile and then goes on, unless someone paused, stopped or replaced it. Audio alone plays on, ducked.
     */
    fun stepAside(on: Boolean) {}
    fun seekBy(deltaMs: Long)
    fun seekTo(ms: Long)
    fun setSpeed(speed: Float)
    fun retry()
    /** Close: stops playback, and tells the sender it stopped. */
    fun close()
    /** Where playback is now, in ms; how much is loaded past it. Main thread. */
    fun positionMs(): Long
    fun bufferedMs(): Long
}
