/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayer
import dev.glassworks.shard.MediaPlayerState
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.ShardStatus
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** The settings' keys, as the prefs hold them. */
internal object Keys {
    const val PLAYERS = "players"
    const val AUTO = "auto"
    const val WAKE = "wake"
    const val LYRICS = "lyrics"
}

/**
 * Shows what a chosen Home Assistant media player plays, full screen, when its music starts, and takes itself away when the
 * music stops ([Session]). The panel follows the players over its ESPHome connection. Without a chosen player it does
 * nothing, and while nothing plays it only waits for Home Assistant's news. All on the main thread.
 */
class NowPlayingShard internal constructor(
    private val source: LyricsSource,
    /** Makes a thread to load on. Tests hand ones they run by hand. */
    private val newWorker: () -> ExecutorService,
    private val now: () -> Long,
) : Shard {
    /** The panel loads the shard through this. */
    constructor() : this(LyricsSource(), { Executors.newSingleThreadExecutor() }, SystemClock::elapsedRealtime)

    private lateinit var shard: ShardContext
    private lateinit var showNow: ButtonEntity
    private val main = Handler(Looper.getMainLooper())
    private val players = LinkedHashMap<String, MediaPlayer>()
    private var session = Session(emptyList())
    private var screen: NowPlayingScreen? = null
    private var screenOn = true
    /** When the screen was last asked to stay on; null while it isn't. */
    private var awakeSince: Long? = null
    @Volatile private var stopped = false

    private val again = Runnable { decide() }

    override fun start(context: ShardContext) {
        shard = context
        showNow = ButtonEntity(context.objectId("show"), context.words("nowplaying.show"), icon = "mdi:music-box-outline") {
            main.post { if (!stopped) { session.ask(); decide() } }
        }
        settings()
        follow()
    }

    override fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        if (::shard.isInitialized) shard.fullScreen.close()
        letSleep()
        players.values.forEach { it.close() }
        players.clear()
    }

    override fun entities(): List<ApiEntity> = listOf(showNow)

    override fun onEvent(event: ShardEvent) {
        main.post { if (!stopped) heard(event) }
    }

    private fun heard(event: ShardEvent) {
        when (event) {
            is ShardEvent.ScreenChanged -> {
                screenOn = event.isOn
                screen?.screen(event.isOn)
            }
            is ShardEvent.LanguageChanged -> {
                settings()
                // Its words are in its views: a fresh one says them in the new language.
                if (screen != null) { takeDown(); decide() }
            }
            is ShardEvent.SettingChanged -> when (event.key) {
                Keys.PLAYERS -> { settings(); follow() }
                Keys.WAKE -> { if (!on(Keys.WAKE, false)) letSleep(); decide() }
                Keys.LYRICS -> screen?.refresh()
                else -> decide()
            }
            else -> {}
        }
    }

    /** The chosen media players, more of them than it can follow too. */
    private fun chosen() = Setting.list(shard.prefs, Keys.PLAYERS).filter(PLAYER::matches).distinct()

    private fun on(key: String, default: Boolean) = shard.prefs.getBoolean(key, default)

    /** Follows the players that are chosen now, and only those. */
    private fun follow() {
        val chosen = chosen().take(MAX_PLAYERS)
        if (chosen != players.keys.toList()) {
            (players.keys - chosen.toSet()).forEach { players.remove(it)?.close() }
            session = Session(chosen)
            val kept = LinkedHashMap(players)
            players.clear()
            for (id in chosen) {
                val player = kept[id] ?: shard.mediaPlayers.follow(id) { state ->
                    if (!stopped) { session.heard(id, state, now()); decide() }
                }
                players[id] = player
                session.heard(id, player.state, now())
            }
        }
        shard.panel.listen(if (chosen.isEmpty()) emptySet() else setOf(PanelEventKind.SCREEN))
        decide()
    }

    /** Shows, changes or closes the screen, as the players and the settings say now. */
    private fun decide() {
        main.removeCallbacks(again)
        // The panel let go of it without a word, as when it couldn't make its view again.
        if (!shard.fullScreen.isShowing) screen = null
        val at = now()
        val id = session.decide(on(Keys.AUTO, true), at)
        val player = players[id]
        var next = session.nextAt()
        if (player == null) {
            if (screen != null) takeDown()
        } else {
            val up = screen ?: NowPlayingScreen(shard, source, newWorker, now, control).also {
                it.screen(screenOn)
                it.show(player)
                screen = it
                if (!shard.fullScreen.show(it)) {
                    // Another shard's screen is up, or it asked too often: later, if the music still plays.
                    screen = null
                    next = minOf(next ?: Long.MAX_VALUE, at + REFUSED_MS)
                }
            }
            if (screen != null) up.show(player)
        }
        next = listOfNotNull(next, stayAwake(at)).minOrNull()
        next?.let { main.postDelayed(again, (it - at).coerceAtLeast(MIN_WAIT_MS)) }
        status()
    }

    /** Closes the screen. It hears of that only while its view is up, which it isn't before the panel's activity is there. */
    private fun takeDown() {
        shard.fullScreen.close()
        screen = null
    }

    /** Keeps the screen on while music plays on it, if the owner wants that. Returns when to ask again: Core lets go in time. */
    private fun stayAwake(at: Long): Long? {
        val playing = screen != null && session.shown?.let { session.state(it) }?.let(Session::plays) == true
        if (!playing || !on(Keys.WAKE, false)) {
            letSleep()
            return null
        }
        val since = awakeSince
        if (since == null || at - since >= AWAKE_MS) {
            // Refused while something is in front or Home Assistant turned the screen off: no reason to keep asking.
            awakeSince = at
            shard.panel.wakeScreen()
        }
        return awakeSince!! + AWAKE_MS
    }

    private fun letSleep() {
        if (awakeSince == null) return
        awakeSince = null
        shard.panel.letScreenSleep()
    }

    private val control = object : NowPlayingScreen.Control {
        override fun hidden(screen: NowPlayingScreen) {
            // An activity that's made again hides the view too, and shows it again: the screen is still the shard's.
            if (this@NowPlayingShard.screen === screen && !shard.fullScreen.isShowing) this@NowPlayingShard.screen = null
        }

        override fun dismissed() {
            session.dismiss()
            if (!stopped) decide()
        }
    }

    private fun settings() {
        val w = shard.words
        shard.settings.show(listOfNotNull(
            Setting.EntityPicker(Keys.PLAYERS, w("nowplaying.players"), w("nowplaying.playersHint", "max" to MAX_PLAYERS), listOf("media_player"), multiple = true),
            if (chosen().size > MAX_PLAYERS) Setting.Note(w("nowplaying.tooMany", "max" to MAX_PLAYERS)) else null,
            Setting.Switch(Keys.AUTO, w("nowplaying.auto"), "", true, SettingEntity.DISABLED_BY_DEFAULT),
            Setting.Switch(Keys.WAKE, w("nowplaying.wake"), "", false, SettingEntity.DISABLED_BY_DEFAULT),
            Setting.Switch(Keys.LYRICS, w("nowplaying.lyrics"), w("nowplaying.lyricsHint"), false, SettingEntity.NONE),
            Setting.Note(w("nowplaying.controlsHint")),
        ))
    }

    private fun status() {
        val w = shard.words
        val shown = session.shown?.let { session.state(it) }
        val states = players.keys.mapNotNull { session.state(it) }
        when {
            players.isEmpty() -> shard.status.show(w("nowplaying.chooseFirst"), ShardStatus.State.PROBLEM)
            shown != null && screen != null -> shard.status.show(w("nowplaying.showing", "player" to (shown.name ?: session.shown)), ShardStatus.State.OK)
            states.all { it.playback == MediaPlayback.UNAVAILABLE } -> shard.status.show(w("nowplaying.waiting"), ShardStatus.State.WORKING)
            else -> shard.status.show(w(if (on(Keys.AUTO, true)) "nowplaying.ready" else "nowplaying.readyAsk"), ShardStatus.State.OK)
        }
    }

    internal companion object {
        /** The SDK's own limit on how many a shard follows. */
        const val MAX_PLAYERS = 8
        const val REFUSED_MS = 15_000L
        /** Under the ten minutes the panel keeps its screen on for a shard. */
        const val AWAKE_MS = 9 * 60_000L
        private const val MIN_WAIT_MS = 50L
        private val PLAYER = Regex("media_player\\.[a-z0-9_]+")
    }
}
