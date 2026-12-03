package dev.glassworks.setup

import dev.glassworks.frame.Input
import dev.glassworks.improv.ImprovState
import dev.glassworks.improv.WifiProvisioner

/**
 * Improv (Wi-Fi over Bluetooth) as the setup screen sees it: a plain snapshot that
 * [dev.glassworks.provisioning.ImprovController.setupFacts] fills in, so the Wi-Fi step's text and buttons
 * are decided here, in pure Kotlin (see WifiStepTest).
 */
data class ImprovFacts(
    /** A provisioning window is open (a session exists), including while Bluetooth is turning on. */
    val running: Boolean = false,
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
    /** Why the last connect failed (the session is back to AUTHORIZED, waiting for a retry). */
    val failure: String? = null,
    /** Why Bluetooth setup couldn't start or stopped by itself (no adapter, advertising failed...). */
    val startError: String? = null,
    /** Joining needs the user to approve a Wi-Fi suggestion notification (no legacy Wi-Fi API). */
    val needsApproval: Boolean = false,
    /** The Bluetooth setup window timed out and can be restarted. */
    val expired: Boolean = false,
)

/** Wi-Fi details sent from the computer (web installer, over Improv Serial): one attempt. */
data class InstallerWifi(val ssid: String, val phase: Phase, val detail: String? = null) {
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
    enum class Action(val label: String) { ALLOW("Allow"), NOT_NOW("Not now"), STOP("Stop"), START("Use Bluetooth"), RETRY("Try again") }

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
        val label = "Bluetooth setup"
        if (!f.running) {
            val err = f.startError
            return when {
                err != null -> ImprovLine(
                    Phase.UNAVAILABLE, "$label · off", "Bluetooth setup couldn't start",
                    "${sentence(err)} Try again or choose another way to connect.", Tone.ROSE, listOf(Action.RETRY),
                )
                f.expired -> ImprovLine(
                    Phase.OFF, "$label · timed out", "Bluetooth setup timed out",
                    "Turn it back on to send your Wi-Fi from Home Assistant.",
                    Tone.MUTED, listOf(Action.START), expired = true,
                )
                else -> ImprovLine(
                    Phase.OFF, "$label · off", "Bluetooth setup is off",
                    "Turn it on so Home Assistant can send your Wi-Fi over Bluetooth.",
                    Tone.MUTED, listOf(Action.START),
                )
            }
        }
        val ssid = f.ssid.ifBlank { null }
        return when (f.state) {
            null, ImprovState.AUTHORIZATION_REQUIRED -> when {
                !f.advertising -> ImprovLine(
                    Phase.STARTING, "$label · starting", "Starting Bluetooth setup…",
                    "This panel will appear in Home Assistant in a few seconds.", Tone.AMBER, listOf(Action.NOT_NOW),
                )
                f.clients > 0 -> ImprovLine(
                    Phase.ASKING, "$label · device connected", "A device wants to send Wi-Fi",
                    "Tap Allow if you're setting up this panel from Home Assistant or your phone.",
                    Tone.AMBER, listOf(Action.ALLOW, Action.NOT_NOW),
                )
                else -> ImprovLine(
                    Phase.READY, "$label · ready", "Bluetooth setup is ready",
                    "In Home Assistant, open Settings → Devices & services, click Add under Discovered (Improv via BLE), then tap Allow here.",
                    Tone.AMBER, listOf(Action.ALLOW, Action.NOT_NOW),
                )
            }
            ImprovState.AUTHORIZED -> {
                val fail = f.failure
                if (input == Input.NONE) ImprovLine(
                    if (fail != null) Phase.FAILED else Phase.AUTHORIZED, "$label · open for ${clock(f.authLeftMs)}",
                    if (fail != null) "Couldn't connect to ${ssid ?: "the network"}" else "Send Wi-Fi from a phone",
                    if (fail != null) failureText(fail) else NO_TOUCH_HOW + approval(f),
                    if (fail != null) Tone.ROSE else Tone.AMBER, emptyList(),
                ) else if (fail != null) ImprovLine(
                    Phase.FAILED, "$label · allowed for ${clock(f.authLeftMs)}",
                    "Couldn't connect to ${ssid ?: "the network"}",
                    failureText(fail),
                    Tone.ROSE, listOf(Action.STOP),
                ) else ImprovLine(
                    Phase.AUTHORIZED, "$label · allowed for ${clock(f.authLeftMs)}", "Waiting for Wi-Fi details",
                    "Enter your Wi-Fi network and password in Home Assistant." + approval(f),
                    Tone.AMBER, listOf(Action.STOP),
                )
            }
            ImprovState.PROVISIONING -> ImprovLine(
                Phase.CONNECTING, "$label · connecting", "Connecting to ${ssid ?: "Wi-Fi"}…",
                // Up to 15 s for the Wi-Fi client, 6 s for a first scan, then 30 s to join: about 51 s at worst.
                f.progress ?: "This can take up to a minute.", Tone.AMBER, emptyList(),
            )
            ImprovState.PROVISIONED -> ImprovLine(
                Phase.CONNECTED, "$label · done", if (ssid != null) "Connected to $ssid" else "The panel is online",
                "Bluetooth setup will turn off automatically in a few seconds.", Tone.GREEN, emptyList(),
            )
        }
    }

    private fun approval(f: ImprovFacts) =
        if (f.needsApproval) " The panel will then ask you to approve the network in a notification." else ""

    /** Without touch, while it is open by itself: where to send the Wi-Fi from. */
    private const val NO_TOUCH_HOW = "Open Home Assistant (Settings → Devices & services) or improv-wifi.com on your phone to send your Wi-Fi."

    /** m:ss, rounded up (the overlay's countdown). */
    fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0) + 999) / 1000
        return "${s / 60}:${"%02d".format(s % 60)}"
    }

    /**
     * A failed join, in words: the reason as a sentence, then "check the password" unless the reason already says what
     * to do ([WifiProvisioner.saysWhatToDo]). The setup step and the Improv overlay both say it this way (#418 verifier).
     */
    fun failureText(fail: String): String =
        sentence(fail) + if (WifiProvisioner.saysWhatToDo(fail)) "" else " $CHECK_PASSWORD"

    /** The one place the app says it. */
    private const val CHECK_PASSWORD = "Check the password and send it again."

    private fun sentence(s: String): String {
        val t = s.trim().replaceFirstChar { it.uppercaseChar() }
        return if (t.endsWith(".") || t.endsWith("!") || t.endsWith("?")) t else "$t."
    }
}
