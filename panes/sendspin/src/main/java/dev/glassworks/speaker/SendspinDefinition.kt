package dev.glassworks.speaker

import dev.glassworks.sendspin.SendspinPlayer
import dev.glassworks.frame.Capability
import android.content.SharedPreferences
import dev.glassworks.pane.IntentExtra
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import java.net.URI

/** The music pane ([SendspinPane]) for the whole process: its on/off and adb extras (frames/aqara-s1-plus/android/README.md). [file] is its settings file. */
class SendspinDefinition(
    file: SharedPreferences,
    /**
     * Runs the page's volume changes: each writes to Music Assistant's socket, which the main thread must
     * not do. One thread, so they reach Music Assistant in the order they were made: the runtime's
     * settings worker. A test runs them by hand.
     */
    private val background: (Runnable) -> Unit,
) : PaneDefinition {
    override val id = "sendspin"
    override val requires = setOf(Capability.SPEAKER)

    private val prefs = SendspinPrefs(file)

    // The whole pane's switch, new with AirPlay (object id `music`). Its setting is the one the pane always had, so a
    // pane that was off stays off. Home Assistant's `sendspin` switch, the panel's since the start, keeps meaning
    // Sendspin: it is now the Sendspin source's switch inside the pane (SendspinPane).
    override val switch = PaneSwitch(
        file, SendspinPrefs.KEY_ENABLED, default = true, title = "Music", detail = "A Sendspin speaker",
        objectId = "music", entityName = "Music", icon = "mdi:music",
        inSetup = true,
        offNote = "Music is off. Music Assistant and AirPlay don't see this panel as a speaker until you turn it on.",
    )

    /**
     * Each source's switch; for Sendspin the Music Assistant connection, what plays, its volume and format (#212); for
     * AirPlay what plays. Then the Now playing card's switch.
     */
    override fun settings(running: Pane?): List<SettingsSection> {
        val p = running as? SendspinPane ?: return emptyList()
        val player = p.view
        val sendspinOn = player.sendspinOn
        // The Music Assistant player's status is the line under the heading, while it's on; Home Assistant's own
        // sensors are listed too. Each source is a card with its switch first.
        return listOf(SettingsSection(
            id, "Music", covers = setOf(SENDSPIN_SWITCH, AIRPLAY_SWITCH, CARD_SWITCH),
            status = { PaneState(PaneState.Kind.RUNNING, sources(player.sendspinOn, player.airplayOn)) },
            items = listOfNotNull(
                if (!sendspinOn) null else SettingsItem.Status(text = { status(player.status, player.serverUrl) }, ok = { connected(player.status.phase) }),
                SettingsItem.Group(MUSIC_ASSISTANT, listOf(
                    SettingsItem.Switch("Sendspin", "Music Assistant plays to the panel, in sync with its other speakers", { player.sendspinOn }) { on, done ->
                        player.setSendspin(on); done(null)
                    },
                ) + if (!sendspinOn) emptyList() else listOf(
                    SettingsItem.Info({ "Now playing" }, { player.nowPlayingText ?: "Nothing" }),
                    SettingsItem.Slider(MUSIC_VOLUME, { player.volume.toFloat() }, 0f, 100f, 1f, { "${it.toInt()} %" }) { v, done ->
                        background { player.setVolume(v.toInt()); done(null) }
                    },
                    SettingsItem.Info({ "Audio" }, { audio(player.status) }),
                )),
                SettingsItem.Group(AIRPLAY, listOf(
                    SettingsItem.Switch("AirPlay", "iPhones, iPads and Macs play to the panel from their AirPlay menu", { player.airplayOn }) { on, done ->
                        player.setAirplay(on); done(null)
                    },
                ) + if (!player.airplayOn) emptyList() else listOf(
                    SettingsItem.Info({ "Now playing" }, { airplayText(player.airplay) }),
                )),
                SettingsItem.Group(ON_THE_SCREEN, listOf(
                    SettingsItem.Switch(SHOW_PLAYING, SHOW_PLAYING_DETAIL, { player.cardOn }) { on, done ->
                        player.setCard(on); done(null)
                    },
                )),
            ),
        ))
    }

    companion object {
        /** Music Assistant's volume for this player, under the panel's master volume (the Sound page). */
        const val MUSIC_VOLUME = "Music volume"

        /** The cards on the Music page, one per source. */
        const val MUSIC_ASSISTANT = "Music Assistant"
        const val AIRPLAY = "AirPlay"
        const val ON_THE_SCREEN = "On the screen"

        /** The Now playing card's switch. */
        const val SHOW_PLAYING = "Show what's playing"
        const val SHOW_PLAYING_DETAIL = "A soft glow along the bottom edge while music plays. Pull it up to see the track"

        private fun connected(phase: SendspinPlayer.Phase) = phase == SendspinPlayer.Phase.READY || phase == SendspinPlayer.Phase.PLAYING

        /** The line under the heading: how the player is connected, and to where. */
        fun status(s: SendspinPlayer.Status, url: String?): String {
            val name = s.serverName ?: "Music Assistant"
            val host = url?.let { runCatching { URI(it).host }.getOrNull() }
            return when (s.phase) {
                SendspinPlayer.Phase.READY, SendspinPlayer.Phase.PLAYING -> "Connected to $name" + (host?.let { " · $it" } ?: "")
                SendspinPlayer.Phase.CONNECTING, SendspinPlayer.Phase.HANDSHAKE -> "Connecting to Music Assistant"
                SendspinPlayer.Phase.HELD -> "Waiting for $name to let the panel in"
                SendspinPlayer.Phase.PAIRING -> "Pairing with $name"
                SendspinPlayer.Phase.CLOSED -> "Not connected to Music Assistant"
            }
        }

        /** The line under the heading: which sources are on. */
        fun sources(sendspin: Boolean, airplay: Boolean): String = when {
            sendspin && airplay -> "Sendspin · AirPlay"
            sendspin -> "Sendspin · Music Assistant"
            airplay -> "AirPlay"
            else -> "No source on"
        }

        /** AirPlay's line: what plays, or how to start. */
        fun airplayText(s: AirPlaySpeaker.Status): String = when {
            !s.running -> s.problem?.let { "Stopped: $it" } ?: "Starting"
            s.sender == null -> if (s.announced) "Nothing. Pick this panel in an AirPlay menu"
                else "Nothing. The network didn't accept the announcement, so the panel may be missing from AirPlay menus"
            else -> s.track?.let { t -> listOfNotNull(t.artist, t.title).joinToString(" – ").ifEmpty { null } } ?: "A track from AirPlay"
        }

        /** The stream's format. The player offers only 48 kHz stereo, so the server sends that: the codec is the choice. */
        fun audio(s: SendspinPlayer.Status): String =
            s.codec.let { codec -> if (s.phase != SendspinPlayer.Phase.PLAYING || codec == null) "Not playing" else "${codec.uppercase()} · 48 kHz · stereo" }
    }

    override val extras = listOf(
        IntentExtra.string("sendspin_server") { prefs.server = it },
        IntentExtra.bool("sendspin_unpaired_access", default = false) { prefs.unpairedAccess = it },
        IntentExtra.bool("sendspin_flac", default = true) { prefs.flac = it },
        IntentExtra.bool(SendspinPrefs.KEY_SENDSPIN, default = true) { prefs.sendspin = it },
        IntentExtra.bool(SendspinPrefs.KEY_AIRPLAY, default = false) { prefs.airplay = it },
        IntentExtra.bool(SendspinPrefs.KEY_CARD, default = false) { prefs.card = it },
    )
}
