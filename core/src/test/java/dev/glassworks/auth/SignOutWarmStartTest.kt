/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.app.Application
import dev.glassworks.testing.AuthThread
import dev.glassworks.web.HaPageData
import dev.glassworks.web.finishPageWrites
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A sign-out takes Vitro's warm start with it ([HaPageData.WARM_CACHE]), as the factory reset does, and so does a sign-in
 * that replaces another without one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SignOutWarmStartTest {
    @Before fun setUp() = AuthThread.renew()
    @After fun tearDown() = finishPageWrites()

    @Test
    fun signingOutRemovesTheWarmStart() {
        val app = RuntimeEnvironment.getApplication()
        HaAuth.init(app)
        val dir = File(app.cacheDir, HaPageData.WARM_CACHE).apply { mkdirs() }
        File(dir, "d-0123.cfg").writeText("{}\n{}")
        val other = File(app.cacheDir, HaPageData.FONTS_CACHE).apply { mkdirs() }
        File(other, "font.ttf").writeText("font")

        val done = CountDownLatch(1)
        HaAuth.signOut("test") { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertFalse("the warm start goes with the sign-in", dir.exists())
        assertTrue("the rest the factory reset clears stays", File(other, "font.ttf").exists())
    }

    @Test
    fun aSignInStoredOverAnotherRemovesTheWarmStart() {
        val app = RuntimeEnvironment.getApplication()
        HaAuth.init(app)
        val dir = File(app.cacheDir, HaPageData.WARM_CACHE).apply { mkdirs() }
        File(dir, "d-0123.cfg").writeText("{}\n{}")
        // Home Assistant's login page on the panel, or an installer's handover: the panel can't tell it's the same one.
        HaAuth.signInStored("Signed in on this panel")
        assertFalse("another account's dashboards don't stay", dir.exists())
    }

    @Test
    fun theSameSignInStoredAgainKeepsItAndAnotherDoesNot() {
        val cache = RuntimeEnvironment.getApplication().cacheDir
        val dir = File(cache, HaPageData.WARM_CACHE)
        fun kept() = dir.apply { mkdirs() }.resolve("s-0123.json").apply { writeText("{}") }.exists()
        assertTrue(kept())
        assertTrue(HaPageData.signInReplaced(cache, "RT1", "RT1"))
        assertTrue("an installer's handover of the panel's own sign-in keeps it", dir.exists())
        assertTrue(HaPageData.signInReplaced(cache, "RT1", "RT2"))
        assertFalse("a new refresh token is another sign-in", dir.exists())
        assertTrue(kept())
        assertTrue(HaPageData.signInReplaced(cache, null, "RT2"))
        assertFalse("not knowing the last one, it goes", dir.exists())
    }
}
