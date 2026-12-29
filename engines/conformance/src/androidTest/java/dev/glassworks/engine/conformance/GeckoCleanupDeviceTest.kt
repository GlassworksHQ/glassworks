/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.StoredAuth
import dev.glassworks.web.WebContexts
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.LinkedBlockingQueue

@RunWith(AndroidJUnit4::class)
class GeckoCleanupDeviceTest : EngineHarness() {
    private val origin get() = ha.origin.replace("127.0.0.1", "localhost")
    private val args get() = InstrumentationRegistry.getArguments()
    private val state get() = context.getSharedPreferences("storage-test", 0)
    private val prefs get() = KioskPrefs(context)
    private fun pending() = context.getSharedPreferences("homes", 0).all.keys.any { it.startsWith("retired_web_context:") }
    private var sequence = 0

    override fun server() = FakeHomeAssistant(state.getInt("port", 0))
    override fun subject(ha: FakeHomeAssistant) = Subjects.storage(ha, origin)

    private fun signIn() {
        val prefs = KioskPrefs(context)
        prefs.url = "$origin/lovelace/home"
        prefs.auth = StoredAuth(origin, "$origin/", FakeHomeAssistant.TOKEN)
        HaAuth.init(context)
    }

    private fun signOut() {
        val done = CountDownLatch(1)
        HaAuth.signOut("test") { if (it) done.countDown() }
        assertTrue("deliberate sign-out", done.await(20, TimeUnit.SECONDS))
    }

    private fun verifyBoth(write: Boolean = false, kept: Boolean = true) {
        for (site in listOf(origin, ha.origin)) {
            val page = open()
            val probe = (++sequence).toString()
            val path = if (write) "/storage/write" else "/storage/read"
            try {
                onMain { page.load("$site$path?$probe") }
                val prefix = "/result/$probe/"
                await("storage transaction on ${if (site == origin) "HA" else "the island"}", FIRST_LOAD_MS) {
                    ha.pages.any { it.startsWith(prefix) }
                }
                val result = ha.pages.first { it.startsWith(prefix) }.removePrefix(prefix)
                val source = if (site == origin) "HA" else "island"
                assertEquals("$source localStorage and IndexedDB", if (kept) "kept-kept" else "empty-empty", result)
                onMain {
                    val settings = (page.view as GeckoView).session!!.settings
                    assertFalse(settings.usePrivateMode)
                    assertEquals(WebContexts.current(context, prefs.homeSpace), settings.contextId.orEmpty())
                }
            } finally {
                onMain { page.close() }
            }
        }
    }

    @Test fun deliberateSignOut() {
        signIn()
        verifyBoth(write = true)
        verifyBoth()
        signOut()
        verifyBoth(kept = false)
        assertFalse(pending())
    }

    @Test fun expiryKeepsBothStores() {
        signIn()
        verifyBoth(write = true)
        val answers = LinkedBlockingQueue<HaAuth.Access>()
        HaAuth.accessToken(true) { answers += it }
        val denied = answers.poll(20, TimeUnit.SECONDS) as HaAuth.Access.Failed
        assertEquals("invalid_grant", denied.reason)
        assertTrue(denied.signedOut)
        verifyBoth()
        assertFalse(pending())
    }

    private fun sameHost(): Pair<String, String> {
        check(context.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit())
        val homes = checkNotNull(prefs.homes)
        val first = checkNotNull(homes.add(origin, "manual"))
        val second = checkNotNull(homes.add(origin, "manual"))
        HaAuth.init(context)
        onMain { assertTrue(HaAuth.openHome(first.id)) }
        return first.id to second.id
    }

    @Test fun sameHostAndAlternateAddressStayIsolatedAcrossSwitchesAndSignOut() {
        val (first, second) = sameHost()
        verifyBoth(write = true)
        onMain { assertTrue(HaAuth.openHome(second)) }
        verifyBoth(kept = false)
        verifyBoth(write = true)
        onMain { assertTrue(HaAuth.openHome(first)) }
        verifyBoth()
        signOut()
        verifyBoth(kept = false)
        verifyBoth(write = true)
        onMain { assertTrue(HaAuth.openHome(second)) }
        verifyBoth()
        signOut()
        verifyBoth(kept = false)
        onMain { assertTrue(HaAuth.openHome(first)) }
        verifyBoth()
    }

    @Test fun removingAnInactiveHomeDoesNotCloseAnOpenSession() {
        val (first, second) = sameHost()
        prefs.auth = StoredAuth(origin, "$origin/", FakeHomeAssistant.TOKEN)
        onMain { assertTrue(HaAuth.openHome(second)) }
        val page = open()
        try {
            val view = page.view as GeckoView
            lateinit var session: org.mozilla.geckoview.GeckoSession
            onMain { session = checkNotNull(view.session) }
            assertTrue(HaAuth.removeHome(first))
            onMain {
                assertEquals(session, view.session)
                page.load("$origin/storage/write?open")
            }
            await("the other home stays usable", FIRST_LOAD_MS) { "/result/open/kept-kept" in ha.pages }
        } finally {
            onMain { page.close() }
        }
    }

    // The normal orchestrator clears app data. The restart run invokes this same test APK in separate
    // processes without clearing it, first proving both stores survive a restart without signing out.
    @Test fun restart() {
        org.junit.Assume.assumeTrue(args.containsKey("phase"))
        HaAuth.init(context)
        when (args.getString("phase")) {
            "seed" -> {
                val (_, second) = sameHost()
                onMain { assertTrue(HaAuth.openHome(second)) }
                verifyBoth(write = true)
                // The runner kills this process on return. The IndexedDB transaction has
                // committed but Gecko writes localStorage later. Keep the seed process alive
                // for that write. The next process must read both values before it signs out.
                val saved = CountDownLatch(1)
                onMain { engine.beforeRestart { saved.countDown() } }
                assertTrue(saved.await(15, TimeUnit.SECONDS))
                SystemClock.sleep(10_000)
                check(state.edit().putInt("port", java.net.URI(origin).port).commit())
            }
            "retire" -> {
                assertTrue(state.contains("port"))
                verifyBoth()
                signOut()
                verifyBoth(kept = false)
                assertTrue(pending())
                check(state.edit().putString("new", WebContexts.current(context, prefs.homeSpace)).commit())
            }
            "reopen" -> {
                assertTrue(pending())
                assertEquals(state.getString("new", null), WebContexts.current(context, prefs.homeSpace))
                verifyBoth(kept = false)
                assertFalse(pending())
            }
            else -> error("unknown phase")
        }
    }
}
