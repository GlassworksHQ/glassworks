/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.HotspotFailure
import dev.glassworks.setup.SetupHotspotPolicy.Stop

private val T = Catalog("onboarding")

/**
 * What the setup screen's Wi-Fi step shows about the setup hotspot (#197), decided here in plain Kotlin so a test
 * reads it: the card's title and text, its QR code, a status line and the one action. The screen draws it in the
 * approved setup card (#34, #63): the same QR tile as the address and sign-in QR codes.
 */
object HotspotStep {
    enum class Tone { MUTED, AMBER, ROSE }

    /** The one action. [OPEN] asks for the hotspot, [ALLOW] asks Android for the permission first. */
    enum class Action {
        OPEN, ALLOW, STOP, RETRY,
        /** The radio is off and the panel can't turn it on: Android's Wi-Fi panel or settings. */
        WIFI_SETTINGS;

        /** Its button's words, in the panel's language. */
        val label: String get() = when (this) {
            OPEN -> T("onboarding.wifi.phone")
            ALLOW -> T("onboarding.hotspot.action.allow")
            STOP -> T("onboarding.wifi.here")
            RETRY -> T("onboarding.hotspot.action.retry")
            WIFI_SETTINGS -> T("onboarding.hotspot.action.wifi_settings")
        }
    }

    /**
     * What the Wi-Fi step shows. With a [title], the hotspot fills the step's card: starting, on, or a start the person
     * asked for that failed (#460). Without one, only a [status] line and an [action] under the Wi-Fi step's own card.
     */
    data class Card(
        /** The card's small label while on: how long it stays open. */
        val label: String? = null,
        val title: String? = null,
        val body: String? = null,
        /** The QR code's text: how to join the hotspot, or the setup page's address once a phone is on it. */
        val qr: String? = null,
        /** A line beside the spinner while it starts. */
        val waiting: String? = null,
        val status: String? = null,
        val tone: Tone = Tone.MUTED,
        val action: Action? = null,
        /** Why it failed, for whoever asks. */
        val why: String? = null,
    )

    /**
     * The card for [view]. [permission]: Android's permission step, which wins over an offer to open the hotspot.
     * [setupUrl]: the setup page on the hotspot's address, once the panel has one. [asked]: the person asked for the
     * hotspot on the setup screen, so a failed start answers them in the card.
     */
    fun card(view: SetupHotspot.View, permission: HotspotPermission.Step, setupUrl: String?, asked: Boolean = false): Card = when (view) {
        is SetupHotspot.View.On -> if (view.phone && setupUrl != null) Card(
            label = label(view),
            title = T("onboarding.hotspot.page.title"),
            // The address on its own line, as on the join card; the network stays written for a second phone.
            body = T("onboarding.hotspot.page.body", "url" to setupUrl, "ssid" to view.network.ssid, "password" to view.network.passphrase),
            qr = setupUrl,
            action = Action.STOP,
        ) else Card(
            label = label(view),
            title = T("onboarding.hotspot.join.title"),
            // Short lines that fit beside the QR code; the address alone on one, as Android would break it at a dot.
            body = if (setupUrl != null) T("onboarding.hotspot.join.body", "url" to setupUrl, "ssid" to view.network.ssid, "password" to view.network.passphrase)
                else T("onboarding.hotspot.join.body_no_url", "ssid" to view.network.ssid, "password" to view.network.passphrase),
            qr = view.network.qrText(),
            action = Action.STOP,
        )
        SetupHotspot.View.Starting -> Card(
            title = T("onboarding.hotspot.starting.title"),
            body = T("onboarding.hotspot.starting.body"),
            waiting = T("onboarding.hotspot.starting.scanning"),
            action = Action.STOP,
        )
        is SetupHotspot.View.Off -> when {
            permission is HotspotPermission.Step.Blocked -> Card(status = permission.why, tone = Tone.ROSE)
            permission is HotspotPermission.Step.Explain -> Card(status = permission.why, tone = Tone.AMBER, action = Action.ALLOW)
            asked && view.error != null && view.error != HotspotFailure.NO_PERMISSION -> Card(
                title = T("onboarding.hotspot.failed.title"),
                body = T("onboarding.hotspot.failed.body"),
                // What somebody can do something about is said at once.
                status = view.error.text.takeIf { view.error in TO_DO },
                tone = Tone.ROSE,
                why = view.error.text,
                action = if (view.error == HotspotFailure.WIFI_OFF) Action.WIFI_SETTINGS else Action.RETRY,
            )
            view.error == HotspotFailure.WIFI_OFF -> Card(status = view.error.text, tone = Tone.ROSE, action = Action.WIFI_SETTINGS)
            view.error != null && view.error != HotspotFailure.NO_PERMISSION -> Card(status = view.error.text, tone = Tone.ROSE, action = Action.RETRY)
            view.stopped == Stop.ANDROID -> Card(
                status = T("onboarding.hotspot.closed_by_android"),
                action = Action.OPEN,
            )
            view.stopped == Stop.TIMED_OUT -> Card(
                status = T("onboarding.hotspot.timed_out"), action = Action.OPEN,
            )
            else -> Card(action = Action.OPEN)
        }
    }

    /** The hotspot's one tap, on any card that offers it. */
    val OPENS = setOf(Action.OPEN, Action.ALLOW, Action.RETRY)

    private val TO_DO = setOf(HotspotFailure.LOCATION_OFF, HotspotFailure.TETHERING_ON, HotspotFailure.WIFI_OFF)

    /** Only in its last minutes. */
    private fun label(on: SetupHotspot.View.On) = wholeMinutes(on.leftMs).takeIf { it <= SOON_MIN }?.let { T("onboarding.hotspot.closes", "count" to it) }

    private const val SOON_MIN = 2

    /** Whole minutes, in words ("1 minute"): see [wholeMinutes]. */
    fun minutes(ms: Long): String = T("onboarding.hotspot.minutes", "count" to wholeMinutes(ms))

    /** Whole minutes, rounded up: the screen refreshes every 2 s, so seconds would flicker. */
    private fun wholeMinutes(ms: Long) = ((ms.coerceAtLeast(0) + 59_999) / 60_000).coerceAtLeast(1)
}
