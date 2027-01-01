/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.os.SystemClock
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.pocket.setup.TypedAddress

/**
 * At which of a home's addresses its Home Assistant is reached now, and where its sign-in may go.
 *
 * Over plain http nothing proves who answers. So an http address is for the home's own network alone, and for that the app
 * has to be sure ([Home.sure]). That a network looks like the home's isn't enough: in many houses the router is at the
 * same address, and so may be a Home Assistant. Everywhere else it's the address for outside: over https, or one whose
 * "http://" someone typed. With none, nothing goes out.
 *
 * A home with just the one address has nowhere else to go, so there the look alone counts. That goes for every home that has
 * no address for outside it could use right now: also one whose alternatives are still to be checked ([HomeAddress.checked]),
 * or is in Tailscale's range with no VPN on ([needsVpn]). To ask at each return home would be too much. Another house with
 * the same look and a Home Assistant at the same address gets that home's token.
 */
object HomeReach {
    sealed interface Way {
        /** At [url]. [home]: it's an address for the home's own network. */
        data class At(val url: String, val home: Boolean) : Way
        /** The Wi-Fi's own page answers for everyone first. */
        data object Portal : Way
        /** This isn't the home's network, as far as anyone knows, and there's no address for anywhere else. */
        data object Nowhere : Way
    }

    /** All verified destinations, with the .local substitution applied only to the sign-in address. */
    private fun destinations(home: Home, base: String?): List<Way.At> =
        home.routes.mapNotNull { route ->
            val primary = route.url == home.base
            if (!primary && !home.canUseAlternate(route)) return@mapNotNull null
            val url = if (primary) base ?: route.url else route.url
            Way.At(url, home = route.where == Where.AT_HOME || !open(route))
        }.distinctBy { it.url }

    internal fun localAddresses(home: Home, base: String? = null) =
        destinations(home, base).filter { it.home }.map { it.url }

    fun inside(home: Home, base: String? = null) = localAddresses(home, base).firstOrNull()

    /** A failed address can change the order to try, never the permission to use a different one. */
    internal fun candidates(home: Home, base: String?, net: HomeNetwork): List<Way.At> {
        val ready = destinations(home, base).filter { at ->
            !needsVpn(home, at.url) || carried(at.url, net)
        }
        // Retain the page's origin while offline. No request may leave the phone.
        if (!net.any) return ready.sortedBy { it.home }
        val outside = ready.any { !it.home }
        val allowed = ready.filter { at ->
            when {
                net.portal && !sure(home, net, at.url) -> false
                !at.home || secure(at.url) || carried(at.url, net) -> true
                sure(home, net, at.url) -> true
                home.vpnHome && net.vpn -> false
                else -> !outside && (looks(home, net) || first(home, net))
            }
        }
        // An internal HTTPS name is safe to try elsewhere, but prefer an external URL when away by default.
        if (home.customOrder || !outside || looks(home, net)) return allowed
        return allowed.sortedBy { it.home && secure(it.url) && !sure(home, net, it.url) }
    }

    fun way(home: Home, base: String?, net: HomeNetwork): Way =
        candidates(home, base, net).firstOrNull() ?: unavailable(net)

    private fun unavailable(net: HomeNetwork) = if (net.any && net.portal) Way.Portal else Way.Nowhere

    /** Before every credential write, require membership as well as permission on this exact network. */
    fun mayCarry(home: Home, url: String, net: HomeNetwork, base: String? = home.base): Boolean =
        net.any && candidates(home, base, net).any { it.url == url }

    /** Automatic verification can check an as-yet unverified origin. A signed link still needs permission to travel there. */
    internal fun mayVerify(home: Home, route: HomeRoute, url: String, net: HomeNetwork): Boolean {
        if (!net.any || net.portal && !sure(home, net, url)) return false
        if (route.where == Where.AWAY && home.localOnly) return false
        if (secure(url)) return true
        if (needsVpn(home, url) && !carried(url, net)) return false
        // An imported public HTTP address has no consent to be contacted away from home.
        if (route.where == Where.AWAY) return open(route) || !home.byLink && sure(home, net, url)
        // The link itself can confirm a familiar LAN. A VPN must actually carry this destination.
        return looks(home, net) && (!net.vpn || !home.vpnHome || net.carries(TypedAddress.shown(url)))
    }

    fun sure(home: Home, net: HomeNetwork, url: String? = inside(home)): Boolean {
        if (!net.any || net.stranger) return false
        if (home.vpnHome && net.vpn) return url != null && net.carries(TypedAddress.shown(url))
        return home.sure == net.which
    }

    /** A person can confirm a Wi-Fi, including one recognised only by a signed link. This can't add a VPN route. */
    internal fun canConfirm(home: Home, net: HomeNetwork) =
        net.local && !(net.vpn && home.vpnHome) && (home.byLink || !sure(home, seen(home, net)))

    /** [net] looks like one the home was reached on before. */
    fun looks(home: Home, net: HomeNetwork) = !net.stranger && net.look != null && net.look in home.networks

    /**
     * Nobody has seen this home on any network yet, and it was signed in to at home: the first Wi-Fi where that works is
     * its own ([learnt]). Before homes had networks, the sign-in went out on every one. Not with a VPN on, which may take
     * it somewhere else, unless nobody has signed in yet: whoever added the address just now knows where it leads.
     */
    private fun first(home: Home, net: HomeNetwork) = !net.stranger && unseen(home) &&
        if (home.used) net.local && !net.vpn else net.local || net.vpn

    /** [home] would take the next network for its own ([first]). So nothing but a person may open it: not an id that anyone may announce. */
    internal fun unseen(home: Home) = home.networks.isEmpty() && home.sure == null && !home.vpnHome && home.base in localAddresses(home)

    /**
     * [home] with [net] as one of its own, and sure of it until the phone is on another one. A VPN with nothing under it to
     * know again only counts until it goes: whether it always leads home is for someone to say ([Home.vpnHome]). Mobile
     * data is nobody's home. But from then on the home is [known], and no Wi-Fi is taken for its own any more.
     */
    fun learnt(home: Home, net: HomeNetwork, byLink: Boolean = false): Home {
        if (!net.any || net.stranger) return home
        if (!net.local && !net.vpn) return known(home)
        val recognised = home.copy(sure = net.which, byLink = byLink && (home.sure != net.which || home.byLink))
        if (!net.local || net.look == null || home.networks.firstOrNull() == net.look) return known(recognised)
        return recognised.copy(networks = (listOf(net.look) + (home.networks - net.look - NO_LOOK)).take(MOST))
    }

    /**
     * [home] with another Home Assistant that said, [on] this network, that it's the one at its address: another house, that
     * only looks the same. It stands, also over a restart, until someone says otherwise (`HaAuth.imHome`) or the phone is on
     * another connection: not another home that opens in between, nor an answer that was on its way.
     */
    fun anotherHere(home: Home, on: HomeNetwork): Home = home.copy(sure = null, stranger = on.which)

    /** Another Home Assistant said that at [home]'s address [on] this network. If it can't be written, the disk is full, say, it counts all the same for as long as the app runs. */
    internal fun anotherHere(homes: Homes, home: Home, on: HomeNetwork) {
        if (!homes.change(home.id) { anotherHere(it, on) }) synchronized(this) { unwritten += Said(home.id, home.base, on.which) }
    }

    private data class Said(val home: String, val at: String?, val which: Long)

    @Volatile private var unwritten: Set<Said> = emptySet()

    /** Someone says that this is the home [home] all the same. */
    @Synchronized internal fun thisIsIt(home: String) { unwritten = unwritten.filterTo(mutableSetOf()) { it.home != home } }

    /** [net] with what was said there of [home] ([HomeNetwork.stranger]). Whatever goes by a network asks with this one. */
    fun seen(home: Home, net: HomeNetwork): HomeNetwork = if (home.stranger == net.which || Said(home.id, home.base, net.which) in unwritten) net.copy(stranger = true) else net

    /** [learnt] for a new [home] that was signed in to [on] that network, if it goes by its address at home. */
    fun signedIn(home: Home, on: HomeNetwork?): Home = if (on != null && home.base != null && home.base in localAddresses(home)) learnt(home, on) else home

    /** [home] as one that was signed in to somewhere. If nobody can say what that network looks like, that isn't a reason to take the next one for the home's ([first]). */
    fun known(home: Home): Home = if (home.networks.isEmpty()) home.copy(networks = listOf(NO_LOOK)) else home

    private fun secure(url: String) = url.startsWith("https://")

    private fun open(route: HomeRoute) = secure(route.url) || route.address.plain || tailnet(route.url)

    fun needsVpn(home: Home, url: String) =
        !secure(url) && tailnet(url) && home.routes.none { it.url == url && it.address.plain }

    fun onlyAtHome(home: Home, url: String) = home.routes.any { it.url == url && !open(it) }

    private fun tailnet(url: String) = HomeFacts.tailnet(TypedAddress.shown(url))

    /** [url] is in Tailscale's range, and the VPN that's on takes what's sent there. Another VPN may leave it to the network under it, where someone else may have that address. */
    private fun carried(url: String, net: HomeNetwork) = tailnet(url) && net.carries(TypedAddress.shown(url))

    // ---- the one in use

    /**
     * What the app uses for a home, from when it opened: an address that changed under a page would leave it half at the old
     * one. [settle] looks again.
     */
    private class Using(val home: String, val way: Way, val network: HomeNetwork)

    @Volatile private var using: Using? = null

    /** One pass down the list on this exact network, including its VPN routes. A new network gets a fresh pass. */
    private class Attempts(val id: String, val network: HomeNetwork, val started: Long, val tried: Set<String>) {
        fun counts(home: Home, net: HomeNetwork) =
            id == home.id && network == net && SystemClock.elapsedRealtime() - started < SILENT_MS
    }

    @Volatile private var attempts: Attempts? = null

    /** A faster answer is a preference for this exact connection and address list, never a new permission. */
    private class Choice(val home: String, val network: HomeNetwork, val order: List<Way.At>, val at: Way.At)

    @Volatile private var choice: Choice? = null

    internal fun options(homes: Homes, home: Home, net: HomeNetwork): List<Way.At> {
        val ready = candidates(home, homes.reach(home), seen(home, net))
        val tried = attempts?.takeIf { it.counts(home, net) }?.tried.orEmpty()
        return if (tried.isEmpty()) ready else ready.filterNot { it.url in tried }
    }

    internal fun prefer(homes: Homes, home: Home, net: HomeNetwork, at: Way.At) {
        val ready = candidates(home, homes.reach(home), seen(home, net))
        if (at in ready) choice = Choice(home.id, net, ready, at)
    }

    /** A real dashboard ends an attempt. If that connection later drops, all addresses can compete again. */
    @Synchronized internal fun connected(homes: Homes, home: Home, net: HomeNetwork, url: String?) {
        val page = using?.takeIf { it.home == home.id && it.network == net } ?: return
        val at = page.way as? Way.At ?: return
        if (at.url != url || !net.any) return
        attempts = null
        prefer(homes, home, net, at)
    }

    internal fun preferred(homes: Homes, home: Home, net: HomeNetwork): Way.At? {
        val pick = choice ?: return null
        if (pick.home != home.id || pick.network != net) return null
        if (pick.order != candidates(home, homes.reach(home), seen(home, net))) return null
        return pick.at.takeUnless { attempts?.let { a -> a.counts(home, net) && it.url in a.tried } == true }
    }

    /** [mayCarry] now, on the network the phone is on. */
    internal fun allowed(context: Context, homes: Homes, home: Home, url: String) =
        mayCarry(home, url, seen(home, HomeNetwork.now(context)), homes.reach(home))

    /**
     * The way to [home] that's in use, or the one that's right now if none is yet. Only the open home's is kept, and only while
     * nobody else has settled one: a thread that still asks about another home, or that was slow, mustn't make the app forget
     * where its page is. That page would stay when the phone leaves its network ([noLonger]).
     */
    internal fun inUse(context: Context, homes: Homes, home: Home): Way {
        val was = using
        was?.takeIf { it.home == home.id && it.fits(homes, home) }?.let { return it.way }
        val open = homes.current?.id == home.id
        val net = HomeNetwork.now(context)
        return look(context, homes, home, net).also { way ->
            if (open) synchronized(this) { if (using === was) using = Using(home.id, way, net) }
        }
    }

    /** An address that isn't the home's any more is nothing to go on with. */
    private fun Using.fits(homes: Homes, home: Home) = way !is Way.At || isIts(homes, home, way.url)

    /** Whether [url] is one of [home]'s addresses. */
    internal fun isIts(homes: Homes, home: Home, url: String) = destinations(home, homes.reach(home)).any { it.url == url }

    /** Whether [page] is on one of [home]'s addresses. */
    internal fun isAt(homes: Homes, home: Home, page: String) = destinations(home, homes.reach(home)).any { FrontendUrls.sameOrigin(page, it.url) }

    /** Looks where [home] is reached now, and uses that from here on. */
    internal fun settle(context: Context, homes: Homes, home: Home): Way {
        val net = HomeNetwork.now(context)
        return look(context, homes, home, net).also { way -> synchronized(this) { using = Using(home.id, way, net) } }
    }

    internal fun look(context: Context, homes: Homes, home: Home, net: HomeNetwork = HomeNetwork.now(context)): Way {
        preferred(homes, home, net)?.let { return it }
        options(homes, home, net).firstOrNull()?.let { return it }
        // All failed. Keep the actual last page for its countdown, even if the first reply changed the order.
        val ready = candidates(home, homes.reach(home), seen(home, net))
        val current = using?.takeIf { it.home == home.id && it.network == net }?.way
        return ready.firstOrNull { it == current } ?: ready.firstOrNull() ?: unavailable(net)
    }

    /** The phone is on another network than when [settle] looked, and [home] is reached another way there. Never with none at all. */
    internal fun stale(context: Context, homes: Homes, home: Home): Boolean {
        val now = using?.takeIf { it.home == home.id }?.way ?: return false
        return HomeNetwork.now(context).any && look(context, homes, home) != now
    }

    /** The app uses an address that its sign-in may not go to any more: whatever still talks to it has to stop. With no network at all nothing goes anywhere. */
    internal fun noLonger(context: Context, homes: Homes, home: Home): Boolean = (using?.takeIf { it.home == home.id }?.way as? Way.At)?.let { at ->
        HomeNetwork.now(context).any && !allowed(context, homes, home, at.url)
    } == true

    /** Whether what's in use still may be: [mayCarry] now. */
    internal fun stillGood(context: Context, homes: Homes, home: Home): Boolean =
        (inUse(context, homes, home) as? Way.At)?.let { allowed(context, homes, home, it.url) } == true

    /** Try each eligible origin once. Keep the last page on failure so its normal retry delay still applies. */
    @Synchronized internal fun silent(context: Context, homes: Homes, home: Home): Boolean {
        val page = using?.takeIf { it.home == home.id } ?: return false
        val at = page.way as? Way.At ?: return false
        val net = HomeNetwork.now(context)
        if (!net.any) return false
        val ready = candidates(home, homes.reach(home), seen(home, net))
        // A response from the old connection tells us nothing about this one.
        if (page.network != net) {
            retry()
            return ready.isNotEmpty()
        }
        val pass = attempts?.takeIf { it.counts(home, net) }
        val tried = pass?.tried.orEmpty() + at.url
        attempts = Attempts(home.id, net, pass?.started ?: SystemClock.elapsedRealtime(), tried)
        return ready.any { it.url !in tried }
    }

    /** A deliberate retry, a new connection order, or the normal retry after the list ran out. */
    internal fun retry() { attempts = null; choice = null }

    /** The home is at its own http address, as far as the app uses one: an address that's only good on one network. */
    internal fun atHome(home: Home): Boolean = (using?.takeIf { it.home == home.id }?.way as? Way.At)?.let { it.home && it.url.startsWith("http://") } == true

    /**
     * Out by the address in use, on a Wi-Fi where nothing says that it isn't the home's: someone there would only have to say
     * so ([learnt]) for the address at home.
     */
    internal fun mayBeHome(context: Context, homes: Homes, home: Home): Boolean {
        val net = seen(home, HomeNetwork.now(context))
        return canConfirm(home, net) && !net.portal && inside(home) != null && (inUse(context, homes, home) as? Way.At)?.home == false
    }

    /** Forgets what's in use: another home opens. */
    internal fun reset() { using = null; retry() }

    /** In [Home.networks]: a network that hadn't said what it looks like. None that has looks like this. */
    private const val NO_LOOK = ""

    /** A house has a few of them, and a phone sees the next router's look once a new one comes. */
    private const val MOST = 8

    private const val SILENT_MS = 10 * 60_000L
}
