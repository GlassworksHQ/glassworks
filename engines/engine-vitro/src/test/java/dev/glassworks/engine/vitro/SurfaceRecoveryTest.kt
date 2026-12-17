/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.ui.SurfaceRecovery.Watch
import dev.glassworks.engine.vitro.ui.SurfaceRecovery.Watch.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When [Watch] relays a window out for a new surface (#1318): after [Watch.MISSES] traversals in a row that drew
 * nothing while the window could draw, never for one that drew, a hidden window or a display that's off, and a
 * bounded number of times. SurfaceRecoveryDeviceTest checks the relayout brings the frames back on an emulator.
 */
class SurfaceRecoveryTest {
    /** One traversal: its pre-draw, its draw if [drew], then the check after it. */
    private fun Watch.traversal(drew: Boolean, canDraw: Boolean = true, now: Long = 0): Action {
        onPreDraw()
        if (drew) onDraw()
        return afterTraversal(canDraw, now)
    }

    @Test
    fun aWindowThatDrawsIsLeftAlone() {
        val w = Watch()
        repeat(100) { assertEquals(Action.None, w.traversal(drew = true, now = it * 16L)) }
    }

    @Test
    fun traversalsThatDrawNothingAskForMoreThenARelayout() {
        val w = Watch()
        w.traversal(drew = true)
        repeat(Watch.MISSES - 1) { assertEquals("miss ${it + 1}", Action.Redraw, w.traversal(drew = false)) }
        assertEquals(Action.Relayout, w.traversal(drew = false))
        // The relayout drew: the count starts over.
        assertEquals(Action.None, w.traversal(drew = true, now = 20))
        repeat(Watch.MISSES - 1) { assertEquals(Action.Redraw, w.traversal(drew = false, now = 40)) }
        assertEquals("a later loss is recovered from too", Action.Relayout, w.traversal(drew = false, now = 50))
    }

    @Test
    fun oneHeldBackFrameIsOrdinary() {
        val w = Watch()
        repeat(10) {
            assertEquals(Action.Redraw, w.traversal(drew = false))
            assertEquals(Action.None, w.traversal(drew = true))
        }
    }

    @Test
    fun aHiddenWindowOrAnOffDisplayIsNoLoss() {
        val w = Watch()
        repeat(20) { assertEquals(Action.None, w.traversal(drew = false, canDraw = false)) }
        // Back on: counted from there.
        repeat(Watch.MISSES - 1) { assertEquals(Action.Redraw, w.traversal(drew = false)) }
        assertEquals(Action.Relayout, w.traversal(drew = false))
    }

    @Test
    fun aCheckWithNoTraversalSinceDoesNothing() {
        val w = Watch()
        assertEquals(Action.None, w.afterTraversal(canDraw = true, now = 0))
        w.traversal(drew = false)
        assertEquals(Action.None, w.afterTraversal(canDraw = true, now = 0))
    }

    @Test
    fun relayoutsThatDontBringAFrameBackAreSpacedAndBounded() {
        val w = Watch()
        var now = 0L
        fun missUntilAction(): Action {
            var a: Action
            do { a = w.traversal(drew = false, now = now) } while (a == Action.Redraw)
            return a
        }
        assertEquals(Action.Relayout, missUntilAction())
        now += 100
        assertEquals("within the cooldown: a traversal at its end", Action.RedrawIn(Watch.COOLDOWN_MS - 100), missUntilAction())
        now = Watch.COOLDOWN_MS
        assertEquals(Action.Relayout, missUntilAction())
        now += Watch.COOLDOWN_MS
        assertEquals(Action.Relayout, missUntilAction())
        now += Watch.COOLDOWN_MS
        assertEquals("${Watch.MAX_RELAYOUTS} relayouts with no frame: it stops asking", Action.None, missUntilAction())
        // A frame resets it.
        w.traversal(drew = true, now = now)
        assertEquals(Action.Relayout, missUntilAction())
    }

    /**
     * CI's #2946 (job 154703925531, shard 18): after a resize, each relayout gave the window a surface whose very first
     * buffer timed out. The relayout's traversal reached the draw listeners before HWUI dropped the surface again, and
     * that draw zeroed the relayout count: 2,488 relayouts in 18 minutes, none committing a frame, never anything
     * stronger. With frame commits to go by (API 29+), only a committed frame ends a recovery, and relayouts that
     * commit nothing lead to a new surface, a bounded number of times.
     */
    @Test
    fun relayoutsWhoseFramesNeverCommitLeadToANewSurface() {
        val w = Watch(commits = true)
        var now = 0L
        w.traversal(drew = true, now = now)
        w.onCommit()
        val actions = mutableListOf<Action>()
        // The loop CI logged: a traversal that draws (the relayout's), then traversals that draw nothing, no commit.
        repeat(200) {
            now += 200
            w.traversal(drew = true, now = now).let { if (it != Action.None) actions += it }
            repeat(Watch.MISSES) { w.traversal(drew = false, now = now).let { a -> if (a != Action.Redraw) actions += a } }
        }
        val relayoutsFirst = actions.takeWhile { it == Action.Relayout || it is Action.RedrawIn }.count { it == Action.Relayout }
        assertEquals("${Watch.MAX_RELAYOUTS} relayouts first", Watch.MAX_RELAYOUTS, relayoutsFirst)
        assertEquals("then a new surface", Action.NewSurface, actions.first { it != Action.Relayout && it !is Action.RedrawIn })
        assertEquals("a bounded number of new surfaces", Watch.MAX_NEW_SURFACES, actions.count { it == Action.NewSurface })
        assertEquals(
            "then it gives up quietly: ${Watch.MAX_NEW_SURFACES} rounds of ${Watch.MAX_RELAYOUTS} relayouts and a new surface",
            (Watch.MAX_RELAYOUTS + 1) * Watch.MAX_NEW_SURFACES, actions.count { it == Action.Relayout || it == Action.NewSurface },
        )
    }

    @Test
    fun aCommittedFrameEndsTheRecovery() {
        val w = Watch(commits = true)
        var now = 0L
        w.traversal(drew = true); w.onCommit()
        repeat(Watch.MISSES - 1) { w.traversal(drew = false, now = now) }
        assertEquals(Action.Relayout, w.traversal(drew = false, now = now))
        // The relayout's frame reaches the screen: recovered, and the next loss starts over with a relayout.
        now += 2_000
        assertEquals(Action.None, w.traversal(drew = true, now = now))
        w.onCommit()
        repeat(4) {
            now += 2_000
            repeat(Watch.MISSES - 1) { assertEquals(Action.Redraw, w.traversal(drew = false, now = now)) }
            assertEquals("loss ${it + 2}: a relayout, never a new surface", Action.Relayout, w.traversal(drew = false, now = now))
            assertEquals(Action.None, w.traversal(drew = true, now = now))
            w.onCommit()
        }
    }

    @Test
    fun newSurfacesAreSpacedLikeRelayouts() {
        val w = Watch(commits = true)
        var now = 0L
        w.traversal(drew = true); w.onCommit()
        fun missUntilAction(): Action {
            var a: Action
            do { a = w.traversal(drew = false, now = now) } while (a == Action.Redraw)
            return a
        }
        repeat(Watch.MAX_RELAYOUTS) { assertEquals(Action.Relayout, missUntilAction()); now += Watch.COOLDOWN_MS }
        now -= Watch.COOLDOWN_MS - 100
        assertEquals(Action.RedrawIn(Watch.COOLDOWN_MS - 100), missUntilAction())
        now += Watch.COOLDOWN_MS
        assertEquals(Action.NewSurface, missUntilAction())
        // The new surface brings no frame either: its next relayout waits out the cooldown too.
        now += 200
        assertEquals(Action.RedrawIn(Watch.COOLDOWN_MS - 200), missUntilAction())
        now += Watch.COOLDOWN_MS
        assertEquals(Action.Relayout, missUntilAction())
    }

    /** Below API 29 there's no frame commit to go by: the watch keeps its #1318 behaviour, a draw ends a recovery. */
    @Test
    fun withoutCommitsADrawStillEndsTheRecoveryAndNoNewSurfaceIsAsked() {
        val w = Watch(commits = false)
        var now = 0L
        w.traversal(drew = true)
        val actions = mutableListOf<Action>()
        repeat(50) {
            now += 2_000
            w.traversal(drew = true, now = now).let { if (it != Action.None) actions += it }
            repeat(Watch.MISSES) { w.traversal(drew = false, now = now).let { a -> if (a != Action.Redraw) actions += a } }
        }
        assertEquals(List(50) { Action.Relayout }, actions)
        assertEquals("and it never asks for a commit callback", false, w.wantsCommit)
    }

    /** Healthy windows: a resize, a rotation (hidden a moment) and a frame held back, each committing, never escalate. */
    @Test
    fun aResizeOrARotationThatCommitsNeverLeadsToANewSurface() {
        val w = Watch(commits = true)
        var now = 0L
        fun frame(drew: Boolean = true, canDraw: Boolean = true): Action {
            now += 16
            return w.traversal(drew = drew, canDraw = canDraw, now = now).also { if (drew && canDraw) w.onCommit() }
        }
        repeat(1_000) { i ->
            val a = when (i % 50) {
                10 -> frame(drew = false) // a resize's first traversal, held back for the new size
                20, 21 -> frame(drew = false, canDraw = false) // a rotation: the window hidden a moment
                else -> frame()
            }
            assertTrue("frame $i: $a", a == Action.None || a == Action.Redraw)
        }
        assertFalse("no commit callback in steady state", w.wantsCommit)
    }

    @Test
    fun commitCallbacksAreAskedForOnlyWhileARelayoutIsUnconfirmed() {
        val w = Watch(commits = true)
        w.traversal(drew = true); w.onCommit()
        assertFalse(w.wantsCommit)
        repeat(Watch.MISSES - 1) { w.traversal(drew = false) }
        assertEquals(Action.Relayout, w.traversal(drew = false))
        assertTrue("after a relayout, until a frame commits", w.wantsCommit)
        w.traversal(drew = true)
        assertTrue("a draw alone doesn't confirm it", w.wantsCommit)
        w.onCommit()
        assertFalse(w.wantsCommit)
    }
}
