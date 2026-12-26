/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.pane.SettingsItem

/**
 * The number over a settings page's lamp (Uplight, #4449): what [slider] sets, from 0 to its top, the lamp as high as it says and
 * out while it isn't [lit]. [label]: what it is, or who set it.
 */
internal class LampDial(val slider: SettingsItem.Slider, val label: () -> String, val lit: () -> Boolean = { true })

/**
 * A page's [items] with [dial] over its lamp. The dial's slider is one of the items too while it can be set there, so what lists
 * or copies settings sees the page as it always was; a surface that draws the lamp leaves that row out.
 */
internal class LampRows(val dial: LampDial, private val items: List<SettingsItem>) : AbstractList<SettingsItem>() {
    override val size get() = items.size
    override fun get(index: Int) = items[index]
}
