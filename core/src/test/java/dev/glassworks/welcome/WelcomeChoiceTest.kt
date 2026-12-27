/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pre-start level choice and playback step-down/give-up rules, called directly with numbers. */
class WelcomeChoiceTest {

    @Test fun px30ColdAndWarmAllLandOnLean() {
        // Real PX30 (Mali-G31, 1024x600) measurements from #4787: LEAN holds 60 fps while GOOD drops frames at burst.
        assertEquals(WelcomeLevel.LEAN, WelcomeChoice.pick(tFull = 78.35f, tBare = 34.09f))
        assertEquals(WelcomeLevel.LEAN, WelcomeChoice.pick(tFull = 71.55f, tBare = 38.04f))
        assertEquals(WelcomeLevel.LEAN, WelcomeChoice.pick(tFull = 65.70f, tBare = 27.94f))
    }

    @Test fun fastChipPicksFullInASingleProbe() {
        val probed = mutableListOf<WelcomeLevel>()
        val level = WelcomeChoice.choose { l ->
            probed += l
            when (l) {
                WelcomeLevel.FULL -> 6.8f
                else -> error("should not probe $l")
            }
        }
        assertEquals(WelcomeLevel.FULL, level)
        assertEquals(listOf(WelcomeLevel.FULL), probed)
    }

    @Test fun midFastChipPicksGoodAndProbesAtMostTwoLevels() {
        val probed = mutableListOf<WelcomeLevel>()
        val level = WelcomeChoice.choose { l ->
            probed += l
            when (l) {
                WelcomeLevel.FULL -> 20f
                WelcomeLevel.BARE -> 8f
                else -> error("unexpected probe $l")
            }
        }
        assertEquals(WelcomeLevel.GOOD, level)
        assertEquals(listOf(WelcomeLevel.FULL, WelcomeLevel.BARE), probed)
    }

    @Test fun accurateMidChipPrefersLeanOverARiskyGood() {
        // On a 1x chip with FULL=32, BARE=12, GOOD is ~20 ms (misses 60 fps) while LEAN is ~15 ms (holds 60 fps).
        assertEquals(WelcomeLevel.LEAN, WelcomeChoice.pick(tFull = 32f, tBare = 12f))
    }

    @Test fun slowButPlayableAndCpuBoundChipsStartAtBare() {
        // Fill-bound chip slower than PX30, still playable at BARE if cost() reads double.
        assertEquals(WelcomeLevel.BARE, WelcomeChoice.pick(tFull = 110f, tBare = 48f))
        // Fixed-overhead/CPU-bound slow chip: low fill slope must not fool optimistic() into GOOD or LEAN.
        assertEquals(WelcomeLevel.BARE, WelcomeChoice.pick(tFull = 52f, tBare = 48f))
    }

    @Test fun hopelessChipReturnsNullBeforeStarting() {
        assertNull(WelcomeChoice.pick(tFull = 160f, tBare = 75f))
        assertNull(WelcomeChoice.pick(tFull = 120f, tBare = 61f))
        assertNull(WelcomeChoice.choose { Float.MAX_VALUE })
        assertNull(WelcomeChoice.choose { Float.NaN })
    }

    @Test fun steppingDownInPlaybackAndGivingUpAtBare() {
        val w = WelcomeChoice.Watch(WelcomeLevel.GOOD)
        // Sustained ~28 fps (36 ms): 11 slow frames keep, 12th steps down to LEAN.
        repeat(11) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(36f)) }
        assertEquals(WelcomeChoice.Action.Down(WelcomeLevel.LEAN), w.onFrame(36f))
        assertEquals(WelcomeLevel.LEAN, w.level)

        // Sustained ~14 fps (70 ms): 6 frames = 420 ms >= 400 ms steps down faster to BARE.
        repeat(5) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(70f)) }
        assertEquals(WelcomeChoice.Action.Down(WelcomeLevel.BARE), w.onFrame(70f))
        assertEquals(WelcomeLevel.BARE, w.level)

        // Sustained ~12 fps (85 ms) at BARE: gives up calmly after 6 frames (~510 ms).
        repeat(5) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(85f)) }
        assertEquals(WelcomeChoice.Action.GiveUp, w.onFrame(85f))
    }

    @Test fun oneLongFrameOrBriefHiccupNeverCausesAStep() {
        val w = WelcomeChoice.Watch(WelcomeLevel.LEAN)
        // One huge GC/driver stall followed by normal 60 fps frames.
        assertEquals(WelcomeChoice.Action.Keep, w.onFrame(250f))
        repeat(20) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(16f)) }
        assertEquals(WelcomeLevel.LEAN, w.level)

        // Five slow frames (< MIN_SLOW_FRAMES) interrupted by one normal frame reset the streak.
        repeat(5) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(90f)) }
        assertEquals(WelcomeChoice.Action.Keep, w.onFrame(16f))
        repeat(5) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(90f)) }
        assertEquals(WelcomeLevel.LEAN, w.level)
    }
}
