/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

/**
 * Waits until the screen shows what HA's page has drawn (#3504). On a loaded emulator Gecko's compositor can be seconds
 * behind the page: three screenshots a second apart agreed on camera controls the page had hidden before the first. The
 * page puts a mark over the middle of its dialog (lib/devicepage.mjs `frameMark`) and takes it away again. A screenshot
 * with it, then one without it, is of a frame drawn after everything before the mark, and has no trace of it.
 */
internal object FrameMark {
    /**
     * How long the mark may take to come, and then again to go: it was up to 12 s on its way. One limit for both failed a
     * screen whose screenshots took 4.5 s each (#3921: 9 in 41 s, the picture kept after them right).
     */
    const val HALF_MS = 30_000L

    /** And in how many screenshots at least, however slow they are: a few looks can all be of frames from before. */
    const val HALF_SHOTS = 5

    /** What the wait leaves of the screen's time for the capture after it. */
    const val CAPTURE_RESERVE_MS = 25_000L

    /** What the wait has at least, however late the dialog was ready: in eight full draws it took up to 28 s and passed. */
    const val LEAST_MS = 40_000L

    /**
     * How long a screen that waits for the mark may take in all, from its start, when the wait begins [waitedMs] into it:
     * its own [timeoutMs], or as much more as leaves the wait [LEAST_MS] and the capture its reserve (#3967).
     */
    fun budget(waitedMs: Long, timeoutMs: Long): Long = maxOf(timeoutMs, waitedMs + LEAST_MS + CAPTURE_RESERVE_MS)

    /** How far apart a picture is searched for the mark, px, and how many of those in a row it covers at least: well under its 40 CSS px. */
    private const val SEARCH_PX = 8
    private const val COVERS = 4

    /** How long the wait took and how many screenshots; [failure]: why the screen never caught up, or null when it did. */
    class Wait(val ms: Long, val shots: Int, val failure: String?) {
        /**
         * Why the picture kept for this screen can't be compared, or null: the wait failed, or the mark is on it,
         * anywhere in the dialog's [box] (x, y, w, h) of a picture [width] x [height] px. A whole square of its color is the
         * mark: a camera's picture can have a spot of it.
         */
        fun problem(box: IntArray?, width: Int, height: Int, pixel: (Int, Int) -> Int): String? {
            if (failure != null) return failure
            val b = box ?: return null
            val columns = maxOf(0, b[0]) until minOf(width, b[0] + b[2]) step SEARCH_PX
            // How many points in a row are the mark's, up to each column: its rows on top of each other are the square.
            val down = IntArray(columns.count())
            for (y in maxOf(0, b[1]) until minOf(height, b[1] + b[3]) step SEARCH_PX) {
                var across = 0
                columns.forEachIndexed { i, x ->
                    down[i] = if (shown(pixel(x, y))) down[i] + 1 else 0
                    across = if (down[i] >= COVERS) across + 1 else 0
                    if (across == COVERS) return LEFT
                }
            }
            return null
        }
    }

    const val LEFT = "the run's own frame mark is on the picture"

    /** The mark's #f0f, give or take the screen's rounding. */
    fun shown(color: Int): Boolean = (color shr 16 and 0xFF) > 200 && (color shr 8 and 0xFF) < 60 && (color and 0xFF) > 200

    /**
     * Waits until the mark has come and gone on the screen. It fails, saying which of the two never happened, once that one
     * has had [HALF_MS] and [HALF_SHOTS] screenshots, and at [until] in any case: an answer or a screenshot that comes later
     * doesn't count. It passes only on a screenshot with the mark and a later one without it, however long they take.
     * [ask] has the page show the mark or take it away, and gives the dialog's box there (screen px: x, y, w, h);
     * [pixel] is a new screenshot's color at a point.
     */
    fun await(ask: (Boolean) -> IntArray?, pixel: (Int, Int) -> Int, now: () -> Long, sleep: (Long) -> Unit, until: Long, stepMs: Long = 150): Wait {
        val from = now()
        var shots = 0
        var box: IntArray? = null
        for (mark in listOf(true, false)) {
            var asked = false
            val began = now()
            val before = shots
            while (true) {
                if (!asked) ask(mark)?.let { box = it; asked = true }
                val at = box
                if (asked && at != null && now() < until && shown(run { shots++; pixel(at[0] + at[2] / 2, at[1] + at[3] / 2) }) == mark && now() < until) break
                if (now() >= until || now() - began >= HALF_MS && (!asked || shots - before >= HALF_SHOTS)) {
                    if (mark) ask(false)
                    return Wait(now() - from, shots, if (mark) "the screen never showed the page's last frame" else "the screen never let go of an older frame of the page")
                }
                sleep(stepMs)
            }
        }
        return Wait(now() - from, shots, null)
    }
}
