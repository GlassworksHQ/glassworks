/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.content.SharedPreferences
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.keyed
import dev.glassworks.pane.SettingsSection

/**
 * The notifications pane ([NotificationsPane]) for the whole process: its on/off, its card on setup's
 * Panes step and its settings page (#118, the approved design). [file] is its settings file, [hub] the
 * running pane's state, [nodeName] this device's ESPHome node name once it has announced itself (#260):
 * Home Assistant names the action after it ([action]).
 */
class NotificationsDefinition(
    file: SharedPreferences,
    private val hub: NotificationsHub,
    private val nodeName: () -> String?,
    private val now: () -> Long,
) : PaneDefinition {
    override val id = NotificationsPane.ID

    private val prefs = NotificationsPrefs(file)

    override val switch = PaneSwitch(
        file, NotificationsPrefs.KEY_ENABLED, default = NotificationsPrefs.DEFAULT_ENABLED,
        title = { notificationText("notifications.title") }, detail = { notificationText("notifications.detail") },
        objectId = "notifications", entityName = "Notifications", icon = "mdi:bell-outline", inSetup = true,
        // The core shows this on the page while the pane is off (#212), then the pane's entities.
        offNote = { OFF_NOTE },
    )

    override fun settings(): List<SettingsSection> = listOf(
        SettingsSection(id, notificationText("notifications.title"), if (switch.on) onItems() else offItems()),
    )

    private fun onItems(): List<SettingsItem> {
        val s = hub.state
        return listOf(
            SettingsItem.Note { status(hub.state) },
            SettingsItem.Group(notificationText("notifications.interruptions"), listOf(
                SettingsItem.Switch(
                    notificationText("notifications.dnd"), notificationText("notifications.heldDetail"), { prefs.doNotDisturb },
                ) { on, done -> prefs.doNotDisturb = on; done(null) }.keyed("Do not disturb"),
                SettingsItem.Link(notificationText("notifications.list"), listLine(s), twin = ::listed) { hub.openList() }.keyed("Notifications on the panel"),
            )).keyed("Interruptions"),
            SettingsItem.Group(notificationText("notifications.try"), listOf(
                SettingsItem.Action(notificationText("notifications.test"), { notificationText("notifications.testDetail") }, notificationText("notifications.send")) { done ->
                    done(if (hub.sendTest()) null else NOT_RUNNING)
                }.keyed("Send a test notification"),
            )).keyed("Try it"),
            inHomeAssistant(),
        )
    }

    private fun offItems(): List<SettingsItem> = listOf(SettingsItem.Note { OFF_NOTE }, inHomeAssistant())

    private fun inHomeAssistant() = SettingsItem.Group(notificationText("notifications.ha"), listOf(
        SettingsItem.Info({ notificationText("notifications.dnd") }, { if (prefs.doNotDisturb) notificationText("notifications.on") else notificationText("notifications.off") }),
        SettingsItem.Info({ notificationText("notifications.action") }, { nodeName()?.let(::action) ?: "esphome.<this panel>_notify" }),
        SettingsItem.Info({ notificationText("notifications.buttons") }, { notificationText("notifications.event", "event" to ActionReport.EVENT) }),
        SettingsItem.Note {
            notificationText("notifications.tip")
        },
    ))

    private fun status(s: NotificationsHub.State): String {
        if (s.list.isEmpty()) return notificationText("notifications.empty")
        val held = s.list.count { it.held }
        val parts = mutableListOf(notificationText("notifications.total", "count" to s.list.size))
        if (held > 0) parts += notificationText("notifications.heldCount", "held" to held)
        parts += notificationText("notifications.last", "ago" to ago(now() - s.list.maxOf { it.postedAt }))
        return parts.joinToString(" · ")
    }

    /** The list the panel opens, read-only, for the Manage page (#518): each one's words as its row in the list says them. */
    private fun listed(): List<SettingsItem> {
        val s = hub.state
        if (s.list.isEmpty()) return listOf(SettingsItem.Note { NOTHING })
        return s.list.map { e ->
            val n = e.notification
            val line = listOfNotNull(
                n.message.takeIf { n.title.isNotEmpty() && it.isNotEmpty() },
                notificationText("notifications.critical").takeIf { n.priority == Priority.CRITICAL },
                (if (s.doNotDisturb) notificationText("notifications.heldDnd") else notificationText("notifications.held")).takeIf { e.held && n.url == null },
                ago(now() - e.postedAt),
            ).joinToString(" · ")
            SettingsItem.Info({ n.title.ifEmpty { n.message } }, { line })
        } + SettingsItem.Note { KEPT }
    }

    private fun listLine(s: NotificationsHub.State) = if (s.list.isEmpty()) notificationText("notifications.none") else notificationText("notifications.openList", "count" to s.list.size)

    companion object {
        /** What being off means: the action stays, and says so (#67 keeps an off pane's entities). */
        val OFF_NOTE: String get() =
            notificationText("notifications.offNote")

        /** The list's words when it is empty, and under it (the panel's sheet and the Manage page). */
        val NOTHING: String get() = notificationText("notifications.nothing")
        val KEPT: String get() = notificationText("notifications.kept")

        /** Why a test didn't show: the pane is on but not running (starting, or stopping meanwhile). */
        val NOT_RUNNING: String get() = notificationText("notifications.notRunning")

        /**
         * What Home Assistant calls the action of the device named [nodeName]: `esphome.`, the node name
         * with `-` as `_`, then `_notify` (the esphome integration's `device_info.name` and the service).
         */
        fun action(nodeName: String) = "esphome.${nodeName.replace('-', '_')}_notify"

        /** "now", "2 min ago", "3 h ago". */
        fun ago(ms: Long): String = when {
            ms < 60_000 -> notificationText("notifications.now")
            ms < 3_600_000 -> notificationText("notifications.minutes", "minutes" to ms / 60_000)
            else -> notificationText("notifications.hours", "hours" to ms / 3_600_000)
        }
    }
}
