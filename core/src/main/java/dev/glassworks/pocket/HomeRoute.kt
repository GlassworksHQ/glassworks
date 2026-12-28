/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import dev.glassworks.auth.FrontendUrls
import dev.glassworks.discovery.HaDiscovery

/** The network an address is intended for travels with it, including when there are several of the same kind. */
data class HomeRoute(val where: Where, val address: HomeAddress) {
    val url: String get() = address.url
    internal fun checked(value: Boolean) = copy(address = address.copy(checked = value))
}

/** A checked away address can become unavailable when the account is restricted to local access. */
internal fun Home.canUseAlternate(route: HomeRoute) =
    route.url != base && route.address.checked && !(localOnly && route.where == Where.AWAY)

/** Editing the order must never put a different origin under an existing sign-in or transfer an address check. */
internal fun Home.withRoutes(ordered: List<HomeRoute>, explicit: Boolean = customOrder): Home {
    val index = ordered.indexOfFirst { it.url == base }
    check(index >= 0)
    return copy(alternatives = ordered.filterIndexed { i, _ -> i != index }, baseIndex = index, customOrder = explicit)
}

internal fun Home.shift(url: String, by: Int): Home {
    val ordered = routes.toMutableList()
    val i = ordered.indexOfFirst { it.url == url }
    if (i < 0 || i + by !in ordered.indices) return this
    ordered.add(i + by, ordered.removeAt(i))
    return withRoutes(ordered, explicit = true)
}

/** Only the sign-in address remains trusted after a new sign-in. */
internal fun Home.unverified() = copy(alternatives = alternatives.filter { it.url != base }.map { it.checked(false) })

/** Update just the address that was checked. Don't overwrite a replacement that arrived while we waited. */
internal fun Home.replaceRoute(old: HomeRoute?, next: HomeRoute?): Home {
    val ordered = routes.toMutableList()
    if (base == null || old?.url == base || old != null && old !in ordered) return this
    if (next != null && ordered.any { it != old && FrontendUrls.sameOrigin(next.url, it.url) }) return this
    when {
        old == null && next != null -> ordered.add(next)
        next == null -> ordered.remove(old)
        else -> ordered[ordered.indexOf(old)] = next
    }
    val result = withRoutes(ordered)
    // A deliberate edit should not cause the old HA suggestion to reappear on the next refresh.
    return if (old?.address?.source == HomeFacts.SOURCE && next != null && next.url != old.url)
        result.copy(hiddenSuggestions = hiddenSuggestions + old.where) else result
}

/** A fresh sign-in may be at any address. Keep the others for rechecking, in the user's order. */
internal fun Home.movedTo(next: HomeRoute, signedIn: Boolean, replaced: String?): Home {
    val ordered = routes.toMutableList()
    val existing = ordered.indexOfFirst { it.url == next.url }
    val old = ordered.indexOfFirst { it.url == replaced }
    when {
        existing >= 0 -> {
            // Promoting a saved address leaves it in place relative to every surviving row.
            ordered[existing] = next
            if (old >= 0 && old != existing) ordered.removeAt(old)
        }
        old >= 0 -> ordered[old] = next
        else -> ordered.add(next)
    }
    val moved = copy(
        dashboard = if (isAuto) dashboard else Homes.moved(dashboard, next.url),
        address = next.address, baseAt = next.where, stranger = null, used = used || signedIn,
    ).withRoutes(ordered)
    return if (!signedIn) moved else moved.copy(localOnly = false, byLink = false).unverified()
}

internal fun manualRoute(where: Where, url: String, plain: Boolean) =
    HomeRoute(where, HomeAddress(url, HaDiscovery.SOURCE_MANUAL, checked = true, plain = plain))
