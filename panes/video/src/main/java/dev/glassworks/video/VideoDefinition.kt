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
import dev.glassworks.pane.keyed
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
        file, VideoPrefs.KEY_ENABLED, default = VideoPrefs.DEFAULT_ENABLED,
        title = { videoText("video.title") }, detail = { videoText("video.detail") },
        objectId = "video", entityName = "Video", icon = "mdi:play-box-outline",
        offNote = { OFF_NOTE },
    )

    override val extras = listOf(
        IntentExtra.bool(VideoPrefs.KEY_FCAST, default = false) { prefs.fcast = it },
    )

    override fun settings(running: Pane?): List<SettingsSection> = listOf(
        SettingsSection(id, videoText("video.title"), listOf(
            // A Status row, not a Note: the panel's page reads it again while it's open, so it follows playback.
            SettingsItem.Status({ status(hub.state) }, { hub.state.phase == Phase.PLAYING }, { hub.state.phase == Phase.ERROR }),
            SettingsItem.Group(videoText("video.picture"), listOf(
                SettingsItem.Choice(
                    videoText("video.shape"),
                    value = { prefs.fit },
                    options = { listOf(VideoPrefs.FIT to videoText("video.fit"), VideoPrefs.FILL to videoText("video.fill")) },
                    line = { if (it == VideoPrefs.FILL) videoText("video.crop") else videoText("video.fit") },
                ) { v, done -> prefs.fit = v; done(null) }.keyed("Shape"),
            )).keyed("Picture"),
            fcastGroup(running as? VideoPane),
            SettingsItem.Group(videoText("video.ha"), listOf(
                SettingsItem.Info({ videoText("video.play") }, { nodeName()?.let { action(it, "play_media") } ?: "esphome.<this panel>_play_media" }),
                SettingsItem.Info({ videoText("video.stop") }, { nodeName()?.let { action(it, "stop_media") } ?: "esphome.<this panel>_stop_media" }),
                SettingsItem.Note {
                    videoText("video.how")
                },
            )),
        )),
    )

    /** Casting from a phone: FCast's switch, and while it's on, how the receiver is doing. */
    private fun fcastGroup(pane: VideoPane?): SettingsItem.Group {
        val on = pane?.fcastOn ?: prefs.fcast
        return SettingsItem.Group(FCAST, listOf(
            SettingsItem.Switch("FCast", videoText("video.castDetail"), { pane?.fcastOn ?: prefs.fcast }) { v, done ->
                if (pane != null) pane.setFcast(v) else prefs.fcast = v
                done(null)
            }.keyed("FCast"),
        ) + if (!on) emptyList() else listOfNotNull(
            pane?.let { p -> SettingsItem.Info({ videoText("video.status") }, { fcastText(p.fcast.status) }) },
            SettingsItem.Note { FCAST_NOTE },
        )).keyed("Cast from a phone")
    }

    private fun status(s: VideoState): String {
        val title = s.item?.title?.takeIf { it.isNotEmpty() }
        return when (s.phase) {
            Phase.IDLE -> videoText("video.idle")
            Phase.LOADING -> listOfNotNull(videoText("video.loading"), title).joinToString(" · ")
            Phase.PLAYING -> listOfNotNull(videoText("video.playing"), title).joinToString(" · ")
            Phase.PAUSED -> listOfNotNull(videoText("video.paused"), title).joinToString(" · ")
            Phase.ERROR -> listOfNotNull(videoText("video.failed"), s.displayError).joinToString(" · ")
        }
    }

    companion object {
        /** The card for casting from a phone. */
        val FCAST: String get() = videoText("video.cast")
        val FCAST_NOTE: String get() = videoText("video.castNote")

        /** FCast's line: whether senders can find the panel, and how many are connected. */
        fun fcastText(s: FcastSource.Status): String = when {
            !s.running -> s.displayProblem?.let { videoText("video.stopped", "it" to it) } ?: videoText("video.starting")
            s.senders > 0 -> videoText("video.senders", "count" to s.senders)
            !s.announced -> videoText("video.notAnnounced", "port" to s.port)
            else -> videoText("video.ready")
        }

        val OFF_NOTE: String get() =
            videoText("video.off")

        /** What Home Assistant calls the action [name] of the device named [nodeName]. */
        fun action(nodeName: String, name: String) = "esphome.${nodeName.replace('-', '_')}_$name"
    }
}
