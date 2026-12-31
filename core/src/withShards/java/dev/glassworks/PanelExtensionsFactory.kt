/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import dev.glassworks.manage.ManageExtensions
import dev.glassworks.manage.ManageShards
import dev.glassworks.pane.SettingsSection
import dev.glassworks.shards.CatalogInstaller
import dev.glassworks.shards.CatalogPage
import dev.glassworks.shards.CommunityCatalogs
import dev.glassworks.shards.HostedCatalog
import dev.glassworks.shards.OfficialCatalog
import dev.glassworks.shards.OfficialUpdates
import dev.glassworks.shards.ShardFiles
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardPane
import dev.glassworks.shards.ShardServices
import dev.glassworks.shards.ShardsPage
import dev.glassworks.shards.debugCatalog
import java.io.File

internal fun panelExtensions(runtime: Glassworks): PanelExtensions = InstalledShards(runtime)

/** The GitHub builds' shards: the ones installed from packages, loaded by [ShardHost]. */
private class InstalledShards(runtime: Glassworks) : ShardExtensions(runtime) {
    private var host: ShardHost? = null

    /** One installer for the app, so an install the page started is still known when the page is drawn again. */
    private var installer: CatalogInstaller? = null

    private var updates: OfficialUpdates? = null

    private var hosted: HostedCatalog? = null

    private var catalogs: CommunityCatalogs? = null

    private var hardwareProbe: ((String) -> Boolean)? = null

    private fun hardware(app: Context): (String) -> Boolean = synchronized(this) {
        hardwareProbe ?: CatalogPage.hardware(app).also { hardwareProbe = it }
    }

    private fun host(context: Context): ShardHost = synchronized(this) {
        host ?: ShardHost(context.applicationContext ?: context, runtime.build).also { host = it }
    }

    private fun hostedCatalog(context: Context): HostedCatalog = synchronized(this) {
        val app = context.applicationContext ?: context
        val host = host(app)
        hosted ?: HostedCatalog(
            host.links(runtime.releases.id),
            openPrefs = { ShardFiles.open(app, HostedCatalog.PREFS) },
            artDir = File(app.cacheDir, HostedCatalog.ART_DIR),
            background = ::inBackground,
        ).also { hosted = it }
    }

    private fun liveOfficialCatalog(context: Context): OfficialCatalog {
        val app = context.applicationContext ?: context
        val host = host(app)
        val has = hardware(app)
        return hostedCatalog(app).official(OfficialCatalog.shipped) { e -> CatalogPage.cantRun(e, host.panel, has) == null }
    }

    private fun communityCatalogs(context: Context): CommunityCatalogs = synchronized(this) {
        val app = context.applicationContext ?: context
        val host = host(app)
        catalogs ?: CommunityCatalogs(
            host.links(runtime.releases.id),
            openPrefs = { ShardFiles.open(app, CommunityCatalogs.PREFS) },
            background = ::inBackground,
            reservedOfficialIds = {
                buildSet {
                    for (e in OfficialCatalog.shipped.entries) add(e.id)
                    hosted?.cached()?.official?.forEach { add(it.entry.id) }
                }
            },
        ).also { catalogs = it }
    }

    override fun run(context: Context, services: ShardServices): List<ShardPane> = host(context).panes(services)
    override fun started(context: Context, id: String) = host(context).store.markStarted(id)
    override fun page(context: Context, restart: () -> Unit): SettingsSection {
        hostedCatalog(context).refresh()
        return ShardsPage(host(context), restart = restart, catalog = catalogPage(context, debugCatalog(context) ?: officialUpdates(context).merged(), restart),
            status = ::statusOf, configurable = { id -> active.any { it.shardId == id && it.section() != null } }).section()
    }
    override fun clear(context: Context): Boolean {
        val cachesCleared = synchronized(this) {
            val h = hosted?.clear() ?: true
            val c = catalogs?.clear() ?: true
            h && c
        }
        return host(context).removeAll() && cachesCleared
    }

    override fun offers(context: Context) = catalogPage(context, liveOfficialCatalog(context)).offers()

    override fun installAndEnable(context: Context, ids: List<String>, done: (String?) -> Unit) =
        catalogPage(context, liveOfficialCatalog(context)).installAndEnable(ids, done)

    private fun catalogPage(context: Context, catalog: OfficialCatalog, restart: () -> Unit = {}): CatalogPage {
        val host = host(context)
        val app = context.applicationContext ?: context
        return CatalogPage(catalog, host.store, installer(app), host.panel, restart, hostedCatalog(app)::artwork, hardware(app))
    }

    private fun installer(app: Context): CatalogInstaller = synchronized(this) {
        val host = host(app)
        installer ?: CatalogInstaller(
            host.store, host.links(runtime.releases.id), File(app.cacheDir, "shard-catalog"),
            freeSpace = { app.filesDir.usableSpace }, background = ::inBackground,
        ).also { installer = it }
    }

    private fun inBackground(work: () -> Unit) = Thread(work, "gw-shard-catalog").apply { isDaemon = true }.start()

    /** The installed official shards' updates, one for the app: the page offers what Home Assistant does. */
    private fun officialUpdates(context: Context): OfficialUpdates = synchronized(this) {
        val app = context.applicationContext ?: context
        val host = host(app)
        val hc = hostedCatalog(app)
        updates ?: OfficialUpdates(
            { OfficialCatalog.shipped }, host.store, host.links(runtime.releases.id), { installer(app) }, host.panel, hardware(app),
            openPrefs = { ShardFiles.open(app, OfficialUpdates.PREFS) }, background = ::inBackground, freeSpace = { app.filesDir.usableSpace },
            onListed = { hc.refresh() }, liveCatalog = { liveOfficialCatalog(app) },
        ).also { updates = it }
    }

    override fun updates(context: Context, link: PanelExtensions.UpdatesLink) = officialUpdates(context).connect(link)

    override fun manage(context: Context, restart: () -> Unit): ManageExtensions {
        val app = context.applicationContext ?: context
        val host = host(app)
        val links = host.links(runtime.releases.id)
        val updates = host.updates(links) { work -> Thread(work, "gw-shard-updates").apply { isDaemon = true }.start() }
        val hc = hostedCatalog(app)
        val cc = communityCatalogs(app)
        return ManageShards(
            host,
            links,
            updates,
            freeSpace = { app.filesDir.usableSpace },
            restart = restart,
            onCheck = {
                hc.refresh()
                cc.refresh()
            },
            hosted = hc,
            catalogs = cc,
            hasHardware = hardware(app),
        )
    }

    override fun diagnostics(context: Context): List<dev.glassworks.manage.ShardDiagnostic> {
        val store = host(context).store
        return store.ids().mapNotNull { id ->
            val inst = store.installed(id) ?: return@mapNotNull null
            val m = inst.manifest
            shardDiagnostic(m.id, m.name, m.version, inst.enabled, m.uses)
        }
    }
}
