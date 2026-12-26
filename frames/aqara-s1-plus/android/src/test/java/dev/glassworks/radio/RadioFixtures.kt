package dev.glassworks.radio

import android.content.Context
import dev.glassworks.Glassworks
import dev.glassworks.KioskPrefs
import dev.glassworks.s1.PanePrefs
import dev.glassworks.radio.ui.RadioFollowUp
import dev.glassworks.setup.SetupState

/** A radio as the mock-ups and view tests show it: fixed facts, no controller behind it. */
class FixedReadout(
    var facts: RadioFollowUp.Facts?,
    private val running: Boolean = facts != null,
    private val allowedNow: String? = null,
    private val mode: RadioMode = facts?.mode ?: RadioMode.OFF,
    private val haBase: String? = facts?.haBase,
    private val panelIp: String? = facts?.panelIp,
    private val lacksFirewall: Boolean = false,
) : RadioReadout {
    override fun controller(): RadioController? = null
    override fun running() = running
    override fun mode() = facts?.mode ?: mode
    override fun facts() = facts
    override fun haBase() = haBase
    override fun panelIp() = panelIp
    override fun allowedClients() = ""
    override fun allowedNow() = allowedNow
    override fun lacksFirewall() = lacksFirewall
}

/** The radio's definition over [readout], with the app's prefs (`kiosk.xml`). */
fun radioDefinition(
    context: Context, readout: RadioReadout,
    /** Whether Home Assistant has a Thread network, for a panel that is signed in to it. */
    thread: dev.glassworks.auth.ThreadKnown? = null,
): RadioDefinition {
    val prefs = KioskPrefs(context)
    val panePrefs = PanePrefs(context)
    return RadioDefinition(panePrefs.radio, { SetupState.setUpBefore(prefs.haBase != null, prefs.haSeen, prefs.apiEncryption, prefs.haSetupSkipped) }, readout, RunningRadio(),
        signedIn = { thread != null }, askThread = { done -> done(thread!!) })
}

/** Where the app's radio definition reads the running radio pane's controller (RadioDefinition.running). */
internal fun Glassworks.runningRadio(context: Context): RunningRadio =
    paneDefinitions(context).filterIsInstance<RadioDefinition>().single().running
