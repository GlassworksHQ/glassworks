/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.glassworks.KioskPrefs
import dev.glassworks.SignInNotStored
import dev.glassworks.auth.StoredAuth
import dev.glassworks.secrets.SecretStore
import dev.glassworks.theme.Themes
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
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

    /** A panel, or Pocket before it knew homes, set up to the last setting that is about its Home Assistant. */
    private fun setUp(p: KioskPrefs = prefs()) = p.apply {
        urlSetting = "$local/lovelace/hall"
        setHaUrl("http://192.0.2.10:8123", "mdns")
        dashboardsJson = """[{"url_path":"garden","title":"Garden"}]"""
        haColors = Themes.GLASSWORKS.dark
        haDark = true
        auth = signIn("one")
    }

    /** All that [KioskPrefs] says of its Home Assistant. */
    private fun all(p: KioskPrefs) = listOf(p.urlSetting, p.haUrl, p.haUrlSource, p.url, p.haBase, p.dashboardsJson, p.haColors, p.haDark, p.auth, p.hasAuth)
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
        assertFalse("the id says nothing of the address", home.id.contains("192") || home.id.contains("home"))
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

    @Test fun aPanelSignedOutOrSetToAnotherHomeAssistantIsNotTheHomeItWas() {
        setUp()
        HomesMove.toPocket(prefs())
        val one = prefs().homeId!!
        HomesMove.toPanel(prefs())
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
                answer(m.name, try { m.invoke(real, *(args ?: emptyArray())) } catch (e: InvocationTargetException) { throw e.targetException })
            } as T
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

    @Test fun aHomeNeverHasAnothersSignInWhenAChangeIsCutOff() {
        lateinit var one: String
        lateinit var two: String
        fun both() {
            setUp()
            HomesMove.toPocket(prefs())
            one = prefs().homeId!!
            two = prefs().homes!!.add(local, "manual", signIn = signIn("two"))!!.id
        }
        fun paired() {
            val h = prefs().homes!!
            for ((id, who) in listOf(one to "one", two to "two")) h.signIn(id)?.let { assertEquals(signIn(who), it) }
            assertEquals(h.current?.let { h.signIn(it.id) }, prefs().auth)
        }
        for (step in listOf<(Homes) -> Unit>({ it.open(two) }, { it.remove(one) }, { it.keepSignIn(one, null) }, { it.keepSignIn(two, signIn("two")) })) {
            cutEverywhere(::both, { step(it.homes!!) }) { _, _ -> paired() }
        }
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

    @Test fun aFactoryResetForgetsEveryHome() {
        setUp()
        HomesMove.toPocket(prefs())
        prefs().homes!!.add(local, "manual", signIn = signIn("two"))
        HomesMove.toPanel(prefs())
        assertTrue(prefs().resetSettings())
        assertEquals(emptyMap<String, Any>(), app.getSharedPreferences("homes", 0).all)
    }
}
