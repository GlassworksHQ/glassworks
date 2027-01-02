/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.view.View
import dev.glassworks.shard.FullScreen
import dev.glassworks.shard.MediaCommand
import dev.glassworks.shard.MediaCommandResult
import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayer
import dev.glassworks.shard.MediaPlayerState
import dev.glassworks.shard.ShardContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService

/**
 * The screen while it's up: the view, and the artwork and lyrics it loads for the player it shows. Its two threads start
 * with the view and end with it. Main thread, but for what they run.
 */
internal class NowPlayingScreen(
    private val shard: ShardContext,
    private val source: LyricsSource,
    private val newWorker: () -> ExecutorService,
    private val now: () -> Long,
    private val control: Control,
) : FullScreen {
    interface Control {
        /** The view left the screen. */
        fun hidden(screen: NowPlayingScreen)

        /** A person closed it. */
        fun dismissed()
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var player: MediaPlayer
    private var state = MediaPlayerState(MediaPlayback.UNAVAILABLE)
    private var view: NowPlayingView? = null
    private var screenOn = true
    private var pictures: ExecutorService? = null
    private var texts: ExecutorService? = null

    /** The picture on screen or on its way: the player and the picture's name. */
    private var picture: Pair<String, String>? = null
    /** The song whose lyrics are on screen or on their way. */
    private var song: Song? = null

    override fun create(context: Context): View {
        pictures = newWorker()
        texts = newWorker()
        // What a stop in the middle of a picture left behind.
        pictures?.execute { shard.files.listFiles { f -> f.name.startsWith(TEMPORARY) }?.forEach { it.delete() } }
        picture = null
        song = null
        return NowPlayingView(context, shard.theme, shard.words, actions, now).also {
            view = it
            it.screen(screenOn)
            it.show(null as Cover?)
            draw()
        }
    }

    override fun onHidden() {
        main.removeCallbacksAndMessages(null)
        view?.end()
        view = null
        pictures?.shutdownNow()
        texts?.shutdownNow()
        pictures = null
        texts = null
        control.hidden(this)
    }

    override fun onDismissed() = control.dismissed()

    fun screen(on: Boolean) {
        screenOn = on
        view?.screen(on)
    }

    /** Shows [player]'s state now. */
    fun show(player: MediaPlayer) {
        // Two players Home Assistant says nothing of have the very same state.
        val same = ::player.isInitialized && this.player.entityId == player.entityId
        this.player = player
        if (same && heard === player.state) return
        heard = player.state
        state = offered(withSong(player.state))
        draw()
    }

    /** What the player said last, and whose song [state] holds. */
    private var heard: MediaPlayerState? = null
    private var songOf: String? = null

    /**
     * [now], with the last song while the player names none: when the music stops, and for a moment between two songs. The
     * screen goes or the next song comes soon after, and an empty one in between looks broken.
     */
    private fun withSong(now: MediaPlayerState): MediaPlayerState {
        val last = state
        val same = songOf == player.entityId
        songOf = player.entityId
        if (!now.title.isNullOrBlank() || !same || last.title.isNullOrBlank()) return now
        val at = this.now()
        // Its place in the song stands still: whatever plays now isn't that song.
        val playing = now.playback == MediaPlayback.PLAYING || now.playback == MediaPlayback.BUFFERING
        return MediaPlayerState(if (playing) MediaPlayback.BUFFERING else if (now.playback == MediaPlayback.PAUSED) now.playback else MediaPlayback.IDLE,
            now.name ?: last.name, last.title, last.artist, last.album, last.contentType, last.artwork, last.durationMs, last.positionMs(at), at,
            now.commands, canSeek = false)
    }

    /**
     * [state] with only what the player can do now. Home Assistant lists what it can do at all: one that has stopped still
     * says Next. Those buttons are off, as the screen is about to go.
     */
    private fun offered(state: MediaPlayerState): MediaPlayerState = when (state.playback) {
        MediaPlayback.PLAYING, MediaPlayback.BUFFERING, MediaPlayback.PAUSED -> state
        else -> MediaPlayerState(state.playback, state.name, state.title, state.artist, state.album, state.contentType, state.artwork, state.durationMs,
            state.positionAtMs, state.positionTimeMs, commands = emptySet(), canSeek = false)
    }

    /** The lyrics were turned on or off. */
    fun refresh() = words()

    private fun draw() {
        val view = view ?: return
        view.show(state)
        artwork()
        words()
    }

    private fun artwork() {
        val wanted = state.artwork?.let { player.entityId to it }
        if (wanted == picture) return
        picture = wanted
        if (wanted == null) view?.show(null as Cover?) else load(wanted, player, tries = 2)
    }

    /** The last song's artwork stays until the next one's is there. */
    private fun load(wanted: Pair<String, String>, player: MediaPlayer, tries: Int) {
        // An answer for a view that's gone isn't one for the next view, although the song may be the same.
        val target = view ?: return
        val size = shard.appContext.resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) }
        pictures?.execute {
            val cover = try { cover(player, wanted.second, size) } catch (_: IOException) { null }
            main.post {
                if (picture != wanted || view !== target) return@post
                if (cover == null && tries > 1) {
                    main.postDelayed({ if (picture == wanted) load(wanted, player, tries - 1) }, RETRY_PICTURE_MS)
                } else {
                    target.show(cover)
                }
            }
        }
    }

    /** By way of a file: a picture may be 20 MiB, more than a small panel can hold twice. */
    private fun cover(player: MediaPlayer, artwork: String, size: Int): Cover? {
        val file = File.createTempFile(TEMPORARY, null, shard.files)
        try {
            return if (file.outputStream().use { player.copyArtwork(artwork, it) }) decode(file.path, size) else null
        } finally {
            file.delete()
        }
    }

    private fun decode(path: String, size: Int): Cover? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = sample(options.outWidth, options.outHeight, size)
        options.inPreferredConfig = Bitmap.Config.RGB_565
        return BitmapFactory.decodeFile(path, options)?.let { Cover(it, Backdrop.of(it)) }
    }

    private fun words() {
        val view = view ?: return
        val wanted = if (shard.prefs.getBoolean(Keys.LYRICS, false)) songOf(state) else null
        if (wanted == song && wanted != null) return
        song = wanted
        view.show(null, pending = wanted != null)
        if (wanted != null) find(wanted, tries = 2)
    }

    private fun find(wanted: Song, tries: Int) {
        val target = view ?: return
        texts?.execute {
            var failed = false
            val found = try { source.find(wanted) } catch (_: IOException) { failed = true; null }
            main.post {
                if (song != wanted || view !== target) return@post
                target.show(found, pending = false)
                if (failed && tries > 1) main.postDelayed({ if (song == wanted) find(wanted, tries - 1) }, RETRY_LYRICS_MS)
            }
        }
    }

    private val actions = object : Actions {
        override fun send(command: MediaCommand) = player.send(command, ::told)
        override fun seek(positionMs: Long) = player.seek(positionMs, ::told)
        override fun close() {
            shard.fullScreen.close()
            control.dismissed()
        }
    }

    private fun told(result: MediaCommandResult) {
        val key = when (result) {
            MediaCommandResult.DONE -> return
            MediaCommandResult.NO_ANSWER -> "nowplaying.notAllowed"
            else -> "nowplaying.failed"
        }
        view?.say(shard.words(key))
    }

    internal companion object {
        const val RETRY_PICTURE_MS = 3_000L
        const val RETRY_LYRICS_MS = 20_000L
        private const val TEMPORARY = "artwork-"

        /** The song [state] plays, if it says enough to look its lyrics up. */
        fun songOf(state: MediaPlayerState): Song? {
            val title = state.title?.trim().orEmpty()
            val artist = state.artist?.trim().orEmpty()
            if (title.isEmpty() || artist.isEmpty() || !(state.contentType == null || state.contentType == "music")) return null
            // To the second: some players round a length once they know it better.
            return Song(title, artist, state.album?.trim()?.ifEmpty { null }, state.durationMs?.let { (it + 500) / 1_000 * 1_000 })
        }

        /** The largest power of two that still leaves a picture of [size]. */
        fun sample(width: Int, height: Int, size: Int): Int {
            var by = 1
            while (minOf(width, height) / (by * 2) >= size.coerceAtLeast(1)) by *= 2
            // A picture far longer than it's wide is cropped, but never decoded at full length.
            while (width.toLong() * height / (by.toLong() * by) > MAX_PIXELS) by *= 2
            return by
        }

        private const val MAX_PIXELS = 4_000_000L
    }
}
