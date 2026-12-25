/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The layout on every size of panel there is: nothing overlaps, leaves the screen or is too small to touch. */
class PlacesTest {
    private val screens = listOf(
        Triple(1440, 720, 1.5f), Triple(1280, 800, 1f), Triple(1280, 800, 2f), Triple(800, 1280, 1f), Triple(480, 480, 1f), Triple(480, 480, 1.5f),
        Triple(720, 720, 1.5f), Triple(750, 1334, 1.5f), Triple(1080, 1920, 2f), Triple(1920, 1080, 1.5f), Triple(720, 612, 1.5f), Triple(1024, 600, 1f),
        Triple(1024, 768, 1f), Triple(2048, 1536, 2f), Triple(800, 600, 1.5f), Triple(1024, 800, 1f), Triple(640, 360, 2f),
    )

    @Test fun `everything has its own place on the screen`() {
        for ((w, h, dp) in screens) for (lyrics in listOf(false, true)) {
            val p = Places.of(w, h, dp, lyrics)
            val name = "${w}x$h at $dp, lyrics $lyrics"
            val boxes = listOfNotNull("art" to p.art, "song" to p.song, "progress" to p.progress, "controls" to p.controls, "close" to p.close,
                p.lyrics?.let { "lyrics" to it })
            for ((what, b) in boxes) {
                assertTrue("$name: $what $b is on the screen", b.left >= 0 && b.top >= 0 && b.right <= w && b.bottom <= h)
                assertTrue("$name: $what $b has a size", b.width > 0 && b.height > 0)
            }
            for ((n, a) in boxes.withIndex()) for (b in boxes.drop(n + 1)) assertTrue("$name: ${a.first} ${a.second} meets ${b.first} ${b.second}", !a.second.meets(b.second))
            assertEquals("$name: a square", p.art.width, p.art.height)
            assertTrue("$name: artwork worth seeing, ${p.art.width}", p.art.width >= minOf(w, h) * 0.2)
            assertTrue("$name: three buttons side by side", p.controls.width >= 3 * p.button)
            assertTrue("$name: 48 dp to touch, ${p.button}", minOf(p.button, p.close.height) >= 48 * dp)
            p.lyrics?.let { assertTrue("$name: room for a line above and below, ${it.height}", it.height >= 3 * p.lyricPx) }
            if (lyrics && w > 640) assertTrue("$name: lyrics", p.lyrics != null)
        }
    }
}
