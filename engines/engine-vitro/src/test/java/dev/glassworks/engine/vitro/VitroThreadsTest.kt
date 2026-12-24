/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.ViewCache
import dev.glassworks.engine.vitro.ui.VitroThreads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference

/**
 * [VitroThreads]' main-thread contract, as [MainThreadChecks] turns it on: a collaborator of VitroView changed from
 * another thread throws, on the main thread it doesn't, and with the check off (the app) nothing is checked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroThreadsTest {
    @get:Rule val mainThread = MainThreadChecks()

    private val view by lazy { View(RuntimeEnvironment.getApplication()) }

    /** What [block] threw on another thread, or null. */
    private fun offMain(block: () -> Unit): Throwable? {
        val thrown = AtomicReference<Throwable?>()
        val t = Thread({ runCatching(block).onFailure { thrown.set(it) } }, "not-main")
        t.start()
        t.join()
        return thrown.get()
    }

    @Test
    fun aCollaboratorChangedOffTheMainThreadThrows() {
        val cache = ViewCache()
        val budget = LayerPool.CardLayerBudget(1L shl 20)
        for ((what, call) in listOf<Pair<String, () -> Unit>>(
            "ViewCache.put" to { cache[0] = view },
            "ViewCache.remove" to { cache.remove(0) },
            "ViewCache.clear" to { cache.clear() },
            "ViewCache.keys" to { cache.keys.retainAll(emptySet()) },
            "ViewCache.entries" to { for (e in cache) e.key },
            "ViewCache.values" to { cache.values.clear() },
            "CardLayerBudget.claim" to { budget.claim(view, 10, 10) },
        )) {
            val e = offMain(call)
            assertTrue("$what off the main thread: $e", e is IllegalStateException && e.message!!.startsWith("$what is main-thread only"))
        }
    }

    @Test
    fun onTheMainThreadItPasses() {
        val cache = ViewCache()
        cache[0] = view
        cache.shownAgain(0, view)
        assertEquals(1, cache.size)
        assertTrue(LayerPool.CardLayerBudget(1L shl 20).claim(view, 10, 10))
    }

    @Test
    fun offChecksNothing() {
        VitroThreads.checking = false
        assertNull(offMain { ViewCache()[0] = view })
    }
}
