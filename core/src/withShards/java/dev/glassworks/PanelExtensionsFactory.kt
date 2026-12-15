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
import dev.glassworks.manage.ManageShards
import dev.glassworks.pane.DoNotDisturb
import dev.glassworks.pane.VoiceMicrophone
import dev.glassworks.shards.*
import java.io.File

internal fun panelExtensions(runtime: Glassworks): PanelExtensions = InstalledShards(runtime)

private class InstalledShards(private val runtime: Glassworks) : PanelExtensions {
    private var host: ShardHost? = null
    private val overlays = ShardOverlays()
    @Volatile private var active: List<ShardPane> = emptyList()

    private fun host(context: Context): ShardHost = synchronized(this) {
        host ?: ShardHost(context.applicationContext ?: context, runtime.build).also { host = it }
    }

    override fun panes(context: PaneContext, identity: () -> DeviceIdentity, voice: VoiceMicrophone?): List<Pane> {
        val host = host(context.context)
        return host.panes(
            ShardServices(
                context.context, identity,
                publishStates = context.publishStates,
                entitiesChanged = context.entitiesChanged,
                sendEvent = context.sendEvent,
                emit = context.emit,
                overlays = overlays,
                microphone = ShardMicrophone(voice),
                started = { id -> host.store.markStarted(id) },
                volume = ShardVolume(runtime.volume(context.context)),
                peers = { id -> HaPeers(id) },
            ),
        ).also { active = it }
    }

    override fun forget(stopped: List<Pane>) {
        if (active === stopped) active = emptyList()
    }

    override fun screensavers() = active.mapNotNull { it.screensaver?.let { host -> host.id to host.name } }
    override fun settings() = active.mapNotNull { it.section() }
    override fun page(context: Context, restart: () -> Unit) =
        ShardsPage(host(context), restart = restart, catalog = catalogPage(context, restart)).section()

    /** One installer for the app, so an install the page started is still known when the page is drawn again. */
    private var installer: CatalogInstaller? = null

    private fun catalogPage(context: Context, restart: () -> Unit): CatalogPage {
        val host = host(context)
        val app = context.applicationContext ?: context
        val installer = synchronized(this) {
            installer ?: CatalogInstaller(
                host.store, host.links(runtime.releases.id), File(app.cacheDir, "shard-catalog"),
                freeSpace = { app.filesDir.usableSpace },
                background = { work -> Thread(work, "gw-shard-catalog").apply { isDaemon = true }.start() },
                restart = restart,
            ).also { installer = it }
        }
        return CatalogPage(debugCatalog(app) ?: OfficialCatalog.shipped, host.store, installer, host.panel, CatalogPage.hardware(app))
    }
    override fun clear(context: Context) = host(context).removeAll()

    override fun manage(context: Context, restart: () -> Unit): ManageExtensions {
        val host = host(context)
        val links = host.links(runtime.releases.id)
        val updates = host.updates(links) { work -> Thread(work, "gw-shard-updates").apply { isDaemon = true }.start() }
        return ManageShards(host, links, updates, freeSpace = { context.filesDir.usableSpace }, restart = restart)
    }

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
