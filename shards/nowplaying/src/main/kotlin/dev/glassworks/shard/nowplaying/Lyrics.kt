/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

/** A song's words, line by line, each with when it's sung. */
internal class Lyrics(val lines: List<Line>) {
    class Line(val atMs: Long, val text: String)

    /** The line sung at [positionMs], or -1 before the first. */
    fun at(positionMs: Long): Int {
        var low = 0
        var high = lines.size
        while (low < high) {
            val mid = (low + high) / 2
            if (lines[mid].atMs <= positionMs) low = mid + 1 else high = mid
        }
        return low - 1
    }

    companion object {
        private val STAMP = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
        private val OFFSET = Regex("^\\[offset:\\s*([+-]?\\d{1,6})\\s*]", RegexOption.IGNORE_CASE)
        /** A word's own time, inside a line. */
        private val WORD = Regex("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>")
        private const val MAX_LINES = 1_000
        private const val MAX_LINE = 300

        /**
         * An LRC file's timed lines, in order; null when it has none. A line may have several times, for a chorus. A line
         * with no words is a break in the singing.
         */
        fun parse(lrc: String): Lyrics? {
            var offset = 0L
            val lines = ArrayList<Line>()
            for (raw in lrc.lineSequence()) {
                val line = raw.trim()
                OFFSET.find(line)?.let { offset = it.groupValues[1].toLong() }
                var end = 0
                val times = ArrayList<Long>()
                while (true) {
                    val m = STAMP.matchAt(line, end) ?: break
                    val (minutes, seconds, fraction) = m.destructured
                    times += minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + (fraction.padEnd(3, '0').toLongOrNull() ?: 0)
                    end = m.range.last + 1
                }
                if (times.isEmpty()) continue
                val text = line.substring(end).replace(WORD, "").trim().take(MAX_LINE)
                times.forEach { lines += Line(it, text) }
                if (lines.size > MAX_LINES) return null
            }
            if (lines.none { it.text.isNotEmpty() }) return null
            // A positive offset shows the words sooner.
            return Lyrics(lines.map { Line((it.atMs - offset).coerceAtLeast(0), it.text) }.sortedBy { it.atMs })
        }
    }
}
