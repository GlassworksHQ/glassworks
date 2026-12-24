/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import android.widget.LinearLayout
import dev.glassworks.pane.SettingsItem
import dev.glassworks.radio.RadioDefinition

/**
 * The settings menu's live radio views: the roles (design C, [RadioTechPicker]), then the panel (radio/ui/RadioSectionView),
 * made once per menu and kept across openings, so the dataset field keeps its focus and text. Their
 * confirmations open [dialog], centred over the whole menu. Main thread. Public for the mock-ups.
 */
class RadioSettingsView(private val host: SettingsItem.NativeHost, private val def: RadioDefinition) : SettingsItem.NativeView {

    private val dialog = RadioDialog(host.context).also { host.addLayer(it) }

    val section = RadioSectionView(host.context, def.supportedModes).apply {
        onRun = { r, done -> def.run(r, "settings menu", done, ::refresh) }
        // Same path as HA's `Thread dataset` text entity; never logged.
        onDataset = def::setDataset
        onFieldFocus = { v -> v.post { host.reveal(v) } }
        // Cancel answers no; Back or the menu closing answers nothing (only Cancel turns back a held switch).
        onAsk = { a, answer -> host.hideKeyboard(); dialog.show(a, onDismiss = { answer(null) }) { answer(it) } }
        onDismissAsk = dialog::dismiss
    }

    override val view = LinearLayout(host.context).apply {
        orientation = LinearLayout.VERTICAL
        addView(section.tiles, LinearLayout.LayoutParams(-1, -2))
        addView(section.panel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * resources.displayMetrics.density).toInt() })
    }

    /** Follows the radio: status, router state, Thread role. */
    override fun refresh() {
        def.readout.controller()?.refreshSoon()
        if (def.readout.mode() != dev.glassworks.radio.RadioMode.OFF) def.choosing = false
        section.updateModes(def.supportedModes)
        section.choosing = def.choosing
        def.readout.facts()?.let(section::bind)
    }

    override fun reset() = dialog.dismiss()

    override fun back(): Boolean = dialog.isOpen.also { if (it) dialog.dismiss() }

    /** For the mock-ups. */
    val previewDialog: RadioDialog get() = dialog
}
