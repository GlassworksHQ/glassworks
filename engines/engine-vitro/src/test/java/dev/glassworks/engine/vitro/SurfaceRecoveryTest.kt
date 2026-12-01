/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.ui.SurfaceRecovery.Watch
import dev.glassworks.engine.vitro.ui.SurfaceRecovery.Watch.Action
import org.junit.Assert.assertEquals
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
}
