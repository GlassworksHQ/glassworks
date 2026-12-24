/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.pane.SettingsItem
import dev.glassworks.settings.settingsText
import dev.glassworks.shard.ShardStatus

/** The Shards pages' shared lines, in the panel's language: the GitHub builds' and the Google Play build's (#2483). */
object ShardLines {
    /** What a shard says it uses ([dev.glassworks.shard.format.ShardManifest.uses]), in words. */
    fun uses(list: List<String>): String =
        if (list.isEmpty()) settingsText("settings.shards.usesNothing")
        else list.joinToString(", ") { u ->
            when (u) {
                "network" -> settingsText("settings.shards.usesNetwork")
                "microphone" -> settingsText("settings.shards.usesMicrophone")
                "speaker" -> settingsText("settings.shards.usesSpeaker")
                "camera" -> settingsText("settings.shards.usesCamera")
                else -> u
            }
        }

    /**
     * A running shard's status line (#2492) as its row on the Shards page, first under its name: green when it's
     * fine, rose when it's a problem, plain while it's working. Its words are read again while the page is open; none when
     * the shard has no line now. Whether the row is there at all follows the line too: the panel's menu builds the page
     * again every couple of seconds while it's open and draws it again when a row comes or goes (ShardStatusRows checks
     * it), and Manage builds the page for each request.
     */
    fun status(line: () -> ShardStatusLine.Line?): SettingsItem? {
        if (line() == null) return null
        return SettingsItem.Status(
            text = { line()?.text.orEmpty() },
            ok = { line()?.state == ShardStatus.State.OK },
            problem = { line()?.state == ShardStatus.State.PROBLEM },
        )
    }

    /** The design's one sentence, on the Shards page, the install screen and the question before turning one on. */
    val TRUST: String get() = settingsText("settings.shards.trust")

    /** The page's line when the sentinel paused the shards, by its code ([ShardSentinel.paused]). */
    fun pausedNotice(why: String): String = settingsText("settings.shards.paused", "why" to reason(why))

    /** A shard's line under its switch when the sentinel turned it off, by its code ([ShardSentinel.offBecause]). */
    fun offLine(why: String): String = settingsText("settings.shards.offBecause", "why" to reason(why))

    /** What happened, for [pausedNotice] and [offLine]. */
    private fun reason(why: String): String = when (why) {
        ShardSentinel.PAUSE_CRASH -> settingsText("settings.shards.whyCrash")
        ShardSentinel.PAUSE_NATIVE -> settingsText("settings.shards.whyNative")
        ShardSentinel.PAUSE_ANR -> settingsText("settings.shards.whyAnr")
        else -> settingsText("settings.shards.whyStart")
    }
}
