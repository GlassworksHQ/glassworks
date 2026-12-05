/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.content.SharedPreferences
import dev.glassworks.frame.Capability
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

    override fun settings(): List<SettingsSection> = listOf(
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
        const val OFF_NOTE =
            "Video is off. The panel's play action stays in Home Assistant and answers “Video is off on this panel” until you turn it on."

        /** What Home Assistant calls the action [name] of the device named [nodeName]. */
        fun action(nodeName: String, name: String) = "esphome.${nodeName.replace('-', '_')}_$name"
    }
}
