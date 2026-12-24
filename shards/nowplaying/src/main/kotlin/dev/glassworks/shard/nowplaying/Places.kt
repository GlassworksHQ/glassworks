/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import kotlin.math.max
import kotlin.math.min

/** A rectangle, in pixels. */
internal data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    fun meets(o: Box) = left < o.right && o.left < right && top < o.bottom && o.top < bottom
}

/**
 * Where everything goes on a screen, from its size and whether the song has lyrics:
 *
 * - wide: the artwork beside the song and its controls, or with lyrics, all of that beside them;
 *   A screen too small for that goes without the lyrics;
 * - tall or square: the artwork over the song and its controls, or with lyrics, a small one in a header above them.
 */
internal class Places(
    val art: Box, val song: Box, val progress: Box, val controls: Box, val lyrics: Box?, val close: Box,
    /** Whether the song's text is centered under the artwork. */
    val centered: Boolean,
    /** Text sizes. */
    val titlePx: Float, val artistPx: Float, val smallPx: Float, val lyricPx: Float,
    val titleLines: Int,
) {
    /** How large each of the three buttons is: they stand side by side on the narrowest screen too. */
    val button get() = min(controls.height, controls.width / 3)

    companion object {
        /** [dp]: pixels in one. */
        fun of(w: Int, h: Int, dp: Float, lyrics: Boolean): Places {
            val short = min(w, h)
            fun part(f: Float) = (short * f).toInt()
            fun atLeast(dps: Float, f: Float) = max((dps * dp).toInt(), part(f))
            val pad = atLeast(16f, 0.07f)
            val gap = part(0.035f)
            val touch = atLeast(48f, 0.11f)
            val controlsH = atLeast(56f, 0.17f)
            val progressH = atLeast(44f, 0.1f)
            val close = Box(w - pad / 2 - touch, pad / 2, w - pad / 2, pad / 2 + touch)
            val title = max(18f * dp, short * 0.062f)
            val artist = max(14f * dp, short * 0.044f)
            val small = max(12f * dp, short * 0.034f)
            val lyric = max(18f * dp, short * 0.06f)
            /** The player's name, the title's lines and the artist. */
            fun songH(lines: Int) = (small * 1.6f + title * 1.25f * lines + artist * 1.5f).toInt()

            fun places(art: Box, song: Box, progress: Box, controls: Box, words: Box?, centered: Boolean, lines: Int) =
                Places(art, song, progress, controls, words, close, centered, title, artist, small, lyric, lines)

            /** The song, the progress and the controls under one another, from [top]. */
            fun column(left: Int, right: Int, top: Int, lines: Int): Triple<Box, Box, Box> {
                val song = Box(left, top, right, top + songH(lines))
                val progress = Box(left, song.bottom + gap / 2, right, song.bottom + gap / 2 + progressH)
                return Triple(song, progress, Box(left, progress.bottom, right, progress.bottom + controlsH))
            }

            if (w > h * 1.25f) {
                val right = close.left - gap
                fun height(lines: Int) = songH(lines) + gap / 2 + progressH + controlsH
                // On a screen that's hardly wide, the three buttons need more than their share.
                val column = max((w * 0.42f).toInt(), pad + 3 * controlsH)
                val under = min(h - 2 * pad - gap - height(1) + pad / 2, column - pad)
                if (lyrics && under >= part(0.2f) && right - column - pad >= 6 * lyric) {
                    val top = (h - under - gap - height(1)) / 2
                    val art = Box(pad, top, pad + under, top + under)
                    val (song, progress, controls) = column(pad, column, art.bottom + gap, 1)
                    return places(art, song, progress, controls, Box(column + pad, pad / 2, right, h - pad / 2), false, 1)
                }
                val side = minOf(h - 2 * pad, (w * 0.42f).toInt(), right - 2 * pad - 3 * controlsH)
                val art = Box(pad, (h - side) / 2, pad + side, (h + side) / 2)
                val lines = if (height(2) <= h - pad) 2 else 1
                val (song, progress, controls) = column(art.right + pad, right, (h - height(lines)) / 2, lines)
                return places(art, song, progress, controls, null, false, lines)
            }

            val controls = Box(pad, h - pad / 2 - controlsH, w - pad, h - pad / 2)
            val progress = Box(pad, controls.top - progressH, w - pad, controls.top)
            if (lyrics) {
                val side = max(songH(1), part(0.24f))
                val art = Box(pad, pad, pad + side, pad + side)
                val song = Box(art.right + gap, pad, close.left - gap / 2, art.bottom)
                return places(art, song, progress, controls, Box(pad, art.bottom + gap, w - pad, progress.top - gap / 2), false, 1)
            }
            val room = progress.top - gap / 2 - pad - gap - songH(if (h > w * 1.25f) 2 else 1)
            val lines = if (h > w * 1.25f) 2 else 1
            val side = min(room, w - 2 * (pad / 2 + touch) - gap)
            val top = pad + (room - side) / 2
            val art = Box((w - side) / 2, top, (w + side) / 2, top + side)
            return places(art, Box(pad, art.bottom + gap, w - pad, art.bottom + gap + songH(lines)), progress, controls, null, true, lines)
        }
    }
}
