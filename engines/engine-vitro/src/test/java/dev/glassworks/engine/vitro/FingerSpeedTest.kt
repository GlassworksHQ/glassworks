/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.FingerSpeed
import org.junit.Assert.assertEquals
import org.junit.Test

/** The speed a low month is flung with ([FingerSpeed]): each finger downwards, then the same one upwards. */
class FingerSpeedTest {
    private class Finger(val what: String, val expected: ClosedFloatingPointRange<Float>, val points: List<Pair<Long, Float>>, val lifts: Long)

    /** Places every [every] ms from [from], over [ms], at [speed] px/ms. */
    private fun MutableList<Pair<Long, Float>>.go(ms: Long, speed: Float, every: Long = 8) = apply {
        val (t0, y0) = lastOrNull() ?: (0L to 500f).also { add(it) }
        for (t in every..ms step every) add(t0 + t to y0 + t * speed)
    }

    private fun path(build: MutableList<Pair<Long, Float>>.() -> Unit) = mutableListOf<Pair<Long, Float>>().apply(build)

    private val still = -0.5f..0.5f

    private fun fingers(): List<Finger> {
        fun of(what: String, expected: ClosedFloatingPointRange<Float>, after: Long = 4, build: MutableList<Pair<Long, Float>>.() -> Unit) =
            path(build).let { Finger(what, expected, it, it.last().first + after) }
        return listOf(
            of("a steady swipe", 999f..1001f) { go(200, 1f) },
            of("one at 240 a second", 999f..1001f) { go(200, 1f, every = 4) },
            of("a swipe that got faster", 1900f..2100f) { go(80, .2f); go(56, 2f) },
            // 1. The other way first.
            of("up 100 px, then a quick flick down 80", 700f..3400f) { go(64, -100 / 64f); go(32, 80 / 32f) },
            of("up 100 px, then a flick down of 24 ms", 100f..3400f) { go(64, -100 / 64f); go(24, 80 / 24f) },
            // 2. It stood still and the panel went on telling its place.
            of("a fast swipe held for 50 ms", still) { go(80, 3f); go(56, 0f) },
            of("held for 90 ms", still) { go(80, 3f); go(88, 0f) },
            of("held for long", still) { go(80, 3f); go(400, 0f) },
            of("held, and told nothing", still, after = 150) { go(80, 3f) },
            of("held in silence, then told once more", still) { go(80, 3f); go(300, 0f, every = 300) },
            // 3. A late frame.
            of("only the last place inside the window", 1400f..1600f) { go(16, 1.5f); go(90, 1.5f, every = 90) },
            of("lifted 60 ms after its last place", 2900f..3100f, after = 60) { go(80, 3f) },
            of("two places in all", 2400f..2600f) { go(40, 2.5f, every = 40) },
            // Places told together, a millisecond apart.
            of("the last two at once", 900f..1100f) { go(80, 1f, every = 20); go(1, 1f, every = 1) },
            // Late, then slower: a curve through these ends going back, as on the emulator.
            Finger("the wrong-way fling", 1300f..1600f, listOf(0L to 312f, 2L to 315f, 30L to 360f, 95L to 456f), 98),
            Finger("a tap", still, listOf(0L to 312f), 40),
            Finger("nothing", still, emptyList(), 10),
        )
    }

    @Test fun aFingerIsAsFastAsItLastWentAndNeverGoesTheOtherWay() {
        for (finger in fingers()) for (way in listOf(1f, -1f)) {
            val speed = FingerSpeed().apply { for ((t, y) in finger.points) add(t, 500f + way * (y - 500f)) }.at(finger.lifts) * way
            assertEquals("${finger.what}, ${if (way > 0) "down" else "up"}: $speed in ${finger.expected}", true, speed in finger.expected)
        }
    }

    @Test fun anotherGestureStartsAfresh() {
        val speed = FingerSpeed()
        for (i in 0L..40L) speed.add(i * 8, i * 20f)
        assertEquals(2500f, speed.at(322), 1f)
        speed.clear()
        assertEquals(0f, speed.at(322), 0f)
        speed.add(330, 900f)
        assertEquals("one place says nothing", 0f, speed.at(332), 0f)
        speed.add(340, 880f)
        assertEquals(-2000f, speed.at(342), 1f)
    }
}
