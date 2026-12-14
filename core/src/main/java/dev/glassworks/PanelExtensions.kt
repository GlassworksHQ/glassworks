/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import android.widget.FrameLayout
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.manage.ManageExtensions
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.VoiceMicrophone

/** The boundary between the panel and optional installed code. Play has no implementation. */
interface PanelExtensions {
    /** [voice] belongs to this device, even when its replacement has already published its panes. */
    fun panes(context: PaneContext, identity: () -> DeviceIdentity, voice: VoiceMicrophone?): List<Pane>
    fun forget(stopped: List<Pane>)
    fun screensavers(): List<Pair<String, String>>
    fun settings(): List<SettingsSection>
    fun page(context: Context, restart: () -> Unit): SettingsSection
    fun clear(context: Context): Boolean
    fun manage(context: Context, restart: () -> Unit): ManageExtensions
    /**
     * The extensions' layer over [root]. [covered]: something of the panel's is over the dashboard. [hideMenu] closes
     * the settings menu, for a card that can't wait under it (a shard's call, as a notification does).
     */
    fun attach(root: FrameLayout, covered: () -> Boolean, hideMenu: () -> Unit = {}): Layer

    interface Layer {
        fun bindIdle(prefs: KioskPrefs)
        fun pause()
        fun dismiss()
        fun consume(action: Int): Boolean
        fun back(): Boolean
        fun languageChanged()
        fun detach()
    }
}
