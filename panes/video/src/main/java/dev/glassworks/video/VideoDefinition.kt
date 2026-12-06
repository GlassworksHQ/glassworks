/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.content.SharedPreferences
import dev.glassworks.frame.Capability
import dev.glassworks.pane.IntentExtra
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection

/**
 * The video pane ([VideoPane]) for the whole process: its on/off and its settings page. [file] is its settings file,
 * [hub] the running pane's state, [nodeName] this device's ESPHome node name once it has announced itself: Home
 * Assistant names the actions after it ([action]).
 */
class VideoDefinition(
    file: SharedPreferences,
    private val hub: VideoHub,
    private val nodeName: () -> String?,
) : PaneDefinition {
    override val id = VideoPane.ID
    override val requires = setOf(Capability.SPEAKER)

    private val prefs = VideoPrefs(file)

    override val switch = PaneSwitch(
        file, VideoPrefs.KEY_ENABLED, default = VideoPrefs.DEFAULT_ENABLED, title = "Video", detail = "Plays links from Home Assistant",
        objectId = "video", entityName = "Video", icon = "mdi:play-box-outline",
        offNote = OFF_NOTE,
    )

    override val extras = listOf(
        IntentExtra.bool(VideoPrefs.KEY_FCAST, default = false) { prefs.fcast = it },
    )

    override fun settings(running: Pane?): List<SettingsSection> = listOf(
        SettingsSection(id, "Video", listOf(
            // A Status row, not a Note: the panel's page reads it again while it's open, so it follows playback.
            SettingsItem.Status({ status(hub.state) }, { hub.state.phase == Phase.PLAYING }, { hub.state.phase == Phase.ERROR }),
            SettingsItem.Group("Picture", listOf(
                SettingsItem.Choice(
                    "Shape",
                    value = { prefs.fit },
                    options = { listOf(VideoPrefs.FIT to "Whole picture", VideoPrefs.FILL to "Fill the screen") },
                    line = { if (it == VideoPrefs.FILL) "Fill the screen · crops the edges" else "Whole picture" },
                ) { v, done -> prefs.fit = v; done(null) },
            )),
            fcastGroup(running as? VideoPane),
            SettingsItem.Group("In Home Assistant", listOf(
                SettingsItem.Info({ "Play" }, { nodeName()?.let { action(it, "play_media") } ?: "esphome.<this panel>_play_media" }),
                SettingsItem.Info({ "Stop" }, { nodeName()?.let { action(it, "stop_media") } ?: "esphome.<this panel>_stop_media" }),
                SettingsItem.Note {
                    "Send a link to a video or audio file, or an HLS stream, from any script or automation: url, title, " +
                        "and data with subtitle, artwork and start. Close on the panel stops it, and the Video sensor goes idle."
                },
            )),
        )),
    )

    /** Casting from a phone: FCast's switch, and while it's on, how the receiver is doing. */
    private fun fcastGroup(pane: VideoPane?): SettingsItem.Group {
        val on = pane?.fcastOn ?: prefs.fcast
        return SettingsItem.Group(FCAST, listOf(
            SettingsItem.Switch("FCast", "Phones and computers cast videos and music to the panel from Grayjay or an FCast app", { pane?.fcastOn ?: prefs.fcast }) { v, done ->
                if (pane != null) pane.setFcast(v) else prefs.fcast = v
                done(null)
            },
        ) + if (!on) emptyList() else listOfNotNull(
            pane?.let { p -> SettingsItem.Info({ "Status" }, { fcastText(p.fcast.status) }) },
            SettingsItem.Note { FCAST_NOTE },
        ))
    }

    private fun status(s: VideoState): String {
        val title = s.item?.title?.takeIf { it.isNotEmpty() }
        return when (s.phase) {
            Phase.IDLE -> "Ready · nothing playing"
            Phase.LOADING -> listOfNotNull("Loading", title).joinToString(" · ")
            Phase.PLAYING -> listOfNotNull("Playing", title).joinToString(" · ")
            Phase.PAUSED -> listOfNotNull("Paused", title).joinToString(" · ")
            Phase.ERROR -> listOfNotNull("Couldn't play", s.error).joinToString(" · ")
        }
    }

    companion object {
        /** The card for casting from a phone. */
        const val FCAST = "Cast from a phone"
        const val FCAST_NOTE = "Anyone on your network can cast to the panel while FCast is on. " +
            "FCast is a trademark of FUTO; Glassworks isn't affiliated."

        /** FCast's line: whether senders can find the panel, and how many are connected. */
        fun fcastText(s: FcastSource.Status): String = when {
            !s.running -> s.problem?.let { "Stopped: $it" } ?: "Starting"
            s.senders > 0 -> "Ready · ${s.senders} ${if (s.senders == 1) "sender" else "senders"} connected"
            !s.announced -> "Ready on port ${s.port}, but the network didn't accept the announcement. Add the panel by its address in the sender app"
            else -> "Ready. Pick this panel in Grayjay or an FCast app"
        }

        const val OFF_NOTE =
            "Video is off. The panel's play action stays in Home Assistant and answers “Video is off on this panel” until you turn it on."

        /** What Home Assistant calls the action [name] of the device named [nodeName]. */
        fun action(nodeName: String, name: String) = "esphome.${nodeName.replace('-', '_')}_$name"
    }
}
