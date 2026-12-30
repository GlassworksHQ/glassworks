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
    /** [home] is where the phone is. [open]: it may open by itself. Else someone has to say so. */
    data class Here(val home: Home, val open: Boolean)

    /**
     * Which other home than [current] the phone is at, by what's [heard] on [net] (the ids of homes) and by how [net] looks.
     * Give [homes] by when they were last open.
     *
     * What's announced counts for more than a look: two houses may have the same router. The one that's open stays if it's
     * among those, or if it's sure to be the one. Many networks look the same out of the box, so a look alone opens no home
     * whose sign-in would go out over plain http on it: that one waits until its own id is heard, or someone taps.
     */
    fun here(homes: List<Home>, current: Home?, net: HomeNetwork, heard: Set<String>, reach: (Home) -> String? = Home::base): Here? {
        if (!net.local) return null
        if (current != null && (current.id in heard || HomeReach.localAddresses(current, reach(current)).any { HomeReach.sure(current, HomeReach.seen(current, net), it) })) return null
        // By itself only where there's a way in: not at a Wi-Fi's own sign-in page, nor to a question.
        fun way(home: Home) = HomeReach.way(home, reach(home), HomeReach.seen(home, net)) as? HomeReach.Way.At
        homes.firstOrNull { it.id in heard && it.id != current?.id }?.let { return Here(it, open = way(it) != null) }
        val home = homes.firstOrNull { HomeReach.looks(it, HomeReach.seen(it, net)) }?.takeIf { it.id != current?.id } ?: return null
        return Here(home, open = way(home)?.let { !it.home || !it.url.startsWith("http://") || HomeReach.sure(home, HomeReach.seen(home, net), it.url) } == true)
    }

    /** The one of [homes] whose Home Assistant is [service]. None that would send its sign-in out on the first network it sees ([HomeReach.unseen]). */
    fun announced(homes: List<Home>, service: HaService): Home? = service.id?.let { id -> homes.firstOrNull { id in it.ids && !HomeReach.unseen(it) } }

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

    /** How long after the app came to the front it looks for them, and how long after that it may do so again. */
    const val LISTENS_MS = 10_000L
    const val AGAIN_LISTENS_MS = 60_000L

    /** After one that's heard, for others: two homes may be on one network, and the one used last counts. */
    const val GATHERS_MS = 1_000L
}
