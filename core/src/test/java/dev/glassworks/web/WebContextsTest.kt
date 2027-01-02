/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebContextsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val file = app.getSharedPreferences("homes", 0)
    private val origin = "http://homeassistant.local:8123"
    private val clears = mutableListOf<Pair<String, Set<String>>>()

    private fun attach() {
        WebContexts.attach(app) { old, hosts -> clears += old to hosts }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun rotate(space: String, alone: Boolean = true) {
        val rotation = WebContexts.Rotation(app, file, space, origin, alone)
        assertTrue(file.edit().also(rotation::save).commit())
        rotation.saved()
    }

    @After fun finish() = finishPageWrites()

    @Test fun aNamedHomeNeverNeedsAHostEvenWithAnotherAddressOrASecondHome() {
        attach()
        rotate("named", alone = false)
        attach()
        assertNotEquals("named", WebContexts.current(app, "named"))
        assertEquals(listOf("named" to emptySet<String>()), clears)
        val key = "retired_web_context:named"
        assertTrue(file.contains(key))
        // A different process sent the first request. The next Gecko startup sends the last.
        file.edit().putString(key, "previous").commit()
        attach()
        attach()
        assertEquals(listOf("named", "named"), clears.map { it.first })
        assertNull(file.getString(key, null))
    }

    @Test fun anUnrelatedHomeAlsoRulesOutClearingTheDefaultHosts() {
        attach()
        rotate("", alone = false)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(WebContexts.current(app, "").isNotEmpty())
        assertTrue(clears.single().second.isEmpty())
    }

    @Test fun anotherHomeAddedBeforeDispatchProtectsItsHosts() {
        val homes = dev.glassworks.KioskPrefs(app).homesFile
        checkNotNull(homes.add(origin, "manual"))
        attach()
        rotate("", alone = true)
        checkNotNull(homes.add("https://other.example", "manual"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("" to emptySet<String>()), clears)
    }

    @Test fun aLateReportFromTheRetiredPageCannotRecreateItsCopy() {
        val old = WebContexts.current(app, "")
        rotate("")
        finishPageWrites()
        HaPageStorage.putLater(app, origin, """{"tab":"late"}""", source = old)
        finishPageWrites()
        assertNull(app.getSharedPreferences("ha_page_storage", 0).getString("copy", null))
        assertNull(HaPageStorage.of(app).items(origin))
    }

    @Test fun onlyTheFirstSignOutOfASoleDefaultHomeUsesHosts() {
        attach()
        rotate("")
        shadowOf(Looper.getMainLooper()).idle()
        val first = WebContexts.current(app, "")
        rotate("")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(setOf("127.0.0.1", "homeassistant.local"), clears.first().second)
        assertEquals(first to emptySet<String>(), clears.last())
        assertNotEquals(first, WebContexts.current(app, ""))
    }

    @Test fun theNextAccountCannotSeeTheOldCopyEvenWhileTheWriterIsBlocked() {
        HaPageStorage.of(app).put(origin, """{"tab":"first"}""")
        val copies = app.getSharedPreferences("ha_page_storage", 0)
        val old = WebContexts.current(app, "")
        val resume = CountDownLatch(1)
        val paused = pageWriter.submit<Boolean> { resume.await(60, TimeUnit.SECONDS) } // the finally lets it go, however slow the run
        try {
            HaPageStorage.putLater(app, origin, """{"tab":"late"}""")
            rotate("")
            assertTrue("the old copy is still there", copies.contains("copy"))
            assertNull(HaPageStorage.of(app).items(origin))
            HaPageStorage.putLater(app, origin, """{"tab":"later"}""", source = old)
            HaPageStorage.putLater(app, origin, """{"tab":"second"}""")
        } finally {
            resume.countDown()
        }
        finishPageWrites()
        assertTrue(paused.get())
        assertEquals("second", HaPageStorage.of(app).items(origin)?.getString("tab"))
        assertNull(copies.getString("copy", null))
    }

    private fun reset(count: Int) {
        dev.glassworks.testing.FakeAndroidKeyStore.install()
        try {
            val homes = dev.glassworks.KioskPrefs(app).homesFile
            repeat(count) { checkNotNull(homes.add(origin, "manual", signIn = dev.glassworks.auth.StoredAuth(origin, "$origin/", "made-up-$it"))) }
            attach()
            assertTrue(homes.clear())
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            dev.glassworks.testing.FakeAndroidKeyStore.uninstall()
        }
    }

    @Test fun aResetOfTheOnlyHomeClearsItsHosts() {
        reset(1)
        assertEquals(listOf("" to setOf("127.0.0.1", "homeassistant.local")), clears)
    }

    @Test fun aResetOfTwoHomesClearsNoHosts() {
        reset(2)
        assertEquals(2, clears.size)
        assertTrue(clears.all { it.second.isEmpty() })
    }
}
