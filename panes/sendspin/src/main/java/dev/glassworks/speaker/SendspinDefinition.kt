/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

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
import dev.glassworks.pane.keyed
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
        file, SendspinPrefs.KEY_ENABLED, default = true,
        title = { musicText("sendspin.title") }, detail = { musicText("sendspin.detail") },
        objectId = "music", entityName = "Music", icon = "mdi:music",
        inSetup = true,
        offNote = { musicText("sendspin.off") },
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
            id, musicText("sendspin.title"), covers = setOf(SENDSPIN_SWITCH, AIRPLAY_SWITCH, CARD_SWITCH),
            status = { PaneState(PaneState.Kind.RUNNING, line(player.sendspinOn, player.airplayOn, player.status, player.serverUrl), waiting = player.sendspinOn && !connected(player.status.phase)) },
            items = listOfNotNull(
                if (!sendspinOn) null else SettingsItem.Status(text = { status(player.status, player.serverUrl) }, ok = { connected(player.status.phase) }),
                SettingsItem.Group(MUSIC_ASSISTANT, listOf(
                    SettingsItem.Switch("Sendspin", musicText("sendspin.sendspinDetail"), { player.sendspinOn }) { on, done ->
                        player.setSendspin(on); done(null)
                    }.keyed("Sendspin"),
                ) + if (!sendspinOn) emptyList() else listOf(
                    SettingsItem.Info({ musicText("sendspin.playing") }, { player.nowPlayingText ?: musicText("sendspin.nothing") }),
                    SettingsItem.Slider(MUSIC_VOLUME, { player.volume.toFloat() }, 0f, 100f, 1f, { "${it.toInt()} %" }) { v, done ->
                        background { player.setVolume(v.toInt()); done(null) }
                    }.keyed("Music volume"),
                    SettingsItem.Info({ musicText("sendspin.audio") }, { audio(player.status) }),
                )).keyed(MUSIC_ASSISTANT),
                SettingsItem.Group(AIRPLAY, listOf(
                    SettingsItem.Switch("AirPlay", musicText("sendspin.airplayDetail"), { player.airplayOn }) { on, done ->
                        player.setAirplay(on); done(null)
                    }.keyed("AirPlay"),
                ) + if (!player.airplayOn) emptyList() else listOf(
                    SettingsItem.Info({ musicText("sendspin.playing") }, { airplayText(player.airplay) }),
                )).keyed(AIRPLAY),
                SettingsItem.Group(ON_THE_SCREEN, listOf(
                    SettingsItem.Switch(SHOW_PLAYING, SHOW_PLAYING_DETAIL, { player.cardOn }) { on, done ->
                        player.setCard(on); done(null)
                    }.keyed("Show what's playing"),
                )).keyed("On the screen"),
            ),
        ))
    }

    companion object {
        /** Music Assistant's volume for this player, under the panel's master volume (the Sound page). */
        val MUSIC_VOLUME: String get() = musicText("sendspin.volume")

        /** The cards on the Music page, one per source. */
        const val MUSIC_ASSISTANT = "Music Assistant"
        const val AIRPLAY = "AirPlay"
        val ON_THE_SCREEN: String get() = musicText("sendspin.screen")

        /** The Now playing card's switch. */
        val SHOW_PLAYING: String get() = musicText("sendspin.show")
        val SHOW_PLAYING_DETAIL: String get() = musicText("sendspin.showDetail")

        private fun connected(phase: SendspinPlayer.Phase) = phase == SendspinPlayer.Phase.READY || phase == SendspinPlayer.Phase.PLAYING

        /** The line under the heading: how the player is connected, and to where. */
        fun status(s: SendspinPlayer.Status, url: String?): String {
            val name = s.serverName ?: "Music Assistant"
            val host = url?.let { runCatching { URI(it).host }.getOrNull() }
            return when (s.phase) {
                SendspinPlayer.Phase.READY, SendspinPlayer.Phase.PLAYING -> musicText("sendspin.connected", "name" to name) + (host?.let { " · $it" } ?: "")
                SendspinPlayer.Phase.CONNECTING, SendspinPlayer.Phase.HANDSHAKE -> musicText("sendspin.connecting")
                SendspinPlayer.Phase.HELD -> musicText("sendspin.held", "name" to name)
                SendspinPlayer.Phase.PAIRING -> musicText("sendspin.pairing", "name" to name)
                SendspinPlayer.Phase.CLOSED -> musicText("sendspin.disconnected")
            }
        }

        /** The pane's line on the Overview: which sources are on, or that Music Assistant isn't there. */
        fun line(sendspin: Boolean, airplay: Boolean, s: SendspinPlayer.Status, url: String?): String =
            if (sendspin && !connected(s.phase)) listOfNotNull(status(s, url), AIRPLAY.takeIf { airplay }).joinToString(" · ") else sources(sendspin, airplay)

        /** The line under the heading: which sources are on. */
        fun sources(sendspin: Boolean, airplay: Boolean): String = when {
            sendspin && airplay -> "Sendspin · AirPlay"
            sendspin -> "Sendspin · Music Assistant"
            airplay -> "AirPlay"
            else -> musicText("sendspin.noSources")
        }

        /** AirPlay's line: what plays, or how to start. */
        fun airplayText(s: AirPlaySpeaker.Status): String = when {
            !s.running -> s.displayProblem?.let { musicText("sendspin.stopped", "it" to it) } ?: musicText("sendspin.starting")
            s.sender == null -> if (s.announced) musicText("sendspin.pick")
                else musicText("sendspin.unannounced")
            else -> s.track?.let { t -> listOfNotNull(t.artist, t.title).joinToString(" – ").ifEmpty { null } } ?: musicText("sendspin.track")
        }

        /** The stream's format. The player offers only 48 kHz stereo, so the server sends that: the codec is the choice. */
        fun audio(s: SendspinPlayer.Status): String =
            s.codec.let { codec -> if (s.phase != SendspinPlayer.Phase.PLAYING || codec == null) musicText("sendspin.silent") else musicText("sendspin.codec", "codec" to codec.uppercase()) }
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
