/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

/**
 * Where a Manage log line comes from, in words: the core's ([AppManage.logSource]) and the frames' (an app's
 * [AppManage.Own.logSource]). The log keeps them in English, as it keeps its lines (docs/i18n.md: logs stay English),
 * and search reads them so; the Log page shows each in the panel's language ([shown]).
 */
object LogSource {
    const val SCREEN = "Screen"
    const val WIFI = "Wi-Fi"
    const val UPDATES = "Updates"
    const val SETUP = "Setup"
    const val VOICE = "Voice"
    const val MUSIC = "Music"
    const val SIGN_IN = "Sign-in"
    const val HOME_ASSISTANT = "Home Assistant"
    const val APP = "App"
    const val RADIO = "Radio"
    const val TIME_ZONE = "Time zone"
    const val WALL_BASE = "Wall base"
    const val RELAY = "Relay"
    const val MANAGE = "Manage"

    /** [source] in the panel's language, or null for one the log names some other way (it shows as it is). */
    fun shown(source: String): String? = when (source) {
        SCREEN -> manageText("manage.log.source.screen")
        WIFI -> manageText("manage.log.source.wifi")
        UPDATES -> manageText("manage.log.source.updates")
        SETUP -> manageText("manage.log.source.setup")
        VOICE -> manageText("manage.log.source.voice")
        MUSIC -> manageText("manage.log.source.music")
        SIGN_IN -> manageText("manage.log.source.signIn")
        HOME_ASSISTANT -> manageText("manage.log.source.homeAssistant")
        APP -> manageText("manage.log.source.app")
        RADIO -> manageText("manage.log.source.radio")
        TIME_ZONE -> manageText("manage.log.source.timeZone")
        WALL_BASE -> manageText("manage.log.source.wallBase")
        RELAY -> manageText("manage.log.source.relay")
        MANAGE -> manageText("manage.log.source.manage")
        else -> null
    }
}
