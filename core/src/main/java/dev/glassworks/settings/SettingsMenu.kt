/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.frame.Frame

/**
 * How the kiosk settings menu ([KioskSettingsOverlay]) is asked for, and texts it shows. Pure, for tests.
 * What is in it: [CoreSettings] and the panes' definitions.
 *
 * Ways in: five taps in the top-left corner, the kiosk's notification in the shade (an intent extra,
 * [EXTRA]), or `adb shell am start -n sh.edm.s1kiosk/.MainActivity --ez kiosk_settings true` (the older
 * `--ez settings true` still works). Anyone at the panel can pull the shade down, so the menu is as
 * "hidden" as the corner gesture.
 */
object SettingsMenu {
    /** Boolean intent extra: open MainActivity with the menu shown (the notification sets it). */
    const val EXTRA = "kiosk_settings"
    /** The earlier name (`--ez settings true`), kept working. */
    const val LEGACY_EXTRA = "settings"

    /** The corner gesture: [CORNER_TAPS] taps within [CORNER_WINDOW_MS], each in the top-left square [CORNER_DP] on a side. */
    const val CORNER_DP = 80f
    const val CORNER_TAPS = 5
    const val CORNER_WINDOW_MS = 3_000L

    /** True when [boolExtra] (name -> value, null = absent) asks for the menu. */
    fun requested(boolExtra: (String) -> Boolean?): Boolean =
        boolExtra(EXTRA) == true || boolExtra(LEGACY_EXTRA) == true

    /** The link on a device whose own settings app is the system's. */
    val ANDROID_TITLE: String get() = settingsText("settings.device.android")

    /** The link's name on [frame]: its own settings app's ([Frame.systemSettingsTitle]), else Android's. */
    fun deviceSettingsTitle(frame: Frame): String = frame.systemSettingsTitle ?: ANDROID_TITLE

    /** The detail under it: what to know first ([Frame.systemSettingsNote]). Without one there is none, and the row is quieter than the rest (#63). */
    fun deviceSettingsDetail(frame: Frame): String = frame.systemSettingsNote.orEmpty()
}
