/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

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

    private val kx = width / on.w
    private val ky = height / on.h
    private val k = min(kx, ky)

    private fun spot(s: Spot) = Spot(s.x * kx, s.y * ky, s.unit * k)
    private fun box(b: Box) = Box(b.x * kx, b.y * ky, b.width * kx, b.height * ky)
    private fun point(p: Point) = Point(p.x * kx, p.y * ky)

    /** The words are under the stack, not beside it. */
    val over: Boolean = on.over

    /** The stack as a step has it; larger, for the moments that are about it; and small, under what it holds up. */
    val rest = spot(on.rest)
    val big = spot(on.big)

    /** Null, with large letters on a small screen: what's held up takes the stack's place, and the stack isn't there meanwhile. */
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

    /** Everything on a large screen is a little larger. */
    val scale: Float = on.scale

    val lamp = point(on.lamp)
    val lampHeld = point(on.lampHeld ?: on.lamp)
    val lampEnd = point(on.lampEnd)

    private class Laid(
        val w: Float, val h: Float, val rest: Spot, val big: Spot, val hold: Spot?, val held: Point, val code: Float, val phone: Point, val dash: Point,
        val words: Box, val end: Spot, val endTitle: Float, val endLetters: Float, val lamp: Point, val lampEnd: Point,
        val lampHeld: Point? = null, val wordsHeld: Box? = null, val scale: Float = 1f, val over: Boolean = false,
    )

    companion object {
        /** From this size of letters on, the words come first. */
        const val LARGE_LETTERS = 1.6f

        /** The back arrow's own corner: so far from the edges, as large as a finger needs it, and where that ends. */
        const val BACK_EDGE = 8f
        const val BACK_SIZE = 52f
        const val BACK_ENDS = BACK_EDGE + BACK_SIZE

        fun of(width: Float, height: Float, letters: Float = 1f): StageShape {
            val large = letters >= LARGE_LETTERS
            val on = when {
                width >= height * 1.2f -> if (height >= 640f) { if (large) WIDE_XL else WIDE } else if (large) WALL_XL else WALL
                width > height * 0.8f -> if (large) SQUARE_XL else SQUARE
                width >= 600f -> if (large) TALL_XL else TALL
                else -> if (large) PHONE_XL else PHONE
            }
            return StageShape(on, width.coerceAtLeast(1f), height.coerceAtLeast(1f))
        }

        private val WALL = Laid(
            960f, 480f, Spot(236f, 240f, 1.9f), Spot(236f, 240f, 2.25f), Spot(236f, 404f, 1.1f), Point(236f, 184f), 228f, Point(150f, 268f), Point(372f, 186f),
            Box(482f, 20f, 430f, 440f), Spot(480f, 158f, 1.86f), 312f, 52f, Point(236f, 480f), Point(480f, 480f),
        )
        private val SQUARE = Laid(
            480f, 480f, Spot(240f, 82f, .8f), Spot(240f, 88f, 1f), Spot(122f, 390f, .75f), Point(122f, 178f), 180f, Point(130f, 232f), Point(190f, 190f),
            Box(28f, 146f, 424f, 330f), Spot(240f, 166f, 1.7f), 312f, 38f, Point(240f, 132f), Point(240f, 282f),
            Point(122f, 436f), Box(238f, 16f, 218f, 448f), .92f, over = true,
        )
        private val WIDE = Laid(
            1280f, 800f, Spot(316f, 400f, 2.9f), Spot(316f, 400f, 3.3f), Spot(316f, 664f, 1.6f), Point(316f, 316f), 350f, Point(230f, 411f), Point(528f, 330f),
            Box(660f, 30f, 560f, 740f), Spot(640f, 270f, 2.9f), 520f, 76f, Point(316f, 800f), Point(640f, 800f), scale = 1.28f,
        )
        private val TALL = Laid(
            800f, 1280f, Spot(400f, 410f, 2.9f), Spot(400f, 400f, 3.2f), Spot(400f, 606f, 1.45f), Point(400f, 280f), 340f, Point(230f, 411f), Point(300f, 480f),
            Box(110f, 740f, 580f, 520f), Spot(400f, 470f, 3f), 790f, 58f, Point(400f, 684f), Point(400f, 690f), scale = 1.28f, over = true,
        )
        private val PHONE = Laid(
            390f, 760f, Spot(195f, 182f, 1.6f), Spot(195f, 178f, 1.75f), Spot(195f, 316f, .5f), Point(195f, 136f), 200f, Point(124f, 221f), Point(125f, 221f),
            Box(24f, 356f, 342f, 392f), Spot(195f, 280f, 2.2f), 474f, 46f, Point(195f, 316f), Point(195f, 420f), Point(195f, 332f), over = true,
        )

        // With large letters. What isn't said here is as above.
        private val WALL_XL = Laid(
            960f, 480f, Spot(128f, 240f, 1.2f), Spot(128f, 240f, 1.35f), Spot(128f, 404f, .85f), Point(128f, 196f), 204f, Point(132f, 236f), Point(220f, 110f),
            Box(258f, 12f, 684f, 456f), WALL.end, WALL.endTitle, WALL.endLetters, Point(128f, 480f), WALL.lampEnd,
        )
        private val SQUARE_XL = Laid(
            480f, 480f, Spot(240f, 58f, .55f), Spot(240f, 58f, .6f), null, Point(240f, 90f), 148f, Point(84f, 150f), Point(150f, 150f),
            Box(22f, 118f, 436f, 354f), SQUARE.end, SQUARE.endTitle, SQUARE.endLetters, Point(240f, 104f), SQUARE.lampEnd,
            Point(240f, 170f), Box(22f, 176f, 436f, 296f), 1f, over = true,
        )
        private val WIDE_XL = Laid(
            1280f, 800f, Spot(210f, 400f, 2f), Spot(210f, 400f, 2.2f), Spot(210f, 650f, 1.2f), Point(210f, 330f), 320f, Point(210f, 375f), Point(360f, 225f),
            Box(430f, 24f, 810f, 752f), WIDE.end, WIDE.endTitle, WIDE.endLetters, Point(210f, 800f), WIDE.lampEnd, scale = 1.12f,
        )
        private val TALL_XL = Laid(
            800f, 1280f, Spot(400f, 230f, 2.2f), Spot(400f, 230f, 2.4f), Spot(400f, 480f, 1.1f), Point(400f, 230f), 300f, Point(190f, 340f), Point(230f, 368f),
            Box(60f, 580f, 690f, 680f), TALL.end, TALL.endTitle, TALL.endLetters, Point(400f, 520f), TALL.lampEnd, Point(400f, 546f), scale = 1.12f, over = true,
        )
        private val PHONE_XL = Laid(
            390f, 760f, Spot(195f, 104f, .95f), Spot(195f, 104f, 1.05f), null, Point(195f, 124f), 196f, Point(112f, 200f), Point(103f, 200f),
            Box(20f, 202f, 350f, 544f), PHONE.end, PHONE.endTitle, PHONE.endLetters, Point(195f, 184f), PHONE.lampEnd, Point(195f, 230f), Box(20f, 240f, 350f, 508f), over = true,
        )
    }
}
