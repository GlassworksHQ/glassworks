/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import dev.glassworks.auth.FrontendUrls.sameOrigin

/**
 * A Home Assistant as it announces itself: [id], the TXT `uuid` it keeps for good (null when it gives none), [name]
 * (`location_name`), the addresses to try ([HaUrls.candidates]), and its [external] address, only to recognize it by.
 * The text form names none of it but the addresses, which the panel logs anyway.
 */
data class HaService(val id: String?, val name: String, val urls: List<String>, val external: String? = null) {
    fun isAt(url: String?): Boolean = url != null && (urls + listOfNotNull(external)).any { sameOrigin(it, url) }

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
        // Where the sign-in is for first: back there, it works again.
        val urls = s.urls.sortedBy { if (sameOrigin(it, signedInAt)) 0 else if (it == known) 1 else 2 }
        return when {
            knownId != null && s.id == knownId -> Step.Own(urls)
            knownId == null && s.isAt(signedInAt) -> if (sameOrigin(signedInAt, known)) Step.Own(urls) else Step.Take(urls)
            s.id == null || s.isAt(known) -> Step.Nothing
            else -> Step.Other
        }
    }
}
