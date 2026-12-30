/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.pane.SettingsItem
import dev.glassworks.ui.LampLight

/** What stands over a settings page's lamp (Uplight, #4449), when it's more than a pane's icon. */
internal sealed interface OverLamp

/**
 * A number: what [slider] sets, from 0 to its top, the lamp as high as it says and out while it isn't [lit]. Over it stands
 * the slider's title, or [alternate] while [showAlternate] (muted, or set by the room). Both are given up front so the page
 * can leave room for the longer one.
 */
internal class LampDial(
    val slider: SettingsItem.Slider,
    val alternate: String,
    private val showAlternate: () -> Boolean,
    val lit: () -> Boolean = { true },
) : OverLamp {
    fun label() = if (showAlternate()) alternate else slider.title
}

/** A word about how things stand [now], the lamp as high as it means. */
internal class LampSays(val now: () -> Said) : OverLamp {
    /** [word] under its [label], the lamp [level] high, or out while it isn't [lit]. */
    data class Said(val label: String, val word: String, val level: Float = 1f, val lit: Boolean = true)
}

/**
 * The themes, a lamp each: [choice] is the picker's, whose options a group's light and dark variant are. While something else
 * decides between light and dark ([decided]), only the theme is there to pick.
 */
internal class LampThemes(
    val choice: SettingsItem.Choice,
    /** The variant that was chosen, dark or light. */
    private val chosen: () -> Boolean,
    private val decided: () -> Boolean = { false },
) : OverLamp {
    /** One theme: its [name], what a screen reader says for it ([said]), its lights as they glow at night, and its options' ids. Home Assistant's has one for both. */
    data class Theme(val name: String, val said: String, val light: LampLight, val darkId: String, val lightId: String)

    /**
     * Every theme, and the picked one's place among them ([at], or -1), in its [dark] variant or its light one. [chosen] is
     * the variant that was picked here, which Home Assistant's answer covers while it decides ([fixed]). [auto] is true when
     * the picked theme itself decides light or dark (Home Assistant).
     */
    data class Shown(
        val themes: List<Theme>,
        val at: Int,
        val dark: Boolean,
        val fixed: Boolean,
        val chosen: Boolean = dark,
        val auto: Boolean = false,
    ) {
        val picked: Theme? get() = themes.getOrNull(at)

        /** What picking [t] saves: the chosen variant stays, also while another one shows. */
        fun id(t: Theme) = if (chosen) t.darkId else t.lightId
    }

    private fun said(s: SettingsItem.Swatch) =
        if (s.auto) settingsText("settings.appearance.autoName", "name" to s.group) else listOf(s.group, s.note).filter { it.isNotEmpty() }.joinToString(", ")

    fun now(): Shown {
        val swatch = checkNotNull(choice.swatch)
        val value = choice.value()
        val all = choice.options().map { (id, _) -> id to swatch(id) }
        val themes = all.groupBy { it.second.group }.map { (name, variants) ->
            // The panel's screens are always night: the dark one's lights, whichever variant is picked.
            val dark = variants.firstOrNull { it.second.dark } ?: variants.first()
            val pale = variants.firstOrNull { !it.second.dark } ?: dark
            val light = if (dark.second.auto) {
                LampLight.forOverlay(dev.glassworks.theme.Themes.Palette(dark.second.a, dark.second.b, dev.glassworks.theme.Themes.GLASSWORKS.dark.ground))
            } else {
                LampLight.of(dark.second.a, dark.second.b)
            }
            Theme(name, said(dark.second), light, dark.first, pale.first)
        }
        val picked = all.firstOrNull { it.first == value }?.second
        val auto = picked?.auto == true
        return Shown(themes, themes.indexOfFirst { value == it.darkId || value == it.lightId }, picked?.dark != false, auto || decided(), chosen(), auto)
    }
}

/**
 * A page's [items] with [over] over its lamp. What's over it is made from one of the items, which stays among them, so what lists
 * or copies settings sees the page as it always was; a surface that draws the lamp leaves that row out.
 */
internal class LampRows(val over: OverLamp, private val items: List<SettingsItem>) : AbstractList<SettingsItem>() {
    override val size get() = items.size
    override fun get(index: Int) = items[index]
}
