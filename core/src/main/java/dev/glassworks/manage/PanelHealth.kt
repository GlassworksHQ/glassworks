/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.settings.statusDetail
import dev.glassworks.settings.statusWord

/**
 * How the panel is, for both Overviews (the Manage page's and the panel's own): what needs a look, the headline that says so,
 * and how high the lamp stands (Uplight, #4449).
 */
class PanelHealth(s: PanelStatus) {
    /** What needs a look: [headline] when it's the only one, and [href], its page on Manage, where that's known. */
    class Trouble(val headline: String, val title: String, val detail: String, val href: String?)

    val troubles: List<Trouble> = s.tiles.filter { it.tone == Tile.Tone.PROBLEM }.map { t ->
        Trouble(t.trouble ?: manageText("manage.overview.look", "name" to t.label), "${t.label} · ${t.value}", t.detail, t.href)
    } + s.panes.filter { it.state.kind == PaneState.Kind.PROBLEM }.map { p ->
        Trouble(manageText("manage.overview.look", "name" to p.title), p.title, p.state.statusDetail.ifEmpty { p.state.statusWord.orEmpty() }, "/" + p.id)
    }

    val fine: Boolean get() = troubles.isEmpty()

    val headline: String get() = when (troubles.size) {
        0 -> manageText("manage.overview.fine")
        1 -> troubles.single().headline
        else -> manageText("manage.panels.needLook", "n" to troubles.size, "count" to troubles.size)
    }

    /** How high the lamp stands, 0 to 1. */
    val level: Float get() = if (fine) 1f else SUNK

    companion object {
        const val SUNK = 0.3f

        /** A pane's line on its card: its status, after the pane's own word (Playing) or, without a [switch] to say it, whether it runs. */
        fun line(state: PaneState, switch: SettingsItem.Switch?): String {
            val word = state.statusWord.orEmpty()
            val detail = state.statusDetail
            return when (state.kind) {
                PaneState.Kind.OFF -> word
                PaneState.Kind.CANT_RUN -> detail.ifEmpty { word }
                else -> {
                    // "On" with the switch's own line says no more than the switch does.
                    val own = state.chip != null && detail != switch?.detail
                    listOf(if (own || switch == null) word else "", detail).filter { it.isNotEmpty() }.joinToString(" · ")
                }
            }
        }

        /** The on/off of [p] in [s], or null for a pane without one, or one that can't run. */
        fun switchOf(s: PanelStatus, p: PaneRow): SettingsItem.Switch? =
            s.sections.firstOrNull { it.id == p.sectionId }?.master?.takeIf { p.state.kind != PaneState.Kind.CANT_RUN }
    }
}
