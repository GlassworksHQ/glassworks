/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.app.Application
import org.junit.After
import dev.glassworks.KioskPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HaAuthLongLivedTest {
    @After
    fun forgetTheSignIn() {
        HaAuth.init(RuntimeEnvironment.getApplication())
        val done = CountDownLatch(1)
        HaAuth.signOut("test") { done.countDown() }
        done.await(5, TimeUnit.SECONDS)
    }

    @Test
    fun onlyTheLongLivedClientIdMarksALongLivedToken() {
        assertTrue(StoredAuth("http://ha.local:8123", StoredAuth.CLIENT_LONG_LIVED, "t").longLived)
        assertFalse(StoredAuth("http://ha.local:8123", "http://panel/", "t").longLived)
    }

    @Test
    fun aLongLivedTokenIsHandedOutAsItIsAndNeverRefreshed() {
        val app = RuntimeEnvironment.getApplication()
        HaAuth.init(app)
        KioskPrefs(app).auth = StoredAuth("http://ha.local:8123", StoredAuth.CLIENT_LONG_LIVED, "the-token")
        val got = AtomicReference<HaAuth.Access?>()
        val latch = CountDownLatch(1)
        HaAuth.accessToken(force = true) { got.set(it); latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        val ok = got.get() as HaAuth.Access.Ok
        assertEquals("the-token", ok.accessToken)
        assertTrue(ok.expiresIn > 0)
    }
}