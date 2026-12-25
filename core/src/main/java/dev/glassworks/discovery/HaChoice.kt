/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import dev.glassworks.auth.FrontendUrls.sameOrigin

/**
 * A Home Assistant as it announces itself: [id], the TXT `uuid` it keeps for good (null when it gives none), [name]
 * (`location_name`), and the addresses to try ([HaUrls.candidates]). The text form has only the addresses, which the panel
 * logs anyway. Anything on the network can announce anything: none of this proves who answers there.
 */
data class HaService(val id: String?, val name: String, val urls: List<String>) {
    fun isAt(url: String): Boolean = urls.any { sameOrigin(it, url) }

    override fun toString(): String = "$urls"
}

/**
 * What a Home Assistant found on the network means for the panel's address. Before the panel is signed in, the one found is
 * taken. After that the panel belongs to one Home Assistant, and only that one's address may change by itself: a second one
 * on the network, or a test instance, used to take the panel over, and its dashboard and sign-in with it.
 *
 * The panel's own is told by its id, remembered with the address. The id is public and can be copied, so it counts only
 * once the address the panel has stops answering, and the sign-in never goes to the new one (#467). Pure.
 */
object HaChoice {
    sealed interface Step {
        /** Use the first of [urls] that answers. */
        data class Take(val urls: List<String>) : Step

        /** The panel's own: it stays at its address while that answers, else the first of [urls] that does. */
        data class Own(val urls: List<String>) : Step

        /**
         * It gives the address the panel is signed in at, and its id isn't the one remembered there, if any: while that
         * address answers, this is its id. It never moves the panel: with the address silent, it is [Other].
         */
        data object Here : Step

        /** Another one: only a person may choose it. */
        data object Other : Step

        /** It can't be told from the panel's own, or offered. */
        data object Nothing : Step
    }

    /**
     * [known]: the address found before, "" for none, with the [knownId] of the Home Assistant there, null while it hasn't
     * been told. [signedInAt]: where the panel's sign-in is for, null without one. [fromMdns]: [known] came from here before.
     */
    fun of(s: HaService, known: String, knownId: String?, signedInAt: String?, fromMdns: Boolean): Step {
        if (signedInAt == null || known.isEmpty()) return Step.Take(HaDiscovery.inOrder(s.urls, known.takeIf { fromMdns && it.isNotEmpty() }))
        val home = sameOrigin(signedInAt, known)
        return when {
            s.id == null -> Step.Nothing
            // Where the sign-in is for first: back there, it works again.
            s.id == knownId -> Step.Own(s.urls.sortedBy { if (sameOrigin(it, signedInAt)) 0 else if (it == known) 1 else 2 })
            home && s.isAt(known) -> Step.Here
            // An earlier version took the panel elsewhere: back to the sign-in's own address, to no other this one gives.
            !home && knownId == null && s.isAt(signedInAt) -> Step.Take(s.urls.filter { sameOrigin(it, signedInAt) })
            s.isAt(known) -> Step.Nothing
            else -> Step.Other
        }
    }
}
