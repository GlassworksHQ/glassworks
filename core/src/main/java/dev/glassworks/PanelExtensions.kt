/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import android.graphics.RectF
import android.view.MotionEvent
import android.widget.FrameLayout
import dev.glassworks.device.HomeAssistantLink
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.manage.ManageExtensions
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.VoiceMicrophone
import dev.glassworks.settings.settingsText
import dev.glassworks.update.GithubRelease

/** The boundary between the panel and optional installed code. Play has no implementation. */
interface PanelExtensions {
    /**
     * [voice] belongs to this device, even when its replacement has already published its panes. [homeAssistant]: what the
     * device reads from Home Assistant over ESPHome.
     */
    fun panes(context: PaneContext, identity: () -> DeviceIdentity, voice: VoiceMicrophone?, homeAssistant: HomeAssistantLink): List<Pane>
    /** Window bounds already occupied above ordinary cards. */
    fun keepClear(column: RectF?, dock: RectF?, live: RectF?) {}

    fun forget(stopped: List<Pane>)
    fun screensavers(): List<Pair<String, String>>
    fun settings(): List<SettingsSection>
    fun page(context: Context, restart: () -> Unit): SettingsSection

    data class Offer(val id: String, val name: String, val description: String, val uses: List<String>,
        /** Who made it. */
        val by: String = "")

    companion object {
        /** What a shard says it uses, in words: the Shards page, its card in the catalog, and setup. */
        fun usesInWords(list: List<String>): String =
            if (list.isEmpty()) settingsText("settings.shards.usesNothing")
            else list.joinToString(", ") { u ->
                when (u) {
                    "network" -> settingsText("settings.shards.usesNetwork")
                    "microphone" -> settingsText("settings.shards.usesMicrophone")
                    "speaker" -> settingsText("settings.shards.usesSpeaker")
                    "camera" -> settingsText("settings.shards.usesCamera")
                    else -> u
                }
            }
    }

    /** Released official shards this panel can add during setup. */
    fun offers(context: Context): List<Offer> = emptyList()

    /** Setup owns the restart, after its channel closes. */
    fun installAndEnable(context: Context, ids: List<String>, done: (String?) -> Unit) {
        done(if (ids.isEmpty()) null else settingsText("settings.shards.github"))
    }

    fun clear(context: Context): Boolean
    fun manage(context: Context, restart: () -> Unit): ManageExtensions

    /** The extensions' own updates in Home Assistant, for the device [link] speaks for; null where the app brings them. */
    fun updates(context: Context, link: UpdatesLink): Updates? = null

    /** What [Updates] needs of the device and the app's own updates. Any thread. */
    class UpdatesLink(
        val publish: () -> Unit,
        /** The entities themselves changed: Home Assistant lists them again. */
        val entitiesChanged: () -> Unit,
        /** Home Assistant asked for a check. */
        val check: () -> Unit,
        /** The app or the frame is updating: nothing else restarts the app meanwhile. */
        val busy: () -> Boolean,
        val restart: () -> Unit,
    )

    interface Updates {
        fun entities(): List<ApiEntity>

        /** The app's update check read these releases of the repo. */
        fun listed(releases: List<GithubRelease>)
        fun stop()
    }

    /**
     * The extensions' layer over [root]. [covered]: something of the panel's is over the dashboard. [hideMenu] closes
     * the settings menu, for a card that can't wait under it (a shard's call, as a notification does). [page]: the
     * dashboard, for what a shard may ask of it (#2489). [idleCovered]: [covered], for the screensaver alone.
     */
    fun attach(root: FrameLayout, covered: () -> Boolean, hideMenu: () -> Unit = {}, page: Page? = null, idleCovered: () -> Boolean = covered): Layer

    /**
     * What the extensions' layer needs of the notifications, which lie over it: [card], the room for a small card of a shard's that
     * mustn't go unseen (px, null for none), and [corner], the top corner for the close button of a shard's own screen. Main thread.
     */
    fun onRoom(tell: ((card: android.util.Size?, corner: Boolean) -> Unit)?) {}

    /** Android permissions the running extensions need, asked for with the panes' (`permissionsToAsk`). None by default. */
    fun permissions(): List<String> = emptyList()

    /** Android has just allowed the app something. Main thread. */
    fun permissionGranted() {}

    /** What the voice assistant does now changed ([Glassworks.voiceState]'s words). Any thread. */
    fun voiceChanged(state: String) {}

    /** Installed/running shards and their redacted structured diagnostics for the Manage API (#4812). */
    fun diagnostics(context: Context): List<dev.glassworks.manage.ShardDiagnostic> = emptyList()

    /** The dashboard, as the activity shows it. Main thread. */
    interface Page {
        /** The page's address now, or null while none shows. */
        val url: String?

        /** Shows [url], an address on the page's own Home Assistant, in place, as a link to it would; false if it can't. */
        fun show(url: String): Boolean

        /** Opens Assist listening, as its microphone button does; false if it can't now. */
        fun startVoice(): Boolean

        /** The screensaver covers the whole page, or is about to go ([dev.glassworks.engine.Page.setCovered]). */
        fun setCovered(covered: Boolean) {}

        /** An urgent card (a call) shows, or is gone. What lies over the extensions' layer and covers it makes room. */
        fun setUrgent(showing: Boolean) {}

        /** A dashboard view's cards, to place over the screensaver ([dev.glassworks.engine.Page.openBlock]). */
        fun openBlock(
            block: dev.glassworks.engine.ViewBlock,
            done: (view: android.view.View?, problem: dev.glassworks.engine.ViewProblem?) -> Unit,
        ): AutoCloseable? = null
    }

    interface Layer {
        /** The screensaver is on screen now. */
        val screensaverShowing: Boolean get() = false

        /** A call or a shard's own screen has the whole screen now. */
        val coversScreen: Boolean get() = false

        /** A shard's card that can't wait (a call) is on the screen, also a small one. */
        val urgentShowing: Boolean get() = false

        /** What lies lower than this (`z`, px) is hidden behind a call or a shard's own screen; null while neither shows. */
        val hidesBelow: Float? get() = null

        /** A shard's card lies over the settings menu, as it's about what somebody tapped there: Back closes it first. */
        val overMenu: Boolean get() = false

        /** The settings menu opened, or is gone. */
        fun menuShowing(showing: Boolean) {}

        /** A button in the dashboard view over the screensaver is here, in the window's px. */
        fun takesTapOverIdle(x: Float, y: Float): Boolean = false

        fun bindIdle(prefs: KioskPrefs)
        fun pause()
        fun dismiss()
        fun consume(action: Int): Boolean
        fun back(): Boolean
        fun languageChanged()
        fun detach()

        /** The page went to [url] ([Page.url]). */
        fun locationChanged(url: String?) {}

        /**
         * The activity's next touch, to watch and never take: the page gets it whatever this does. [dashboard] false
         * for one that wakes the screensaver or is on something over it. Called before the screen policy hears of it.
         */
        fun touched(ev: MotionEvent, dashboard: Boolean) {}
    }
}
