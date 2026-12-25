/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

/** Where "Set up Wi-Fi" and "Use another network" lead on the panel. */
enum class WifiSettingsWay {
    /** The device's own Wi-Fi settings. */
    DEVICE,

    /** The panel's own settings, whose Network page changes Wi-Fi with a way back. */
    MENU,

    /** Wi-Fi details from a phone or a computer: nothing on the panel itself can choose a network safely. */
    SEND,
    ;

    companion object {
        /**
         * [forgets]: the device's Wi-Fi settings drop its saved networks ([dev.glassworks.frame.Frame.wifiSettingsForget]).
         * They are for a panel that has none yet then: one that was [onlineBefore] would lose the network it is only out
         * of reach of. The Network page needs a network to come back to, so it is the way only while the panel is [online].
         */
        fun of(forgets: Boolean, onlineBefore: Boolean, online: Boolean): WifiSettingsWay = when {
            !forgets || !onlineBefore && !online -> DEVICE
            online -> MENU
            else -> SEND
        }
    }
}
