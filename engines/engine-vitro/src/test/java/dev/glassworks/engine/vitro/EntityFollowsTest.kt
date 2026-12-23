/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.vitro.data.EntityFollows
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** What the dialogs follow, past their closing animation and across the page's clients. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EntityFollowsTest {
    private val log = ArrayList<String>()
    private val follows = EntityFollows(Handler(Looper.getMainLooper()))

    private fun client(name: String): (Set<String>) -> () -> Unit = { ids -> log += "$name+$ids"; { log += "$name-$ids" } }
    private fun later(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private fun said() = log.toList().also { log.clear() }

    @Test fun oneEndsALittleAfterItsDialogOnce() {
        follows.source = client("a")
        val end = follows.follow(setOf("x"))
        assertEquals(listOf("a+[x]"), said())
        end()
        end()
        later(EntityFollows.LINGER_MS - 1)
        assertEquals(emptyList<String>(), said())
        later(1)
        assertEquals(listOf("a-[x]"), said())
        later(1000)
        assertEquals(emptyList<String>(), said())
    }

    @Test fun aNewClientFollowsForTheOpenDialogsOnly() {
        val early = follows.follow(setOf("early"))
        follows.source = client("a")
        follows.follow(setOf("closing"))()
        assertEquals("before there was a client", listOf("a+[early]", "a+[closing]"), said())
        follows.source = client("b")
        assertEquals(listOf("a-[closing]", "a-[early]", "b+[early]"), said())
        early()
        later(EntityFollows.LINGER_MS)
        assertEquals(listOf("b-[early]"), said())
    }

    @Test fun whatLingersEndsWithThePage() {
        follows.source = client("a")
        follows.follow(setOf("open"))
        follows.follow(setOf("closing"))()
        said()
        follows.settle()
        assertEquals(listOf("a-[closing]"), said())
        later(1000)
        assertEquals(emptyList<String>(), said())
    }
}
