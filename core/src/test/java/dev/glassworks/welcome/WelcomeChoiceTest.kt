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

        // A cancelled probe returns Float.MAX_VALUE (finite); forced mode must treat it as failed too.
        probed.clear()
        val cancelled = WelcomeGlass.pickFor(WelcomeLevel.FULL) { l ->
            probed += l
            Float.MAX_VALUE
        }
        assertNull(cancelled)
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

    private fun simulate(frames: List<Float>, initial: WelcomeLevel): List<Pair<Int, WelcomeChoice.Action>> {
        val w = WelcomeChoice.Watch(initial)
        var t = 0.0
        val out = mutableListOf<Pair<Int, WelcomeChoice.Action>>()
        for (ms in frames) {
            t += ms
            val a = w.onFrame(ms)
            if (a != WelcomeChoice.Action.Keep) {
                out += kotlin.math.round(t).toInt() to a
                if (a == WelcomeChoice.Action.GiveUp) break
            }
        }
        return out
    }

    private fun assertSimulation(
        name: String,
        frames: List<Float>,
        initial: WelcomeLevel,
        expected: List<Pair<Int, WelcomeChoice.Action>>,
    ) {
        val actual = simulate(frames, initial)
        assertEquals("$name from $initial actions", expected.map { it.second }, actual.map { it.second })
        val frameTol = kotlin.math.ceil(frames.max().toDouble()).toInt() + 1
        for (i in expected.indices) {
            val expMs = expected[i].first
            val actMs = actual[i].first
            assertTrue(
                "$name from $initial step $i: expected ~$expMs ms (±$frameTol), got $actMs ms",
                kotlin.math.abs(actMs - expMs) <= frameTol,
            )
        }
    }

    private fun repeatPattern(times: Int, vararg pattern: Float): List<Float> =
        buildList(times * pattern.size) { repeat(times) { for (ms in pattern) add(ms) } }

    @Test fun watchRuleTableMatchesFromFullAndLean() {
        val v = 1000f / 60f
        val dGood = WelcomeChoice.Action.Down(WelcomeLevel.GOOD)
        val dLean = WelcomeChoice.Action.Down(WelcomeLevel.LEAN)
        val dBare = WelcomeChoice.Action.Down(WelcomeLevel.BARE)
        val plain = WelcomeChoice.Action.GiveUp

        data class Case(
            val name: String,
            val frames: List<Float>,
            val fromFull: List<Pair<Int, WelcomeChoice.Action>>,
            val fromLean: List<Pair<Int, WelcomeChoice.Action>>,
        )

        val cases = listOf(
            Case("30 fps steady", repeatPattern(200, 33.4f), emptyList(), emptyList()),
            Case("16,16,50,50 (30 fps)", repeatPattern(60, v, v, 50f, 50f), emptyList(), emptyList()),
            Case(
                "16/50 pairs + 143 stall",
                repeatPattern(7, v, 50f) + listOf(143f) + repeatPattern(40, v, 50f),
                emptyList(),
                emptyList(),
            ),
            Case(
                "33/50 (24 fps)",
                repeatPattern(70, 33.3f, 50f),
                listOf(1083 to dGood, 2166 to dLean, 3249 to dBare),
                listOf(1083 to dBare),
            ),
            Case(
                "5x50+33",
                repeatPattern(20, 50f, 50f, 50f, 50f, 50f, 33.3f),
                listOf(667 to dGood, 1333 to dLean, 2033 to dBare, 2700 to plain),
                listOf(667 to dBare, 1333 to plain),
            ),
            Case(
                "6x33+100 (23 fps)",
                repeatPattern(20, 33.3f, 33.3f, 33.3f, 33.3f, 33.3f, 33.3f, 100f),
                listOf(1199 to dGood, 2398 to dLean, 3598 to dBare),
                listOf(1199 to dBare),
            ),
            Case("5x33+50 (27.7 fps)", repeatPattern(30, 33.3f, 33.3f, 33.3f, 33.3f, 33.3f, 50f), emptyList(), emptyList()),
            Case(
                "steady 40",
                repeatPattern(130, 40f),
                listOf(1040 to dGood, 2080 to dLean, 3120 to dBare),
                listOf(1040 to dBare),
            ),
            Case(
                "steady 50",
                repeatPattern(100, 50f),
                listOf(650 to dGood, 1300 to dLean, 1950 to dBare, 2600 to plain),
                listOf(650 to dBare, 1300 to plain),
            ),
            Case(
                "steady 63.5",
                repeatPattern(80, 63.5f),
                listOf(698 to dGood, 1397 to dLean, 2096 to dBare, 2794 to plain),
                listOf(698 to dBare, 1397 to plain),
            ),
            Case(
                "steady 100",
                repeatPattern(50, 100f),
                listOf(700 to dLean, 1400 to plain),
                listOf(700 to plain),
            ),
            Case(
                "steady 200",
                repeatPattern(25, 200f),
                listOf(800 to dLean, 1600 to plain),
                listOf(800 to plain),
            ),
            Case(
                "PX30 clustered",
                repeatPattern(60, 15.9f) + repeatPattern(6, 47.7f) + listOf(143f) + repeatPattern(150, 15.9f),
                emptyList(),
                emptyList(),
            ),
            Case(
                "PX30 burst first",
                listOf(143f) + repeatPattern(6, 47.7f) + repeatPattern(200, 15.9f),
                emptyList(),
                emptyList(),
            ),
            Case(
                "two stalls 143",
                repeatPattern(20, 15.9f) + listOf(143f) + repeatPattern(10, 15.9f) + listOf(143f) + repeatPattern(100, 15.9f),
                emptyList(),
                emptyList(),
            ),
            Case("90 Hz 22/33/44 (30 fps)", repeatPattern(60, 22.2f, 33.3f, 44.4f), emptyList(), emptyList()),
            Case("120 Hz mixed 30 fps", repeatPattern(70, 25f, 41.7f), emptyList(), emptyList()),
            Case("60 fps", repeatPattern(300, v), emptyList(), emptyList()),
        )

        for (c in cases) {
            assertSimulation(c.name, c.frames, WelcomeLevel.FULL, c.fromFull)
            assertSimulation(c.name, c.frames, WelcomeLevel.LEAN, c.fromLean)
        }
    }

    @Test fun randomPx30LikeFlightsNeverStepDown() {
        val rng = kotlin.random.Random(1)
        repeat(2_000) { flight ->
            val frames = FloatArray(230) {
                val p = rng.nextFloat()
                when {
                    p < 0.93f -> 15.9f
                    p < 0.98f -> 31.9f
                    else -> 47.7f
                }
            }
            frames[rng.nextInt(frames.size)] = 48f + rng.nextFloat() * (143f - 48f)
            val w = WelcomeChoice.Watch(WelcomeLevel.LEAN)
            for (ms in frames) {
                assertEquals("random PX30 flight $flight", WelcomeChoice.Action.Keep, w.onFrame(ms))
            }
        }
    }

    /** Under 30 fps on faster screens too, and exactly 30 on them. */
    @Test fun mixedVsyncIntervalsAt60And90And120Hz() {
        val slow = listOf(
            "60 Hz 3x33+50" to floatArrayOf(33.33f, 33.33f, 33.33f, 50f),
            "90 Hz 33/44" to floatArrayOf(33.33f, 44.44f),
            "120 Hz 33/42" to floatArrayOf(33.33f, 41.67f),
            "120 Hz 25/42/42" to floatArrayOf(25f, 41.67f, 41.67f),
        )
        for ((name, p) in slow) {
            val steps = simulate(repeatPattern(200 / p.size, *p), WelcomeLevel.GOOD)
            assertEquals(name, listOf(WelcomeChoice.Action.Down(WelcomeLevel.LEAN), WelcomeChoice.Action.Down(WelcomeLevel.BARE)), steps.map { it.second })
            assertTrue("$name took ${steps[0].first} ms", steps[0].first in 1_000..1_150)
        }
        val holds = listOf(
            "90 Hz 22/44" to floatArrayOf(22.22f, 44.44f),
            "90 Hz 33/33/22/44" to floatArrayOf(33.33f, 33.33f, 22.22f, 44.44f),
            "120 Hz 25/25/50" to floatArrayOf(25f, 25f, 50f),
        )
        for ((name, p) in holds) assertEquals(name, emptyList<Any>(), simulate(repeatPattern(200 / p.size, *p), WelcomeLevel.GOOD))
    }

    @Test fun aLongStallOrTwoOrThreeSlowFramesDontStepDown() {
        for (base in listOf(16.67f, 33.33f)) {
            assertEquals("450 ms among $base", emptyList<Any>(), simulate(repeatPattern(15, base) + 450f + repeatPattern(60, base), WelcomeLevel.LEAN))
        }
        val hiccups = repeatPattern(20, 16.67f) + repeatPattern(2, 140f) + repeatPattern(30, 16.67f) + repeatPattern(3, 80f) + repeatPattern(70, 16.67f)
        assertEquals("two of 140 ms, then three of 80", emptyList<Any>(), simulate(hiccups, WelcomeLevel.LEAN))
        // Nor does a stall make a mildly slow panel skip a level.
        val spiked = simulate(repeatPattern(15, 36.5f) + 400f + repeatPattern(20, 36.5f), WelcomeLevel.FULL)
        assertEquals(listOf(WelcomeChoice.Action.Down(WelcomeLevel.GOOD)), spiked.map { it.second })
    }

    @Test fun watchClearsHistoryOnResetAndLevelChange() {
        val w = WelcomeChoice.Watch(WelcomeLevel.GOOD)
        // 12 frames of 50 ms keep (sum - longest = 550 < 600); 13th would step down.
        repeat(12) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f)) }
        // Pause/resume clears the ring so one slow frame afterward cannot finish the old window.
        w.reset()
        assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f))
        assertEquals(WelcomeLevel.GOOD, w.level)

        // 11 more frames keep, 13th since reset steps down to LEAN and clears the ring.
        repeat(11) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f)) }
        assertEquals(WelcomeChoice.Action.Down(WelcomeLevel.LEAN), w.onFrame(50f))
        repeat(12) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f)) }
        assertEquals(WelcomeChoice.Action.Down(WelcomeLevel.BARE), w.onFrame(50f))
        repeat(12) { assertEquals(WelcomeChoice.Action.Keep, w.onFrame(50f)) }
        assertEquals(WelcomeChoice.Action.GiveUp, w.onFrame(50f))
    }
}
