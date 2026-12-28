/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.os.SystemClock
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.pocket.setup.TypedAddress

/**
 * At which of a home's two addresses its Home Assistant is reached now, and where its sign-in may go.
 *
 * Over plain http nothing proves who answers. So an http address is for the home's own network alone, and for that the app
 * has to be sure ([Home.sure]). That a network looks like the home's isn't enough: in many houses the router is at the
 * same address, and so may be a Home Assistant. Everywhere else it's the address for outside: over https, or one whose
 * "http://" someone typed. With none, nothing goes out.
 *
 * A home with just the one address has nowhere else to go, so there the look alone counts. That goes for every home that has
 * no address for outside it could use right now: also one whose second address is still to be checked ([HomeAddress.checked]),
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

    /** The address that's for the home's own network, and the one for everywhere else. A plain http one that nobody typed as such is never for outside, whatever its name looks like. */
    fun inside(home: Home, base: String? = null): String? {
        val url = home.atHome?.takeIf { ready(home, it) } ?: home.away?.takeIf { ready(home, it) && !open(home, it) } ?: return null
        return if (url == home.base) base ?: url else url
    }
    fun outside(home: Home, net: HomeNetwork): String? = home.away?.takeIf { ready(home, it) && open(home, it) && (!needsVpn(home, it) || carried(it, net)) }

    /** [base]: [Home.base] as the app reaches it now ([Homes.reach]). [silent]: nobody answered on this connection at the inside one (true) or the outside one (false). */
    fun way(home: Home, base: String?, net: HomeNetwork, silent: Boolean? = null): Way {
        val inside = inside(home, base)?.let { Way.At(it, home = true) }
        val outside = outside(home, net)?.let { Way.At(if (it == home.base) base ?: it else it, home = false) }
        val may = inside != null && mayCarry(home, inside.url, net)
        return when {
            !net.any -> outside ?: inside ?: Way.Nowhere // nobody answers either way, and nothing goes out
            net.portal && !sure(home, net, inside?.url) -> Way.Portal
            silent == true && outside != null -> outside
            inside != null && may && (silent == false || outside == null || !secure(inside.url) || sure(home, net, inside.url) || looks(home, net)) -> inside
            outside != null -> outside
            else -> Way.Nowhere
        }
    }

    /** Whether the sign-in may go to [url] on [net]: asked each time, right before it does. */
    fun mayCarry(home: Home, url: String, net: HomeNetwork): Boolean = when {
        !net.any || net.portal && !sure(home, net, url) -> false // a portal at home is a router without internet
        FrontendUrls.sameOrigin(url, home.other?.url) && home.other?.checked != true -> false
        secure(url) || FrontendUrls.sameOrigin(url, outside(home, net)) || carried(url, net) -> true
        sure(home, net, url) -> true
        home.vpnHome && net.vpn -> false // neither a familiar Wi-Fi nor an earlier route covers this destination
        else -> outside(home, net) == null && (looks(home, net) || first(home, net))
    }

    /** The VPN switch is permission for a route to this address. A name alone says nothing about where it will resolve. */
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
    internal fun unseen(home: Home) = home.networks.isEmpty() && home.sure == null && !home.vpnHome && inside(home) == home.base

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
        if (!homes.change(home.id) { anotherHere(it, on) }) synchronized(this) { unwritten += Said(home.id, inside(home), on.which) }
    }

    private data class Said(val home: String, val at: String?, val which: Long)

    @Volatile private var unwritten: Set<Said> = emptySet()

    /** Someone says that this is the home [home] all the same. */
    @Synchronized internal fun thisIsIt(home: String) { unwritten = unwritten.filterTo(mutableSetOf()) { it.home != home } }

    /** [net] with what was said there of [home] ([HomeNetwork.stranger]). Whatever goes by a network asks with this one. */
    fun seen(home: Home, net: HomeNetwork): HomeNetwork = if (home.stranger == net.which || Said(home.id, inside(home), net.which) in unwritten) net.copy(stranger = true) else net

    /** [learnt] for a new [home] that was signed in to [on] that network, if it goes by its address at home. */
    fun signedIn(home: Home, on: HomeNetwork?): Home = if (on != null && home.base != null && inside(home) == home.base) learnt(home, on) else home

    /** [home] as one that was signed in to somewhere. If nobody can say what that network looks like, that isn't a reason to take the next one for the home's ([first]). */
    fun known(home: Home): Home = if (home.networks.isEmpty()) home.copy(networks = listOf(NO_LOOK)) else home

    /** The one the home goes by, or its other one once that proved to be the same Home Assistant's ([HomeAddress.checked]). */
    private fun ready(home: Home, url: String) = url == home.base || home.other?.checked == true

    private fun secure(url: String) = url.startsWith("https://")

    /** [url] may be used from anywhere, one in Tailscale's range while a VPN takes it there. */
    private fun open(home: Home, url: String) = secure(url) || typed(home, url) || tailnet(url)

    /** [home]'s address [url] only leads there, and safely, while a VPN is on. */
    fun needsVpn(home: Home, url: String) = !secure(url) && !typed(home, url) && tailnet(url)

    /** [home]'s address for outside that the app only uses at home: over plain http, and nobody typed that. */
    fun onlyAtHome(home: Home, url: String) = !open(home, url)

    private fun typed(home: Home, url: String) = (if (url == home.base) home.address else home.other)?.plain == true
    private fun tailnet(url: String) = HomeFacts.tailnet(TypedAddress.shown(url))

    /** [url] is in Tailscale's range, and the VPN that's on takes what's sent there. Another VPN may leave it to the network under it, where someone else may have that address. */
    private fun carried(url: String, net: HomeNetwork) = tailnet(url) && net.carries(TypedAddress.shown(url))

    // ---- the one in use

    /**
     * What the app uses for a home, from when it opened: an address that changed under a page would leave it half at the old
     * one. [settle] looks again.
     */
    private class Using(val home: String, val way: Way)

    @Volatile private var using: Using? = null

    /** Where nobody answered, on which connection, and when: a restart, or no internet. */
    private class Silent(val home: String, val which: Long, val at: Long, val inside: Boolean) {
        fun counts(home: Home, net: HomeNetwork) = this.home == home.id && which == net.which && SystemClock.elapsedRealtime() - at < SILENT_MS
    }

    @Volatile private var silent: Silent? = null

    /** [mayCarry] now, on the network the phone is on. */
    internal fun allowed(context: Context, home: Home, url: String): Boolean = mayCarry(home, url, seen(home, HomeNetwork.now(context)))

    /**
     * The way to [home] that's in use, or the one that's right now if none is yet. Only the open home's is kept, and only while
     * nobody else has settled one: a thread that still asks about another home, or that was slow, mustn't make the app forget
     * where its page is. That page would stay when the phone leaves its network ([noLonger]).
     */
    internal fun inUse(context: Context, homes: Homes, home: Home): Way {
        val was = using
        was?.takeIf { it.home == home.id && it.fits(homes, home) }?.let { return it.way }
        val open = homes.current?.id == home.id
        return look(context, homes, home).also { way -> if (open) synchronized(this) { if (using === was) using = Using(home.id, way) } }
    }

    /** An address that isn't the home's any more is nothing to go on with. */
    private fun Using.fits(homes: Homes, home: Home) = way !is Way.At || isIts(homes, home, way.url)

    /** Whether [url] is one of [home]'s addresses. */
    internal fun isIts(homes: Homes, home: Home, url: String) = url == homes.reach(home) || url == home.base || url == home.other?.url

    /** Looks where [home] is reached now, and uses that from here on. */
    internal fun settle(context: Context, homes: Homes, home: Home): Way = look(context, homes, home).also { way -> synchronized(this) { using = Using(home.id, way) } }

    internal fun look(context: Context, homes: Homes, home: Home, net: HomeNetwork = HomeNetwork.now(context)): Way {
        return way(home, homes.reach(home), seen(home, net), silent?.takeIf { it.counts(home, net) }?.inside)
    }

    /** The phone is on another network than when [settle] looked, and [home] is reached another way there. Never with none at all. */
    internal fun stale(context: Context, homes: Homes, home: Home): Boolean {
        val now = using?.takeIf { it.home == home.id }?.way ?: return false
        return HomeNetwork.now(context).any && look(context, homes, home) != now
    }

    /** The app uses an address that its sign-in may not go to any more: whatever still talks to it has to stop. With no network at all nothing goes anywhere. */
    internal fun noLonger(context: Context, home: Home): Boolean = (using?.takeIf { it.home == home.id }?.way as? Way.At)?.let { at ->
        HomeNetwork.now(context).any && !allowed(context, home, at.url)
    } == true

    /** Whether what's in use still may be: [mayCarry] now. */
    internal fun stillGood(context: Context, homes: Homes, home: Home): Boolean =
        (inUse(context, homes, home) as? Way.At)?.let { allowed(context, home, it.url) } == true

    /**
     * Nobody answers at the address in use. True when the other one may be used here too: that's next, for a while. When
     * that one fails as well, both count again.
     */
    internal fun silent(context: Context, homes: Homes, home: Home): Boolean {
        val at = using?.takeIf { it.home == home.id }?.way as? Way.At ?: return false
        val net = HomeNetwork.now(context)
        if (!net.any) return false
        val both = silent?.takeIf { it.counts(home, net) }?.inside == !at.home
        silent = if (both) null else Silent(home.id, net.which, SystemClock.elapsedRealtime(), at.home)
        return !both && (look(context, homes, home) as? Way.At)?.home == !at.home
    }

    /** The home is at its own http address, as far as the app uses one: an address that's only good on one network. */
    internal fun atHome(home: Home): Boolean = (using?.takeIf { it.home == home.id }?.way as? Way.At)?.let { it.home && it.url.startsWith("http://") } == true

    /**
     * Out by the address in use, on a Wi-Fi where nothing says that it isn't the home's: someone there would only have to say
     * so ([learnt]) for the address at home.
     */
    internal fun mayBeHome(context: Context, homes: Homes, home: Home): Boolean {
        val net = seen(home, HomeNetwork.now(context))
        return canConfirm(home, net) && !net.portal && !sure(home, net) && inside(home) != null && (inUse(context, homes, home) as? Way.At)?.home == false
    }

    /** Forgets what's in use: another home opens. */
    internal fun reset() { using = null; silent = null }

    /** In [Home.networks]: a network that hadn't said what it looks like. None that has looks like this. */
    private const val NO_LOOK = ""

    /** A house has a few of them, and a phone sees the next router's look once a new one comes. */
    private const val MOST = 8

    private const val SILENT_MS = 10 * 60_000L
}
