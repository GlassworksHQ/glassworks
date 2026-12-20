/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/**
 * Registers the account again once the panel can reach the network (#940). On the S1, a panel that booted before its
 * Wi-Fi was up failed its first registration ("Protocol not supported [93]": baresip had no transport yet) and never
 * tried again: the address that came up later was one baresip already knew, so nothing rebound.
 *
 * - When the network comes up (no addresses before, some now) or Android validates it, and the account isn't
 *   registered, it registers once. A registered account is left alone: registering again on an unchanged contact can
 *   lose the panel (docs/research/sip-intercom-baresip.md, item 14).
 * - A registration that fails for lack of a way out (no transport, no route, no address) is tried again after 5 s,
 *   then 10, 20 … up to 5 minutes between tries, so a panel offline for long or a dead server never spins. A refusal
 *   from the server (a wrong password, 403) isn't retried: the settings say why. Success or a new account starts over.
 *
 * On the intercom's thread: [schedule] runs its action there later.
 */
class RegistrationRetry(
    private val schedule: (delayMs: Long, action: () -> Unit) -> Unit,
    private val register: () -> Unit,
    private val log: (String) -> Unit = {},
) {
    private var registered = false
    /** A registration is on its way: another trigger before its answer would only send a second one. */
    private var pending = false
    private var online = false
    private var failures = 0
    /** Bumped by every success, new account or new network, so a retry scheduled before it does nothing. */
    private var round = 0

    /** The panel's addresses now ([NetworkWatch]). */
    fun addresses(ips: List<String>) {
        val was = online
        online = ips.isNotEmpty()
        if (online && !was) networkUp(Trigger.NETWORK_UP)
    }

    /** Android validated the default network: it reaches the internet, so most likely the server too. */
    fun validated() {
        online = true
        networkUp(Trigger.VALIDATED)
    }

    /** The account was set or changed: a registration is on its way already. */
    fun accountChanged() {
        registered = false
        pending = true
        failures = 0
        round++
    }

    /** The registrar's answer: [ok], or why not, with baresip's errno in brackets when it never got there. */
    fun result(ok: Boolean, why: String) {
        registered = ok
        pending = false
        if (ok) { failures = 0; round++; return }
        if (!noWayOut(why)) return
        val delay = (FIRST_MS shl failures.coerceAtMost(MAX_SHIFT)).coerceAtMost(MAX_MS)
        failures++
        val mine = round
        log("registration couldn't leave the panel ($why); again in ${delay / 1000} s")
        schedule(delay) { if (mine == round && !registered && !pending) send() }
    }

    /** What brought the network back, for the log. */
    private enum class Trigger { NETWORK_UP, VALIDATED }

    private fun networkUp(why: Trigger) {
        failures = 0
        round++
        if (registered || pending) return
        log("$why: registering again")
        send()
    }

    private fun send() {
        pending = true
        register()
    }

    companion object {
        const val FIRST_MS = 5_000L
        const val MAX_MS = 300_000L
        private const val MAX_SHIFT = 6

        /** errnos that mean the registration never left the panel: no transport, no route, no address to send from. */
        private val NO_WAY_OUT = setOf(93, 97, 99, 101, 113)

        fun noWayOut(why: String): Boolean =
            Regex("""\[(\d+)]""").findAll(why).any { it.groupValues[1].toIntOrNull() in NO_WAY_OUT }
    }
}
