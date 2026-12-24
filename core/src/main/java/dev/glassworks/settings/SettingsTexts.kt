/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.PaneState

internal val settingsText = Catalog("settings")

/**
 * Manage API v1 uses the original slash-separated titles as identifiers when copying settings.
 * Only the displayed path follows the language. Keep these wire values stable even if the copy
 * in the English catalog changes. Pane and frame keys belong to their own sections.
 */
internal fun copyKeys(section: String): Map<String, String> = when (section) {
    "dashboard" -> mapOf(
        settingsText("settings.dashboard.full") to "Full screen",
        settingsText("settings.dashboard.picker") to "Dashboard",
        settingsText("settings.dashboard.zoom") to "Zoom",
        settingsText("settings.dashboard.hosts") to "Secure hosts",
    )
    CoreSettings.SCREEN -> mapOf(
        settingsText("settings.screen.range") to "Presence range",
        settingsText("settings.screen.wake") to "Wake when someone's near",
        settingsText("settings.screen.idle") to "Turn off when idle",
        settingsText("settings.screen.returnToDashboard") to "Return to dashboard when idle",
        settingsText("settings.screen.auto") to "Auto brightness",
        settingsText("settings.screen.brightness") to "Brightness",
        settingsText("settings.screen.rotation") to "Rotation",
    )
    CoreSettings.SOUND -> mapOf(
        settingsText("settings.sound.volume") to "Volume",
        settingsText("settings.sound.mute") to "Mute",
    )
    CoreSettings.NETWORK -> mapOf(settingsText("settings.wifi.title") to "Wi-Fi")
    CoreSettings.APPEARANCE -> mapOf(
        settingsText("settings.appearance.theme") to "Theme",
        settingsText("settings.appearance.follow") to "Follow Home Assistant's dark mode",
        settingsText("settings.appearance.dark") to "Custom theme, dark",
        settingsText("settings.appearance.light") to "Custom theme, light",
        settingsText("settings.appearance.accent") to "Accent",
        settingsText("settings.appearance.second") to "Second accent",
        settingsText("settings.appearance.background") to "Background",
        settingsText("settings.appearance.assist") to "Assist",
    )
    else -> emptyMap()
}

/** The default state labels belong to the menu. Keep a pane's own status as it supplied it. */
internal val PaneState.statusWord: String?
    get() = chip ?: when (kind) {
        PaneState.Kind.RUNNING -> settingsText("settings.overview.running")
        PaneState.Kind.OFF -> settingsText("settings.status.off")
        PaneState.Kind.CANT_RUN -> settingsText("settings.status.unavailable")
        PaneState.Kind.PROBLEM -> settingsText("settings.status.problem")
        PaneState.Kind.UNKNOWN -> null
    }

internal val PaneState.statusDetail: String
    get() = if (kind == PaneState.Kind.OFF && detail == "Turned off") settingsText("settings.status.disabled") else detail
