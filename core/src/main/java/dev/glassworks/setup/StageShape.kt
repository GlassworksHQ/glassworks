/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import kotlin.math.max
import kotlin.math.min

/**
 * Where setup's stage has everything, for one size of screen, in dp: the stack, what it holds up, the words beside or under
 * them, and the light. Five screens were laid out by hand (the design's own table, #1878); any other is the one of them it's
 * most like, stretched to its size. With letters 1.6 times as large or more the stack gives the words its room. Pure.
 */
class StageShape private constructor(private val on: Laid, val width: Float, val height: Float) {
    /** The middle of the stack and the size of its unit. */
    data class Spot(val x: Float, val y: Float, val unit: Float)
    data class Box(val x: Float, val y: Float, val width: Float, val height: Float)
    data class Point(val x: Float, val y: Float)

    /** The middle of the lamp's line, and how long that is. */
    data class Lamp(val x: Float, val y: Float, val width: Float)

    private val kx = width / on.w
    private val ky = height / on.h
    private val k = min(kx, ky)

    private fun spot(s: Spot) = Spot(s.x * kx, s.y * ky, s.unit * k)
    private fun box(b: Box) = Box(b.x * kx, b.y * ky, b.width * kx, b.height * ky)
    private fun point(p: Point) = Point(p.x * kx, p.y * ky)
    private fun lamp(l: Lamp) = Lamp(l.x * kx, l.y * ky, l.width * k)

    /** The words are under the stack, not beside it. */
    val over: Boolean = on.over

    /** The stack as a step has it; larger, for the moments that are about it; and small, under what it holds up. */
    val rest = spot(on.rest)
    val big = spot(on.big)

    /** On phones and square layouts, what's held up takes the stack's place. */
    val hold: Spot? = on.hold?.let(::spot)

    /** Where the welcome has its stack, and setup its last scene. */
    val end = spot(on.end)

    /** The heading of the last scene: its baseline, and its size in sp. */
    val endTitle: Float = on.endTitle * ky
    val endLetters: Float = on.endLetters * k

    /** The middle of what's held up, and how large each kind of it is. */
    val held = point(on.held)
    val code: Float = on.code * k
    val phone = Point(on.phone.x * k, on.phone.y * k)

    /** A picture of the dashboard has the screen's own proportions. */
    val dashboard: Point = (on.dash.x * k).let { w -> min(w, on.dash.y * k * width / height).let { Point(it, it * height / width) } }

    /** The words, and where they go while something is held up beside them. */
    val words = box(on.words)
    val wordsHeld: Box = box(on.wordsHeld ?: on.words)

    /** On a square screen, a step whose choices fill it has the stack small at the top, no devices around it, and the words right under it. */
    val small: Spot? = on.small?.let(::spot)
    val wordsFull: Box = box(on.wordsFull ?: on.words)

    /** Everything on a large screen is a little larger. */
    val scale: Float = on.scale

    /** The lamp stands right under the stack, or at the foot of a wide glass: never through a plate. */
    val lamp = lamp(on.lamp)
    val lampHeld = lamp(on.lampHeld ?: on.lamp)
    val lampEnd = lamp(on.lampEnd)
    val lampSmall = lamp(on.lampSmall ?: on.lamp)

    /** How thick its line is: a large screen is looked at from further away. */
    val lampThick: Float = 3.5f * if (width > 1000f || height > 1000f) 1.4f else if (over && width < 500f) .86f else 1f

    /** How wide the tile of a device is that the radio reaches. */
    val tile: Float = if (on.fan) FAN_TILE * k else if (scale > 1f) 58f else 42f

    /**
     * The middles of those tiles, around the stack: beside the words, or over them. None is on the back arrow, past an edge
     * or near a word, and nor is its line to the stack. Over the words there's room for two on each side, on a square screen in a flat fan.
     */
    val around: List<Point> = when {
        on.fan -> FAN.map { Point(it.x * kx, it.y * ky) }
        over -> (if (scale > 1f) 1.48f * rest.unit / 2.9f else .86f * min(1f, width / 390f)).let { far -> OVER.map { Point(it.x * far, it.y * far) } }
        else -> min(rest.unit / 1.9f, 1.48f).let { far -> BESIDE.map { Point(it.x * far, it.y * far) } }
    }.map { p ->
        val half = tile / 2
        val right = (if (over) width else words.x) - EDGE - half
        besideBack((rest.x + p.x).coerceAtMost(right).coerceAtLeast(EDGE + half), max(6f + half, rest.y + p.y), half)
    }

    /** Beside the back arrow or under it, whichever is closer, never in a finger's way. */
    private fun besideBack(x: Float, y: Float, half: Float): Point {
        val free = BACK_ENDS + 6f + half
        return if (x >= free || y >= free) Point(x, y) else if (free - x <= free - y) Point(free, y) else Point(x, free)
    }

    /** What's written beside the stack ends here: before the words, or the edge. */
    val namesEnd: Float = (if (over) width else words.x) - NAME_GAP

    private class Laid(
        val w: Float, val h: Float, val rest: Spot, val big: Spot, val hold: Spot?, val held: Point, val code: Float, val phone: Point, val dash: Point,
        val words: Box, val end: Spot, val endTitle: Float, val endLetters: Float, val lamp: Lamp, val lampEnd: Lamp,
        val lampHeld: Lamp? = null, val wordsHeld: Box? = null, val scale: Float = 1f, val over: Boolean = false,
        /** The devices stand in a flat fan. */
        val fan: Boolean = false,
        val small: Spot? = null, val lampSmall: Lamp? = null, val wordsFull: Box? = null,
    )

    companion object {
        /** From this size of letters on, the words come first. */
        const val LARGE_LETTERS = 1.6f

        /** The back arrow's own corner: so far from the edges, as large as a finger needs it, and where that ends. */
        const val BACK_EDGE = 8f
        const val BACK_SIZE = 52f
        const val BACK_ENDS = BACK_EDGE + BACK_SIZE

        /** So far from the edges of the screen, and from the words beside them, the devices stay; and a name from both. */
        private const val EDGE = 10f
        private const val NAME_GAP = 14f

        /** From the middle of the stack to each device: beside the words, over them, and on a square screen, where they're so wide. */
        private val BESIDE = listOf(Point(-150f, -150f), Point(132f, -168f), Point(-176f, 30f), Point(168f, -20f), Point(-116f, 168f))
        private val OVER = listOf(Point(-188f, -56f), Point(188f, -56f), Point(-180f, 42f), Point(180f, 42f))
        private val FAN = listOf(Point(-98f, -30f), Point(98f, -30f), Point(-166f, 14f), Point(166f, 14f))
        private const val FAN_TILE = 36f

        fun of(width: Float, height: Float, letters: Float = 1f): StageShape {
            val large = letters >= LARGE_LETTERS
            val on = when {
                width >= height * 1.2f -> if (height >= 640f) { if (large) WIDE_XL else WIDE } else if (large || (height < 400f && letters >= 1.2f)) WALL_XL else WALL
                width > height * 0.8f -> if (large) SQUARE_XL else SQUARE
                // The smallest phones need the words' room from somewhat smaller letters on, as on their side.
                else -> column(width, large || (width < 600f && letters > 1f && letters * 760f / height >= 1.5f))
            }
            return StageShape(on, width.coerceAtLeast(1f), height.coerceAtLeast(1f))
        }

        /** On a tablet Pocket still puts its words below the stack. Only a low window puts them beside it. */
        internal fun pocket(width: Float, height: Float, letters: Float, beside: Boolean): StageShape {
            val large = letters >= LARGE_LETTERS
            val on = if (beside) { if (large) WALL_XL else WALL } else column(width, large)
            return StageShape(on, width.coerceAtLeast(1f), height.coerceAtLeast(1f))
        }

        private fun column(width: Float, large: Boolean) =
            if (width >= 600f) { if (large) TALL_XL else TALL } else if (large) PHONE_XL else PHONE

        private val WALL = Laid(
            960f, 480f, Spot(236f, 240f, 1.9f), Spot(236f, 240f, 2.25f), Spot(236f, 404f, 1.1f), Point(236f, 184f), 228f, Point(150f, 268f), Point(372f, 186f),
            Box(482f, 20f, 430f, 440f), Spot(480f, 158f, 1.86f), 312f, 52f, Lamp(236f, 463f, 193f), Lamp(480f, 463f, 193f),
        )
        private val SQUARE = Laid(
            480f, 480f, Spot(240f, 78f, .8f), Spot(240f, 77f, .92f), null, Point(122f, 240f), 190f, Point(136f, 243f), Point(190f, 190f),
            Box(28f, 154f, 424f, 314f), Spot(240f, 166f, 1.7f), 312f, 38f, Lamp(240f, 137f, 112f), Lamp(240f, 286f, 150f),
            Lamp(122f, 376f, 128f), Box(238f, 16f, 218f, 448f), .92f, over = true, fan = true,
            small = Spot(240f, 39f, .46f), lampSmall = Lamp(240f, 70f, 76f), wordsFull = Box(28f, 84f, 424f, 386f),
        )
        private val WIDE = Laid(
            1280f, 800f, Spot(316f, 400f, 2.9f), Spot(316f, 400f, 3.3f), Spot(316f, 664f, 1.6f), Point(316f, 316f), 350f, Point(230f, 411f), Point(528f, 330f),
            Box(660f, 30f, 560f, 740f), Spot(640f, 270f, 2.9f), 520f, 76f, Lamp(316f, 768f, 290f), Lamp(640f, 768f, 290f), scale = 1.28f,
        )
        private val TALL = Laid(
            800f, 1280f, Spot(400f, 410f, 2.9f), Spot(400f, 400f, 3.2f), Spot(400f, 606f, 1.45f), Point(400f, 280f), 340f, Point(230f, 411f), Point(300f, 480f),
            Box(110f, 740f, 580f, 520f), Spot(400f, 470f, 3f), 790f, 58f, Lamp(400f, 684f, 290f), Lamp(400f, 690f, 300f), Lamp(400f, 684f, 226f), scale = 1.28f, over = true,
        )
        private val PHONE = Laid(
            390f, 760f, Spot(195f, 182f, 1.6f), Spot(195f, 178f, 1.75f), null, Point(195f, 160f), 232f, Point(156f, 278f), Point(143f, 279f),
            Box(24f, 356f, 342f, 392f), Spot(195f, 280f, 2.2f), 474f, 46f, Lamp(195f, 316f, 170f), Lamp(195f, 420f, 176f), Lamp(195f, 322f, 150f), over = true,
        )

        // With large letters. What isn't said here is as above.
        private val WALL_XL = Laid(
            960f, 480f, Spot(128f, 240f, 1.2f), Spot(128f, 240f, 1.35f), Spot(128f, 404f, .85f), Point(128f, 196f), 204f, Point(132f, 236f), Point(220f, 110f),
            Box(258f, 12f, 684f, 456f), WALL.end, WALL.endTitle, WALL.endLetters, Lamp(128f, 463f, 110f), WALL.lampEnd, Lamp(128f, 463f, 193f),
        )
        private val SQUARE_XL = Laid(
            480f, 480f, Spot(240f, 58f, .55f), Spot(240f, 58f, .6f), null, Point(240f, 90f), 148f, Point(84f, 150f), Point(150f, 150f),
            Box(22f, 118f, 436f, 354f), SQUARE.end, SQUARE.endTitle, SQUARE.endLetters, Lamp(240f, 104f, 80f), SQUARE.lampEnd,
            Lamp(240f, 170f, 96f), Box(22f, 176f, 436f, 296f), 1f, over = true,
        )
        private val WIDE_XL = Laid(
            1280f, 800f, Spot(210f, 400f, 2f), Spot(210f, 400f, 2.2f), Spot(210f, 650f, 1.2f), Point(210f, 330f), 320f, Point(210f, 375f), Point(360f, 225f),
            Box(430f, 24f, 810f, 752f), WIDE.end, WIDE.endTitle, WIDE.endLetters, Lamp(210f, 768f, 220f), WIDE.lampEnd, Lamp(210f, 768f, 290f), scale = 1.12f,
        )
        private val TALL_XL = Laid(
            800f, 1280f, Spot(400f, 230f, 2.2f), Spot(400f, 230f, 2.4f), Spot(400f, 480f, 1.1f), Point(400f, 230f), 300f, Point(190f, 340f), Point(230f, 368f),
            Box(60f, 580f, 690f, 680f), TALL.end, TALL.endTitle, TALL.endLetters, Lamp(400f, 520f, 220f), TALL.lampEnd, Lamp(400f, 546f, 200f), scale = 1.12f, over = true,
        )
        private val PHONE_XL = Laid(
            390f, 760f, Spot(195f, 104f, .95f), Spot(195f, 104f, 1.05f), null, Point(195f, 124f), 196f, Point(112f, 200f), Point(103f, 200f),
            Box(20f, 202f, 350f, 544f), PHONE.end, PHONE.endTitle, PHONE.endLetters, Lamp(195f, 184f, 120f), PHONE.lampEnd, Lamp(195f, 230f, 120f), Box(20f, 240f, 350f, 508f), over = true,
        )
    }
}
