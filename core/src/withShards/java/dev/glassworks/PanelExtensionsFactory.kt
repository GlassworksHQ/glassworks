/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import dev.glassworks.manage.ManageExtensions
import dev.glassworks.manage.ManageShards
import dev.glassworks.shards.CatalogInstaller
import dev.glassworks.shards.CatalogPage
import dev.glassworks.shards.OfficialCatalog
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

    private fun host(context: Context): ShardHost = synchronized(this) {
        host ?: ShardHost(context.applicationContext ?: context, runtime.build).also { host = it }
    }

    override fun run(context: Context, services: ShardServices): List<ShardPane> = host(context).panes(services)
    override fun started(context: Context, id: String) = host(context).store.markStarted(id)
    override fun page(context: Context, restart: () -> Unit) =
        ShardsPage(host(context), restart = restart, catalog = catalogPage(context, debugCatalog(context) ?: OfficialCatalog.shipped, restart),
            status = ::statusOf, configurable = { id -> active.any { it.shardId == id && it.section() != null } }).section()
    override fun clear(context: Context) = host(context).removeAll()

    override fun offers(context: Context) = catalogPage(context, OfficialCatalog.shipped).offers()

    override fun installAndEnable(context: Context, ids: List<String>, done: (String?) -> Unit) =
        catalogPage(context, OfficialCatalog.shipped).installAndEnable(ids, done)

    private fun catalogPage(context: Context, catalog: OfficialCatalog, restart: () -> Unit = {}): CatalogPage {
        val host = host(context)
        val app = context.applicationContext ?: context
        val installer = synchronized(this) {
            installer ?: CatalogInstaller(
                host.store, host.links(runtime.releases.id), File(app.cacheDir, "shard-catalog"),
                freeSpace = { app.filesDir.usableSpace },
                background = { work -> Thread(work, "gw-shard-catalog").apply { isDaemon = true }.start() },
            ).also { installer = it }
        }
        return CatalogPage(catalog, host.store, installer, host.panel, restart, CatalogPage.hardware(app))
    }

    override fun manage(context: Context, restart: () -> Unit): ManageExtensions {
        val host = host(context)
        val links = host.links(runtime.releases.id)
        val updates = host.updates(links) { work -> Thread(work, "gw-shard-updates").apply { isDaemon = true }.start() }
        return ManageShards(host, links, updates, freeSpace = { context.filesDir.usableSpace }, restart = restart)
    }
}
