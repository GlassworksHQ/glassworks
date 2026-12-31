/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import dev.glassworks.pocket.LoadingClock.Companion.CLOSED
import dev.glassworks.pocket.LoadingClock.Companion.LAID
import dev.glassworks.pocket.LoadingClock.Companion.LEAD
import dev.glassworks.pocket.LoadingClock.Companion.MOVES
import dev.glassworks.pocket.LoadingClock.Companion.RISEN
import dev.glassworks.pocket.LoadingClock.Companion.STANDING
import dev.glassworks.pocket.LoadingClock.Companion.UNFOLD
import dev.glassworks.pocket.LoadingClock.Companion.UNFOLD_IN_THE_AIR
import dev.glassworks.pocket.LoadingClock.Companion.UNFOLD_STANDING_PLATE
import dev.glassworks.pocket.LoadingClock.Companion.VANISH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Pocket's loading screen does when (#1878), with a page that's ready early, late, twice, or gone again. */
class LoadingClockTest {
    private val clock = LoadingClock()

    private fun pass(ms: Float) { var left = ms; while (left > 0) { clock.step(minOf(10f, left)); left -= 10f } }
    private fun started() = clock.apply { start() }

    @Test fun nothingMovesWhileTheSplashIsUp() {
        pass(5_000f)
        assertEquals("the splash's own picture", 0f, clock.at, 0f)
        started()
        pass(100f)
        assertEquals(100f, clock.at, 0.01f)
    }

    /** How long a page that's ready after [ms] still has this over it, in steps of a 60 Hz screen's frame or finer. */
    private fun leftAfter(ms: Float): Float {
        val c = LoadingClock().apply { start() }
        var t = 0f
        while (t < ms) { c.step(4f); t += 4f }
        c.ready()
        t = 0f
        while (c.shown) { c.step(4f); t += 4f }
        return t
    }

    @Test fun aPageThatsReadyIsOnItsOwnWithin400Ms() {
        val most = mapOf(
            0f to VANISH, 60f to VANISH, // before the plate moved
            100f to 390f, 200f to 390f, 300f to 390f, // on its way out of the pocket
            340f to UNFOLD_IN_THE_AIR, 500f to UNFOLD_IN_THE_AIR, 880f to UNFOLD_IN_THE_AIR,
            920f to LEAD + UNFOLD, 1_600f to LEAD + UNFOLD, 5_000f to LEAD + UNFOLD, 60_000f to LEAD + UNFOLD)
        for ((ready, longest) in most) {
            val left = leftAfter(ready)
            assertTrue("ready after $ready ms: $left ms, at most $longest", left <= longest + 8)
        }
        for (ready in 0..2_000 step 20) assertTrue("ready after $ready ms", leftAfter(ready.toFloat()) <= 400)
    }

    @Test fun aPageThereBeforeThePlateMovesJustFadesIn() {
        clock.ready()
        assertFalse("no longer waiting for it", clock.waiting)
        started()
        pass(VANISH / 2)
        assertEquals(0.5f, clock.vanished, 0.05f)
        assertEquals("the plate stays in the pocket", 0f, clock.at, 0f)
        assertEquals("and nothing unfolds", CLOSED, clock.open, 0f)
        pass(VANISH / 2 + 10)
        assertFalse(clock.shown)
        assertEquals("whole again for the next time", 0f, clock.vanished, 0f)
    }

    @Test fun aPageThatGoesWhileItFadesInHasThePlateBack() {
        clock.ready()
        started()
        pass(60f)
        clock.cover()
        assertTrue(clock.waiting)
        pass(200f)
        assertEquals(0f, clock.vanished, 0f)
        assertEquals("and goes on as ever", 200f, clock.at, 0.1f)
        assertTrue(clock.shown)
    }

    @Test fun aPageReadyAsThePlateLeavesThePocketHurriesIt() {
        started()
        pass(MOVES + 10)
        clock.ready()
        pass(100f)
        assertEquals("as soon as the plate is out", RISEN, clock.at, 0f)
        assertEquals("with nothing to draw together first", 0f, clock.lead, 0f)
        assertTrue("it opens", clock.open >= 0f)
        pass(100f)
        assertEquals("standing, as it came out", RISEN, clock.at, 0f)
        assertTrue("while the pocket falls away", clock.passed > RISEN + 200)
        pass(UNFOLD_STANDING_PLATE)
        assertFalse(clock.shown)
    }

    @Test fun thePageTakesTouchesForTheLastThirdOfIt() {
        started()
        pass(2_000f)
        assertFalse(clock.through)
        clock.ready()
        pass(LEAD + UNFOLD / 2)
        assertFalse("half open", clock.through)
        pass(UNFOLD / 4)
        assertTrue(clock.through)
        clock.cover()
        assertFalse("the page went", clock.through)
        clock.ready()
        pass(LEAD + UNFOLD)
        assertFalse("there's nothing to go through", clock.through)
    }

    @Test fun aPageReadyWhileThePlateLiesBackTakesItFromTheAir() {
        started()
        pass(LAID - 100)
        clock.ready()
        pass(20f)
        assertTrue(clock.open >= 0f)
        assertEquals(0f, clock.lead, 0f)
        assertTrue("it keeps moving, so nothing stops short", clock.at > LAID - 100)
        pass(260f)
        val rest = clock.at
        assertTrue("it glides to a stop", rest < LAID + 50)
        pass(60f)
        assertEquals(rest, clock.at, 10f)
    }

    @Test fun aSlowPageOpensTheStackThatStands() {
        started()
        pass(4_000f)
        assertTrue("the light climbs for as long as it takes", clock.moving)
        clock.ready()
        pass(10f)
        assertEquals(LEAD, clock.lead, 0f)
        pass(LEAD + UNFOLD)
        assertFalse(clock.shown)
        assertFalse(clock.moving)
    }

    @Test fun aSecondReadyChangesNothing() {
        started()
        pass(2_000f)
        clock.ready()
        pass(200f)
        val open = clock.open
        clock.ready()
        assertEquals("not from the start", open, clock.open, 0f)
        pass(LEAD + UNFOLD)
        assertFalse(clock.shown)
        clock.ready()
        assertFalse("nor after it's over", clock.shown)
    }

    @Test fun aPageThatGoesWhileItOpensFoldsBack() {
        started()
        pass(2_000f)
        clock.ready()
        pass(250f)
        val open = clock.open
        clock.cover()
        assertTrue(clock.waiting)
        pass(20f)
        assertTrue("back from where it was", clock.open < open && clock.open > 0f)
        pass(1_000f)
        assertEquals("the stack stands again", CLOSED, clock.open, 0f)
        assertTrue(clock.shown)
        clock.ready()
        pass(LEAD + UNFOLD + 20)
        assertFalse(clock.shown)
    }

    @Test fun readyWhileItFoldsBackGoesOnFromThere() {
        started()
        pass(2_000f)
        clock.ready()
        pass(300f)
        clock.cover()
        pass(50f)
        val open = clock.open
        clock.ready()
        pass(20f)
        assertTrue(clock.open > open)
    }

    @Test fun aLaterCoverFoldsThePageBackIntoTheStack() {
        started()
        clock.ready()
        pass(VANISH + 20)
        assertFalse(clock.shown)
        clock.cover()
        assertTrue(clock.shown)
        assertTrue("never the pocket again", clock.at >= STANDING)
        assertEquals("from the whole page", LEAD + UNFOLD, clock.open, 0f)
        pass(700f)
        assertEquals(CLOSED, clock.open, 0f)
    }

    @Test fun troubleShowsOnceTheStackStandsAndThenHoldsStill() {
        clock.troubled = true
        clock.says = true
        started()
        pass(LAID)
        assertEquals("no dashed plate in the air", 0f, clock.trouble, 0f)
        pass(2_000f)
        assertEquals(1f, clock.trouble, 0f)
        assertEquals(1f, clock.said, 0f)
        assertFalse("nothing moves: a phone left on this draws nothing", clock.moving)
        clock.troubled = false
        assertTrue(clock.moving)
        pass(500f)
        assertEquals(0f, clock.trouble, 0f)
    }

    @Test fun aPageThatComesAfterTroubleHasItsPlateBackBeforeItLiftsOff() {
        clock.troubled = true
        started()
        pass(3_000f)
        clock.ready()
        pass(LEAD + 10)
        assertEquals(0f, clock.trouble, 0.01f)
    }

    @Test fun leavingInTheMiddleOfItEndsIt() {
        started()
        pass(200f)
        clock.leave()
        assertEquals("the stack, whole", STANDING, clock.at, 0f)
        assertFalse("nobody sees it", clock.moving)
        clock.comeBack()
        assertTrue(clock.moving)
        clock.ready()
        pass(300f)
        clock.leave()
        assertFalse("the page is there when they're back", clock.shown)
    }

    @Test fun aPageReadyInTheBackgroundIsThereAtOnce() {
        started()
        pass(200f)
        clock.leave()
        clock.ready()
        assertFalse(clock.shown)
        clock.cover()
        assertEquals("nothing folds either", CLOSED, clock.open, 0f)
        assertTrue(clock.shown)
    }

    @Test fun withAnimationsOffItsOneStillPictureThenThePage() {
        clock.still = true
        assertEquals(STANDING, clock.at, 0f)
        assertFalse(clock.moving)
        clock.troubled = true
        clock.says = true
        assertEquals(1f, clock.trouble, 0f)
        assertEquals(1f, clock.said, 0f)
        clock.ready()
        assertFalse(clock.shown)
        clock.cover()
        assertEquals(CLOSED, clock.open, 0f)
    }

    @Test fun animationsThatEndInTheMiddleOfItLeaveThePage() {
        started()
        pass(2_000f)
        clock.ready()
        pass(300f)
        clock.still = true
        assertFalse("not half open for good", clock.shown)
    }

    @Test fun aHeldUpFrameDoesntSkipTheWay() {
        started()
        clock.step(900f)
        assertTrue("the plate is still in the pocket", clock.at <= 50f)
    }

    @Test fun anHourOfWaitingKeepsTheLightEven() {
        started()
        pass(3_600_000f)
        assertTrue(clock.at < STANDING + 40_000)
        val at = clock.at
        clock.step(10f)
        assertEquals(10f, clock.at - at, 0.01f)
    }
}
