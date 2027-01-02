/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Looper
import dev.glassworks.KioskPrefs
import dev.glassworks.pocket.setup.HaAuthForATest
import dev.glassworks.pocket.setup.SetupHome
import dev.glassworks.SignInNotStored
import dev.glassworks.auth.StoredAuth
import dev.glassworks.discovery.HaChoice
import dev.glassworks.discovery.HaService
import dev.glassworks.secrets.SecretStore
import dev.glassworks.settings.PinLock
import dev.glassworks.theme.Themes
import dev.glassworks.web.finishPageWrites
import java.lang.invoke.MethodHandles
import java.lang.reflect.Proxy
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Pocket's homes on disk ([Homes]), and the way between them and a panel's one Home Assistant ([HomesMove]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private var keyStoreUp = true
    private val secrets = SecretStore { key.takeIf { keyStoreUp } }

    private val local = "http://homeassistant.local:8123"
    private fun signIn(who: String, base: String = local) = StoredAuth(base, "$base/glassworks/", "made-up-refresh-$who")

    private fun prefs(context: Context = app) = KioskPrefs(context, secrets)
    private fun files() = listOf("kiosk", "auth", "homes")
    private fun wipe() { for (f in files()) app.getSharedPreferences(f, 0).edit().clear().commit() }

    @Before fun clean() = wipe()
    @After fun finishRemovals() = finishPageWrites()

    /** A panel, or Pocket before it knew homes, set up to the last setting that is about its Home Assistant. */
    private fun setUp(p: KioskPrefs = prefs()) = p.apply {
        urlSetting = "$local/lovelace/hall"
        setHaUrl("http://192.0.2.10:8123", "mdns", "id-one", chosen = true)
        dashboardsJson = """[{"url_path":"garden","title":"Garden"}]"""
        setHaColors(Themes.GLASSWORKS.dark, true)
        haDark = true
        auth = signIn("one")
    }

    /** All that [KioskPrefs] says of its Home Assistant. */
    private fun all(p: KioskPrefs) = listOf(p.urlSetting, p.haUrl, p.haUrlSource, p.haUrlId, p.haUrlChosen, p.signedInAt, p.wouldUse("http://192.0.2.10:8123"), p.url, p.haBase, p.dashboardsJson, p.haColors, p.haAccentChosen, p.haDark, p.auth, p.hasAuth)
    private fun rawPocket() = app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()

    // ---- the one Home Assistant becomes the first home

    @Test fun theFirstHomeIsWhatTheAppWasSetTo() {
        val before = all(setUp())
        assertNull("a panel has none", prefs().homes)
        assertTrue(HomesMove.toPocket(prefs()))
        assertEquals(before, all(prefs()))
        val home = prefs().homes!!.all.single()
        assertEquals("what the app kept so far is this home's", "", home.space)
        assertTrue(home.used)
        assertEquals("the id says nothing of the address: it is random", 4, java.util.UUID.fromString(home.id).version())
        assertFalse("one place for a sign-in", app.getSharedPreferences("auth", 0).contains("refresh_token"))
    }

    @Test fun aPocketFromBeforeHomesKeepsEverythingAndItsRenderer() {
        val before = all(setUp())
        app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket_vitro_enabled", false).commit()
        rawPocket()
        repeat(2) {
            assertEquals(before, all(prefs()))
            assertFalse(prefs().vitroEnabled)
        }
        assertEquals(1, prefs().homes!!.all.size)
    }

    @Test fun anAppSetToNothingHasNoHomeUntilItsGivenOne() {
        rawPocket()
        assertEquals(emptyList<Home>(), prefs().homes!!.all)
        assertNull(prefs().homeId)
        assertNull(prefs().haBase)
        assertNull(prefs().auth)
        prefs().urlSetting = "$local/"
        assertEquals(local, prefs().homes!!.current!!.base)
        assertEquals("homeassistant.local", prefs().homes!!.current!!.title)
    }

    @Test fun homesThatLookTheSameAreNumbered() {
        fun home(id: String, name: String?, at: String) = Home(id, name, address = HomeAddress(at, ""))
        val names = listOf(home("a", "Home", local), home("b", "Home", "http://192.0.2.10:8123"), home("c", "Home", local), home("d", null, local), home("e", "Home", local)).names()
        assertEquals(mapOf("a" to "Home", "b" to "Home", "c" to "Home (2)", "d" to "homeassistant.local", "e" to "Home (3)"), names)
    }

    @Test fun signInsAreSealed() {
        setUp()
        assertTrue(HomesMove.toPocket(prefs()))
        prefs().homes!!.add(local, "manual", signIn = signIn("two"))
        val text = app.getSharedPreferences("homes", 0).all.toString()
        assertFalse(text, "made-up-refresh" in text)
        assertFalse("nor in a log line", "made-up-refresh" in prefs().auth.toString() + prefs().homes!!.all)
    }

    // ---- several, at one address

    @Test fun twoHomesAtOneAddressShareNothing() {
        setUp()
        HomesMove.toPocket(prefs())
        val homes = prefs().homes!!
        val one = homes.current!!
        val before = all(prefs())
        prefs().vitroEnabled = false

        val two = homes.add(local, "mdns", "The other house")!!
        assertEquals("added, not opened", one.id, prefs().homeId)
        homes.keepSignIn(two.id, signIn("two"))
        assertTrue(homes.open(two.id))
        val p = prefs()
        assertEquals(two.id, p.homeId)
        assertEquals("the same address", local, p.haBase)
        assertEquals("its own dashboard", KioskPrefs.AUTO, p.urlSetting)
        assertEquals(signIn("two"), p.auth)
        assertTrue("its own renderer", p.vitroEnabled)
        assertNull("its own colors", p.haColors)
        assertEquals("", p.dashboardsJson)
        assertNotEquals(one.space, p.homes!!.current!!.space)
        p.urlSetting = "$local/garden"
        p.haDark = false

        assertTrue(homes.open(one.id))
        assertEquals("as it was", before, all(prefs()))
        assertFalse(prefs().vitroEnabled)
    }

    @Test fun everyHomesHostIsKnownToTheEngineAndOnlyTheOpenOnesIsTrusted() {
        setUp()
        HomesMove.toPocket(prefs())
        prefs().homes!!.add("http://192.0.2.77:8123", "manual")
        assertEquals(listOf("homeassistant.local", "192.0.2.77"), prefs().engineHosts())
        assertEquals(listOf("homeassistant.local"), prefs().secureHosts())
    }

    @Test fun savingAnotherAddressDoesNotGiveItsHostASecureContext() {
        val previous = HomeNetwork.read
        try {
            val net = HomeNetwork(any = true, local = true, look = "home", which = 7)
            HomeNetwork.read = { net }
            rawPocket()
            val homes = prefs().homes!!
            val h = homes.add(local, "manual", signIn = signIn("one"), on = net)!!
            val pending = HomeRoute(Where.AWAY, HomeAddress("https://suggested.example", HomeFacts.SOURCE))
            val other = manualRoute(Where.AT_HOME, "http://cabin.local:8123", false)
            val secure = manualRoute(Where.AWAY, "https://harbour.example", false)
            homes.change(h.id) { it.copy(alternatives = listOf(pending, other, secure)) }
            val p = prefs()
            p.extraSecureHosts = "explicit.example"
            assertEquals(setOf("homeassistant.local", "explicit.example"), p.engineHosts().toSet())
            homes.change(h.id) { it.shift(other.url, -1) }
            assertEquals(other.url, (HomeReach.settle(app, homes, homes.current!!) as HomeReach.Way.At).url)
            assertTrue("only when opening the local page", "cabin.local" in p.engineHosts())
            HomeNetwork.read = { HomeNetwork(any = true, which = 8) }
            assertFalse("a stale selection cannot keep permission", "cabin.local" in p.engineHosts())
            assertEquals(secure.url, (HomeReach.settle(app, homes, homes.current!!) as HomeReach.Way.At).url)
            assertFalse("HTTPS needs no HTTP exception", "harbour.example" in p.engineHosts())
        } finally {
            HomeNetwork.read = previous
        }
    }

    /** Before Android 12 a `.local` page loads through the address its Home Assistant was found at (#449). */
    @Test @Config(sdk = [30])
    fun theAddressEachHomeIsReachedAtIsKnownToTheEngineToo() {
        setUp()
        HomesMove.toPocket(prefs())
        val cabin = prefs().homes!!.add("http://192.0.2.20:8123", "mdns", dashboard = "http://cabin.local:8123/lovelace/0")!!
        val atStart = prefs().engineHosts()
        assertEquals(listOf("192.0.2.10", "homeassistant.local", "cabin.local", "192.0.2.20"), atStart)
        assertEquals("only the open one is trusted", listOf("192.0.2.10"), prefs().secureHosts())
        assertTrue(prefs().homes!!.open(cabin.id))
        assertTrue("${prefs().secureHosts()}: no restart to open it", atStart.containsAll(prefs().secureHosts()))
    }

    /** A crash loop has to end in the browser, whatever there is to open. */
    @Test fun withNoHomeTheRendererIsKeptToo() {
        rawPocket()
        assertEquals(emptyList<Home>(), prefs().homes!!.all)
        assertTrue("Vitro, as Pocket starts out", prefs().vitroEnabled)
        prefs().vitroEnabled = false
        assertFalse(prefs().vitroEnabled)
        prefs().vitroEnabled = true
        assertTrue(prefs().vitroEnabled)
        assertTrue(prefs().turnVitroOffAfterCrashes("made up", 1L))
        assertFalse("off for the next start", prefs().vitroEnabled)
        assertEquals("made up", prefs().vitroTurnedOff?.reason)
        assertTrue("and it says so", prefs().takeVitroOffNotice())
        prefs().urlSetting = "$local/"
        assertTrue("a home has its own", prefs().vitroEnabled)
        prefs().vitroEnabled = false
        assertEquals(false, prefs().homes!!.current!!.vitro)
    }

    @Test fun aRemovedHomeLeavesNothingAndTheLastOneUsedOpens() {
        setUp()
        HomesMove.toPocket(prefs())
        val homes = prefs().homes!!
        val one = homes.current!!
        val two = homes.add(local, "manual", signIn = signIn("two"))!!
        val never = homes.add(local, "manual")!!
        homes.open(two.id)
        homes.open(never.id)
        assertTrue(homes.remove(never.id))
        assertEquals(two.id, homes.current!!.id)
        assertTrue(homes.remove(two.id))
        assertEquals(one.id, homes.current!!.id)
        assertEquals(signIn("one"), prefs().auth)
        assertNull(homes.signIn(two.id))
        assertEquals("the browser still has theirs", listOf(never.space, two.space), homes.spacesGone)
        homes.spacesCleared(listOf(never.space, two.space))
        assertEquals(emptyList<String>(), homes.spacesGone)
        assertTrue(homes.remove(one.id))
        assertNull(prefs().haBase)
        assertNull(prefs().auth)
        assertNotEquals("the app's own place held the first home's", "", homes.add(local, "manual")!!.space)
    }

    // ---- the wall panel again

    @Test fun theWallPanelGetsTheOpenHomeAndTheOthersWait() {
        setUp()
        HomesMove.toPocket(prefs())
        val homes = prefs().homes!!
        val one = homes.current!!.id
        val two = homes.add(local, "manual", signIn = signIn("two"))!!
        homes.open(two.id)
        prefs().urlSetting = "$local/garden"
        val open = all(prefs())
        assertTrue(HomesMove.toPanel(prefs()))
        assertNull(prefs().homes)
        assertEquals(open, all(prefs()))

        // As a panel: another dashboard, and signed in anew.
        prefs().urlSetting = "$local/wall"
        prefs().auth = signIn("two-again")
        assertTrue(HomesMove.toPocket(prefs()))
        assertEquals(two.id, prefs().homeId)
        assertEquals("$local/wall", prefs().urlSetting)
        assertEquals(signIn("two-again"), prefs().auth)
        assertEquals(signIn("one"), prefs().homes!!.signIn(one))
        assertEquals(2, prefs().homes!!.all.size)
    }

    @Test fun whatSomeoneChoseIsKeptUntilAnotherHomeOpens() {
        setUp()
        HomesMove.toPocket(prefs())
        val homes = prefs().homes!!
        val one = homes.current!!.id
        val two = homes.add(local, "manual", signIn = signIn("two"))!!.id
        homes.add(local, "manual")
        assertEquals("only those someone is signed in to, the open one first", listOf(one, two), homes.signedIn.map { it.id })
        homes.open(two)
        homes.pick(Picked("look", 7, 42))
        assertEquals(Picked("look", 7, 42), prefs().homes!!.picked)
        assertEquals(listOf(two, one), prefs().homes!!.signedIn.map { it.id })
        homes.open(two)
        assertEquals("still that one", Picked("look", 7, 42), prefs().homes!!.picked)
        homes.open(one)
        assertNull(prefs().homes!!.picked)
    }

    /** A home with the other engine opens in a new process, and what was found out here still counts there. */
    @Test fun whatWasFoundOutOnAConnectionOutlastsARestart() {
        setUp()
        HomesMove.toPocket(prefs())
        val homes = prefs().homes!!
        val one = homes.current!!.id
        homes.change(one) { it.copy(networks = listOf("ours"), sure = 7) }
        val net = HomeNetwork(any = true, local = true, look = "ours", which = 7)
        homes.change(one) { HomeReach.anotherHere(it, net) }
        homes.moved(7)
        val left = prefs().homes!!
        assertEquals(7L, left.movedOn)
        val h = left.get(one)!!
        assertFalse(HomeReach.mayCarry(h, local, HomeReach.seen(h, net)))
        assertTrue("on another connection", HomeReach.mayCarry(h, local, HomeReach.seen(h, net.copy(which = 8))))
        assertTrue(homes.move(one, "http://192.0.2.44:8123", "manual"))
        assertNull("that was about the last address", prefs().homes!!.get(one)!!.stranger)
    }

    /** What someone chose was that home: once it's gone, it mustn't keep the one they're at from opening. */
    @Test fun aChoiceGoesWithTheHomeItWasFor() {
        setUp()
        HomesMove.toPocket(prefs())
        val homes = prefs().homes!!
        val two = homes.add(local, "manual", signIn = signIn("two"))!!.id
        val three = homes.add(local, "manual", signIn = signIn("three"))!!.id
        homes.open(two)
        homes.pick(Picked("look", 7, 42))
        homes.remove(three)
        assertEquals("another one's end changes nothing", Picked("look", 7, 42), prefs().homes!!.picked)
        homes.remove(two)
        assertNull(prefs().homes!!.picked)
    }

    @Test fun olderHomesKeepTheirChecksAndAReorderedListOutlastsARestart() {
        val homes = Homes(app, secrets)
        val h = homes.add(local, "manual", signIn = signIn("one"))!!
        val saved = app.getSharedPreferences("homes", 0)
        val old = JSONObject(saved.getString("homes", null)!!)
        val record = old.getJSONArray("homes").getJSONObject(0)
        record.remove("alternatives")
        val first = manualRoute(Where.AWAY, "https://harbour.example", false)
        record.put("other", JSONObject().put("url", first.url).put("source", "manual").put("checked", true))
        saved.edit().putString("homes", old.toString()).commit()
        val upgraded = Homes(app, secrets).current!!
        assertEquals(listOf(first), upgraded.alternatives)
        val facts = HomeFacts(null, "https://advertised.example", null, null)
        assertEquals(listOf(first), facts.learntBy(upgraded).alternatives)
        val restored = facts.learntBy(upgraded.copy(hiddenSuggestions = emptySet()))
        assertEquals(listOf(first.url, "https://advertised.example"), restored.alternatives.map { it.url })
        assertFalse(restored.alternatives.last().address.checked)
        val second = manualRoute(Where.AWAY, "http://backup.example:8123", true)
        val inside = manualRoute(Where.AT_HOME, "http://192.0.2.42:8123", false).checked(false)
        val id = h.id
        assertTrue(homes.change(id) { it.replaceRoute(null, second).shift(second.url, -2).replaceRoute(null, inside) })
        val after = Homes(app, secrets).current!!
        assertEquals(listOf(second, h.routes.single(), first, inside), after.routes)
        assertEquals(local, after.base)
        assertEquals(signIn("one"), homes.signIn(id))
        val oldReader = JSONObject(saved.getString("homes", null)!!).getJSONArray("homes").getJSONObject(0)
        val other = oldReader.getJSONObject("other")
        assertEquals(second.url, other.getString("url"))
        assertTrue(other.getBoolean("plain"))
        assertTrue(other.getBoolean("checked"))
        assertEquals(after, after.replaceRoute(inside, first))
        assertEquals(after, after.replaceRoute(inside.checked(true), null))
        assertTrue(homes.change(id) { it.replaceRoute(second, null) })
        assertEquals(listOf(h.routes.single(), first, inside), Homes(app, secrets).current!!.routes)
    }

    @Test fun anOlderBuildCanStillReadOneVerifiedAddressOnTheOtherSide() {
        val homes = Homes(app, secrets)
        val h = homes.add(local, "manual", signIn = signIn("one"))!!
        val sameSide = manualRoute(Where.AT_HOME, "http://cabin.local:8123", false)
        val pending = manualRoute(Where.AWAY, "https://pending.example", false).checked(false)
        val other = manualRoute(Where.AWAY, "https://harbour.example", false)
        homes.change(h.id) { it.copy(alternatives = listOf(sameSide, pending, other)) }
        val saved = app.getSharedPreferences("homes", 0)
        val old = JSONObject(saved.getString("homes", null)!!)
        val record = old.getJSONArray("homes").getJSONObject(0)
        assertEquals(other.url, record.getJSONObject("other").getString("url"))
        for (field in listOf("alternatives", "base_index", "grouped_index", "hidden_suggestions")) record.remove(field)
        saved.edit().putString("homes", old.toString()).commit()
        assertEquals(listOf(other), Homes(app, secrets).current!!.alternatives)
        assertEquals(signIn("one"), homes.signIn(h.id))
    }

    @Test fun anAwayAddressCannotBecomeALocalAccountsSignInAddress() {
        val homes = Homes(app, secrets)
        val h = homes.add(local, "manual", signIn = signIn("one"))!!
        val away = manualRoute(Where.AWAY, "https://backup.example", false)
        val inside = manualRoute(Where.AT_HOME, "http://cabin.local:8123", false)
        homes.change(h.id) { it.copy(localOnly = true, alternatives = listOf(away, inside)) }
        assertFalse(homes.move(h.id, away.url, "manual", promote = true))
        assertEquals(local, homes.current!!.base)
        assertEquals(signIn("one"), homes.signIn(h.id))
        val saved = JSONObject(app.getSharedPreferences("homes", 0).getString("homes", null)!!)
        assertFalse(saved.getJSONArray("homes").getJSONObject(0).has("other"))
        assertTrue(homes.move(h.id, inside.url, "manual", promote = true))
    }

    @Test fun forgettingTheOriginalNeedsAVerifiedReplacementAndPreservesTheDashboard() {
        val homes = Homes(app, secrets)
        val dashboard = "$local/lovelace/room?view=one#details"
        val h = homes.add(local, "manual", dashboard = dashboard, signIn = signIn("one"))!!
        val backup = manualRoute(Where.AWAY, "https://backup.example", false)
        val pending = manualRoute(Where.AWAY, "https://pending.example", false).checked(false)
        assertTrue(homes.change(h.id) { it.copy(alternatives = listOf(pending, backup)).shift(local, 1) })
        assertFalse(homes.move(h.id, pending.url, "manual", promote = true))
        assertEquals(local, homes.current!!.base)
        assertTrue(homes.move(h.id, backup.url, "manual", promote = true))
        val after = Homes(app, secrets).current!!
        assertEquals(listOf(pending, backup), after.routes)
        assertEquals(backup.url + "/lovelace/room?view=one#details", after.dashboard)
        assertEquals(signIn("one").copy(haBase = backup.url), homes.signIn(h.id))
        assertEquals(h.space, after.space)
        assertEquals(setOf(Where.AT_HOME), after.hiddenSuggestions)
    }

    @Test fun confirmingHttpForAnImportedAddressKeepsWhereItCameFrom() {
        val homes = Homes(app, secrets)
        val url = "http://harbour.example:8123"
        val original = homes.add(url, "mdns", dashboard = "$url/lovelace/room", signIn = signIn("one", url))!!
        assertTrue(homes.move(original.id, url, "manual", plain = true))
        val saved = Homes(app, secrets)
        assertEquals(original.copy(address = original.address!!.copy(plain = true)), saved.current)
        assertEquals(signIn("one", url), saved.signIn(original.id))
    }

    @Test fun promotingTheFirstCheckedAddressPreservesPendingRowsAndAutomaticGrouping() {
        val homes = Homes(app, secrets)
        val h = homes.add(local, "manual", signIn = signIn("one"))!!
        val pending = manualRoute(Where.AWAY, "https://pending.example", false).checked(false)
        val backup = manualRoute(Where.AWAY, "https://backup.example", false)
        assertTrue(homes.change(h.id) { it.copy(alternatives = listOf(pending, backup)) })
        assertTrue(homes.move(h.id, backup.url, "manual", promote = true))
        val moved = Homes(app, secrets).current!!
        assertEquals(backup.url, moved.base)
        assertEquals(listOf(pending, backup), moved.routes)

        val inside = manualRoute(Where.AT_HOME, "https://inside.home.arpa", false)
        val added = moved.replaceRoute(null, inside)
        assertEquals("new home addresses still come first by default", listOf(inside, pending, backup), added.routes)
        val away = HomeNetwork(any = true, which = 9)
        assertEquals("off Wi-Fi the outside address still wins", listOf(backup.url, inside.url),
            HomeReach.candidates(added, added.base, away).map { it.url })
        val two = added.replaceRoute(pending, null)
        assertEquals(listOf(inside, backup), two.routes)
        assertEquals(listOf(backup, inside), two.shift(backup.url, -1).routes)
    }

    @Test fun automaticPositionFollowsAViewChangeButDoesNotCarryToAnotherServer() {
        val homes = Homes(app, secrets)
        val h = homes.add(local, "manual", signIn = signIn("one"))!!
        val pending = manualRoute(Where.AWAY, "https://pending.example", false).checked(false)
        val backup = manualRoute(Where.AWAY, "https://backup.example", false)
        assertTrue(homes.change(h.id) { it.copy(alternatives = listOf(pending, backup)) })
        assertTrue(homes.move(h.id, backup.url, "manual", promote = true))
        assertTrue(homes.change(h.id) { it.copy(dashboard = backup.url + "/lovelace/lights") })
        assertEquals(listOf(pending, backup), homes.current!!.routes)
        val different = "https://cabin.example"
        assertTrue(homes.change(h.id) { it.copy(dashboard = "$different/lovelace/lights") })
        assertEquals(listOf(different, pending.url), homes.current!!.routes.map { it.url })
        assertFalse(homes.current!!.alternatives.single().address.checked)

        assertTrue(homes.change(h.id) { it.shift(pending.url, -1) })
        assertTrue(homes.change(h.id) { it.copy(dashboard = "$local/lovelace/main") })
        assertEquals("a deliberate order stays", listOf(pending.url, local), homes.current!!.routes.map { it.url })
    }

    @Test fun promotingACheckedAddressLeavesTheOtherRowsInOrder() {
        val homes = Homes(app, secrets)
        val h = homes.add(local, "manual", signIn = signIn("one"))!!
        val waiting = manualRoute(Where.AWAY, "https://pending.example", false).checked(false)
        val backup = manualRoute(Where.AWAY, "https://backup.example", false)
        val last = manualRoute(Where.AWAY, "https://last.example", false)
        assertTrue(homes.change(h.id) { it.copy(alternatives = listOf(waiting, backup, last), customOrder = true) })
        assertTrue(homes.move(h.id, backup.url, "manual", promote = true))
        val moved = Homes(app, secrets).current!!
        assertEquals(backup.url, moved.base)
        assertEquals(listOf(waiting, backup, last), moved.routes)
    }

    @Test fun aFreshSignInAtABackupTrustsOnlyThatOrigin() {
        val homes = Homes(app, secrets)
        val h = homes.add(local, "manual", signIn = signIn("one"))!!
        val remote = manualRoute(Where.AWAY, "https://harbour.example", false)
        val backup = manualRoute(Where.AWAY, "https://backup.example", false)
        assertTrue(homes.change(h.id) { it.copy(alternatives = listOf(remote, backup)).shift(backup.url, -1) })
        homes.keepSignIn(h.id, signIn("two", backup.url))
        val fresh = homes.current!!
        assertEquals(backup.url, fresh.base)
        assertEquals(listOf(local, backup.url, remote.url), fresh.routes.map { it.url })
        assertEquals(listOf(local, remote.url), fresh.alternatives.map { it.url })
        assertTrue(fresh.alternatives.none { it.address.checked })
        val here = HomeNetwork(any = true, local = true)
        assertEquals(listOf(backup.url), HomeReach.candidates(fresh, fresh.base, here).map { it.url })
    }

    @Test fun eachEligibleAddressIsTriedOnceAndANewNetworkStartsAfresh() {
        val homes = Homes(app, secrets)
        val remote = "https://harbour.example"
        val backup = "https://backup.example"
        val net = HomeNetwork(any = true, which = 9, local = true, look = "ours")
        val read = HomeNetwork.read
        HomeReach.reset()
        try {
            HomeNetwork.read = { net }
            val h = homes.add(local, "manual", signIn = signIn("one"), on = net)!!.copy(alternatives = listOf(
                manualRoute(Where.AWAY, "https://pending.example", false).checked(false),
                manualRoute(Where.AWAY, remote, false), manualRoute(Where.AWAY, backup, false),
            ))
            fun next() = (HomeReach.settle(app, homes, h) as HomeReach.Way.At).url
            fun failed() = HomeReach.silent(app, homes, h)
            assertEquals(local, next())
            assertTrue(failed())
            assertEquals(remote, next())
            assertTrue(failed())
            assertEquals(backup, next())
            assertFalse(failed())
            assertEquals(backup, next())
            HomeReach.retry()

            // A fast startup can begin at the end of the list and exhaust it in the middle.
            HomeReach.prefer(homes, h, net, HomeReach.options(homes, h, net).last())
            assertEquals(backup, next())
            assertTrue(failed())
            assertEquals(local, next())
            assertTrue(failed())
            assertEquals(remote, next())
            assertFalse(failed())
            assertEquals("keep the actual failed page until retry", remote, next())

            HomeReach.retry()
            assertEquals(local, next())
            assertTrue(failed())
            assertEquals(remote, next())
            HomeNetwork.read = { HomeNetwork(any = true, which = 10) }
            assertTrue(failed())
            assertEquals("the old failure does not count on mobile", remote, next())
            assertTrue(failed())
            assertEquals(backup, next())
            HomeReach.connected(homes, h, HomeNetwork.now(app), backup)
            assertEquals("the last working address", backup, next())
            assertTrue("the dashboard was there and lost its connection", failed())
            assertEquals(remote, next())
            HomeNetwork.read = { net }
            assertEquals(local, next())
        } finally {
            HomeNetwork.read = read
            HomeReach.reset()
        }
    }

    @Test fun reorderingKeepsTheOriginalDashboardAndSignInThroughPanelMode() {
        setUp()
        assertTrue(HomesMove.toPocket(prefs()))
        val homes = prefs().homes!!
        val original = homes.current!!
        val signIn = homes.signIn(original.id)!!
        val second = manualRoute(Where.AWAY, "https://harbour.example", false)
        val first = manualRoute(Where.AWAY, "https://backup.example", false)
        assertTrue(homes.change(original.id) {
            it.replaceRoute(null, second).replaceRoute(null, first).shift(first.url, -2)
        })
        assertTrue(HomesMove.toPanel(prefs()))
        assertEquals(original.dashboard, prefs().urlSetting)
        assertEquals(original.address?.url, prefs().haUrl)
        assertEquals(signIn.refreshToken, prefs().auth?.refreshToken)
        assertTrue(HomesMove.toPocket(prefs()))
        val restored = prefs().homes!!.current!!
        assertEquals(original.id, restored.id)
        assertEquals(original.dashboard, restored.dashboard)
        assertEquals(original.address, restored.address)
        assertEquals(listOf(first, original.routes.single(), second), restored.routes)
        assertEquals(signIn.refreshToken, homes.signIn(original.id)?.refreshToken)
    }

    @Test fun aSecondAddressOutlastsARestartAndTheWayThroughAWallPanel() {
        setUp()
        HomesMove.toPocket(prefs())
        val id = prefs().homeId!!
        val other = HomeAddress("https://harbour.example", "manual", checked = true)
        assertTrue(prefs().homes!!.change(id) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, other))) })
        assertEquals(other, prefs().homes!!.get(id)!!.alternatives.single().address)
        assertEquals(Where.AT_HOME, prefs().homes!!.get(id)!!.baseAt)
        HomesMove.toPanel(prefs())
        assertFalse("nothing of it is the panel's", app.getSharedPreferences("kiosk", 0).all.toString().contains("harbour.example"))
        HomesMove.toPocket(prefs())
        assertEquals(other, prefs().homes!!.get(id)!!.alternatives.single().address)

        HomesMove.toPanel(prefs())
        prefs().auth = signIn("another")
        HomesMove.toPocket(prefs())
        assertTrue("whether someone typed its http:// goes along", prefs().homes!!.move(id, local, "manual", plain = true))
        HomesMove.toPanel(prefs())
        HomesMove.toPocket(prefs())
        assertEquals(HomeAddress(local, "manual", checked = true, plain = true), prefs().homes!!.get(id)!!.address)
        assertEquals("signed in anew there: to be checked again", other.copy(checked = false), prefs().homes!!.get(id)!!.alternatives.single().address)
        assertTrue(prefs().homes!!.clear())
        assertFalse(app.getSharedPreferences("homes", 0).all.toString().contains("harbour.example"))
    }

    /**
     * A panel follows the Home Assistant with the id it remembers when that one moves (HaChoice). So the id goes where the
     * address goes, both ways: one left behind from another home would take the panel to that one.
     */
    @Test fun theIdOfAHomeAssistantStaysWithItsAddress() {
        val away = "http://192.0.2.20:8123"
        val moved = HaService("id-one", "Harbour House", listOf("http://192.0.2.11:8123"))
        fun step() = prefs().run { HaChoice.of(moved, haUrl, haUrlId, signedInAt, fromMdns = haUrlSource == "mdns") }
        setUp()
        assertTrue("its own, at a new address", step() is HaChoice.Step.Own)
        assertTrue(HomesMove.toPocket(prefs()))
        val homes = prefs().homes!!
        val one = homes.current!!.id
        val two = homes.add(away, "mdns", signIn = signIn("two", away))!!.id
        assertEquals("id-one", prefs().haUrlId)
        assertTrue(homes.open(two))
        assertNull("this one's isn't known, whatever the panel had", prefs().haUrlId)
        assertFalse("nor did anyone choose it on a panel", prefs().haUrlChosen)
        assertEquals(away, prefs().signedInAt)
        assertTrue(prefs().wouldUse(away))

        assertTrue(HomesMove.toPanel(prefs()))
        assertEquals(away, prefs().haUrl)
        assertNull(prefs().haUrlId)
        assertFalse("nor left on disk", app.getSharedPreferences("kiosk", 0).contains("ha_url_id"))
        assertFalse(prefs().haUrlChosen)
        assertEquals("another one", HaChoice.Step.Other, step())

        prefs().setHaUrl(away, "mdns", "id-two") // the panel heard it
        assertTrue(HomesMove.toPocket(prefs()))
        assertEquals("id-two", prefs().homes!!.get(two)!!.address!!.id)
        assertEquals("id-one", prefs().homes!!.get(one)!!.address!!.id)
        assertTrue(prefs().homes!!.open(one) && HomesMove.toPanel(prefs()))
        assertEquals("id-one", prefs().haUrlId)
        assertTrue("and was chosen there", prefs().haUrlChosen)
        assertTrue("its own again", step() is HaChoice.Step.Own)
    }

    @Test fun inPocketWithNoHomeNothingOfThePanelsAnswers() {
        setUp()
        assertTrue(HomesMove.toPocket(prefs()))
        assertTrue(prefs().homes!!.remove(prefs().homeId!!))
        assertEquals("on disk for the panel", "id-one", app.getSharedPreferences("kiosk", 0).getString("ha_url_id", null))
        assertNull(prefs().haUrlId)
        assertFalse(prefs().haUrlChosen)
        assertNull(prefs().signedInAt)
        assertTrue("any address will do, as before the first one", prefs().wouldUse("http://192.0.2.66:8123"))
        assertTrue("a new address starts a home", prefs().setHaUrl("http://192.0.2.20:8123", "mdns", "id-two"))
        assertEquals(HomeAddress("http://192.0.2.20:8123", "mdns", "id-two"), prefs().homes!!.current!!.address)
        assertEquals("the panel's settings stay", "id-one", app.getSharedPreferences("kiosk", 0).getString("ha_url_id", null))
    }

    /** Someone gets to another Home Assistant through Pocket, and not around the PIN in front of the panel's settings. */
    @Test fun aPanelsPinOutlastsPocketAndTrustsNoOtherHome() {
        setUp()
        fun lock() = PinLock(prefs().rawFile, home = { prefs().haBase })
        assertNull(lock().set("1234"))
        prefs().remoteControl = true
        fun bases() = listOf(KioskPrefs.AUTO, "$local/", "http://192.0.2.77:8123/x").map { prefs().baseOf(it) }
        val asPanel = bases()
        assertTrue(HomesMove.toPocket(prefs()))
        assertEquals("the open home answers in its place", asPanel, bases())
        val homes = prefs().homes!!
        val one = homes.current!!.id
        val away = "http://192.0.2.20:8123"
        assertTrue(homes.open(homes.add(away, "manual", signIn = signIn("two", away))!!.id))
        assertEquals("and another one with its own", away, prefs().baseOf(KioskPrefs.AUTO))

        assertTrue(HomesMove.toPanel(prefs()))
        assertEquals(away, prefs().haBase)
        assertTrue(lock().isSet)
        assertFalse("not the Home Assistant it was set with", lock().trustsHome())
        assertEquals(PinLock.Check.Ok, lock().check("1234"))
        assertTrue("the panel's own, whichever home it shows", prefs().remoteControl)
        assertTrue(HomesMove.toPocket(prefs()) && prefs().homes!!.open(one) && HomesMove.toPanel(prefs()))
        assertTrue("back at that one", lock().trustsHome())
    }

    // ---- whose the panel is, across Pocket

    private val away = "http://192.0.2.20:8123"

    /** A panel that a Home Assistant has added, at [at], known by [id]. */
    private fun added(at: String = "http://192.0.2.10:8123", id: String? = "id-one") = prefs().apply {
        setHaUrl(at, "mdns", id)
        auth = signIn("one", at)
        apiKey = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 5 })
        apiEncryption = true
        haSeen = true
        signedInPerson = "person-one"
    }

    private fun asPocket(work: (Homes) -> Unit) {
        assertTrue(HomesMove.toPocket(prefs()))
        assertNull("Pocket asks nobody", prefs().leftHome)
        work(prefs().homes!!)
        assertTrue(HomesMove.toPanel(prefs()))
    }

    private fun Homes.another(at: String, id: String?) {
        val home = add(at, "mdns", signIn = signIn("two", at))!!
        if (id != null) assertTrue(change(home.id) { it.copy(address = it.address!!.copy(id = id)) })
        assertTrue(open(home.id))
    }

    /** Another home was opened in Pocket, and the app is a wall panel again: as with any other change of its address, somebody is asked. */
    @Test fun aPanelThatComesBackFromPocketWithAnotherHomeAsksWhoseItIs() {
        for (id in listOf("id-two", null)) {
            wipe(); added()
            asPocket { it.another(away, id) }
            val left = prefs().leftHomeToAsk()!!
            assertEquals("$id", "http://192.0.2.10:8123" to "id-one", left.url to left.id)
            assertEquals(away, prefs().haBase)
            assertTrue("nothing ends before somebody said so", prefs().hasPlace)
            assertEquals("whose the sign-in is, is asked anew", "" to "person-one", prefs().signedInPerson to prefs().personBefore)
            // There and back once more, with the question open.
            asPocket { }
            assertEquals("id-one", prefs().leftHome?.id)
            assertTrue(prefs().answerLeftHome(another = true))
            assertTrue(prefs().placeEnded && !prefs().hasPlace && prefs().apiKey.isEmpty())
            assertEquals("the sign-in is the next one's", signIn("two", away), prefs().auth)
            assertNull(prefs().leftHome)
        }
    }

    /** The panel was given a home, and then another Home Assistant has its place at the same address: that home is signed out as well. */
    @Test fun theHomeThePanelWasGivenEndsWithThePlace() {
        for (case in listOf("as it was", "refused before", "signed in to the next one", "key store out")) {
            wipe(); added(at = local)
            asPocket { }
            val p = prefs()
            assertTrue(p.setHaUrl(local, "mdns", "id-two", also = dev.glassworks.discovery.HomeMoves(p).sameAddress("id-two")))
            assertTrue(p.leftHomeToAsk()!!.here)
            if (case == "refused before") p.auth = null // the next one turned it away, and nobody is signed in
            if (case == "signed in to the next one") p.auth = signIn("two")
            assertTrue(prefs().answerLeftHome(another = true))
            if (case == "key store out") keyStoreUp = false // right after it: before it, nothing could be saved at all
            assertTrue("$case: until it's done", prefs().lentEnded)
            if (case == "key store out") {
                assertFalse(case, HomesMove.endLent(prefs()))
                assertFalse("$case: no way into Pocket with it", HomesMove.toPocket(prefs()))
                assertFalse(prefs().pocket)
                keyStoreUp = true
            }
            assertTrue(case, HomesMove.toPocket(prefs())) // the app ended before anything else
            assertFalse(prefs().lentEnded)
            assertEquals(local, prefs().haBase)
            assertEquals(case, if (case == "signed in to the next one") signIn("two") else null, prefs().auth)
            assertTrue(case, prefs().homes!!.all.none { prefs().homes!!.signIn(it.id)?.refreshToken == signIn("one").refreshToken })
        }
    }

    /** It came back with the next one's home, at the same address: that one's sign-in stays, in both places. */
    @Test fun theNextOnesHomeKeepsItsSignIn() {
        wipe(); added(at = local)
        asPocket { it.another(local, "id-two") }
        assertTrue(prefs().answerLeftHome(another = true))
        assertTrue(HomesMove.endLent(prefs()))
        assertEquals(signIn("two"), prefs().auth)
        assertEquals(signIn("two"), prefs().homesFile.lent?.let { prefs().homesFile.signIn(it.id) })
    }

    /** Nobody knows the other one's id: wherever the app ends, the settings can still say it. */
    @Test fun aMoveToTheSameAddressCutOffAnywhereCanStillBeSaid() {
        cutEverywhere({ wipe(); added(at = local); HomesMove.toPocket(prefs()); prefs().homes!!.another(local, null) }, { check(HomesMove.toPanel(it)) }) { cut, _ ->
            if (prefs().pocket) assertTrue(HomesMove.toPanel(prefs()))
            assertEquals("cut at $cut", "id-one", prefs().leftHome?.id)
        }
    }

    /** Both are at homeassistant.local. */
    @Test fun anotherHomeAtTheSameAddressCanBeSaidAfterPocket() {
        wipe(); added(at = local)
        asPocket { it.another(local, "id-two") }
        assertTrue("the settings have it, and setup doesn't ask", prefs().leftHomeToAsk()!!.here)
        assertEquals("id-one", prefs().leftHome?.id)
        assertTrue(prefs().answerLeftHome(another = true))
        assertTrue(prefs().placeEndedHere)
        assertEquals(signIn("two"), prefs().auth)
        // Nobody knows the ids yet: it can be said once the panel has heard the one that's there.
        wipe(); added(at = local, id = null)
        asPocket { it.another(local, null) }
        assertNull(prefs().leftHome)
        prefs().setHaUrl(local, "mdns", "id-two")
        assertTrue(prefs().leftHomeToAsk()!!.here)
    }

    @Test fun backWithTheSameHomeNothingChanges() {
        fun kept() = prefs().run { listOf(all(this), hasPlace, apiKey, haSeen, leftHome, placeEnded, signedInPerson, personBefore) }
        wipe(); added()
        val before = kept()
        asPocket { }
        assertEquals(before, kept())
        asPocket { homes ->
            val one = homes.current!!.id
            homes.another(away, "id-two")
            assertTrue(homes.open(one))
        }
        assertEquals("another one was open in between", before, kept())
        // Its Home Assistant has another address, which Pocket made sure of: the sign-in went along.
        for (id in listOf("id-one", null)) {
            wipe(); added(id = id)
            asPocket { assertTrue(it.move(it.current!!.id, away, "manual")) }
            assertEquals(away, prefs().haBase)
            assertNull("$id", prefs().leftHome)
            assertTrue(prefs().hasPlace && !prefs().placeEnded)
            assertEquals(signIn("one", away).refreshToken, prefs().auth?.refreshToken)
            assertEquals("person-one" to null, prefs().signedInPerson to prefs().personBefore)
        }
    }

    /** The home got another address with a new sign-in there: that can be another Home Assistant. */
    @Test fun aHomeSignedInToAnewSomewhereElseAsks() {
        wipe(); added()
        asPocket { assertTrue(it.move(it.current!!.id, away, "manual", signIn("new", away))) }
        assertEquals("http://192.0.2.10:8123", prefs().leftHomeToAsk()?.url)
        assertEquals("person-one", prefs().personBefore)
        // Signed in anew where it was: the same place, and perhaps another person.
        wipe(); added()
        asPocket { it.keepSignIn(it.current!!.id, signIn("new", "http://192.0.2.10:8123")) }
        assertNull(prefs().leftHome)
        assertEquals("person-one", prefs().personBefore)
    }

    /** Removed there already: nobody loses the panel, and what was the first one's goes at once. */
    @Test fun aPanelRemovedThereStartsAfreshWithTheNext() {
        wipe(); added().run { apiEncryption = false; rawFile.edit().putBoolean(KioskPrefs.KEY_HA_REMOVED, true).commit() }
        asPocket { it.another(away, "id-two") }
        assertTrue(prefs().placeEnded)
        assertEquals(signIn("two", away), prefs().auth)
    }

    /** "Reset the panel" keeps the key: who has it is remembered with it, whichever home is open and whatever comes next. */
    @Test fun aResetRemembersWhoHasThePanelAlsoAfterPocket() {
        fun after(reset: () -> Unit) {
            reset()
            assertTrue(prefs().apiEncryption)
            prefs().setHaUrl(away, "mdns", "id-two")
            assertEquals("id-one", prefs().leftHomeToAsk()?.id)
            assertEquals("http://192.0.2.10:8123", prefs().leftHome?.url)
        }
        wipe(); added()
        asPocket { it.another(away, "id-two") }
        after { prefs().auth = null; assertTrue(prefs().resetSettings()) }
        wipe(); added()
        assertTrue(HomesMove.toPocket(prefs()))
        prefs().homes!!.another(away, "id-two")
        after { assertTrue(prefs().resetSettings()) }
    }

    /** The app can end anywhere on the way, and the same step again gets there, with the question. */
    @Test fun aMoveToAnotherHomeCutOffAnywhereStillAsks() {
        fun pocket() { added(); HomesMove.toPocket(prefs()); prefs().homes!!.another(away, "id-two") }
        cutEverywhere({ wipe(); pocket() }, { check(HomesMove.toPanel(it)) }) { cut, _ ->
            if (prefs().pocket) assertTrue(HomesMove.toPanel(prefs()))
            assertEquals("cut at $cut", "id-one", prefs().leftHomeToAsk()?.id)
            assertEquals("cut at $cut", signIn("two", away), prefs().auth)
            assertEquals("cut at $cut", "person-one", prefs().personBefore)
        }
    }

    /** A `.local` home that Android 11 reaches at its IP address: the panel has the same sign-in, for that one. */
    @Test @Config(sdk = [30])
    fun signingOutAsAPanelEndsTheHomesSignInWhicheverAddressThePanelHadItFor() {
        setUp()
        HomesMove.toPocket(prefs())
        val one = prefs().homeId!!
        HomesMove.toPanel(prefs())
        val panels = prefs().auth!!
        assertEquals("http://192.0.2.10:8123", panels.haBase)
        assertEquals(local, prefs().homesFile.signIn(one)!!.haBase)
        assertTrue(HomesMove.signedOutAsPanel(prefs(), panels))
        prefs().auth = null
        HomesMove.toPocket(prefs())
        assertEquals(one, prefs().homeId)
        assertNull("still signed out", prefs().auth)
    }

    /** Or signed in anew as a panel: another token, at the same Home Assistant. */
    @Test fun signingOutOfANewSignInAsAPanelEndsTheHomesToo() {
        setUp()
        HomesMove.toPocket(prefs())
        HomesMove.toPanel(prefs())
        assertTrue(HomesMove.signedOutAsPanel(prefs(), signIn("anew")))
        prefs().auth = null
        HomesMove.toPocket(prefs())
        assertNull(prefs().auth)
    }

    @Test fun aPanelSignedOutOrSetToAnotherHomeAssistantIsNotTheHomeItWas() {
        setUp()
        HomesMove.toPocket(prefs())
        val one = prefs().homeId!!
        HomesMove.toPanel(prefs())
        assertTrue(HomesMove.signedOutAsPanel(prefs(), signIn("one"))) // as HaAuth does
        prefs().auth = null
        HomesMove.toPocket(prefs())
        assertEquals(one, prefs().homeId)
        assertNull("that sign-in is over", prefs().auth)

        prefs().auth = signIn("one-again")
        HomesMove.toPanel(prefs())
        val elsewhere = "http://192.0.2.77:8123"
        prefs().auth = null
        prefs().urlSetting = "$elsewhere/"
        prefs().auth = signIn("three", elsewhere)
        HomesMove.toPocket(prefs())
        assertNotEquals(one, prefs().homeId)
        assertEquals(signIn("three", elsewhere), prefs().auth)
        assertEquals("the home it was stays, signed in", signIn("one-again"), prefs().homes!!.signIn(one))
    }

    // ---- a login page before there's a home

    @Test fun aLoginPageHasAPlaceOfItsOwnThatItsHomeKeeps() {
        setUp()
        HomesMove.toPocket(prefs())
        val homes = prefs().homes!!
        assertEquals("", homes.pageSpace)
        val space = homes.newSpace()
        assertEquals(space, homes.pageSpace)
        assertEquals("not while its page is up", emptyList<String>(), homes.spacesGone)
        val two = homes.add(local, "manual", signIn = signIn("two"), space = space)!!
        homes.endSpace()
        assertEquals(space, two.space)
        assertEquals(emptyList<String>(), homes.spacesGone)
        assertEquals("the open home's again", "", homes.pageSpace)

        val left = homes.newSpace()
        homes.endSpace()
        assertEquals("nobody signed in, or the app was killed", listOf(left), prefs().homes!!.spacesGone)
        homes.spacesCleared(listOf(left))
        assertEquals(emptyList<String>(), homes.spacesGone)
    }

    // ---- cut off anywhere

    private class Killed : RuntimeException()

    /** The app's files, whose process ends just before write number [left] reaches the disk. */
    private class Dying(base: Context, var left: Int) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        private val files = HashMap<String, SharedPreferences>()
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = files.getOrPut(name) {
            val real = super.getSharedPreferences(name, mode)
            wrap(SharedPreferences::class.java, real) { m, r -> if (m == "edit") editor(r as SharedPreferences.Editor) else r }
        }

        private fun editor(real: SharedPreferences.Editor): SharedPreferences.Editor {
            lateinit var self: SharedPreferences.Editor
            self = wrap(SharedPreferences.Editor::class.java, real, before = { if (it == "commit" || it == "apply") if (left-- <= 0) throw Killed() }) { _, r -> if (r === real) self else r }
            return self
        }

        @Suppress("UNCHECKED_CAST")
        private fun <T : Any> wrap(type: Class<T>, real: T, before: (String) -> Unit = {}, answer: (String, Any?) -> Any?): T =
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, args ->
                before(m.name)
                answer(m.name, MethodHandles.lookup().unreflect(m).bindTo(real).invokeWithArguments(args?.asList().orEmpty()))
            } as T
    }

    /** While [full], what's written to [file] (with [only]: when that setting is in it) stays in memory and never reaches the disk, and Android says so. */
    private class Full(base: Context, private val file: String, private val only: String? = null) : ContextWrapper(base) {
        var full = false
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val real = super.getSharedPreferences(name, mode)
            return if (name != file) real else object : SharedPreferences by real { override fun edit() = editor(real.edit()) }
        }

        private fun editor(e: SharedPreferences.Editor) = object : SharedPreferences.Editor by e {
            private var counts = only == null
            private fun on(key: String, put: () -> Unit) = apply { if (key == only) counts = true; put() }
            override fun putBoolean(key: String, value: Boolean) = on(key) { e.putBoolean(key, value) }
            override fun putString(key: String, value: String?) = on(key) { e.putString(key, value) }
            override fun putLong(key: String, value: Long) = on(key) { e.putLong(key, value) }
            override fun putInt(key: String, value: Int) = on(key) { e.putInt(key, value) }
            override fun remove(key: String) = on(key) { e.remove(key) }
            override fun commit() = e.commit() && !(full && counts)
        }
    }

    /** Runs [step] cut off before its 1st write, its 2nd, … until it gets through, each time from [start]. Returns how often it was cut. */
    private fun cutEverywhere(start: () -> Unit, step: (KioskPrefs) -> Unit, check: (cut: Int, whole: Boolean) -> Unit): Int {
        for (writes in 0..40) {
            wipe()
            start()
            val whole = try { step(prefs(Dying(app, writes))); true } catch (e: Killed) { false }
            check(writes, whole)
            if (whole) return writes
        }
        throw AssertionError("never got through")
    }

    @Test fun noSignInIsLostWhenTheMoveIsCutOffAnywhere() {
        val whole = { p: KioskPrefs -> all(p) }
        wipe()
        val expected = whole(setUp())
        fun pocket() { setUp(); HomesMove.toPocket(prefs()) }

        val toPocket = cutEverywhere({ setUp() }, { check(HomesMove.toPocket(it)) }) { cut, _ ->
            assertEquals("into Pocket, cut at $cut", expected, all(prefs()))
            // Whatever mode it woke up in, the same step again gets there.
            if (!prefs().pocket) assertTrue(HomesMove.toPocket(prefs()))
            assertEquals(expected, all(prefs()))
            assertEquals("one home", 1, prefs().homes!!.all.size)
        }
        assertTrue("$toPocket writes", toPocket >= 3)

        cutEverywhere({ setUp(); rawPocket() }, { it.homes!!.all }) { cut, _ ->
            assertEquals("a Pocket from before homes, cut at $cut", expected, all(prefs()))
            assertEquals(1, prefs().homes!!.all.size)
        }

        cutEverywhere(::pocket, { check(HomesMove.toPanel(it)) }) { cut, _ ->
            assertEquals("into the panel, cut at $cut", expected, all(prefs()))
            if (prefs().pocket) assertTrue(HomesMove.toPanel(prefs()))
            assertEquals(expected, all(prefs()))
        }

        cutEverywhere({ pocket(); HomesMove.toPanel(prefs()) }, { check(HomesMove.toPocket(it)) }) { cut, _ ->
            assertEquals("back into Pocket, cut at $cut", expected, all(prefs()))
            if (!prefs().pocket) assertTrue(HomesMove.toPocket(prefs()))
            assertEquals(expected, all(prefs()))
            assertEquals("still one home", 1, prefs().homes!!.all.size)
        }
    }

    /** Nothing but the address says that it's the same home. Another one there is another home all the same. */
    @Test fun aMoveCutOffWithNobodySignedInMakesNoSecondHome() {
        fun signedOut() = setUp().apply { auth = null }
        val expected = all(signedOut())
        val writes = cutEverywhere({ signedOut() }, { check(HomesMove.toPocket(it)) }) { cut, _ ->
            if (!prefs().pocket) assertTrue(HomesMove.toPocket(prefs()))
            assertEquals("cut at $cut", expected, all(prefs()))
            assertEquals("one home, cut at $cut", 1, prefs().homes!!.all.size)
        }
        assertTrue("$writes writes", writes >= 2)
    }

    /** Pocket's setup ends, killed before any of its writes. The next start goes on, and someone picks another home then. */
    @Test fun aFirstRunEndsWithOneHomeWhereverItIsCutOff() {
        val other = "http://192.0.2.77:8123"
        fun finish(c: Context, base: String, who: String) {
            assertTrue(SetupHome.save(c, SetupHome(base, "manual", auth = signIn(who, base), dashboard = "garden")))
            assertTrue(HomesMove.toPocket(KioskPrefs(c)))
        }
        val haAuth = HaAuthForATest(app)
        val real = SetupHome.revoke
        SetupHome.revoke = { _, _ -> }
        try {
            for (writes in 0..40) {
                wipe()
                val whole = try { finish(Dying(app, writes), local, "one"); true } catch (e: Killed) { false }
                val pocket = KioskPrefs(app).pocket
                if (!pocket) finish(app, other, "two")
                val home = KioskPrefs(app).homes!!.all.single()
                assertEquals("cut at $writes", if (pocket) local else other, home.base)
                assertEquals("cut at $writes", signIn(if (pocket) "one" else "two", home.base!!), KioskPrefs(app).auth)
                if (whole) return assertTrue("$writes writes", writes > 4)
            }
            throw AssertionError("never got through")
        } finally {
            SetupHome.revoke = real
            haAuth.end()
        }
    }

    @Test fun aHomeNeverHasAnothersSignInWhenAChangeIsCutOff() {
        lateinit var one: String
        lateinit var two: String
        fun both() {
            setUp()
            HomesMove.toPocket(prefs())
            one = prefs().homeId!!
            two = prefs().homes!!.add(local, "manual", signIn = signIn("two"))!!.id
        }
        // What each step leaves: the home that's open, and the homes with their sign-ins. Before it, both, with the first open.
        fun left(): Pair<String?, Map<String, StoredAuth?>> = prefs().homes!!.run { current?.id to all.associate { it.id to signIn(it.id) } }
        fun check(name: String, step: (Homes) -> Unit, after: () -> Pair<String?, Map<String, StoredAuth?>>) = cutEverywhere(::both, { step(it.homes!!) }) { cut, whole ->
            val before = one to mapOf(one to signIn("one"), two to signIn("two"))
            // All of it or nothing. A removal cut off later, as it clears the home's caches, is done all the same.
            assertTrue("$name, cut at $cut: ${left()}", left() == after() || !whole && left() == before)
            assertEquals("$name, cut at $cut", if (left().first == one) left().second[one] else signIn("two"), prefs().auth)
        }
        check("open", { it.open(two) }) { two to mapOf(one to signIn("one"), two to signIn("two")) }
        check("remove", { it.remove(one) }) { two to mapOf(two to signIn("two")) }
        check("sign out", { it.keepSignIn(one, null) }) { one to mapOf(one to null, two to signIn("two")) }
        check("sign in again", { it.keepSignIn(two, signIn("two-again")) }) { one to mapOf(one to signIn("one"), two to signIn("two-again")) }
    }

    /** Storage is full, say: Android then still has the new mode in memory, and the old one on disk. */
    @Test fun aModeThatCouldntBeSavedIsNotTheAppsMode() {
        val app = Full(app, "kiosk", only = "pocket")
        val expected = all(setUp(prefs(app)))
        app.full = true
        assertFalse(HomesMove.toPocket(prefs(app)))
        assertFalse(prefs(app).pocket)
        assertEquals("a panel, signed in", expected, all(prefs(app)))
        app.full = false
        assertTrue(HomesMove.toPocket(prefs(app)))
        app.full = true
        assertFalse(HomesMove.toPanel(prefs(app)))
        assertTrue(prefs(app).pocket)
        assertEquals(expected, all(prefs(app)))
        app.full = false
        assertTrue(HomesMove.toPanel(prefs(app)))
        assertEquals(expected, all(prefs(app)))
        assertEquals("one home all along", 1, prefs(app).homesFile.all.size)
    }

    /** All or nothing also here: what isn't on disk isn't so in memory either. */
    @Test fun aChangeOfHomesThatCouldntBeSavedChangesNothing() {
        val app = Full(app, "homes")
        setUp(prefs(app))
        assertTrue(HomesMove.toPocket(prefs(app)))
        val homes = prefs(app).homes!!
        val one = homes.current!!.id
        val two = homes.add(local, "manual", signIn = signIn("two"))!!.id
        fun state() = listOf(homes.all, homes.current, homes.signIn(one), homes.signIn(two), homes.spacesGone, all(prefs(app)))
        val before = state()
        app.full = true
        assertFalse(homes.open(two))
        assertEquals("open", before, state())
        assertFalse(homes.change(one) { it.copy(name = "Harbour House") })
        assertEquals("change", before, state())
        assertNull(homes.add("http://192.0.2.20:8123", "manual"))
        assertEquals("add", before, state())
        assertTrue(runCatching { homes.keepSignIn(one, null) }.isFailure)
        assertEquals("sign out", before, state())
        assertFalse(homes.remove(two))
        assertEquals("remove", before, state())
        assertFalse(homes.clear())
        assertEquals("reset", before, state())
        app.full = false
        assertTrue(homes.open(two))
        assertEquals(two, prefs(app).homeId)
    }

    @Test fun theOldPlaceKeepsTheSignInUntilTheNewOneIsWritten() {
        val app = Full(app, "homes")
        val expected = all(setUp(prefs(app)))
        rawPocket()
        app.full = true
        repeat(3) {
            assertNull("not moved", prefs(app).homes)
            assertEquals("signed in all the same", expected, all(prefs(app)))
        }
        assertTrue("the only copy on disk", app.getSharedPreferences("auth", 0).contains("refresh_token"))
        app.full = false
        assertNotNull(prefs(app).homes)
        assertEquals(expected, all(prefs(app)))
    }

    // ---- the key store out

    @Test fun withTheKeyStoreOutTheAppGoesOnAsBeforeAndMovesLater() {
        val before = all(setUp())
        rawPocket()
        keyStoreUp = false
        assertNull("nothing is moved that can't be read", prefs().homes)
        assertEquals("$local/lovelace/hall", prefs().urlSetting)
        assertNull(prefs().auth)
        keyStoreUp = true
        assertEquals(before, all(prefs()))
        assertNotNull(prefs().homes)
    }

    @Test fun withTheKeyStoreOutNoSignInReplacesTheOthers() {
        setUp()
        HomesMove.toPocket(prefs())
        val homes = prefs().homes!!
        val two = homes.add(local, "manual")!!
        keyStoreUp = false
        val cold = prefs().homes!!
        assertThrows(SignInNotStored::class.java) { cold.keepSignIn(two.id, signIn("two")) }
        assertThrows(SignInNotStored::class.java) { cold.keepSignIn(homes.current!!.id, null) }
        assertNull(cold.add(local, "manual", signIn = signIn("three")))
        assertFalse(cold.remove(two.id))
        assertFalse("the panel would have none", HomesMove.toPanel(prefs()))
        assertTrue(prefs().pocket)
        keyStoreUp = true
        assertEquals(signIn("one"), prefs().auth)
        assertEquals(2, prefs().homes!!.all.size)
    }

    @Test fun withTheKeyStoreOutAPanelStaysOneSoNothingOfItIsLeftBehind() {
        setUp()
        HomesMove.toPocket(prefs())
        HomesMove.toPanel(prefs())
        prefs().urlSetting = "$local/wall"
        keyStoreUp = false
        assertFalse(HomesMove.toPocket(prefs()))
        assertFalse(prefs().pocket)
        assertEquals("$local/wall", prefs().urlSetting)
        keyStoreUp = true
        assertTrue(HomesMove.toPocket(prefs()))
        assertEquals("$local/wall", prefs().urlSetting)
        assertEquals(signIn("one"), prefs().auth)
    }

    @Test fun aFactoryResetForgetsEveryHomeAndStillKnowsWhatTheBrowserHasToClear() {
        setUp()
        HomesMove.toPocket(prefs())
        val removed = prefs().homes!!.add(local, "manual")!!
        prefs().homes!!.remove(removed.id)
        val two = prefs().homes!!.add(local, "manual", signIn = signIn("two"))!!
        HomesMove.toPanel(prefs())
        assertTrue(prefs().resetSettings())
        val contexts = listOf("", two.space).flatMap { listOf("web_context:$it", "retired_web_context:$it") }.toSet()
        assertEquals("nothing but that", contexts + "spaces_gone", app.getSharedPreferences("homes", 0).all.keys)
        assertEquals(listOf(removed.space, two.space), prefs().homesFile.spacesGone)
        prefs().homesFile.spacesCleared(listOf(removed.space, two.space))
        assertEquals(contexts, app.getSharedPreferences("homes", 0).all.keys)
        setUp()
        HomesMove.toPocket(prefs())
        assertEquals("a new start: the first home has the app's own place", "", prefs().homes!!.current!!.space)
    }

    /** A listener that waits for another thread, which needs the store too. */
    @Test fun aListenerMayWaitForTheStore() {
        setUp()
        HomesMove.toPocket(prefs())
        val homes = prefs().homes!!
        var read: Home? = null
        val listener = {
            val t = Thread { homes.change(homes.current!!.id) { it.copy(name = "Harbour House") }; read = homes.current }.apply { start() }
            t.join(5_000)
        }
        Homes.addListener(listener)
        try {
            homes.change(homes.current!!.id) { it.copy(dark = false) }
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            Homes.removeListener(listener)
        }
        assertEquals("Harbour House", read?.name)
    }
}
