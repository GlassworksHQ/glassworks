/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import android.widget.FrameLayout
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.pane.DoNotDisturb
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.VoiceMicrophone
import dev.glassworks.shards.HaPeers
import dev.glassworks.shards.IdleDisplay
import dev.glassworks.shards.ShardMicrophone
import dev.glassworks.shards.ShardOverlays
import dev.glassworks.shards.ShardPane
import dev.glassworks.shards.ShardServices
import dev.glassworks.shards.ShardVolume
import dev.glassworks.shards.WakeTouch

/**
 * What every build that runs shards gives the panel, wherever their code comes from: the panes, the overlays above the
 * dashboard, the idle screensaver, the shards' own settings sections. The GitHub builds' [panes] are the installed
 * shards ([InstalledShards], src/withShards); the Google Play build's are the official shards compiled into it
 * (src/play, #2483). Each says how its Shards page, factory reset and Manage page go.
 */
internal abstract class ShardExtensions(protected val runtime: Glassworks) : PanelExtensions {
    protected val overlays = ShardOverlays()
    @Volatile protected var active: List<ShardPane> = emptyList()

    /** The panes of the shards that are on, made with [services]; ready to start. */
    protected abstract fun run(context: Context, services: ShardServices): List<ShardPane>

    /** Shard [id] started: what the build keeps of that. */
    protected abstract fun started(context: Context, id: String)

    override fun panes(context: PaneContext, identity: () -> DeviceIdentity, voice: VoiceMicrophone?): List<Pane> {
        val app = context.context
        return run(
            app,
            ShardServices(
                app, identity,
                publishStates = context.publishStates,
                entitiesChanged = context.entitiesChanged,
                sendEvent = context.sendEvent,
                emit = context.emit,
                overlays = overlays,
                microphone = ShardMicrophone(voice),
                started = { id -> started(app, id) },
                volume = ShardVolume(runtime.volume(app)),
                peers = { id -> HaPeers(id) },
            ),
        ).also { active = it }
    }

    override fun forget(stopped: List<Pane>) {
        if (active === stopped) active = emptyList()
    }

    /** Shard [id]'s status line now (#2492), for the Shards page: none unless it's running. */
    protected fun statusOf(id: String) = active.firstOrNull { it.shardId == id }?.statusLine

    override fun screensavers() = active.mapNotNull { it.screensaver?.let { host -> host.id to host.name } }
    override fun settings() = active.mapNotNull { it.section() }

    override fun attach(root: FrameLayout, covered: () -> Boolean, hideMenu: () -> Unit): PanelExtensions.Layer =
        ShardLayer(root, covered, hideMenu)

    private inner class ShardLayer(private val root: FrameLayout, private val covered: () -> Boolean, hideMenu: () -> Unit) :
        FrameLayout(root.context), PanelExtensions.Layer {
        private val touch = WakeTouch()
        private var display: IdleDisplay? = null

        init {
            elevation = 8f * resources.displayMetrics.density
            root.addView(this, LayoutParams(-1, -1))
            overlays.attach(this, {
                ShardOverlays.androidQuiet(context) || runtime.panes.any { it is DoNotDisturb && it.doNotDisturb }
            }, { runtime.screen.wake("shard") }, hideMenu)
        }

        override fun bindIdle(prefs: KioskPrefs) {
            dismiss()
            val id = prefs.screensaver
            display = if (id.isEmpty()) null else IdleDisplay(
                root, { active.firstOrNull { it.shardId == id }?.screensaver },
                prefs.screensaverSec.coerceAtLeast(1) * 1000L,
                covered = { childCount > 0 || covered() },
            )
            runtime.screen.onIdle = display?.let { it::idle }
        }

        override fun pause() {
            runtime.screen.onIdle = null
            dismiss()
            display = null
        }

        override fun dismiss() { display?.dismiss() }
        override fun consume(action: Int) = touch.consume(action) { display?.dismiss() == true }
        override fun back() = overlays.back()
        override fun languageChanged() { overlays.languageChanged() }
        override fun detach() { overlays.detach(this) }
    }
}
