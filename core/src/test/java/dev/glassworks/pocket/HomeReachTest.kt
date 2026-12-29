/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import dev.glassworks.pocket.HomeReach.Way
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which of a home's addresses is used on which network, and where its sign-in may go. */
class HomeReachTest {
    private val local = "http://homeassistant.local:8123"
    private val remote = "https://home.example"
    private val one = Home("a", address = HomeAddress(local, "manual"), used = true, networks = listOf("ours"))
    private val both = one.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(remote, HomeFacts.SOURCE, checked = true))))
    private val sure = both.copy(sure = 2)

    private val none = HomeNetwork(any = false)
    private val mobile = HomeNetwork(any = true, which = 1)
    private val ours = HomeNetwork(any = true, local = true, look = "ours", which = 2)
    private val cafe = HomeNetwork(any = true, local = true, look = "cafe", which = 3)
    private fun HomeNetwork.vpn() = copy(vpn = true, look = look?.plus("+vpn"), which = which + 100, routes = listOf(HomeNetwork.Route("100.64.0.0", 10)))

    private fun Home.on(net: HomeNetwork) = HomeReach.way(this, base, net)
    private val inside = Way.At(local, home = true)
    private val outside = Way.At(remote, home = false)

    @Test fun whereItsSureItIsTheAddressAtHomeAndAnywhereElseOutside() {
        assertEquals(inside, sure.on(ours))
        assertTrue(HomeReach.mayCarry(sure, local, ours))
        for (net in listOf(mobile, cafe, cafe.vpn(), mobile.vpn(), ours.vpn())) {
            assertEquals("$net", outside, sure.on(net))
            assertFalse("$net", HomeReach.mayCarry(sure, local, net))
            assertTrue("https proves who answers: $net", HomeReach.mayCarry(sure, remote, net))
        }
    }

    /** A router at 192.168.1.1 is in every other house, and a `homeassistant.local` in many. */
    @Test fun aNetworkThatOnlyLooksLikeTheHomesIsNotEnough() {
        assertEquals(outside, both.on(ours))
        assertFalse(HomeReach.mayCarry(both, local, ours))
        assertEquals("sure once, on another connection", outside, both.copy(sure = 7).on(ours))
        assertEquals("not even with nobody outside", listOf(outside), HomeReach.candidates(both, both.base, ours))
    }

    /** Many routers have the same address and range out of the box: another name server, and it's another network. */
    @Test fun halfALookIsNone() {
        val h = both.copy(networks = listOf("router.names"))
        assertFalse(HomeReach.looks(h, ours.copy(look = "router.others")))
        assertTrue(HomeReach.looks(h, ours.copy(look = "router.names")))
    }

    /** At home with the internet down some routers show a page of their own, and Android takes that for a sign-in page. */
    @Test fun aPortalCountsForNothingWhereItsSureToBeTheHome() {
        val down = ours.copy(portal = true)
        assertEquals(inside, sure.on(down))
        assertTrue(HomeReach.mayCarry(sure, local, down))
        assertEquals("anywhere else nothing goes out before it", Way.Portal, sure.on(cafe.copy(portal = true)))
        assertFalse(HomeReach.mayCarry(sure, remote, cafe.copy(portal = true)))
        assertEquals("nor where it only looks like it", Way.Portal, one.on(down))
    }

    @Test fun anHttpsAddressAtHomeProvesItself() {
        val https = "https://ha.example.com"
        val h = Home("e", address = HomeAddress(https, "manual"), alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(remote, "manual", checked = true))), baseAt = Where.AT_HOME, used = true, networks = listOf("ours"))
        assertEquals(Way.At(https, home = true), h.on(ours))
        assertEquals("where it isn't home the other one is meant", outside, h.on(cafe))
        assertEquals("and with that one silent this is worth a try", listOf(outside, Way.At(https, home = true)), HomeReach.candidates(h, h.base, cafe))
        assertEquals("the only one", Way.At(https, home = true), h.copy(alternatives = emptyList()).on(mobile))
    }

    /** With nowhere else to go it's as it was: the look counts, and the first Wi-Fi where it works. */
    @Test fun aRemoteRefreshCannotMakeTheNextWifiTheFirstOne() {
        val known = one.copy(networks = emptyList(), sure = ours.which)
        assertEquals(inside, known.on(ours))
        assertEquals(Way.Nowhere, known.on(cafe))
    }

    @Test fun aHomeWithOneAddressIsKnownByTheLook() {
        assertEquals(inside, one.on(ours))
        assertTrue(HomeReach.mayCarry(one, local, ours))
        for (net in listOf(mobile, cafe, cafe.vpn(), mobile.vpn())) {
            assertEquals("$net", Way.Nowhere, one.on(net))
            assertFalse("$net", HomeReach.mayCarry(one, local, net))
        }
        val before = one.copy(networks = emptyList())
        assertEquals(inside, before.on(cafe))
        assertEquals("never over mobile data", Way.Nowhere, before.on(mobile))
        assertEquals("nor through a VPN, which may lead anywhere", Way.Nowhere, before.on(ours.vpn()))
        assertEquals("nor with another address to go to", outside, both.copy(networks = emptyList()).on(ours))
        val after = HomeReach.learnt(before, ours)
        assertEquals(inside, after.on(ours.copy(which = 9)))
        assertEquals(Way.Nowhere, after.on(cafe))
    }

    @Test fun aSignInNeverGoesOutWithoutANetworkOrThroughAPortal() {
        for (net in listOf(none, cafe.copy(portal = true))) for (url in listOf(local, remote)) assertFalse("$net", HomeReach.mayCarry(sure, url, net))
        assertEquals(Way.Portal, sure.on(cafe.copy(portal = true)))
        assertFalse("nor where the network says nothing of itself", HomeReach.mayCarry(one, local, ours.copy(look = null)))
    }

    /** A name on the internet over plain http: only someone's own "http://" makes that the way in from outside. */
    @Test fun aPlainAddressIsForOutsideOnlyWhenSomeoneTypedIt() {
        val plain = "http://home.example:8123"
        val guessed = Home("b", address = HomeAddress(plain, "manual"), used = true, networks = listOf("ours"))
        assertEquals("by its name it's from anywhere", plain, guessed.away)
        assertEquals("on the home's own network", Way.At(plain, home = true), guessed.on(ours))
        assertEquals(Way.Nowhere, guessed.on(cafe))
        assertFalse(HomeReach.mayCarry(guessed, plain, cafe))
        assertFalse(HomeReach.mayCarry(guessed, plain, mobile))
        val typed = guessed.copy(address = HomeAddress(plain, "manual", plain = true))
        assertEquals(Way.At(plain, home = false), typed.on(cafe))
        assertTrue(HomeReach.mayCarry(typed, plain, mobile))
        assertEquals("Home Assistant's word isn't enough", Way.Nowhere, one.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(plain, HomeFacts.SOURCE, checked = true)))).on(cafe))
        val second = one.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(plain, "manual", checked = true, plain = true))))
        assertEquals(Way.At(plain, home = false), second.on(cafe))
        assertFalse("which says nothing of the one at home", HomeReach.mayCarry(second, local, ours))
        val atHome = one.copy(address = HomeAddress(local, "manual", plain = true))
        assertEquals("a typed http:// at home stays at home", Way.Nowhere, atHome.on(cafe))
    }

    @Test fun aSignedProofCanVerifyAnUncheckedAddressOnlyWhereItIsAllowed() {
        val http = HomeRoute(Where.AWAY, HomeAddress("http://harbour.example", "manual"))
        val https = HomeRoute(Where.AWAY, HomeAddress(remote, HomeFacts.SOURCE))
        val tunnel = HomeRoute(Where.AWAY, HomeAddress("http://100.101.102.103:8123", "manual"))
        val h = sure.copy(alternatives = listOf(http, https, tunnel))
        fun allowed(route: HomeRoute, net: HomeNetwork, home: Home = h) =
            HomeReach.mayVerify(home, route, route.url, HomeReach.seen(home, net))

        assertFalse(allowed(http, mobile))
        assertFalse(allowed(http, ours, h.copy(sure = null)))
        assertFalse(allowed(http, ours, h.copy(byLink = true)))
        assertTrue(allowed(http, ours))
        assertTrue(allowed(https, cafe))
        assertFalse(allowed(https, none))
        assertFalse(allowed(https, cafe.copy(portal = true)))
        assertFalse(allowed(https, ours, h.copy(localOnly = true)))
        assertFalse(allowed(tunnel, mobile))
        assertFalse(allowed(tunnel, mobile.vpn().copy(routes = emptyList())))
        assertTrue(allowed(tunnel, mobile.vpn()))
        assertFalse("the proof itself grants nothing", HomeReach.mayCarry(h, remote, cafe))
    }

    /** Tailscale's VPN encrypts what goes to 100.64/10. Without it on, a phone's carrier may have that address. */
    @Test fun aTailscaleAddressIsForOutsideWhileAVpnIsOn() {
        val tail = "http://100.101.102.103:8123"
        val h = one.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(tail, "manual", checked = true))))
        assertEquals(Way.At(tail, home = false), h.on(mobile.vpn()))
        assertEquals(Way.At(tail, home = false), h.on(cafe.vpn()))
        assertTrue(HomeReach.mayCarry(h, tail, mobile.vpn()))
        assertEquals(Way.Nowhere, h.on(mobile))
        assertFalse(HomeReach.mayCarry(h, tail, mobile))
        assertEquals("at home without it, as with one address", inside, h.on(ours))
        assertTrue(HomeReach.needsVpn(h, tail))
        val only = Home("t", address = HomeAddress(tail, "manual"), used = true, networks = listOf("ours"))
        assertEquals("the only one", tail, (only.on(mobile.vpn()) as Way.At).url)
        assertEquals(Way.Nowhere, only.on(mobile))
        val typed = one.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(tail, "manual", checked = true, plain = true))))
        assertEquals("with someone's own http:// anywhere", Way.At(tail, home = false), typed.on(mobile))
    }

    /** A company's VPN, say, that takes only what's meant for the company: the rest goes to the café, which may have that address too. */
    @Test fun aVpnThatDoesntTakeTailscalesAddressesIsNoWayThere() {
        val tail = "http://100.101.102.103:8123"
        val h = one.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(tail, "manual", checked = true))))
        for (routes in listOf(emptyList(), listOf(HomeNetwork.Route("198.51.100.0", 24)), listOf(HomeNetwork.Route("0.0.0.0", 0), HomeNetwork.Route("100.64.0.0", 10, through = false)))) {
            val net = cafe.vpn().copy(routes = routes)
            assertEquals("$routes", Way.Nowhere, h.on(net))
            assertFalse("$routes", HomeReach.mayCarry(h, tail, net))
        }
        assertEquals("one that takes everything", Way.At(tail, home = false), h.on(cafe.vpn().copy(routes = listOf(HomeNetwork.Route("0.0.0.0", 0)))))
    }

    /** A name, not an address: anyone's name server may answer for it. */
    @Test fun aNameThatLooksLikeATailscaleAddressIsNone() {
        val name = "http://100.64.home.arpa:8123"
        val h = one.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(name, "manual", checked = true))))
        assertFalse(HomeReach.mayCarry(h, name, cafe.vpn().copy(routes = listOf(HomeNetwork.Route("0.0.0.0", 0)))))
        assertFalse(HomeReach.needsVpn(h, name))
    }

    /** Another Home Assistant said there that it's the one at the home's address. */
    @Test fun whereAStrangerHasTheHomesAddressOnlyHttpsGoesOut() {
        val here = ours.copy(stranger = true)
        for (h in listOf(sure, one, one.copy(networks = emptyList()), one.copy(sure = 2))) assertFalse("$h", HomeReach.mayCarry(h, local, here))
        assertFalse("nor over a VPN that leads home", HomeReach.mayCarry(one.copy(vpnHome = true), local, here.vpn()))
        assertEquals(outside, sure.on(here))
        assertEquals("and nothing is learnt there", one, HomeReach.learnt(one, here))
        val https = Home("e", address = HomeAddress(remote, "manual"), baseAt = Where.AT_HOME, used = true, networks = listOf("ours"))
        assertTrue("it proves itself", HomeReach.mayCarry(https, remote, here))
    }

    /** Every address that shows is used, or says when. */
    @Test fun anAddressThatIsNotUsedOutsideIsKnownToBe() {
        val plain = "http://home.example:8123"
        assertTrue(HomeReach.onlyAtHome(Home("b", address = HomeAddress(plain, "mdns")), plain))
        assertFalse(HomeReach.onlyAtHome(Home("b", address = HomeAddress(plain, "manual", plain = true)), plain))
        assertFalse(HomeReach.onlyAtHome(both, remote))
    }

    @Test fun anAddressSomeoneJustAddedOpensItsLoginPageAlsoThroughAVpn() {
        val added = Home("c", address = HomeAddress(local, "manual"))
        assertEquals(inside, added.on(mobile.vpn()))
        assertEquals(inside, added.on(cafe))
        assertEquals("which mobile data can't reach", Way.Nowhere, added.on(mobile))
    }

    @Test fun aHomeSignedInToFromOutsideDoesntTrustTheFirstNetwork() {
        val away = Home("d", address = HomeAddress(remote, "manual"), alternatives = listOf(HomeRoute(Where.AT_HOME, HomeAddress(local, HomeFacts.SOURCE, checked = true))), used = true)
        assertEquals(outside, away.on(cafe))
        assertFalse(HomeReach.mayCarry(away, local, cafe))
        assertEquals(inside, HomeReach.learnt(away, ours).on(ours))
    }

    /** Home Assistant may name an address that's somebody else's by now, and a new sign-in may be another Home Assistant's. */
    @Test fun theSecondAddressCountsOnceItProvedToBeTheSameOne() {
        val said = one.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(remote, HomeFacts.SOURCE))))
        assertEquals(Way.Nowhere, said.on(mobile))
        assertFalse(HomeReach.mayCarry(said, remote, mobile))
        val away = Home("d", address = HomeAddress(remote, "manual"), alternatives = listOf(HomeRoute(Where.AT_HOME, HomeAddress(local, "manual"))), used = true, networks = listOf("ours"), sure = 2)
        assertEquals("not at home either", outside, away.on(ours))
        assertFalse(HomeReach.mayCarry(away, local, ours))
    }

    @Test fun theVpnSwitchOnlyCountsForAnAddressItCarries() {
        val address = "http://192.0.2.10:8123"
        val v = both.copy(address = HomeAddress(address, "manual"), baseAt = Where.AT_HOME, vpnHome = true)
        val route = HomeNetwork.Route("192.0.2.0", 24)
        val through = mobile.vpn().copy(routes = listOf(route))
        val excluded = through.copy(routes = listOf(route, HomeNetwork.Route("192.0.2.10", 32, through = false)))
        val routed = Way.At(address, home = true)
        assertEquals(routed, v.on(through))
        assertEquals(outside, v.copy(vpnHome = false).on(through))
        assertEquals(outside, v.on(cafe.vpn()))
        assertEquals(outside, v.on(cafe))
        assertEquals(outside, v.on(excluded))
        assertFalse("a route can change in place", HomeReach.mayCarry(v.copy(sure = through.which), address, excluded))
        val familiar = cafe.vpn()
        assertEquals(Way.Nowhere, v.copy(networks = listOf(familiar.look!!), alternatives = emptyList()).on(familiar))
        val named = both.copy(vpnHome = true)
        assertEquals("no IP to compare", outside, named.on(through))
        assertEquals("a .local name reached by its actual IP", routed, HomeReach.way(named, address, through))
        assertFalse(HomeReach.mayCarry(named, local, through))
        assertFalse("a Wi-Fi confirmation cannot add a missing route", HomeReach.canConfirm(named, cafe.vpn()))
        assertFalse(HomeReach.mayCarry(v, address, through.copy(stranger = true)))
    }

    @Test fun aSignInOnOneVpnDoesNotMakeAnotherOneTheHomes() {
        val worked = HomeReach.learnt(both, mobile.vpn())
        assertFalse("that it worked once says nothing of the next time", worked.vpnHome)
        assertEquals(inside, worked.on(mobile.vpn()))
        assertEquals("another VPN, or this one anew", outside, worked.on(mobile.vpn().copy(which = 200)))
        val here = HomeReach.learnt(both, cafe.vpn())
        assertFalse(here.vpnHome)
        assertEquals("with the VPN on, on this Wi-Fi", inside, here.on(cafe.vpn()))
        assertEquals("not without it", outside, here.on(cafe))
    }

    /** Its first Wi-Fi may be a café's: someone who set it up over a VPN never said that they were at home. */
    @Test fun aHomeSetUpWithNothingToKnowItByTakesNoWifiForItsOwn() {
        val new = one.copy(networks = emptyList())
        for ((from, counts) in listOf(mobile.vpn() to true, ours.copy(look = null) to true, mobile to false)) {
            val h = HomeReach.learnt(new, from)
            assertEquals("$from", if (counts) from.which else null, h.sure)
            assertEquals("asks: $from", Way.Nowhere, h.on(cafe))
            assertFalse("$from", HomeReach.mayCarry(h, local, cafe))
            assertEquals("once someone said so, it's known by that alone", listOf("ours"), HomeReach.learnt(h, ours).networks)
        }
        assertEquals("nothing was sent without a network", new, HomeReach.learnt(new, none))
    }

    @Test fun withNoNetworkNothingIsTakenForHome() {
        assertEquals(outside, both.on(none))
        assertEquals("the only one", inside, one.on(none))
    }

    @Test fun whereNobodyAnswersTheOtherAddressIsNextIfItMayBeUsed() {
        assertEquals(listOf(inside, outside), HomeReach.candidates(sure, sure.base, ours))
        assertEquals("the only one", listOf(inside), HomeReach.candidates(one, one.base, ours))
    }

    @Test fun explicitOrderWinsAmongVerifiedAddressesAllowedOnThisNetwork() {
        val backup = manualRoute(Where.AWAY, "https://backup.example", false)
        val waiting = manualRoute(Where.AWAY, "https://waiting.example", false).checked(false)
        val another = manualRoute(Where.AT_HOME, "http://192.0.2.42:8123", false)
        val h = sure.copy(alternatives = listOf(waiting, backup, another) + sure.alternatives)
            .shift(backup.url, -3)
        fun here(net: HomeNetwork) = HomeReach.candidates(h, h.base, net).map { it.url }
        assertEquals(listOf(backup.url, local, another.url, remote), here(ours))
        assertEquals(listOf(backup.url, remote), here(cafe))
        assertEquals(listOf(backup.url, remote), here(mobile))
        assertTrue(here(cafe.copy(portal = true)).isEmpty())
        assertFalse(HomeReach.mayCarry(h, waiting.url, ours))
        assertFalse(HomeReach.mayCarry(h, "https://not-saved.example", ours))
        assertFalse(HomeReach.mayCarry(h.copy(localOnly = true), backup.url, ours))
        assertEquals(local, h.base)
    }

    @Test fun eachHomeAddressNeedsItsOwnRouteThroughTheVpn() {
        val first = "http://192.0.2.20:8123"
        val second = "http://198.51.100.30:8123"
        val h = both.copy(vpnHome = true, alternatives = listOf(manualRoute(Where.AT_HOME, second, false)) + both.alternatives)
        val tunnel = mobile.vpn().copy(routes = listOf(HomeNetwork.Route("198.51.100.0", 24)))
        assertEquals(listOf(second, remote), HomeReach.candidates(h, first, tunnel).map { it.url })
        assertFalse(HomeReach.mayCarry(h, first, tunnel, first))
        assertTrue(HomeReach.mayCarry(h, second, tunnel, first))
        val other = tunnel.copy(routes = listOf(HomeNetwork.Route("192.0.2.0", 24)))
        assertEquals(listOf(first, remote), HomeReach.candidates(h, first, other).map { it.url })
        assertTrue(HomeReach.mayCarry(h, first, other, first))
        assertFalse(HomeReach.mayCarry(h, local, other, first))
        assertFalse(HomeReach.mayCarry(h, second, other, first))
    }

    @Test fun aHomeKeepsItsLastNetworks() {
        var h = one
        for (i in 1..12) h = HomeReach.learnt(h, ours.copy(look = "n$i"))
        assertEquals(8, h.networks.size)
        assertEquals("n12", h.networks.first())
        h = HomeReach.learnt(h, ours.copy(look = "n7"))
        assertEquals("known again, and first", listOf("n7", "n12"), h.networks.take(2))
        assertEquals(8, h.networks.toSet().size)
        assertEquals("a Wi-Fi that hasn't said what it looks like", 5L, HomeReach.learnt(one, ours.copy(look = null, which = 5)).sure)
        assertEquals(one, HomeReach.learnt(one, mobile))
    }
}
