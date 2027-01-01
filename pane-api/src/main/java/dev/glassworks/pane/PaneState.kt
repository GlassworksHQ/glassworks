/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import dev.glassworks.i18n.Catalog

private val T = Catalog("pane")

/**
 * Whether a pane runs now, for the Manage page: its [kind], the line under its name ([detail], "Wake word
 * “Okay Nabu” · Assist", or the reason it can't run), and the chip's word when not the kind's own
 * ([chip], "Playing"). [waiting]: it runs, and what it's for isn't there yet, as [detail] says: no green dot then, and no "Running".
 */
data class PaneState(val kind: Kind, val detail: String, val chip: String? = null, val waiting: Boolean = false) {
    enum class Kind { RUNNING, OFF, CANT_RUN, PROBLEM, UNKNOWN }

    companion object {
        val UNKNOWN = PaneState(Kind.UNKNOWN, "")
    }
}

/**
 * A pane's state from its settings section, the same on the panel's rail and on the Manage page (#243):
 * Off while its on/off ([SettingsSection.master]) is off, else Can't run while [SettingsSection.unavailable]
 * says why. Off wins: a pane that is off offers nothing, also where it couldn't run anyway (the radio
 * without the root helper). Otherwise [running] says what the pane is doing, by default the section's own
 * [SettingsSection.status]; when it can't say, the pane reads On with its switch's line. No section: unknown.
 */
fun paneState(section: SettingsSection?, running: () -> PaneState? = { section?.status?.invoke() }): PaneState {
    val on = section?.master?.let { m -> runCatching { m.value() }.getOrNull() }
    val unavailable = section?.let { runCatching { it.unavailable() }.getOrNull() }
    return when {
        on == false -> PaneState(PaneState.Kind.OFF, T("pane.state.turned_off"))
        unavailable != null -> PaneState(PaneState.Kind.CANT_RUN, unavailable)
        else -> runCatching(running).getOrNull()
            ?: if (on == true) PaneState(PaneState.Kind.RUNNING, section.master.detail, chip = T("pane.state.on")) else PaneState.UNKNOWN
    }
}

/** The chip's word: the pane's own ([PaneState.chip]) else its kind's (Running, Off, Can't run, Problem); null for none. */
val PaneState.chipWord: String?
    get() = chip ?: if (waiting) null else when (kind) {
        PaneState.Kind.RUNNING -> T("pane.state.running")
        PaneState.Kind.OFF -> T("pane.state.off")
        PaneState.Kind.CANT_RUN -> T("pane.state.cant_run")
        PaneState.Kind.PROBLEM -> T("pane.state.problem")
        PaneState.Kind.UNKNOWN -> null
    }

/** The chip's dot: green while the pane runs, rose for a problem, quiet otherwise. Status colours mean status only (#243). */
enum class ChipTone { OK, PROBLEM, QUIET }

val PaneState.chipTone: ChipTone
    get() = when (kind) {
        PaneState.Kind.RUNNING -> if (waiting) ChipTone.QUIET else ChipTone.OK
        PaneState.Kind.PROBLEM -> ChipTone.PROBLEM
        else -> ChipTone.QUIET
    }
