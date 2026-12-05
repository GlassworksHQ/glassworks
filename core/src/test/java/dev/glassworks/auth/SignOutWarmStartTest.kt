/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.app.Application
import dev.glassworks.web.HaPageData
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A sign-out takes Vitro's warm start with it ([HaPageData.WARM_CACHE]), as the factory reset does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SignOutWarmStartTest {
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
}
