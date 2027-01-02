/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.frame.Input
import dev.glassworks.improv.ImprovState
import dev.glassworks.i18n.Catalog
import dev.glassworks.improv.WifiProvisioner
import dev.glassworks.provisioning.ImprovDone

private val T = Catalog("onboarding")

/**
 * Improv (Wi-Fi over Bluetooth) as the setup screen sees it: a plain snapshot that
 * [dev.glassworks.provisioning.ImprovController.setupFacts] fills in, so the Wi-Fi step's text and buttons
 * are decided here, in pure Kotlin (see WifiStepTest).
 */
data class ImprovFacts(
    /** A provisioning window is open (a session exists), including while Bluetooth is turning on. */
    val running: Boolean = false,
    /** It only runs because it started by itself: nobody asked for it, or allowed anything yet. */
    val byItself: Boolean = false,
    /** The advertisement is up: Home Assistant can discover the panel now. */
    val advertising: Boolean = false,
    /** BLE centrals connected to the Improv service (HA, a Bluetooth proxy, improv-wifi.com). */
    val clients: Int = 0,
    /** The session's state while [running], else null. */
    val state: ImprovState? = null,
    /** Time left on the "Allow" authorization (AUTHORIZED only). */
    val authLeftMs: Long = 0,
    /** The network being joined / last tried ("" if none yet). */
    val ssid: String = "",
    /** Progress from the Wi-Fi side (e.g. "approve the notification"), while connecting. */
    val progress: String? = null,
    /** Why the last connect failed (the session is back to AUTHORIZED, waiting for a retry): the library's reason. */
    val failure: String? = null,
    /** The network the panel went back to after that failure, if it did ([WifiProvisioner.Outcome.Failed.restored]). */
    val failureRestored: String? = null,
    /** Why Bluetooth setup couldn't start or stopped by itself (no adapter, advertising failed...). */
    val startError: String? = null,
    /** [startError] is that Bluetooth is off and the app can't turn it on: the step says to do that first. */
    val bluetoothOff: Boolean = false,
    /** Joining needs the user to approve a Wi-Fi suggestion notification (no legacy Wi-Fi API). */
    val needsApproval: Boolean = false,
    /** The Bluetooth setup window timed out and can be restarted. */
    val expired: Boolean = false,
)

/** Wi-Fi details from a computer (Kiln, over USB), the setup page on a phone, or this panel's own screen: one attempt. */
data class InstallerWifi(
    val ssid: String,
    val phase: Phase,
    /** While connecting, the library's progress line; once failed, its reason ([WifiWords] says both on screen). */
    val detail: String? = null,
    /** Once failed, the network the panel went back to, if it did. */
    val restored: String? = null,
    val via: ImprovDone.Via = ImprovDone.Via.COMPUTER,
) {
    enum class Phase { CONNECTING, CONNECTED, FAILED }
}

object WifiStep {

    enum class Phase { OFF, UNAVAILABLE, STARTING, READY, ASKING, AUTHORIZED, FAILED, CONNECTING, CONNECTED }

    enum class Tone { MUTED, AMBER, GREEN, ROSE }

    /**
     * Inline buttons. [ALLOW] / [NOT_NOW] mean the same as the overlay's "Allow" / "Not now"
     * (authorize for 2 min / end the provisioning window); [STOP] ends an allowed window; [START]
     * opens a new one.
     */
    enum class Action {
        ALLOW, NOT_NOW, STOP, START, RETRY;

        /** Its button's words, in the panel's language. */
        val label: String get() = when (this) {
            ALLOW -> T("onboarding.improv.action.allow")
            NOT_NOW -> T("onboarding.improv.action.not_now")
            STOP -> T("onboarding.improv.action.stop")
            START -> T("onboarding.improv.action.start")
            RETRY -> T("onboarding.improv.action.retry")
        }
    }

    /** One status block for the Wi-Fi step: a label, a title, a detail line and its buttons. */
    data class ImprovLine(
        val phase: Phase,
        val label: String,
        val title: String,
        val detail: String,
        val tone: Tone,
        val actions: List<Action>,
        /** True when the Bluetooth provisioning window closed on its timeout (as opposed to dismissed or never started). */
        val expired: Boolean = false,
    )

    /**
     * The step's Improv line. [input]: without touch ([Input.NONE]) nobody can press Allow or Stop, so while it is
     * authorized by itself (dev.glassworks.provisioning.ImprovSelfAuth) the line says what to do on a phone instead.
     */
    fun improv(f: ImprovFacts, input: Input = Input.TOUCH): ImprovLine {
        if (!f.running) {
            val err = f.startError
            return when {
                err != null -> ImprovLine(
                    Phase.UNAVAILABLE, T("onboarding.improv.label.off"), T("onboarding.improv.unavailable.title"),
                    if (f.bluetoothOff) T("onboarding.improv.unavailable.bluetooth_off") else T("onboarding.improv.unavailable.body", "reason" to sentence(err)), Tone.ROSE, listOf(Action.RETRY),
                )
                f.expired -> ImprovLine(
                    Phase.OFF, T("onboarding.improv.label.timed_out"), T("onboarding.improv.timed_out.title"),
                    T("onboarding.improv.timed_out.body"),
                    Tone.MUTED, listOf(Action.START), expired = true,
                )
                else -> ImprovLine(
                    Phase.OFF, T("onboarding.improv.label.off"), T("onboarding.improv.off.title"),
                    T("onboarding.improv.off.body"),
                    Tone.MUTED, listOf(Action.START),
                )
            }
        }
        val ssid = f.ssid.ifBlank { null }
        return when (f.state) {
            null, ImprovState.AUTHORIZATION_REQUIRED -> when {
                !f.advertising -> ImprovLine(
                    Phase.STARTING, T("onboarding.improv.label.starting"), T("onboarding.improv.starting.title"),
                    T("onboarding.improv.starting.body"), Tone.AMBER, listOf(Action.NOT_NOW),
                )
                f.clients > 0 -> ImprovLine(
                    Phase.ASKING, T("onboarding.improv.label.asking"), T("onboarding.improv.asking.title"),
                    T("onboarding.improv.asking.body"),
                    Tone.AMBER, listOf(Action.ALLOW, Action.NOT_NOW),
                )
                else -> ImprovLine(
                    Phase.READY, T("onboarding.improv.label.ready"), T("onboarding.improv.ready.title"),
                    T("onboarding.improv.ready.body"),
                    Tone.AMBER, listOf(Action.ALLOW, Action.NOT_NOW),
                )
            }
            ImprovState.AUTHORIZED -> {
                val fail = f.failure
                if (input == Input.NONE) ImprovLine(
                    if (fail != null) Phase.FAILED else Phase.AUTHORIZED, T("onboarding.improv.label.open_for", "time" to clock(f.authLeftMs)),
                    if (fail != null) couldntConnect(ssid) else T("onboarding.improv.no_touch.title"),
                    if (fail != null) failureText(fail, f.failureRestored) else withApproval(T("onboarding.improv.no_touch.body"), f),
                    if (fail != null) Tone.ROSE else Tone.AMBER, emptyList(),
                ) else if (fail != null) ImprovLine(
                    Phase.FAILED, T("onboarding.improv.label.allowed_for", "time" to clock(f.authLeftMs)),
                    couldntConnect(ssid),
                    failureText(fail, f.failureRestored),
                    Tone.ROSE, listOf(Action.STOP),
                ) else ImprovLine(
                    Phase.AUTHORIZED, T("onboarding.improv.label.allowed_for", "time" to clock(f.authLeftMs)), T("onboarding.improv.authorized.title"),
                    withApproval(T("onboarding.improv.authorized.body"), f),
                    Tone.AMBER, listOf(Action.STOP),
                )
            }
            ImprovState.PROVISIONING -> ImprovLine(
                Phase.CONNECTING, T("onboarding.improv.label.connecting"), T("onboarding.wifi.connecting", "network" to (ssid ?: T("onboarding.wifi.network"))),
                // Up to 15 s for the Wi-Fi client, 6 s for a first scan, then 30 s to join: about 51 s at worst.
                f.progress?.let(WifiWords::progress) ?: T("onboarding.improv.connecting.body"), Tone.AMBER, emptyList(),
            )
            ImprovState.PROVISIONED -> ImprovLine(
                Phase.CONNECTED, T("onboarding.improv.label.done"), if (ssid != null) T("onboarding.wifi.connected", "network" to ssid) else T("onboarding.improv.connected.online"),
                T("onboarding.improv.connected.body"), Tone.GREEN, emptyList(),
            )
        }
    }

    /** [text], and when Android will ask to approve the network, a sentence that says so. */
    private fun withApproval(text: String, f: ImprovFacts) =
        if (f.needsApproval) "$text ${T("onboarding.improv.approval")}" else text

    private fun couldntConnect(ssid: String?) =
        if (ssid != null) T("onboarding.improv.failed.title", "network" to ssid) else T("onboarding.improv.failed.title_no_network")

    /** m:ss, rounded up (the overlay's countdown). */
    fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0) + 999) / 1000
        return String.format(dev.glassworks.i18n.Language.locale, "%d:%02d", s / 60, s % 60)
    }

    /**
     * A failed join, in words: why and what to do, and the network the panel went back to ([restored]). The setup step and
     * the Improv overlay both say it this way (#418 verifier).
     */
    fun failureText(fail: String, restored: String? = null): String = WifiWords.failure(fail, restored)

    private fun sentence(s: String): String {
        val t = s.trim().replaceFirstChar { it.uppercaseChar() }
        return if (t.endsWith(".") || t.endsWith("!") || t.endsWith("?")) t else "$t."
    }
}
