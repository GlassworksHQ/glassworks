/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.StoredAuth
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.testing.AuthThread
import dev.glassworks.testing.FakeAndroidKeyStore
import dev.glassworks.ui.Mockup
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** "Dashboard sign-in" on the panel's settings page, and its *Sign out*: the same way out as Home Assistant's own button. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SignOutRowTest {
    private val app = RuntimeEnvironment.getApplication()
    private val revoked = CopyOnWriteArrayList<String>()
    private val left = AtomicInteger()
    private val listener: () -> Unit = { left.incrementAndGet() }
    private val authPrefs = HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }
    private val runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
    private lateinit var ha: HttpServer
    private lateinit var prefs: KioskPrefs
    private var closed = 0

    private val base get() = "http://127.0.0.1:${ha.address.port}"

    /** What the settings keep of a sign-out for the whole process. */
    private fun kept(name: String) = S1Settings::class.java.getDeclaredField(name).apply { isAccessible = true }
    private val waiting get() = kept("signingOuts").get(S1Settings) as AtomicInteger

    @Before fun setUp() {
        AuthThread.renew()
        waiting.set(0)
        FakeAndroidKeyStore.install()
        ha = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/auth/revoke") { x ->
                revoked += x.requestBody.readBytes().toString(Charsets.UTF_8)
                x.sendResponseHeaders(200, -1)
                x.close()
            }
            start()
        }
        prefs = KioskPrefs(app)
        HaAuth.init(app)
        authPrefs.set(HaAuth, prefs)
        HaAuth.addPersonListener(listener)
        prefs.setHaUrl(base, "mdns", "id-home")
    }

    @After fun tearDown() {
        // An answer that comes late would be the next test's.
        until("every sign-out is answered") { waiting.get() == 0 }
        kept("signInLeftAt").setInt(S1Settings, -1)
        HaAuth.removePersonListener(listener)
        runCatching { prefs.auth = null }
        ha.stop(0)
        FakeAndroidKeyStore.uninstall()
    }

    private fun signIn(at: String = base) { prefs.auth = StoredAuth(at, "http://192.0.2.10:8099/", "made-up-refresh-token") }

    private fun model() = S1Settings.model(runtime, prefs, emptyList(), deviceSettings = false, fullScreen = {}, signedOut = { closed++ }, context = app)

    /** The row in the page's model: a button, only who it is, or none. */
    private fun row(): SettingsItem? = model().sections.single { it.id == "dashboard" }.items.firstOrNull {
        it is SettingsItem.Action && it.title == CoreSettings.ACCOUNT_TITLE || it is SettingsItem.Info && it.title() == CoreSettings.ACCOUNT_TITLE
    }

    private fun menu(): KioskSettingsOverlay = Mockup.show(KioskSettingsOverlay(Mockup.activity())).also { o ->
        o.reload = ::model
        o.show(model())
        o.previewSection("dashboard")
        Mockup.idle()
        Mockup.layout(o)
    }

    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun words(v: View) = views(v).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun button(v: View, text: String) = views(v).filterIsInstance<TextView>().filter { it.isShown && it.isClickable && it.text.toString() == text }.toList()

    private fun until(what: String, holds: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!holds()) { assertTrue(what, System.nanoTime() < end); Mockup.idle(); Thread.sleep(5) }
        Mockup.idle()
    }

    /** Asks with the row's button and answers with the question's [answer]. */
    private fun answer(o: KioskSettingsOverlay, answer: String) {
        button(o, "Sign out").single().performClick()
        Mockup.idle()
        Mockup.layout(o)
        assertTrue("${words(o)}", "Sign this panel out?" in words(o))
        button(o.previewSheet()!!, answer).single().performClick()
        Mockup.idle()
    }

    @Test fun theButtonIsThereOnlyWhereTheresASignInToEnd() {
        assertNull("nobody is signed in", row())
        signIn()
        assertEquals("Sign out", (row() as SettingsItem.Action).label)
        signIn("http://192.0.2.77:8123")
        assertNull("the sign-in is for an address the panel left", row())
        // A page drawn without the app behind it, as a preview is, only says who it is.
        val preview = CoreSettings(prefs, "1.0.0", status = { "" }, deviceSettings = null, licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {},
            hardware = MenuFixture.S1_HARDWARE, account = { "Signed in as Alex" }).sections().values.flatMap { it.items }
        assertTrue(preview.any { it is SettingsItem.Info && it.title() == CoreSettings.ACCOUNT_TITLE })
        assertFalse(preview.any { it is SettingsItem.Action && it.title == CoreSettings.ACCOUNT_TITLE })
    }

    @Test fun pocketHasItsOwnWayOut() {
        signIn()
        assertNotNull(row())
        app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        prefs = KioskPrefs(app)
        authPrefs.set(HaAuth, prefs)
        assertNotNull("its homes", prefs.homes)
        assertFalse("${row()}", row() is SettingsItem.Action)
    }

    @Test fun noChangesNothing() {
        signIn()
        val o = menu()
        answer(o, "Cancel")
        assertNull("the question is gone", o.previewSheet())
        assertTrue(o.isShowing && HaAuth.signedIn)
        assertEquals(1, button(o, "Sign out").size)
        assertEquals(listOf(0, 0, 0), listOf(revoked.size, left.get(), closed))
    }

    @Test fun yesEndsTheSignInHereAndInHomeAssistantAndNothingElse() {
        signIn()
        prefs.urlSetting = "$base/lovelace/hall"
        prefs.apiKey = "bWFkZS11cA=="
        prefs.apiEncryption = true
        prefs.haSeen = true
        prefs.hideHeader = false
        fun kept() = listOf(prefs.urlSetting, prefs.apiKey, prefs.apiEncryption, prefs.haSeen, prefs.hideHeader, prefs.haBase, prefs.haUrlId, prefs.hasPlace)
        val before = kept()
        val o = menu()
        answer(o, "Sign out")
        until("the menu makes room for the sign-in") { closed == 1 }
        assertFalse(HaAuth.signedIn)
        assertNull(prefs.auth)
        assertEquals("Home Assistant ended it", listOf("token=made-up-refresh-token"), revoked.toList())
        assertEquals("the person's messages go", 1, left.get())
        assertEquals(before, kept())
        assertNull("and the row with it", row())
        assertTrue("${words(o)}", CoreSettings.ACCOUNT_TITLE !in words(o))
    }

    /** A second tap before the first is through, or a page that's still open somewhere. */
    @Test fun twiceInARowDoesNothingMore() {
        signIn()
        val row = row() as SettingsItem.Action
        val said = CopyOnWriteArrayList<String>()
        repeat(2) { row.run { said += it.toString() } }
        until("both answered") { said.size == 2 && closed == 2 }
        row.run { said += it.toString() }
        until("and a late one") { said.size == 3 }
        assertEquals(listOf("null", "null", "null"), said.toList())
        assertEquals(1, revoked.size)
        assertFalse(HaAuth.signedIn)
    }

    @Test fun withoutAConnectionItSignsOutHereAndSaysWhatIsLeftToDoThere() {
        signIn()
        ha.stop(0)
        val o = menu()
        answer(o, "Sign out")
        val left = "Signed out here, but Home Assistant didn't confirm it. Remove this sign-in there too: your profile → Security → Refresh tokens."
        until("it says so: ${words(o)}") { left in words(o) }
        assertFalse(HaAuth.signedIn)
        assertEquals(1, this.left.get())
        assertEquals("the page stays, to be read", 0, closed)
        o.refresh() // drawn again every couple of seconds
        Mockup.layout(o)
        assertEquals("once, in the row's place: ${words(o)}", 1, words(o).count { it == left })
        assertTrue(o.isShowing && button(o, "Sign out").isEmpty())
        assertEquals("on Manage as well", left, (row() as SettingsItem.Info).detail())
        signIn()
        HaAuth.signInStored("Signed in again")
        prefs.auth = null
        assertNull("until somebody signs in, also when nobody looked at the page meanwhile", row())
    }

    /** The first press has something left to do there: the menu stays for it, whoever signs out after that. */
    @Test fun twiceWithHomeAssistantOffKeepsWhatIsLeftToDo() {
        signIn()
        ha.stop(0)
        val row = row() as SettingsItem.Action
        val said = CopyOnWriteArrayList<String>()
        repeat(2) { row.run { said += it.toString() } }
        until("both answered") { said.size == 2 }
        repeat(20) { Mockup.idle(); Thread.sleep(5) }
        assertEquals("$said", 0, closed)
        assertTrue("$said", said.all { "Refresh tokens" in it })
        val other = AtomicInteger()
        HaAuth.signOut("Home Assistant button") { other.incrementAndGet() }
        until("another sign-out") { other.get() == 1 }
        assertTrue("it's still to do", "Refresh tokens" in (row() as SettingsItem.Info).detail())
        signIn()
        HaAuth.signInStored("Signed in again")
        HaAuth.signOut("Home Assistant button") { other.incrementAndGet() }
        until("and out") { other.get() == 2 }
        assertNull("somebody had signed in", row())
    }

    /** The page is drawn again while Home Assistant takes its time: no second press until it has answered. */
    @Test fun theButtonIsOffAsLongAsItWaits() {
        signIn()
        val gate = java.util.concurrent.CountDownLatch(1)
        ha.removeContext("/auth/revoke")
        ha.createContext("/auth/revoke") { x -> gate.await(8, java.util.concurrent.TimeUnit.SECONDS); x.sendResponseHeaders(503, -1); x.close() }
        val o = menu()
        try {
            answer(o, "Sign out")
            assertFalse(button(o, "Sign out").single().isEnabled)
            o.previewSection("screen"); Mockup.idle()
            o.previewSection("dashboard"); Mockup.idle(); Mockup.layout(o)
            assertFalse("drawn again", button(o, "Sign out").single().isEnabled)
        } finally { gate.countDown() }
        until("answered: ${words(o)}") { words(o).any { "Refresh tokens" in it } }
        // One that couldn't be done can be pressed again.
        signIn()
        HaAuth.signInStored("Signed in again")
        o.show(model()); o.previewSection("dashboard"); Mockup.idle(); Mockup.layout(o)
        assertTrue(button(o, "Sign out").single().isEnabled)
    }

    /** Some answers get lost. The button is only off while the menu stays open, and only on its own page. */
    @Test fun anActionThatNeverAnswersCanBeRunAgainOnceTheMenuOpensAnew() {
        val runs = ArrayList<(String?) -> Unit>()
        fun page(id: String) = dev.glassworks.pane.SettingsSection(id, id, listOf(SettingsItem.Action("Try it", { "" }, "Go") { done -> runs += done }))
        val m = KioskSettingsOverlay.Model(listOf(page("one"), page("two")), "1.0.0")
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        fun open(id: String): TextView {
            o.show(m); o.previewSection(id); Mockup.idle(); Mockup.layout(o)
            return button(o, "Go").single()
        }
        open("one").performClick()
        assertFalse(open("one").isEnabled)
        assertTrue("the other page has its own", open("two").isEnabled)
        o.hide(); Mockup.idle()
        open("one").run { assertTrue(isEnabled); performClick() }
        runs[0](null) // the first answer after all
        Mockup.idle()
        assertFalse("the second run is still out", open("one").isEnabled)
        runs[1](null)
        Mockup.idle()
        assertTrue(open("one").isEnabled)
    }

    /** Somebody signs in again before Home Assistant has answered: the one before did go, and nothing is wrong. */
    @Test fun aSignInMeanwhileIsNoProblemOfTheSignOut() {
        signIn()
        val gate = java.util.concurrent.CountDownLatch(1)
        ha.removeContext("/auth/revoke")
        ha.createContext("/auth/revoke") { x -> gate.await(8, java.util.concurrent.TimeUnit.SECONDS); x.sendResponseHeaders(200, -1); x.close() }
        val said = CopyOnWriteArrayList<String>()
        try {
            (row() as SettingsItem.Action).run { said += it.toString() }
            prefs.auth = StoredAuth(base, "http://192.0.2.10:8099/", "made-up-next-token")
            HaAuth.signInStored("Signed in again")
        } finally { gate.countDown() }
        until("answered") { said.isNotEmpty() }
        assertEquals(listOf("null"), said.toList())
        assertEquals("made-up-next-token", prefs.auth?.refreshToken)
    }

    /** The app ended before Home Assistant had answered: the page says what's left to do there, as it would have without that. */
    @Test fun afterARestartTheRowSaysWhatIsLeftToDoToo() {
        signIn()
        prefs.storeAuth(null, retire = true, ending = prefs.auth)
        ha.stop(0)
        fun set(name: String, value: Any) = HaAuth::class.java.getDeclaredField(name).apply { isAccessible = true }.set(HaAuth, value)
        set("finishAt", 0L); set("signIns", 0)
        try {
            assertNull(row())
            HaAuth.finishSignOuts()
            assertTrue("Refresh tokens" in (row() as SettingsItem.Info).detail())
            signIn()
            HaAuth.signInStored("Signed in again")
            assertTrue(row() is SettingsItem.Action)
        } finally { HaAuth.forgetSignOuts(); set("unfinished", false) }
    }

    /** Manage's own page says it in the row: for the browser the sign-out worked. */
    @Test fun onManageASignOutThatHomeAssistantDidntConfirmIsStillDone() {
        signIn()
        ha.stop(0)
        val page = S1Settings.model(runtime, prefs, emptyList(), deviceSettings = false, fullScreen = {}, context = app).sections.single { it.id == "dashboard" }
        val said = CopyOnWriteArrayList<String>()
        page.items.filterIsInstance<SettingsItem.Action>().single { it.title == CoreSettings.ACCOUNT_TITLE }.run { said += it.toString() }
        until("answered") { said.isNotEmpty() }
        assertEquals(listOf("null"), said.toList())
        assertTrue("Refresh tokens" in (row() as SettingsItem.Info).detail())
    }

    @Test fun theSettingsPinIsInFrontOfIt() {
        signIn()
        val lock = PinLock(app.getSharedPreferences("kiosk", 0))
        assertNull(lock.set("2580"))
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.lock = lock
        o.show(model())
        Mockup.idle()
        Mockup.layout(o)
        assertNotNull(o.previewPad())
        assertEquals("${words(o)}", 0, button(o, "Sign out").size)
    }

    /** A remote's OK and TalkBack's double tap: on the row, and on the question's answers. */
    @Test fun aKeyboardAndTalkBackReachIt() {
        signIn()
        val o = menu()
        fun reachable(v: TextView) {
            assertTrue("${v.text}: focus", v.isFocusable)
            val node = v.createAccessibilityNodeInfo()
            assertTrue("${v.text}: a double tap", node.isClickable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        }
        val out = button(o, "Sign out").single().also(::reachable)
        assertTrue(out.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        Mockup.idle()
        Mockup.layout(o)
        val sheet = o.previewSheet()!!
        for (answer in listOf("Cancel", "Sign out")) reachable(button(sheet, answer).single())
        assertEquals("nothing yet", 0, revoked.size)
    }
}
