package dev.glassworks.hawebrtc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sound every player shares: on for one that is to be heard, whatever silent ones come and go. */
class PlayoutTest {
    private val said = ArrayList<Boolean>()
    private val set: (Boolean) -> Unit = { said += it }
    private val playout = Playout()

    @Test fun silentPlayersNeverTurnItOn() {
        repeat(3) { playout.join(false, set) }
        repeat(3) { playout.leave(false, set) }
        assertEquals(listOf(false, false, false), said)
    }

    @Test fun aSilentOneNeverTurnsAnothersSoundOff() {
        playout.join(true, set)
        playout.join(false, set)
        playout.leave(false, set)
        assertTrue(said.toString(), said.all { it })
    }

    @Test fun mutingTheOnlyOneHeardTurnsItOffAndUnmutingOnAgain() {
        playout.join(true, set)
        playout.change(false, set)
        assertEquals(listOf(true, false), said)
        playout.change(true, set)
        assertEquals(listOf(true, false, true), said)
        playout.change(false, set)
        playout.leave(false, set)
        assertEquals("a muted one leaves nothing on", false, said.last())
    }

    @Test fun mutingOneLeavesAnotherHeard() {
        playout.join(true, set)
        playout.join(true, set)
        playout.change(false, set)
        assertTrue(said.toString(), said.all { it })
        playout.leave(true, set)
        assertEquals("the last one heard has gone", false, said.last())
    }

    @Test fun itStaysOnUntilTheLastOneToBeHeardGoes() {
        playout.join(false, set)
        playout.join(true, set)
        playout.join(true, set)
        playout.leave(true, set)
        assertEquals(listOf(false, true, true), said)
        playout.leave(true, set)
        assertEquals("the silent one is still there", false, said.last())
        playout.join(true, set)
        assertEquals("and again", true, said.last())
    }
}
