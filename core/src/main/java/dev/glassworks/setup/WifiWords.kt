/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.i18n.Catalog
import dev.glassworks.improv.WifiProvisioner

private val T = Catalog("onboarding")

/**
 * The Wi-Fi library's words ([WifiProvisioner]: why a join failed, how it's going) in the panel's language. A library
 * can't read a catalog, so its English is the code: matched here by name. A reason it builds with a value in it (a refused suggestion's status) shows as the
 * library said it, with "check the password" after it.
 */
object WifiWords {

    /** Why a join failed, and what to do about it: each is a sentence or two. */
    fun reason(r: String): String = known(r) ?: if (r.isBlank()) T("onboarding.wifi.failed.body") else T("onboarding.improv.check_password", "reason" to sentence(r))

    /** [reason] for one the library has a name for, else null. */
    fun known(r: String): String? = when (r) {
        WifiProvisioner.RADIO_DIDNT_COME_BACK -> T("onboarding.wifi.reason.radio_didnt_come_back")
        WifiProvisioner.UNUSABLE_PASSWORD -> T("onboarding.wifi.reason.unusable_password")
        WifiProvisioner.WRONG_PASSWORD -> T("onboarding.wifi.reason.wrong_password")
        WifiProvisioner.KEPT_PASSWORD -> T("onboarding.wifi.reason.kept_password")
        WifiProvisioner.TIMED_OUT -> T("onboarding.wifi.reason.timed_out")
        WifiProvisioner.WIFI_OFF -> T("onboarding.wifi.reason.wifi_off")
        WifiProvisioner.WIFI_WONT_TURN_ON -> T("onboarding.wifi.reason.wifi_wont_turn_on")
        WifiProvisioner.NO_LOCATION -> T("onboarding.wifi.reason.no_location")
        WifiProvisioner.NOT_RECORDED -> T("onboarding.wifi.reason.not_recorded")
        WifiProvisioner.NO_SUGGESTIONS -> T("onboarding.wifi.reason.no_suggestions")
        WifiProvisioner.PSK_PASSWORD -> T("onboarding.wifi.reason.psk_password")
        WifiProvisioner.SAE_PASSWORD -> T("onboarding.wifi.reason.sae_password")
        WifiProvisioner.WEP_KEY -> T("onboarding.wifi.reason.wep_key")
        WifiProvisioner.EAP_UNSUPPORTED -> T("onboarding.wifi.reason.eap_unsupported")
        else -> null
    }

    /** A line about the join while it runs. */
    fun progress(p: String): String = when (p) {
        WifiProvisioner.WAITING_FOR_WIFI -> T("onboarding.wifi.progress.waiting")
        WifiProvisioner.TURNING_WIFI_ON -> T("onboarding.wifi.progress.turning_on")
        WifiProvisioner.APPROVE_SUGGESTION -> T("onboarding.wifi.progress.approve")
        else -> p
    }

    /** The network the device went back to after a failed join: its name, or which one when it has none to read. */
    fun network(restored: String): String = when (restored) {
        WifiProvisioner.PREVIOUS_NETWORK -> T("onboarding.wifi.reason.previous_network")
        WifiProvisioner.PREVIOUS_NETWORK_AUTO_JOIN -> T("onboarding.wifi.reason.previous_network_auto_join")
        else -> restored
    }

    /** A failed join in one line: why, and the network the device went back to ([restored]), if it did. */
    fun failure(reason: String, restored: String?): String =
        back(reason(reason), restored)

    /** [said], and the network the device is on again, if it is. */
    fun back(said: String, restored: String?): String =
        if (restored == null) said else T("onboarding.wifi.reason.back_on", "reason" to said, "network" to network(restored))

    private fun sentence(s: String): String {
        val t = s.trim().replaceFirstChar { it.uppercaseChar() }
        return if (t.endsWith(".") || t.endsWith("!") || t.endsWith("?")) t else "$t."
    }
}
