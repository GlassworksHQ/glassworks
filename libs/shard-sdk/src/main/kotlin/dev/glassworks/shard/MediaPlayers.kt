/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.os.SystemClock
import java.io.OutputStream

/**
 * Home Assistant's media players, for a shard ([ShardContext.mediaPlayers]): what one plays, its artwork, and its
 * play, pause, skip and seek. Nothing else of Home Assistant's. The panel implements it over its ESPHome connection.
 *
 * Follow only players the owner picked, with a [Setting.EntityPicker] for `media_player`. The panel does no work for one
 * nobody follows. The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 */
public interface MediaPlayers {
    /**
     * Follows the player [entityId], such as `media_player.kitchen`, until [MediaPlayer.close] or the shard's stop.
     * [onChange] runs on the main thread with the player's state, once it's known and on every change. A state that
     * only moved on in time isn't a change: read [MediaPlayerState.positionMs] when you draw it. Main thread.
     *
     * @throws IllegalArgumentException when [entityId] isn't a media player's, or the shard follows eight already.
     * @throws IllegalStateException off the main thread, or after the shard stopped.
     */
    public fun follow(entityId: String, onChange: (MediaPlayerState) -> Unit): MediaPlayer
}

/** A media player a shard follows ([MediaPlayers.follow]). The panel and shard-sdk-testing implement it. */
public interface MediaPlayer : AutoCloseable {
    /** Its entity id. */
    public val entityId: String

    /**
     * Its state now: [MediaPlayback.UNAVAILABLE] with no text until Home Assistant answers, or while the panel isn't
     * connected to it.
     */
    public val state: MediaPlayerState

    /**
     * Has Home Assistant do [command]. [done] runs once on the main thread with how it went. Send only what a person asked
     * for, by touching something. After [close] it's [MediaCommandResult.NOT_CONNECTED]. Any thread.
     */
    public fun send(command: MediaCommand, done: (MediaCommandResult) -> Unit)

    /** Plays on from [positionMs], as [send] does. Only for a player whose [MediaPlayerState.canSeek] is true. */
    public fun seek(positionMs: Long, done: (MediaCommandResult) -> Unit)

    /**
     * Writes the picture named [artwork] ([MediaPlayerState.artwork]) to [destination], which you own. False when it isn't
     * the player's picture any more, or couldn't be fetched: discard any partial output. The panel fetches it from its own
     * Home Assistant only, caps it at 20 MiB, and allows 20 a minute per shard. Downsample it when you decode. For a worker
     * thread.
     */
    public fun copyArtwork(artwork: String, destination: OutputStream): Boolean

    /** Stops following it. Does nothing the second time. Main thread. */
    override fun close()
}

/** What a media player does ([MediaPlayerState.playback]). Later SDKs may add values. */
public enum class MediaPlayback {
    /** Playing. */
    PLAYING,

    /** Waiting for more of what it plays. */
    BUFFERING,

    /** Paused. */
    PAUSED,

    /** On, and playing nothing. */
    IDLE,

    /** Off, or in standby. */
    OFF,

    /** Unknown: Home Assistant can't reach it, or the panel can't reach Home Assistant. */
    UNAVAILABLE,
}

/** Something a person asks of a media player ([MediaPlayer.send]). Later SDKs may add commands. */
public enum class MediaCommand {
    /** Play on. */
    PLAY,

    /** Pause. */
    PAUSE,

    /** The next track. */
    NEXT,

    /** The previous track, or the start of this one, as the player decides. */
    PREVIOUS,
}

/** How a command went ([MediaPlayer.send]). Later SDKs may add values. */
public enum class MediaCommandResult {
    /** Home Assistant did it. */
    DONE,

    /** Home Assistant tried, and it failed. */
    FAILED,

    /**
     * Home Assistant didn't answer in time. Usually it doesn't let the panel perform actions: the owner turns on "Allow
     * the device to perform Home Assistant actions" in the panel's options under Settings, Devices & services, ESPHome.
     */
    NO_ANSWER,

    /** The panel isn't connected to Home Assistant. */
    NOT_CONNECTED,
}

/**
 * A media player's state. Text is null where the player doesn't say.
 *
 * Its constructor keeps its parameters, in their order, for good: a later SDK adds a parameter only at the end, in a new
 * constructor, and keeps this one as an explicit secondary constructor (the SDK's README, API versions).
 *
 * @property playback Playing, paused and so on.
 * @property name What the owner calls the player, such as "Kitchen speaker".
 * @property title The track's title.
 * @property artist Its artist.
 * @property album Its album.
 * @property contentType Home Assistant's word for what it plays, such as `music`, `tvshow` or `movie`.
 * @property artwork Names the picture of what it plays, for [MediaPlayer.copyArtwork]; another name is another picture.
 * @property durationMs How long the track is.
 * @property positionAtMs Where it was in the track at [positionTimeMs]; null when the player doesn't say.
 * @property positionTimeMs When it was at [positionAtMs], in [SystemClock.elapsedRealtime]'s time.
 * @property commands What the player can do now.
 * @property canSeek Whether [MediaPlayer.seek] works.
 */
public class MediaPlayerState(
    public val playback: MediaPlayback,
    public val name: String? = null,
    public val title: String? = null,
    public val artist: String? = null,
    public val album: String? = null,
    public val contentType: String? = null,
    public val artwork: String? = null,
    public val durationMs: Long? = null,
    public val positionAtMs: Long? = null,
    public val positionTimeMs: Long = 0,
    public val commands: Set<MediaCommand> = emptySet(),
    public val canSeek: Boolean = false,
) {
    /**
     * Where it is in the track at [now], in [SystemClock.elapsedRealtime]'s time: it moves on by itself while the player
     * plays, and never passes the end. Null when the player doesn't say.
     */
    public fun positionMs(now: Long = SystemClock.elapsedRealtime()): Long? {
        val at = positionAtMs ?: return null
        val moved = if (playback == MediaPlayback.PLAYING) (now - positionTimeMs).coerceAtLeast(0) else 0
        return (at + moved).coerceIn(0, durationMs?.coerceAtLeast(0) ?: Long.MAX_VALUE)
    }

    /** What it does, without what it plays, for logs. */
    override fun toString(): String = "MediaPlayerState($playback)"
}
