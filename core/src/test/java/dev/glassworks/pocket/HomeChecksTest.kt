/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import android.os.Looper
import dev.glassworks.pocket.HomeReach.Way
import java.time.Duration
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Run checks in any completion order and advance the phone's clock without sleeping. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeChecksTest {
    private val local = Way.At("http://homeassistant.local:8123", home = true)
    private val remote = Way.At("https://harbour.example", home = false)
    private val backup = Way.At("https://backup.example", home = false)
    private val jobs = mutableListOf<Runnable>()
    private val down = mutableSetOf<Way.At>()
    private val selected = mutableListOf<Way.At?>()
    private fun start(ordered: Boolean = false) = HomeChecks(
        listOf(local, remote, backup), ordered, { at, _ -> at !in down }, Executor { jobs.add(it) },
    ) { selected += it }.also { it.start() }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun answer(index: Int) { jobs[index].run(); shadowOf(Looper.getMainLooper()).idle() }

    @Test fun aLocalAddressGetsABriefChanceToAnswerAfterTheRemoteOne() {
        start()
        assertEquals(3, jobs.size)
        answer(1)
        pass(99)
        assertTrue(selected.isEmpty())
        answer(0)
        assertEquals(listOf(local), selected)
        answer(2)
        pass(3_000)
        assertEquals("one dashboard opens", listOf(local), selected)
    }

    @Test fun noWaitingForADeadLocalAddressOrForASilentPeerOfTheSameKind() {
        start()
        pass(30)
        answer(2)
        pass(100)
        assertEquals(listOf(backup), selected)
    }

    @Test fun theSavedPriorityHasOneSharedHeadStart() {
        start(ordered = true)
        answer(2)
        pass(490)
        assertTrue(selected.isEmpty())
        answer(1)
        assertEquals(listOf(remote), selected)
    }

    @Test fun aLateAnswerDoesNotRestartTheHeadStart() {
        start(ordered = true)
        pass(480)
        answer(2)
        pass(20)
        assertEquals(listOf(backup), selected)
    }

    @Test fun anExplicitFailureNeedsNoGrace() {
        start(ordered = true)
        down.add(local)
        answer(1)
        answer(0)
        assertEquals(listOf(remote), selected)
    }

    @Test fun fourStalledChecksLeaveTimeForTheFifthAddress() {
        val routes = (1..5).map { Way.At("https://home$it.example", home = false) }
        val budgets = mutableListOf<Int>()
        HomeChecks(routes, true, { route, ms ->
            budgets += ms
            route == routes.last()
        }, Executor { jobs += it }) { selected += it }.start()
        // All four workers start together and stay occupied until their respective timeouts.
        jobs.take(4).forEach { it.run() }
        val firstFree = budgets.minOrNull()!!
        pass(firstFree.toLong())
        assertTrue("the shared deadline is still open", selected.isEmpty())
        answer(4)
        assertTrue(budgets.last() in 1..(2_500 - firstFree))
        assertEquals(listOf(routes.last()), selected)
        pass(2_500)
        assertEquals(1, selected.size)
    }

    @Test fun withNoManifestGiveTheNormalDashboardOneChance() {
        start()
        pass(2_500)
        assertEquals(listOf(null), selected)
        answer(1)
        assertEquals(1, selected.size)
    }

    @Test fun changingHomesOrGoingIntoTheBackgroundCancelsEvenAQueuedWinner() {
        val turn = start()
        jobs[0].run()
        turn.cancel()
        answer(1)
        pass(3_000)
        assertTrue(selected.isEmpty())
    }
}
