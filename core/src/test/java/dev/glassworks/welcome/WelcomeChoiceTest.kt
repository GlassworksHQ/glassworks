/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pre-start level choice and playback step-down/give-up rules, called directly with numbers. */
class WelcomeChoiceTest {

    @Test fun px30ColdAndWarmAllLandOnLean() {
        // Real PX30 (Mali-G31, 1024x600) measurements from #4787: LEAN holds 60 fps while GOOD drops frames at burst.
        assertEquals(WelcomeLevel.LEAN, WelcomeChoice.pick(tFull = 78.35f, tBare = 34.09f))
        assertEquals(WelcomeLevel.LEAN, WelcomeChoice.pick(tFull = 71.55f, tBare = 38.04f))
        assertEquals(WelcomeLevel.LEAN, WelcomeChoice.pick(tFull = 65.70f, tBare = 27.94f))
        // Follow-up PX30 verification runs (8 cold + warm starts): FULL 46..52 ms, BARE 19.5..23.6 ms.
        assertEquals(WelcomeLevel.LEAN, WelcomeChoice.pick(tFull = 46f, tBare = 19.5f))
        assertEquals(WelcomeLevel.LEAN, WelcomeChoice.pick(tFull = 52f, tBare = 23.6f))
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

    @Test fun forcedLevelFailureNeverFallsThroughToAutomatic() {
        val probed = mutableListOf<WelcomeLevel>()
        val failed = WelcomeGlass.pickFor(WelcomeLevel.FULL) { l ->
            probed += l
            Float.NaN
        }
        assertNull(failed)
        assertEquals(listOf(WelcomeLevel.FULL), probed)

        // A valid forced level is kept regardless of speed, probing only that level.
        probed.clear()
        val kept = WelcomeGlass.pickFor(WelcomeLevel.GOOD) { l ->
            probed += l
            120f
        }
        assertEquals(WelcomeLevel.GOOD, kept)
        assertEquals(listOf(WelcomeLevel.GOOD), probed)
    }

    @Test fun steppingDownInPlaybackAndGivingUpAtBare() {
        val w = WelcomeChoice.Watch(WelcomeLevel.GOOD)
        // Sustained ~28 fps (36 ms): 13 frames keep, 14th (504 ms) steps down by 1 to LEAN.
        repeat(13) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(36f)) }
        assertEquals(WelcomeChoice.Action.Down(WelcomeLevel.LEAN), w.onFrame(36f))
        assertEquals(WelcomeLevel.LEAN, w.level)

        // Sustained 20 fps (50 ms): 9 frames keep, 10th (500 ms) steps down by 1 to BARE.
        repeat(9) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f)) }
        assertEquals(WelcomeChoice.Action.Down(WelcomeLevel.BARE), w.onFrame(50f))
        assertEquals(WelcomeLevel.BARE, w.level)

        // Sustained 20 fps (50 ms) at BARE: gives up calmly after 10 frames (500 ms).
        repeat(9) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f)) }
        assertEquals(WelcomeChoice.Action.GiveUp, w.onFrame(50f))
    }

    @Test fun farOverBudgetSkipsALevelAndWorstCaseStaysAboutTwoSeconds() {
        // ~14 fps (70 ms >= 68 ms) starting at FULL skips GOOD -> LEAN, then skips BARE -> GiveUp in ~1.12 s.
        val fast = WelcomeChoice.Watch(WelcomeLevel.FULL)
        var elapsed = 0f
        val actions = mutableListOf<WelcomeChoice.Action>()
        for (i in 0 until 30) {
            elapsed += 70f
            val a = fast.onFrame(70f)
            if (a != WelcomeChoice.Action.Keep) {
                actions += a
                if (a == WelcomeChoice.Action.GiveUp) break
            }
        }
        assertEquals(listOf(WelcomeChoice.Action.Down(WelcomeLevel.LEAN), WelcomeChoice.Action.GiveUp), actions)
        assertTrue("far-over give-up took $elapsed ms", elapsed <= 1_200f)

        // Starting at GOOD at 70 ms skips LEAN straight to BARE.
        val fromGood = WelcomeChoice.Watch(WelcomeLevel.GOOD)
        repeat(7) { assertEquals(WelcomeChoice.Action.Keep, fromGood.onFrame(70f)) }
        assertEquals(WelcomeChoice.Action.Down(WelcomeLevel.BARE), fromGood.onFrame(70f))

        // Worst case from FULL all the way down to GiveUp stays ~2 s across slow speeds (28 fps down to 5 fps).
        for (frameMs in listOf(36f, 50f, 70f, 100f, 150f, 200f)) {
            val w = WelcomeChoice.Watch(WelcomeLevel.FULL)
            var total = 0f
            var gaveUp = false
            for (i in 0 until 200) {
                total += frameMs
                if (w.onFrame(frameMs) == WelcomeChoice.Action.GiveUp) {
                    gaveUp = true
                    break
                }
            }
            assertTrue("gave up at $frameMs ms/frame", gaveUp)
            assertTrue("worst case at $frameMs ms/frame took $total ms (> 2050 ms)", total <= 2_050f)
        }
    }

    @Test fun px30RealFlightStaysOnLeanIncludingClusteredBurst() {
        // Mirrors real PX30 flights (215..249 frames, median 15.93 ms, p95 31.9..47.7 ms, worst 48..143 ms,
        // 5..13 frames > 34 ms, 35..61 frames > 20 ms), with slow frames clustered tightly around the burst.
        val flight = mutableListOf<Float>()
        // Calm opening (80 frames, mostly 16 ms with occasional 32 ms).
        repeat(80) { i -> flight += if (i % 7 == 0) 31.9f else 15.93f }
        // Burst peak: 6x 48 ms + 1x 143 ms + 32 ms + 16 ms sitting close together around the burst.
        flight += listOf(
            15.93f, 31.9f, 15.93f, 47.7f, 15.93f, 31.9f, 47.7f, 47.7f, 143f,
            47.7f, 15.93f, 31.9f, 47.7f, 15.93f, 15.93f, 31.9f, 47.7f, 15.93f, 31.9f, 15.93f,
        )
        // Rest of flight (130 frames, mostly 16 ms with remaining 32 ms and 6 scattered 48 ms frames -> 13 over 34 ms).
        repeat(130) { i ->
            flight += when {
                i % 22 == 5 -> 47.7f
                i % 5 == 0 -> 31.9f
                else -> 15.93f
            }
        }
        assertTrue("frame count in PX30 range: ${flight.size}", flight.size in 215..249)
        assertTrue("over 34 ms in PX30 range", flight.count { it > 34f } in 5..13)
        assertTrue("over 20 ms in PX30 range", flight.count { it > 20f } in 35..61)

        val w = WelcomeChoice.Watch(WelcomeLevel.LEAN)
        for ((index, ms) in flight.withIndex()) {
            assertEquals("PX30 flight frame $index ($ms ms)", WelcomeChoice.Action.Keep, w.onFrame(ms))
        }
        assertEquals(WelcomeLevel.LEAN, w.level)
    }

    @Test fun mixedVsyncIntervalsUnder30FpsStepDownAt60_90_120Hz() {
        val patterns = listOf(
            "60Hz 33/50 (24 fps)" to floatArrayOf(33f, 50f),
            "60Hz 5x50+1x33 (21 fps)" to floatArrayOf(50f, 50f, 50f, 50f, 50f, 33f),
            "60Hz 3x33.33+1x50 (26.7 fps)" to floatArrayOf(33.33f, 33.33f, 33.33f, 50f),
            "90Hz 33.33/44.44 (25.7 fps)" to floatArrayOf(33.33f, 44.44f),
            "120Hz 33.33/41.67 (26.7 fps)" to floatArrayOf(33.33f, 41.67f),
            "120Hz 25/41.67/41.67 (27.7 fps)" to floatArrayOf(25f, 41.67f, 41.67f),
        )
        for ((name, pattern) in patterns) {
            val w = WelcomeChoice.Watch(WelcomeLevel.GOOD)
            var elapsed = 0f
            var stepped: WelcomeChoice.Action? = null
            for (i in 0 until 40) {
                val ms = pattern[i % pattern.size]
                elapsed += ms
                val a = w.onFrame(ms)
                if (a != WelcomeChoice.Action.Keep) {
                    stepped = a
                    break
                }
            }
            assertEquals("$name should step down", WelcomeChoice.Action.Down(WelcomeLevel.LEAN), stepped)
            assertTrue("$name took $elapsed ms", elapsed in 480f..650f)
        }
    }

    @Test fun holding30FpsAt60_90_120HzNeverStepsDown() {
        val patterns = listOf(
            "60Hz steady 30 fps" to floatArrayOf(33.33f),
            "60Hz mixed 16.67/50 (30 fps)" to floatArrayOf(16.67f, 50f),
            "90Hz steady 30 fps" to floatArrayOf(33.33f),
            "90Hz mixed 22.22/44.44 (30 fps)" to floatArrayOf(22.22f, 44.44f),
            "90Hz mixed 33.33/33.33/22.22/44.44 (30 fps)" to floatArrayOf(33.33f, 33.33f, 22.22f, 44.44f),
            "120Hz steady 30 fps" to floatArrayOf(33.33f),
            "120Hz mixed 25/41.67 (30 fps)" to floatArrayOf(25f, 41.67f),
            "120Hz mixed 25/25/50 (30 fps)" to floatArrayOf(25f, 25f, 50f),
        )
        for ((name, pattern) in patterns) {
            val w = WelcomeChoice.Watch(WelcomeLevel.LEAN)
            repeat(200) { i ->
                assertEquals("$name frame $i", WelcomeChoice.Action.Keep, w.onFrame(pattern[i % pattern.size]))
            }
            assertEquals(name, WelcomeLevel.LEAN, w.level)
        }
    }

    @Test fun oneLongFrameOrShortHiccupNeverCausesAStep() {
        // Single long GC/driver stall during 60 fps or 30 fps never steps down.
        for (base in listOf(16.67f, 33.33f)) {
            val w = WelcomeChoice.Watch(WelcomeLevel.LEAN)
            repeat(15) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(base)) }
            assertEquals(WelcomeChoice.Action.Keep, w.onFrame(450f))
            repeat(30) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(base)) }
            assertEquals(WelcomeLevel.LEAN, w.level)
        }

        // Short 2-frame and 3-frame hiccups surrounded by 60 fps never step down.
        val hiccup = WelcomeChoice.Watch(WelcomeLevel.LEAN)
        repeat(20) { assertEquals(WelcomeChoice.Action.Keep, hiccup.onFrame(16.67f)) }
        repeat(2) { assertEquals(WelcomeChoice.Action.Keep, hiccup.onFrame(140f)) }
        repeat(30) { assertEquals(WelcomeChoice.Action.Keep, hiccup.onFrame(16.67f)) }
        repeat(3) { assertEquals(WelcomeChoice.Action.Keep, hiccup.onFrame(80f)) }
        repeat(30) { assertEquals(WelcomeChoice.Action.Keep, hiccup.onFrame(16.67f)) }
        assertEquals(WelcomeLevel.LEAN, hiccup.level)

        // One huge spike during a barely-slow 36 ms stream still steps down by 1 (not a false 2-level skip).
        val spiked = WelcomeChoice.Watch(WelcomeLevel.FULL)
        repeat(13) { assertEquals(WelcomeChoice.Action.Keep, spiked.onFrame(36f)) }
        assertEquals(WelcomeChoice.Action.Down(WelcomeLevel.GOOD), spiked.onFrame(400f))
    }

    @Test fun watchClearsHistoryOnResetAndLevelChange() {
        val w = WelcomeChoice.Watch(WelcomeLevel.GOOD)
        repeat(9) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f)) }
        // Pause/resume clears history so one slow frame afterward cannot finish the old window.
        w.reset()
        assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f))
        assertEquals(WelcomeLevel.GOOD, w.level)

        // Stepping down clears history so the new level starts with a fresh window.
        repeat(8) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f)) }
        assertEquals(WelcomeChoice.Action.Down(WelcomeLevel.LEAN), w.onFrame(50f))
        repeat(9) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f)) }
        assertEquals(WelcomeChoice.Action.Down(WelcomeLevel.BARE), w.onFrame(50f))
    }
}
