/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.SendspinApi
import dev.glassworks.esphome.SendspinTokenSource
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.esphome.TextSensorEntity
import dev.glassworks.raop.DacpRemote
import dev.glassworks.sendspin.SendspinPlayer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** The music the panel plays itself, by name among the panel's players ([dev.glassworks.pane.PanelSignals]). */
private const val MUSIC_PLAYER = "music"

/**
 * The music pane (docs/sendspin.md): a Sendspin player for Music Assistant and an AirPlay receiver, each with
 * its own switch, while the pane's switch is on. Its id stays `sendspin` (#1493). [haBase] is the Home Assistant
 * the panel talks to, for the `auto` server address.
 *
 * The newest source has the speaker: while both play, the one that started last is heard, and the other goes quiet
 * locally and keeps its timeline, as both do for voice ([arbitrate]).
 *
 * While it runs, [hub] has what plays, for the audio halo ([MusicOverlay]) when "Show what's playing" is on.
 */
class SendspinPane(ctx: PaneContext, haBase: () -> String?, private val hub: MusicHub = MusicHub()) : Pane {
    override val id = "sendspin"

    // A metadata message can arrive ahead of playback. Wake the views once at that boundary
    // instead of asking for the track every second while only the handle shows.
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val trackDue = Runnable { if (running) hub.changed() }

    private val prefs = SendspinPrefs(ctx.prefs(id))
    private val publishStates = ctx.publishStates

    /** Starts and stops the two players in the order they were asked for, off the caller's thread. */
    private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "music-pane").apply { isDaemon = true } }
    @Volatile private var running = false

    // Guarded by speaker: who has the speaker. Only arbitrate() sets the sources' ducking.
    private val speaker = Any()
    private var claimed = false
    /** Who holds the speaker now ([PanelEvent.SpeakerClaimed.owner]); [claimed] while any does. Under `speaker`. */
    private val claims = HashSet<String>()
    private val arbiter = SpeakerArbiter()
    /** What the halo showed last while something played, so it can linger after both stop. Under `speaker`. */
    private val lastPlayed = LastPlayed()

    private val pairings = PrefsSsStore(ctx.context)

    /** The engine (libs/sendspin). Music Assistant shows the panel under its Home Assistant name. Public for tests. */
    val player: SendspinPlayer = SendspinPlayer(
        ctx.context, pairings,
        SendspinPlayer.Identity(
            name = ctx.device.friendlyName, productName = ctx.device.model, manufacturer = ctx.device.manufacturer,
            softwareVersion = "${ctx.build.product} ${ctx.build.versionName}", macAddress = ctx.device.macAddress,
        ),
        prefs, haBase, { ctx.publishStates(); arbitrate() },
    )

    /** The AirPlay receiver (libs/raop), under the panel's name in the AirPlay menu. Public for tests. */
    val airplay: AirPlaySpeaker = AirPlaySpeaker(
        ctx.context, { ctx.device.friendlyName }, prefs::airplayId,
        onPlaying = { arbitrate() },
        onChanged = ctx.publishStates,
        onNowPlaying = hub::changed,
    )

    /** What this panel's players are called elsewhere, next to its MAC: Music Assistant's ID for it, and AirPlay's. */
    val playerIds: Set<String> get() = setOf(player.clientId, prefs.airplayId().joinToString("") { "%02x".format(it) })

    /**
     * Music Assistant's volume for this player, which the halo's slider moves while Music Assistant plays. A drag sends
     * only the latest level: each send writes the server's socket, on [work].
     */
    private val sendspinVolume = object : MusicHub.SourceVolume {
        private val pending = AtomicInteger(-1)
        @Volatile private var wantMuted: Boolean? = null
        override val level: Int get() = pending.get().takeIf { it >= 0 } ?: player.volume
        override val muted: Boolean get() = wantMuted ?: player.muted
        override fun set(level: Int) {
            if (pending.getAndSet(level.coerceIn(0, 100)) >= 0) return // a send is queued: it takes this level
            runCatching { work.execute { pending.getAndSet(-1).takeIf { it >= 0 }?.let(player::setVolume) } }
                .onFailure { pending.set(-1) } // the pane has stopped
        }
        override fun mute(on: Boolean) {
            wantMuted = on
            runCatching { work.execute { player.setMuted(on); wantMuted = null } }.onFailure { wantMuted = null }
        }
    }

    init {
        hub.volume = { source -> if (source == MusicNow.Source.SENDSPIN) sendspinVolume else null }
        // The halo's buttons, off the main thread: a send writes Music Assistant's socket, or asks the AirPlay sender.
        hub.command = { source, c ->
            when (source) {
                // Refused once the pane has stopped.
                MusicNow.Source.SENDSPIN -> runCatching { work.execute { player.send(c.toSendspin()) } }
                // On the remote's own queue: a sender slow to answer doesn't hold up the switches or stop.
                MusicNow.Source.AIRPLAY -> airplay.send(c.toDacp())
            }
        }
    }

    /** What the settings page ([SendspinDefinition]) shows and sets: the player's, or a still one in the mock-ups. */
    var view: MusicView = object : MusicView {
        override val status get() = player.status
        override val serverUrl get() = player.serverUrl
        override val nowPlayingText get() = player.nowPlayingText
        override val volume get() = player.volume
        override fun setVolume(volume: Int) = player.setVolume(volume)
        override val sendspinOn get() = prefs.sendspin
        override val airplayOn get() = prefs.airplay
        override val airplay get() = this@SendspinPane.airplay.status
        override fun setSendspin(on: Boolean) = this@SendspinPane.setSendspin(on)
        override fun setAirplay(on: Boolean) = this@SendspinPane.setAirplay(on)
        override val cardOn get() = prefs.card
        override fun setCard(on: Boolean) = this@SendspinPane.setCard(on)
    }

    // The pane's on/off (`music`) is the core's, from SendspinDefinition.switch. Each source's switch starts or
    // stops a network service, as a pane switch does, so it takes an encrypted connection too (authOnly, #847).
    override fun entities(): List<ApiEntity> = listOf(
        SwitchEntity(
            SENDSPIN_SWITCH, "Sendspin", "mdi:speaker-wireless", EntityCategory.CONFIG,
            disabledByDefault = true,
            get = { prefs.sendspin }, set = { setSendspin(it) },
        ).apply { authOnly = true },
        SwitchEntity(
            AIRPLAY_SWITCH, "AirPlay", "mdi:cast-audio", EntityCategory.CONFIG,
            disabledByDefault = true,
            get = { prefs.airplay }, set = { setAirplay(it) },
        ).apply { authOnly = true },
        // Changes what the dashboard shows, as the sources' switches change what plays: an encrypted connection too.
        SwitchEntity(
            CARD_SWITCH, "Show what's playing", "mdi:music-box-outline", EntityCategory.CONFIG,
            disabledByDefault = true,
            get = { prefs.card }, set = { setCard(it) },
        ).apply { authOnly = true },
        TextSensorEntity(
            "sendspin_status", "Sendspin status", "mdi:speaker-wireless", EntityCategory.DIAGNOSTIC,
            disabledByDefault = true, get = { player.statusText() },
        ),
        TextSensorEntity(
            "airplay_status", "AirPlay status", "mdi:cast-audio", EntityCategory.DIAGNOSTIC,
            disabledByDefault = true, get = { AirPlaySpeaker.statusText(airplay.status) },
        ),
    )

    /** The Sendspin switch: saved, and the player follows at once while the pane runs. */
    fun setSendspin(on: Boolean) {
        prefs.sendspin = on
        reconcile()
    }

    /** The AirPlay switch: saved, and the receiver follows at once while the pane runs. */
    fun setAirplay(on: Boolean) {
        prefs.airplay = on
        reconcile()
    }

    /** "Show what's playing": saved, and the halo follows at once. */
    fun setCard(on: Boolean) {
        prefs.card = on
        hub.changed()
        publishStates()
    }

    /**
     * Starts or stops each source to match its switch, on the pane's thread. Also run for the core's
     * [PanelEvent.SettingChanged], so an adb extra or the Manage page reaches it the same way. Both
     * players' start and stop are no-ops when they're already so.
     */
    private fun reconcile() = work.execute {
        if (running && prefs.sendspin) player.start() else player.stop("user_request")
        if (running && prefs.airplay) airplay.start() else airplay.stop()
        publishStates()
    }

    override fun bind(server: ApiServer) {
        server.sendspin = object : SendspinTokenSource {
            override fun clientIdIfStarted() = player.takeIf { it.started }?.clientId ?: ""
            override fun pairingToken(): Pair<Int, String?> {
                val status = pairingStatus(prefs.enabled && prefs.sendspin, player.started, player.pairingReady)
                return status to if (status == SendspinApi.STATUS_OK) player.pairingToken() else null
            }
        }
    }

    /** The core starts it while the switch is on, and stops it when it is turned off. Each player runs if its own switch is on. */
    override fun start() = onWork {
        running = true
        if (prefs.sendspin) player.start()
        if (prefs.airplay) airplay.start()
        hub.attach(nowPlaying)
        hub.addListener(signalPlayers)
        dev.glassworks.pane.PanelSignals.addPlayer(MUSIC_PLAYER, musicPlaying)
    }

    // client/goodbye's reason: the person turned the player off, or the panel is stopping.
    override fun stop() = onWork {
        running = false
        main.removeCallbacks(trackDue)
        dev.glassworks.pane.PanelSignals.removePlayer(MUSIC_PLAYER, musicPlaying)
        hub.removeListener(signalPlayers)
        hub.detach(nowPlaying)
        synchronized(speaker) { lastPlayed.forget() }
        player.stop(if (prefs.enabled) "shutdown" else "user_request")
        airplay.stop()
    }

    /**
     * Works out who has the speaker from the latest state, whoever calls it: voice's claim quiets both, and while both
     * sources play, the one that started last is heard. Every change reaches here after it's made, and the last call
     * reads the last state, so overlapping changes can't leave a stale answer.
     */
    private fun arbitrate(): Unit = synchronized(speaker) {
        val quiet = arbiter.decide(claimed, airplay = airplay.playing, sendspin = player.status.phase == SendspinPlayer.Phase.PLAYING)
        player.setDucked(quiet.sendspin)
        airplay.setDucked(quiet.airplay)
        main.removeCallbacks(trackDue)
        if (running) player.nextTrackAtNanos?.let { at ->
            main.postDelayed(trackDue, (at - System.nanoTime()).coerceAtLeast(0) / 1_000_000 + 1)
        }
        hub.changed()
    }

    /**
     * What plays now, for the halo: the source that has the speaker (the newer while both play), else what played last,
     * so the halo can linger a few seconds after it stops. Any thread; reads only what the sources hold.
     */
    private val nowPlaying: () -> MusicNow = {
        val sendspin = prefs.sendspin && player.status.phase == SendspinPlayer.Phase.PLAYING
        val ap = airplay.playing
        val source = synchronized(speaker) {
            when {
                sendspin && ap -> if (arbiter.airplayNewest) MusicNow.Source.AIRPLAY else MusicNow.Source.SENDSPIN
                ap -> MusicNow.Source.AIRPLAY
                sendspin -> MusicNow.Source.SENDSPIN
                else -> null
            }
        }
        val playing = when (source) {
            MusicNow.Source.SENDSPIN -> sendspinNow(player.track, true, player.commands)
            MusicNow.Source.AIRPLAY -> airplayNow(airplay.status, true, airplay.controllable)
            null -> null
        }
        val now = synchronized(speaker) { lastPlayed.next(playing) }
        // A paused track can be played again from the halo: what the source accepts now, not then.
        when {
            now.playing -> now
            now.source == MusicNow.Source.SENDSPIN -> now.copy(commands = musicCommands(player.commands))
            now.source == MusicNow.Source.AIRPLAY -> now.copy(commands = if (airplay.controllable) AIRPLAY_COMMANDS else emptySet())
            else -> now
        }
    }

    /** What plays, for a shard (#2489): the music, without its cover or position. */
    private val musicPlaying = dev.glassworks.pane.PanelSignals.Player {
        val now = nowPlaying()
        dev.glassworks.pane.PanelSignals.Playing(
            when {
                now.source == null -> dev.glassworks.pane.PanelSignals.Playing.State.IDLE
                now.playing -> dev.glassworks.pane.PanelSignals.Playing.State.PLAYING
                else -> dev.glassworks.pane.PanelSignals.Playing.State.PAUSED
            },
            now.title, now.artist, now.album,
        )
    }

    /** What the halo hears, a shard hears too: only when one listens ([dev.glassworks.pane.PanelSignals.playerChanged]). */
    private val signalPlayers: () -> Unit = { dev.glassworks.pane.PanelSignals.playerChanged() }

    /** Runs [block] on the pane's thread and waits for it, so start and stop keep their order with the switches'. */
    private fun onWork(block: () -> Unit) {
        work.submit(block).get()
    }

    override fun onEvent(event: PanelEvent) {
        when (event) {
            is PanelEvent.SettingChanged -> when (event.key) {
                // A new client/hello must carry the changed setting: reconnect.
                SendspinPrefs.KEY_UNPAIRED, SendspinPrefs.KEY_SERVER -> player.restartSession()
                SendspinPrefs.KEY_FLAC -> player.onFlacSettingChanged()
                SendspinPrefs.KEY_SENDSPIN, SendspinPrefs.KEY_AIRPLAY -> reconcile()
                SendspinPrefs.KEY_CARD -> { hub.changed(); publishStates() }
            }
            // Music Assistant was let in through the Home Assistant before: it pairs anew, with another key.
            is PanelEvent.HomeLeft -> { pairings.forget(); player.restartSession() }
            // Sendspin keeps its timeline (the group plays on); the panel just goes quiet locally. So does AirPlay.
            is PanelEvent.SpeakerClaimed -> {
                synchronized(speaker) {
                    if (event.claimed) claims += event.owner else claims -= event.owner
                    claimed = claims.isNotEmpty()
                }
                arbitrate()
            }
            // The master volume, where the device's own volume is fixed: each source's level stays its own.
            is PanelEvent.VolumeGain -> {
                player.setOutputGain(event.gain)
                airplay.setOutputGain(event.gain)
            }
        }
    }
}

/**
 * Who has the speaker, from the latest state: voice's claim quiets both sources, and while both play, the one that
 * started last is heard. Not thread-safe: the pane calls it under its lock.
 */
internal class SpeakerArbiter {
    data class Quiet(val sendspin: Boolean, val airplay: Boolean)

    private var airplayWas = false
    private var sendspinWas = false
    /** While both play, AirPlay started last and has the speaker. */
    var airplayNewest = false
        private set

    fun decide(claimed: Boolean, airplay: Boolean, sendspin: Boolean): Quiet {
        if (sendspin && !sendspinWas) airplayNewest = false
        if (airplay && !airplayWas) airplayNewest = true // both at once: AirPlay, someone just chose it on their phone
        airplayWas = airplay
        sendspinWas = sendspin
        // Only a source that plays has anything to quiet; one that starts later becomes the newest anyway.
        val both = airplay && sendspin
        return Quiet(sendspin = claimed || (both && airplayNewest), airplay = claimed || (both && !airplayNewest))
    }
}

/** What Music Assistant plays, as the halo shows it, and what the halo can ask of its group. */
internal fun sendspinNow(t: SendspinPlayer.Track?, playing: Boolean, commands: Set<SendspinPlayer.Command> = emptySet()): MusicNow {
    val p = t?.progress
    return MusicNow(
        MusicNow.Source.SENDSPIN, playing, t?.title, t?.artist, t?.album, t?.artworkUrl?.let { Cover.Link(it) },
        positionMs = p?.positionMs ?: -1, durationMs = p?.durationMs ?: 0, speed = p?.speed ?: 1f, atMs = (p?.atNanos ?: 0) / 1_000_000,
        commands = musicCommands(commands),
    )
}

/** What the halo can ask of Music Assistant's group, of what it accepts: Stop isn't one (the halo pauses). */
internal fun musicCommands(c: Set<SendspinPlayer.Command>): Set<MusicNow.Command> = c.mapNotNull { it.toMusic() }.toSet()

private fun SendspinPlayer.Command.toMusic(): MusicNow.Command? = when (this) {
    SendspinPlayer.Command.PLAY -> MusicNow.Command.PLAY
    SendspinPlayer.Command.PAUSE -> MusicNow.Command.PAUSE
    SendspinPlayer.Command.PREVIOUS -> MusicNow.Command.PREVIOUS
    SendspinPlayer.Command.NEXT -> MusicNow.Command.NEXT
    SendspinPlayer.Command.STOP -> null
}

/**
 * What the halo asks an AirPlay sender (DACP): play and pause by name, not the toggle, as the halo knows the sender
 * paused only once its audio stops coming; a second press of Pause can't start it again.
 */
private fun MusicNow.Command.toDacp(): DacpRemote.Command = when (this) {
    MusicNow.Command.PLAY -> DacpRemote.Command.PLAY
    MusicNow.Command.PAUSE -> DacpRemote.Command.PAUSE
    MusicNow.Command.PREVIOUS -> DacpRemote.Command.PREVIOUS
    MusicNow.Command.NEXT -> DacpRemote.Command.NEXT
}

/** What a sender whose remote control answers can do from the halo. */
internal val AIRPLAY_COMMANDS = setOf(MusicNow.Command.PLAY, MusicNow.Command.PAUSE, MusicNow.Command.PREVIOUS, MusicNow.Command.NEXT)

private fun MusicNow.Command.toSendspin(): SendspinPlayer.Command = when (this) {
    MusicNow.Command.PLAY -> SendspinPlayer.Command.PLAY
    MusicNow.Command.PAUSE -> SendspinPlayer.Command.PAUSE
    MusicNow.Command.PREVIOUS -> SendspinPlayer.Command.PREVIOUS
    MusicNow.Command.NEXT -> SendspinPlayer.Command.NEXT
}

/**
 * What played last, for the halo's few seconds after the music stops: the track as it was, not playing. A stopped
 * source has often let go of it already (an AirPlay sender's teardown clears the title and cover), and a different
 * track would also bring back a halo someone closed. Not thread-safe: the pane calls it under its lock.
 */
internal class LastPlayed {
    private var last: MusicNow? = null

    /** What the halo shows: [playing] while something plays, else the last track it played, stopped. */
    fun next(playing: MusicNow?): MusicNow {
        if (playing != null) { last = playing; return playing }
        return last?.copy(playing = false) ?: MusicNow()
    }

    fun forget() { last = null }
}

/**
 * What an AirPlay sender plays, as the halo shows it. The sender says where the track is when it starts or seeks, and
 * nothing when it pauses: the speaker stops the position while no audio comes and moves it on from there when it
 * does ([AirPlaySpeaker.Progress]).
 */
internal fun airplayNow(s: AirPlaySpeaker.Status, playing: Boolean, controllable: Boolean = false): MusicNow {
    val t = s.track
    val p = s.progress
    return MusicNow(
        MusicNow.Source.AIRPLAY, playing, t?.title, t?.artist, t?.album, s.cover,
        positionMs = p?.positionMs ?: -1, durationMs = p?.durationMs ?: 0, speed = if (p?.paused == true) 0f else 1f, atMs = (p?.atNanos ?: 0) / 1_000_000,
        commands = if (controllable) AIRPLAY_COMMANDS else emptySet(),
    )
}

/** The pane as the settings page sees it: the Sendspin player ([SendspinPlayer] has its part) and AirPlay. */
interface MusicView {
    val status: SendspinPlayer.Status
    val serverUrl: String?
    val nowPlayingText: String?
    val volume: Int
    val sendspinOn: Boolean
    val airplayOn: Boolean
    val airplay: AirPlaySpeaker.Status

    /** Writes to Music Assistant's socket: not on the main thread. */
    fun setVolume(volume: Int)

    fun setSendspin(on: Boolean)
    fun setAirplay(on: Boolean)

    /** "Show what's playing" ([SendspinPrefs.card]). */
    val cardOn: Boolean
    fun setCard(on: Boolean)
}

/**
 * The sources' switches' object ids. Home Assistant keys entities by them: never change them. Sendspin's is the one
 * the panel has always had, so existing entities and automations carry on.
 */
internal const val SENDSPIN_SWITCH = "sendspin"
internal const val AIRPLAY_SWITCH = "airplay"
/** "Show what's playing": the switch's key is the same as its setting's key. */
internal const val CARD_SWITCH = "music_card"

// `started` means "started since boot" and is never cleared, so the setting has to be checked first.
internal fun pairingStatus(enabled: Boolean, started: Boolean, secretsReadable: Boolean = true): Int = when {
    !enabled -> SendspinApi.STATUS_DISABLED
    // The key store is down: a token now would pair Music Assistant with a stand-in identity.
    !started || !secretsReadable -> SendspinApi.STATUS_NOT_READY
    else -> SendspinApi.STATUS_OK
}
