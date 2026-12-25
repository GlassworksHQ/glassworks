/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.net.WifiChange
import dev.glassworks.net.WifiChange.Block
import dev.glassworks.net.WifiChange.Last
import dev.glassworks.net.WifiChange.Refusal
import dev.glassworks.net.WifiChange.State
import dev.glassworks.net.WifiChange.Why
import dev.glassworks.pane.SettingsItem

/**
 * The Network page's Wi-Fi row (#660), the same on the panel's menu and the Manage page: the network the panel is on, a
 * change under way, or how the last one ended, and a sheet to pick another. Where the device can't change networks from
 * the app ([WifiChange.Block]), a line says so and why, and nothing is offered. The words live here once.
 */
object WifiSettings {
    val TITLE: String get() = settingsText("settings.wifi.title")

    /** The sheet's line, on both surfaces. It promises 2 minutes: [WifiChange.BUDGET_MS]. */
    val HINT: String get() = settingsText("settings.wifi.hint")

    /** On the Manage page after a change is accepted: the page loses the panel while it switches, and how to find it again. */
    val SWITCHING: String get() = settingsText("settings.wifi.switching")

    /** The row for [change], or the line that says why the device can't change Wi-Fi here. Null without one at all. */
    fun item(change: WifiChange?, connected: () -> Boolean): SettingsItem? {
        change ?: return null
        val block = runCatching { change.block() }.getOrNull()
        if (block != null && block != Block.NOT_READY) {
            return SettingsItem.Info(title = { TITLE }, detail = { settingsText("settings.wifi.blocked", "now" to link(connected()), "how" to blocked(block)) })
        }
        return SettingsItem.Wifi(
            title = TITLE,
            detail = { detail(change.state, change.current()?.name, connected()) },
            hint = HINT,
            label = settingsText("settings.wifi.change"),
            problem = { val s = change.state; s is State.Idle && s.last.let { it != null && !(it is Last.Joined && it.saved) } },
            nearby = { change.nearby() },
            open = { change.state is State.Idle },
        ) { network, password, done ->
            done(change.start(network, password)?.let(::refusal))
        }
    }

    /** The row's line for [s]: [current] is the network the panel is on now, when it can tell. */
    fun detail(s: State, current: String?, connected: Boolean): String = when (s) {
        is State.Joining -> settingsText("settings.wifi.joining", "target" to s.target, "previous" to s.previous.name)
        is State.Waiting -> settingsText("settings.wifi.waiting", "target" to s.target)
        is State.GoingBack -> settingsText("settings.wifi.goingBack", "target" to s.target, "why" to why(s.why), "previous" to s.previous.name)
        is State.Idle -> when (val l = s.last) {
            is Last.Back -> settingsText("settings.wifi.back", "previous" to l.previous, "target" to l.target, "why" to why(l.why))
            is Last.Stuck -> settingsText("settings.wifi.stuck", "target" to l.target, "previous" to l.previous)
            is Last.Joined -> if (l.saved) current ?: link(connected) else settingsText("settings.wifi.unsaved", "target" to l.target)
            null -> current ?: link(connected)
        }
    }

    private fun link(connected: Boolean) = if (connected) settingsText("settings.wifi.connected") else settingsText("settings.wifi.notConnected")

    fun why(w: Why): String = when (w) {
        Why.PASSWORD -> settingsText("settings.wifi.whyPassword")
        Why.NO_CONNECTION -> settingsText("settings.wifi.whyConnection")
        Why.KEPT_PASSWORD -> settingsText("settings.wifi.whyKeptPassword")
        Why.MAYBE_PASSWORD -> settingsText("settings.wifi.whyMaybePassword")
        Why.NO_HOME_ASSISTANT -> settingsText("settings.wifi.whyHomeAssistant")
        Why.TIMED_OUT -> settingsText("settings.wifi.whyTime")
        Why.INTERRUPTED -> settingsText("settings.wifi.whyRestart")
        Why.REPLACED -> settingsText("settings.wifi.whyReplaced")
    }

    fun refusal(r: Refusal): String = when (r) {
        is Refusal.Blocked -> blocked(r.block)
        Refusal.Busy -> dev.glassworks.pane.SettingsChange.WIFI_BUSY
        Refusal.NotOnWifi -> settingsText("settings.wifi.offline")
        Refusal.Same -> settingsText("settings.wifi.same")
        Refusal.NotSaved -> settingsText("settings.wifi.notSaved")
        Refusal.SavedUnknown -> settingsText("settings.wifi.savedUnknown")
    }

    /** Why this device can't change Wi-Fi from the app, and what to do instead. */
    private fun blocked(b: Block): String = when (b) {
        Block.SUGGESTIONS_ONLY -> settingsText("settings.wifi.suggestionsOnly")
        Block.NO_OVERLAY -> settingsText("settings.wifi.noOverlay")
        Block.NO_LOCATION -> settingsText("settings.wifi.noLocation")
        Block.NOT_READY -> settingsText("settings.wifi.notReady")
    }
}
