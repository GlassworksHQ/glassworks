/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.settingsText
import dev.glassworks.settings.statusDetail
import dev.glassworks.settings.statusWord
import java.util.Locale

/**
 * How the panel is, for both Overviews (the Manage page's and the panel's own): what needs a look, the headline that says so,
 * and how high the lamp stands (Uplight, #4449).
 */
class PanelHealth(private val s: PanelStatus) {
    /** What needs a look: [headline] when it's the only one, and [href], its page on Manage, where that's known. */
    class Trouble(val headline: String, val title: String, val detail: String, val href: String?)

    val troubles: List<Trouble> = s.tiles.filter { it.tone == Tile.Tone.PROBLEM }.map { t ->
        Trouble(t.trouble ?: manageText("manage.overview.look", "name" to t.label), "${t.label} · ${t.value}", t.detail, t.href)
    } + s.panes.filter { it.state.kind == PaneState.Kind.PROBLEM || stopped(s, it) }.map { p ->
        Trouble(manageText("manage.overview.look", "name" to p.title), p.title, sentence(p.state.statusDetail).ifEmpty { p.state.statusWord.orEmpty() }, "/" + p.id)
    }

    /** A pane that's on without the hardware for it isn't one to fix, but not everything works either. */
    private val lacking = s.panes.any { isOn(s, it) && it.state.kind == PaneState.Kind.CANT_RUN }

    /**
     * Nothing is wrong, but the panel isn't in Home Assistant, and nobody said to leave it so: that comes first. What's missing, and
     * where in Home Assistant it's added, in setup's words.
     */
    val toAdd: Trouble? = s.tiles.firstOrNull { it.tone == Tile.Tone.OFF }?.takeIf { troubles.isEmpty() }?.let { t ->
        val way = listOf(t.label, SETUP("onboarding.ha.step.settings"), SETUP("onboarding.ha.step.devices"), SETUP("onboarding.ha.step.add", "name" to s.name))
        Trouble(manageText("manage.overview.add"), "${t.label} · ${t.value}", way.joinToString(" › "), s.haBase?.let { it.trimEnd('/') + "/config/integrations/dashboard" })
    }

    val fine: Boolean get() = troubles.isEmpty()

    /** [fine], with nothing left to do: the green dot. */
    val allFine: Boolean get() = fine && toAdd == null

    /** The page [t] is about in the panel's menu: its pane's or its section's id, or null. One of Manage's own (/signin) isn't there. */
    fun section(t: Trouble): String? {
        val id = t.href?.removePrefix("/") ?: return null
        return s.panes.firstOrNull { it.id == id }?.sectionId ?: s.sections.firstOrNull { it.id == id }?.id
    }

    /** The one the panel's white button is for: the first with a page in its menu. */
    val main: Trouble? get() = troubles.firstOrNull { section(it) != null }

    val headline: String get() = when (troubles.size) {
        0 -> toAdd?.headline ?: if (lacking) settingsText("settings.overview.running") else manageText("manage.overview.fine")
        1 -> troubles.single().headline
        else -> manageText("manage.panels.needLook", "n" to troubles.size, "count" to troubles.size)
    }

    /** How high the lamp stands, 0 to 1. */
    val level: Float get() = if (fine) 1f else SUNK

    companion object {
        const val SUNK = 0.3f
        private val SETUP = Catalog("onboarding")

        /** A pane's line on its card: its status, after the pane's own word (Playing) or, without a [switch] to say it, whether it runs. */
        fun line(state: PaneState, switch: SettingsItem.Switch?): String {
            val word = state.statusWord.orEmpty()
            val detail = state.statusDetail
            return when (state.kind) {
                PaneState.Kind.OFF -> word
                PaneState.Kind.CANT_RUN -> sentence(detail).ifEmpty { word }
                else -> {
                    // "On" with the switch's own line says no more than the switch does.
                    val own = state.chip != null && detail != switch?.detail
                    listOf(if (own || switch == null) word else "", detail).filter { it.isNotEmpty() }.joinToString(" · ")
                }
            }
        }

        /** A reason also said in the middle of a sentence ("it has no Bluetooth LE"), standing alone. */
        private fun sentence(reason: String) = reason.replaceFirstChar { it.titlecase(Locale.ROOT) }

        private fun section(s: PanelStatus, p: PaneRow) = s.sections.firstOrNull { it.id == p.sectionId }
        private fun isOn(s: PanelStatus, p: PaneRow) = section(s, p)?.master?.let { runCatching(it.value).getOrDefault(false) } == true

        /**
         * On, but stopped by something that can be put right: Bluetooth or location is off, a permission is missing. Its status
         * says it can't run ([SettingsSection.status]); what the panel doesn't have is the section's own
         * [SettingsSection.unavailable].
         */
        fun stopped(s: PanelStatus, p: PaneRow): Boolean = p.state.kind == PaneState.Kind.CANT_RUN && isOn(s, p) &&
            section(s, p)?.let { runCatching(it.unavailable).getOrNull() } == null

        /** The on/off of [p] in [s], or null for a pane without one, or one this panel hasn't the hardware for. */
        fun switchOf(s: PanelStatus, p: PaneRow): SettingsItem.Switch? =
            section(s, p)?.master?.takeIf { p.state.kind != PaneState.Kind.CANT_RUN || stopped(s, p) }
    }
}
