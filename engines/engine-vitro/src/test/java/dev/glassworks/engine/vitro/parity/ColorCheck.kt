/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import java.io.File

/**
 * Whether a case has a fill in a color the other side lacks ([StrayColor]): a calendar's bar magenta where HA's is green
 * passed every structure check. A case has no limit of its own and no baseline takes a color in. The one way past it is the
 * device run's own list, [known]: where it names an issue for the case's color, the same difference is known here too
 * (HA draws the dial of `t-thermostat-removed-to-added` too big, #1425). It's only read: the device run keeps it.
 */
internal class ColorCheck(private val known: DeviceParityReportTest.DeviceKnown?) {
    /**
     * [wrong]: the color, with the issue when it's known. [failure]: the same, when no issue names it. [stale]: the list
     * names an issue, and the color is clearly right here.
     */
    data class Verdict(val wrong: String? = null, val failure: String? = null, val stale: String? = null)

    fun judge(case: String, found: StrayColor.Found): Verdict {
        // A local corpus of real dashboards has no list: its colors are in the report, for a person to read.
        if (known == null) return Verdict()
        val issue = known.colorIssue(case)
        if (found.delta > StrayColor.LIMIT) {
            val what = describe(found)
            return if (issue == null) Verdict(wrong = what, failure = what) else Verdict(wrong = "$what; known: $issue (device-known.json)")
        }
        val clear = found.delta <= StrayColor.LIMIT / DeviceParityReportTest.CLEAR_MARGIN
        return Verdict(stale = if (issue != null && clear) "device-known.json names $issue for its color, and the color matches here now: check whether the entry can go" else null)
    }

    companion object {
        const val HINT = "fix Vitro, or if Home Assistant's picture is wrong, see \"A wrong color\" in tools/vitro-parity/README.md"

        fun of(corpus: String, root: File): ColorCheck =
            ColorCheck(if (corpus == "committed") DeviceParityReportTest.DeviceKnown(File(root, "device-known.json")) else null)

        /** “a color Home Assistant doesn't have there: Vitro #ff00ff at (212, 96), where Home Assistant has #00c853; its nearest is #1c1c1c, Δ0.48 > 0.10”. */
        fun describe(f: StrayColor.Found): String {
            val (one, other) = if (f.ofFirst) "Home Assistant" to "Vitro" else "Vitro" to "Home Assistant"
            return "a color $other doesn't have there: $one ${hex(f.color)} at (${f.at?.left}, ${f.at?.top}), where $other has ${hex(f.has)}" +
                (if (f.nearest == f.has) "" else "; its nearest is ${hex(f.nearest)}") + ", Δ${num2(f.delta)} > ${num2(StrayColor.LIMIT)}"
        }

        private fun hex(c: Int) = "#%06x".format(c and 0xFFFFFF)
    }
}
