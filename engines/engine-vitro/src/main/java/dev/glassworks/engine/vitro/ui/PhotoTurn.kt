/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import kotlin.math.abs

/**
 * How a photo is stored turned: a phone writes the sensor's own picture and an EXIF orientation beside it, 1 to 8. A browser
 * turns it (`image-orientation: from-image`), Android's decoder doesn't. Read here, as Android's own reader takes a stream
 * only from Android 7.
 */
internal class PhotoTurn private constructor(private val orientation: Int) {
    /** Whether [shown], what [apply] gave for [stored], is as wide as the file's picture is high: turned by a quarter. */
    fun swappedSides(stored: Bitmap?, shown: Bitmap?): Boolean = orientation >= 5 && shown !== stored

    /** Whether the picture is as wide as the file's is high. */
    val quarter: Boolean get() = orientation >= 5

    /**
     * [stored] as it's meant to be seen, [scale] times its size, and [stored] let go. [stored] itself when that changes nothing, or
     * when there's no memory for the second copy: a photo on its side is better than none.
     */
    fun apply(stored: Bitmap, scale: Float = 1f, exact: Pair<Int, Int>? = null): Bitmap {
        val sx = exact?.let { it.first.toFloat() / stored.width } ?: scale
        val sy = exact?.let { it.second.toFloat() / stored.height } ?: scale
        if (orientation == 1 && sx == 1f && sy == 1f) return stored
        val turn = Matrix()
        turn.postScale(sx, sy)
        // The turn first, then the mirror: 5 and 7 are a quarter turn, mirrored.
        turn.postRotate(when (orientation) { 3 -> 180f; 5, 6 -> 90f; 7, 8 -> 270f; else -> 0f })
        if (orientation == 2 || orientation == 5 || orientation == 7) turn.postScale(-1f, 1f)
        if (orientation == 4) turn.postScale(1f, -1f)
        val turned = try {
            copy(stored, turn)
        } catch (_: OutOfMemoryError) {
            return stored
        }
        return turned.also { if (it !== stored) stored.recycle() }
    }

    companion object {
        /** How much of a file is read for it: the EXIF segment is among a JPEG's first, and one is at most 64 KiB. */
        const val HEAD_BYTES = 128 shl 10

        val NONE = PhotoTurn(1)

        private val turnedCopy: (Bitmap, Matrix) -> Bitmap = { b, turn -> Bitmap.createBitmap(b, 0, 0, b.width, b.height, turn, abs(turn.mapRadius(1f) - 1f) > 1e-3f) }

        /** Makes the turned copy; tests have it run out of memory, and [resetCopy] after. */
        internal var copy: (Bitmap, Matrix) -> Bitmap = turnedCopy

        internal fun resetCopy() { copy = turnedCopy }

        /** The turn a JPEG's first [length] bytes say; [NONE] for another format, no EXIF, or one that can't be read. */
        fun of(jpeg: ByteArray, length: Int = jpeg.size): PhotoTurn {
            val o = runCatching { Reader(jpeg, minOf(length, jpeg.size)).orientation() }.getOrNull() ?: 1
            return if (o in 2..8) PhotoTurn(o) else NONE
        }
    }

    /** A read past [end] throws, which [of] takes for no turn. */
    private class Reader(private val b: ByteArray, private val end: Int) {
        private fun u8(at: Int): Int { if (at < 0 || at >= end) throw IndexOutOfBoundsException(); return b[at].toInt() and 0xFF }
        private fun u16(at: Int, little: Boolean = false) = if (little) u8(at) or (u8(at + 1) shl 8) else (u8(at) shl 8) or u8(at + 1)
        private fun u32(at: Int, little: Boolean) = if (little) u16(at, true) or (u16(at + 2, true) shl 16) else (u16(at) shl 16) or u16(at + 2)

        fun orientation(): Int? {
            if (u16(0) != 0xFFD8) return null
            var at = 2
            while (true) {
                if (u8(at) != 0xFF) return null
                val marker = u8(at + 1)
                // Fill bytes before a marker.
                if (marker == 0xFF) { at++; continue }
                // The picture itself begins: no EXIF came before it.
                if (marker == 0xDA || marker == 0xD9) return null
                if (marker == 0xE1 && isExif(at + 4)) return fromTiff(at + 10)
                at += 2 + u16(at + 2)
            }
        }

        private fun isExif(at: Int) = EXIF.indices.all { u8(at + it) == EXIF[it] }

        /** The orientation (tag 0x0112, a short) in the first directory of the TIFF block at [at]. */
        private fun fromTiff(at: Int): Int? {
            val little = when (u16(at)) { 0x4949 -> true; 0x4D4D -> false; else -> return null }
            if (u16(at + 2, little) != 42) return null
            val directory = at + u32(at + 4, little)
            for (i in 0 until u16(directory, little)) {
                val entry = directory + 2 + 12 * i
                if (u16(entry, little) == 0x0112) return if (u16(entry + 2, little) == 3) u16(entry + 8, little) else null
            }
            return null
        }
    }
}

/** "Exif" and two zeros. */
private val EXIF = intArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0)
