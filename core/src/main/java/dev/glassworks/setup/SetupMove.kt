/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Motion

/**
 * What of setup's movement a panel may be too slow for, dearest to have first (#1878). A panel without one takes the shorter
 * way: it's all still there, only at once. What isn't here every panel has. Which ones a panel can hold is measured with
 * `tools/perf/setup_moves.py`.
 */
enum class SetupMove {
    /** A home's colors spread from the lamp, the rings and rims with them. */
    LIGHT,

    /** What's held up stands up from the stack, and lies down on it again. */
    STANDS,

    /** The old words fade, the new ones come line by line. */
    WORDS,

    /** A band of light crosses all three plates at the end. */
    BAND,

    /** Soft light around the stack and what it holds, a ring's two softer lines, and the small pieces at the end. */
    GLOW;

    companion object {
        val ALL: Set<SetupMove> = entries.toSet()

        /** Everything takes its shorter way. */
        val QUIET: Set<SetupMove> = emptySet()

        /** A 32-bit app is on a small processor, as on the Aqara S1 Plus. None of them has been measured there yet. */
        val ON_32_BIT: Set<SetupMove> = QUIET

        fun of(context: Context): Set<SetupMove> = when {
            Motion.lowMemory(context) -> QUIET
            "64" !in Platform.processAbi -> ON_32_BIT
            else -> ALL
        }

        /** [names] with commas in between, for the measuring; unknown ones count for nothing. */
        fun named(names: String): Set<SetupMove> = names.split(',').mapNotNullTo(HashSet()) { n -> entries.firstOrNull { it.name.equals(n.trim(), ignoreCase = true) } }
    }
}
