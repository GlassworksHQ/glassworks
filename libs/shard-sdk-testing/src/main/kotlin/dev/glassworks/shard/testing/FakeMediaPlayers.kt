/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import android.content.Context
import android.view.View
import dev.glassworks.shard.FullScreen
import dev.glassworks.shard.FullScreenHost
import dev.glassworks.shard.MediaCommand
import dev.glassworks.shard.MediaCommandResult
import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayer
import dev.glassworks.shard.MediaPlayerState
import dev.glassworks.shard.MediaPlayers
import java.io.OutputStream

/** [MediaPlayers] a test drives: [set] gives a player a state, and each [FakeMediaPlayer] records what the shard asked. */
public class FakeMediaPlayers : MediaPlayers {
    private val states = LinkedHashMap<String, MediaPlayerState>()

    /** Every player the shard followed, in order, closed ones too. */
    public val all: MutableList<FakeMediaPlayer> = ArrayList()

    /** The players it follows now. */
    public val followed: List<FakeMediaPlayer> get() = all.filter { !it.isClosed }

    /** How each command goes, until a test says otherwise. */
    public var result: MediaCommandResult = MediaCommandResult.DONE

    /** Each picture's bytes, by [MediaPlayerState.artwork]. */
    public val artwork: MutableMap<String, ByteArray> = LinkedHashMap()

    /** The one the shard follows as [entityId], or an [AssertionError]. */
    public fun player(entityId: String): FakeMediaPlayer =
        followed.lastOrNull { it.entityId == entityId } ?: throw AssertionError("the shard doesn't follow $entityId; it follows ${followed.map { it.entityId }}")

    /** [entityId]'s state is [state] now: whoever follows it hears, on this thread, as the panel's main thread would say it. */
    public fun set(entityId: String, state: MediaPlayerState) {
        states[entityId] = state
        followed.filter { it.entityId == entityId }.forEach { it.change(state) }
    }

    /** Follows it. A state [set] before is there at once, but [onChange] hears only changes from now on. */
    override fun follow(entityId: String, onChange: (MediaPlayerState) -> Unit): MediaPlayer {
        require(Regex("media_player\\.[a-z0-9_]+").matches(entityId)) { "not a media player: '$entityId'" }
        require(followed.size < MAX_FOLLOWED) { "a shard follows $MAX_FOLLOWED media players at most" }
        return FakeMediaPlayer(this, entityId, states[entityId] ?: MediaPlayerState(MediaPlayback.UNAVAILABLE), onChange).also { all += it }
    }

    private companion object {
        const val MAX_FOLLOWED = 8
    }
}

/**
 * A player of [FakeMediaPlayers].
 *
 * @property entityId Its entity id, as the shard gave it.
 */
public class FakeMediaPlayer internal constructor(
    private val players: FakeMediaPlayers,
    override val entityId: String,
    state: MediaPlayerState,
    private val onChange: (MediaPlayerState) -> Unit,
) : MediaPlayer {
    /** Its state, as [FakeMediaPlayers.set] left it. */
    override var state: MediaPlayerState = state
        private set

    /** What the shard asked, in order: `PAUSE`, `seek 42000`. */
    public val sent: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    /** Whether the shard closed it. */
    public var isClosed: Boolean = false
        private set

    internal fun change(state: MediaPlayerState) {
        this.state = state
        onChange(state)
    }

    /** Records it, and answers with [FakeMediaPlayers.result] on this thread. */
    override fun send(command: MediaCommand, done: (MediaCommandResult) -> Unit) {
        sent += command.name
        done(players.result)
    }

    /** Records it, and answers with [FakeMediaPlayers.result] on this thread. */
    override fun seek(positionMs: Long, done: (MediaCommandResult) -> Unit) {
        sent += "seek $positionMs"
        done(players.result)
    }

    /** Writes [FakeMediaPlayers.artwork]'s bytes for [artwork], while it's the player's picture. */
    override fun copyArtwork(artwork: String, destination: OutputStream): Boolean {
        val bytes = players.artwork[artwork]?.takeIf { !isClosed && state.artwork == artwork } ?: return false
        destination.write(bytes)
        return true
    }

    /** Stops it hearing changes. */
    override fun close() {
        isClosed = true
    }
}

/** A [FullScreenHost] that makes the shard's view, and lets a test press Back. */
public class FakeFullScreenHost(private val context: Context) : FullScreenHost {
    /** Every screen the shard showed, in order. */
    public val shown: MutableList<FullScreen> = ArrayList()

    /** While false, [show] refuses, as while another shard's screen is up. */
    public var available: Boolean = true

    /** The view that's up, or null. */
    public var view: View? = null
        private set

    private var screen: FullScreen? = null

    /** Whether a screen is up. */
    override val isShowing: Boolean get() = screen != null

    /** Makes [screen]'s view, unless [available] is false. */
    override fun show(screen: FullScreen): Boolean {
        if (!available) return false
        close()
        this.screen = screen
        shown += screen
        view = screen.create(context)
        return true
    }

    /** Takes it down. */
    override fun close() {
        val gone = screen ?: return
        screen = null
        view = null
        gone.onHidden()
    }

    /** A person presses Back while the shard's screen is up. */
    public fun back() {
        val gone = checkNotNull(screen) { "no full screen is up" }
        close()
        gone.onDismissed()
    }
}
