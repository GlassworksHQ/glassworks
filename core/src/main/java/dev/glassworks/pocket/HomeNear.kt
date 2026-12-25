/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.HaService

/** Someone chose the open home, on this network. [look] and [which] are [HomeNetwork]'s, [seen] when the phone was last on it, in System.currentTimeMillis. */
data class Picked(val look: String?, val which: Long, val seen: Long)

/**
 * Which home the phone is at. A home is known by a network it was reached on before, and else by the id its Home Assistant
 * announces there. Anyone may announce an id, so it only picks a home: where its sign-in may go is [HomeReach]'s, as ever.
 */
object HomeNear {
    /** The one of [homes] whose network this is: the first, so give them by when they were last open. */
    fun at(homes: List<Home>, net: HomeNetwork): Home? = net.look?.takeIf { net.local }?.let { look -> homes.firstOrNull { look in it.networks } }

    /** The one of [homes] whose Home Assistant is [service]. */
    fun announced(homes: List<Home>, service: HaService): Home? = service.id?.let { id -> homes.firstOrNull { id in it.ids } }

    /**
     * Whether what someone [picked] still counts on [net]: until the phone is on another Wi-Fi. Back on the same one within
     * a few minutes it never left, as far as anyone living there is concerned.
     */
    fun holds(picked: Picked?, net: HomeNetwork, now: Long): Boolean = picked != null &&
        (!net.local || net.look == null || net.look == picked.look && (net.which == picked.which || now - picked.seen in 0 until AGAIN_MS))

    /** Someone chose the home that's open now. */
    fun chosen(context: Context, homes: Homes) = HomeNetwork.now(context).let { homes.pick(Picked(it.look?.takeIf { _ -> it.local }, it.which, System.currentTimeMillis())) }

    private const val AGAIN_MS = 5 * 60_000L

    /** Replaceable in tests. */
    @Volatile internal var listen: (Context, (HaService) -> Unit) -> () -> Unit = { context, heard ->
        val main = Handler(Looper.getMainLooper())
        val d = HaDiscovery(context, UrlConnectionPoster(), heard = { s -> main.post { heard(s) } }) { _, _ -> }
        d.start()
        d::stop
    }

    /** How long after the app came to the front it looks for them. */
    const val LISTENS_MS = 10_000L
}
