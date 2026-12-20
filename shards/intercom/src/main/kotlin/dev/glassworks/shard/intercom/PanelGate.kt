/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/**
 * What [Calls] asks about calls between panels (#2289). Server calls never come here: they keep their own rules.
 * All on the intercom's thread.
 */
interface PanelGate {
    /** Whether a panel's call may ring: [Trusted] by name, or [Refused] before anything rings or Home Assistant hears it. */
    sealed class Check {
        data class Trusted(val panelId: String, val name: String) : Check()
        data class Refused(val why: CallSignature.Verdict, val panelId: String?) : Check()
    }

    /** A call came to the panel-to-panel account. */
    fun incoming(callId: String, call: PanelCall): Check

    /** The header that proves this panel on its answer to [panelId]'s call [callId]. */
    fun answerHeader(callId: String, panelId: String): String?

    /** A panel this one called answered: whether the answer proves it's that panel. */
    fun answered(callId: String, panelId: String, call: PanelCall): Check

    /** A pairing message. */
    fun message(source: String, body: String)

    /** What the card says when a call to panel [name] didn't go through ([reason]: baresip's, or a refused check). */
    fun failed(name: String, reason: String, why: CallSignature.Verdict? = null): String
}
