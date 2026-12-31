/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where setup's stage has its things on each size of screen. */
class StageShapeTest {
    /** Every size a frame has or a tablet is likely to, in dp. */
    private val sizes = listOf(
        960f to 480f, 1280f to 800f, 480f to 480f, 800f to 1280f, 390f to 760f, // the five that were laid out
        480f to 408f, // a square one with Android's bar
        500f to 889f, 540f to 960f, 1024f to 600f, 480f to 800f, 360f to 800f, 640f to 360f, 1080f to 1920f, 720f to 720f, 1920f to 1080f,
    )

    @Test fun theS1IsAsItWasDrawn() {
        val s = StageShape.of(960f, 480f)
        assertEquals(StageShape.Spot(236f, 240f, 1.9f), s.rest)
        assertEquals(StageShape.Spot(236f, 404f, 1.1f), s.hold)
        assertEquals(228f, s.code, 0f)
        assertEquals(StageShape.Point(372f, 186f), s.dashboard)
        assertEquals(StageShape.Box(482f, 20f, 430f, 440f), s.words)
        assertEquals("the lamp is near the foot of the screen", StageShape.Lamp(236f, 463f, 193f), s.lamp)
        assertFalse(s.over)
    }

    @Test fun aSquareScreenMakesRoomBesideWhatItHolds() {
        val s = StageShape.of(480f, 480f)
        assertEquals("only the lamp goes under it", null, s.hold)
        assertTrue(s.lampHeld.x == s.held.x && s.lampHeld.y > s.held.y + maxOf(s.code, s.phone.y, s.dashboard.y) / 2)
        assertTrue(s.held.x + s.code / 2 <= s.wordsHeld.x)
        assertTrue("else the words are under it", s.over && s.words.y > s.rest.y)
    }

    /** Whatever the screen: all of it is on it, and the words never lie under what's held up. */
    @Test fun everythingIsOnEveryScreen() {
        for ((w, h) in sizes) for (letters in listOf(1f, 2f)) {
            val s = StageShape.of(w, h, letters)
            val at = "$w x $h at $letters"
            fun on(what: String, x: Float, y: Float, bw: Float, bh: Float) = assertTrue("$at: $what is off the screen", x >= -.5f && y >= -.5f && x + bw <= w + .5f && y + bh <= h + .5f)
            for ((what, b) in listOf("the words" to s.words, "the words beside it" to s.wordsHeld)) on(what, b.x, b.y, b.width, b.height)
            for ((what, p) in listOf("the code" to StageShape.Point(s.code, s.code), "the phone" to s.phone, "the dashboard" to s.dashboard)) {
                val x = s.held.x - p.x / 2
                val y = s.held.y - p.y / 2
                on(what, x, y, p.x, p.y)
                val b = s.wordsHeld
                assertFalse("$at: $what lies over the words", x < b.x + b.width - 1 && x + p.x > b.x + 1 && y < b.y + b.height - 1 && y + p.y > b.y + 1)
            }
            // What stands up comes from the stack: it's there under it, large enough to see, with room for the light between them.
            s.hold?.let { p ->
                on("the stack under it", p.x - 52 * p.unit, p.y - 49 * p.unit, 104 * p.unit, 98 * p.unit)
                val low = s.held.y + maxOf(s.code, s.phone.y, s.dashboard.y) / 2
                assertTrue("$at: the stack touches what it holds up", p.y - 49 * p.unit >= low + 8)
                val b = s.wordsHeld
                assertFalse("$at: the stack lies over the words", p.x + 52 * p.unit > b.x && p.x - 52 * p.unit < b.x + b.width && p.y + 49 * p.unit > b.y && p.y - 49 * p.unit < b.y + b.height)
                assertTrue("$at: the stack is ${98 * p.unit} high", 98 * p.unit >= 36)
            } ?: assertTrue("$at: only phones and square layouts go without", s.over && (w < 600f || w > h * .8f))
            assertTrue("$at: the code is ${s.code} wide", s.code >= if (letters > 1f) 120f else 140f)
            // The stack is 104 units wide and about 98 high.
            for ((what, p) in listOf("the stack" to s.rest, "the large stack" to s.big, "the last stack" to s.end)) on(what, p.x - 52 * p.unit, p.y - 49 * p.unit, 104 * p.unit, 98 * p.unit)
        }
    }

    /** The devices the radio reaches: on the screen, apart, and with their lines to the stack clear of the words and the arrow. With large letters over the words there are none. */
    @Test fun theDevicesAreClearOfTheWords() {
        for ((w, h) in sizes + listOf(320f to 320f, 360f to 360f, 360f to 640f, 1280f to 720f, 800f to 360f)) for (letters in listOf(1f, 2f)) {
            val s = StageShape.of(w, h, letters)
            if (s.over && letters > 1f) continue
            val at = "$w x $h at $letters"
            val half = s.tile / 2
            assertEquals(at, if (s.over) 4 else 5, s.around.size)
            for ((i, p) in s.around.withIndex()) {
                assertTrue("$at: $p is off the screen", p.x - half >= 5 && p.y - half >= 5 && p.x + half <= w - 5 && p.y + half <= h - 5)
                if (s.over) assertTrue("$at: $p comes near the words at ${s.words.y}", p.y + half <= s.words.y - 10 && s.rest.y < s.words.y)
                else assertTrue("$at: $p comes near the words at ${s.words.x}", p.x + half <= s.words.x - 9 && s.rest.x < s.words.x)
                assertTrue("$at: $p is on the back arrow", p.x - half >= StageShape.BACK_ENDS || p.y - half >= StageShape.BACK_ENDS)
                for (o in s.around.drop(i + 1)) assertTrue("$at: $p and $o touch", kotlin.math.abs(p.x - o.x) > s.tile + 4 || kotlin.math.abs(p.y - o.y) > s.tile + 4)
            }
        }
    }

    /** What's written beside the stack ends before the words. */
    @Test fun namesEndBeforeTheWords() {
        for ((w, h) in sizes) StageShape.of(w, h).let { s -> assertTrue("$w x $h", s.namesEnd < if (s.over) w else s.words.x) }
    }

    /** The lamp's line stands under everything it lights, and over the words: never through a plate, a phone or a line of text. */
    @Test fun theLampIsClearOfEverything() {
        for ((w, h) in sizes) for (letters in listOf(1f, 2f)) {
            val s = StageShape.of(w, h, letters)
            val at = "$w x $h at $letters"
            for ((what, p, l) in listOfNotNull(Triple("the stack", s.rest, s.lamp), Triple("the large stack", s.big, s.lamp), Triple("the last stack", s.end, s.lampEnd), s.hold?.let { Triple("the small stack", it, s.lampHeld) }))
                assertTrue("$at: the line (${l.y}) is under $what (${p.y + 49 * p.unit})", l.y >= p.y + 49 * p.unit + 1)
            val low = s.held.y + maxOf(s.code, s.phone.y, s.dashboard.y) / 2
            assertTrue("$at: the line (${s.lampHeld.y}) is under what's held up ($low)", s.lampHeld.y >= low + 3)
            for ((what, l) in listOf("it" to s.lamp, "it, held" to s.lampHeld, "it, last" to s.lampEnd))
                assertTrue("$at: all of $what is on the screen: $l", l.x - l.width / 2 >= 0 && l.x + l.width / 2 <= w && l.y + s.lampThick < h)
            if (s.over) assertTrue("$at: the words (${s.words.y}) begin under the line (${s.lamp.y})", s.words.y >= s.lamp.y + 8)
        }
    }

    @Test fun aPictureOfTheDashboardHasTheScreensProportions() {
        for ((w, h) in sizes) StageShape.of(w, h).dashboard.let { assertEquals("$w x $h", w / h, it.x / it.y, .01f) }
    }

    @Test fun largeLettersGetTheRoom() {
        for ((w, h) in sizes) {
            val usual = StageShape.of(w, h)
            val large = StageShape.of(w, h, StageShape.LARGE_LETTERS)
            assertTrue("$w x $h", large.words.width * large.words.height > usual.words.width * usual.words.height && large.rest.unit < usual.rest.unit)
        }
    }
}
