/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.manage.ManageExtensions
import dev.glassworks.manage.ManagePages
import dev.glassworks.manage.ManageServer
import dev.glassworks.manage.Session
import dev.glassworks.platform.Platform
import dev.glassworks.shards.BuiltInShards
import dev.glassworks.shards.BuiltInShardsPage
import dev.glassworks.shards.RunningShard
import dev.glassworks.shards.ShardAssetFiles
import dev.glassworks.shards.ShardCatalog
import dev.glassworks.shards.ShardFiles
import dev.glassworks.shards.ShardPane
import dev.glassworks.shards.ShardSecrets
import dev.glassworks.shards.ShardSentinel
import dev.glassworks.shards.ShardServices
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import java.io.File

/** The Google Play build's shards: the official ones compiled into it ([BuiltInShards], #2483). No store, no loader. */
internal fun panelExtensions(runtime: Glassworks): PanelExtensions? = BuiltIns(runtime)

private class BuiltIns(runtime: Glassworks) : ShardExtensions(runtime) {
    private var state: BuiltInShardsPage.State? = null
    private var sentinel: ShardSentinel? = null

    private fun state(context: Context): BuiltInShardsPage.State = synchronized(this) {
        state ?: BuiltInShardsPage.State(ShardFiles.open(app(context), STATE)) { ShardFiles.open(app(context), ShardFiles.prefsName(it)) }.also { state = it }
    }

    private fun sentinel(context: Context): ShardSentinel = synchronized(this) {
        sentinel ?: run {
            val app = app(context)
            val state = state(app)
            ShardSentinel(
                ShardFiles.open(app, SENTINEL),
                turnOff = { id -> state.set(id, false) },
                clock = android.os.SystemClock::elapsedRealtime,
                wallClock = System::currentTimeMillis,
                boot = { VitroSentinel.bootId(app) },
                pid = android.os.Process::myPid,
                exitOf = { pid -> Platform.processExit(app, pid) },
                tombstoneOf = { pid -> Platform.nativeCrashTrace(app, pid, TOMBSTONE_MAX) },
                updatedAt = {
                    @Suppress("DEPRECATION")
                    runCatching { app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime }.getOrDefault(0L)
                },
                libraries = BuiltInShards.ALL.flatMap { b -> b.libraries.map { it to b.id } }.toMap(),
            )
        }.also { sentinel = it }
    }

    @Suppress("TooGenericExceptionCaught") // the boundary around making a shard: whatever its constructor does, the panel carries on
    override fun run(context: Context, services: ShardServices): List<ShardPane> {
        val app = app(context)
        val sentinel = sentinel(app)
        val enabled = state(app).enabledIds(sentinel)
        if (enabled.isEmpty()) return emptyList()
        // The last start's crash, if a shard caused it, turns that shard off before anything of this one starts.
        val on = sentinel.start(enabled)
        if (on.isEmpty()) return emptyList()
        sentinel.install(android.os.Handler(android.os.Looper.getMainLooper()))
        val sealer by lazy { dev.glassworks.secrets.SecretStore.keystore() }
        return on.mapNotNull { id ->
            val b = BuiltInShards.named(id) ?: return@mapNotNull null
            // Watching its classes before its constructor runs: a crash there is traced to it.
            sentinel.trackPackage(b.packagePrefix, id)
            try {
                ShardPane(
                    RunningShard(id, b.make(), BuiltIns::class.java.classLoader!!, null, b.name, b.uses, ShardAssetFiles.Resources(b.assets), b.switches) { state(app).agreed(b, it) },
                    ShardCatalog.resources(id, b.words),
                    ShardFiles.open(app, ShardFiles.prefsName(id)),
                    dataDir(app, id),
                    ShardSecrets(id, ShardFiles.open(app, ShardFiles.secretsName(id)), sealer),
                    services,
                )
            } catch (e: RuntimeException) {
                EspHomeLog.w("Built-in shard $id didn't start: $e", e)
                null
            }
        }
    }

    override fun started(context: Context, id: String) {}

    override fun page(context: Context, restart: () -> Unit) =
        BuiltInShardsPage(state(context), { sentinel(context) }, ::statusOf,
            configurable = { id -> active.any { it.shardId == id && it.section() != null } }, restart = restart).section()

    override fun clear(context: Context): Boolean {
        val app = app(context)
        var all = true
        for (b in BuiltInShards.ALL) {
            state(app).forget(b.id)
            all = deletePrefs(app, ShardFiles.prefsName(b.id)) && all
            all = deletePrefs(app, ShardFiles.secretsName(b.id)) && all
            all = File(File(app.filesDir, ShardFiles.ROOT), b.id).let { it.deleteRecursively() || !it.exists() } && all
            if (KioskPrefs(app).screensaver == b.id) KioskPrefs(app).screensaver = ""
        }
        all = deletePrefs(app, SENTINEL) && all
        return all
    }

    /** Manage's Shards page is the shared one ([page]); there's nothing to upload, link or update here. */
    override fun manage(context: Context, restart: () -> Unit): ManageExtensions = NoInstalls

    override fun diagnostics(context: Context): List<dev.glassworks.manage.ShardDiagnostic> {
        val st = state(context)
        return BuiltInShards.ALL.map { b ->
            shardDiagnostic(b.id, b.name, b.version, st.on(b.id), b.uses)
        }
    }

    private object NoInstalls : ManageExtensions {
        override val uploadPath = "/shards/upload"
        override val actions = emptySet<String>()
        override fun checkUpdates() {}
        override fun content(session: String, viewer: ManagePages.Viewer, query: Map<String, String>, typed: Map<String, String>) = ManageExtensions.Content("", "")
        override fun post(server: ManageServer, req: HttpRequest, session: Session, viewer: ManagePages.Viewer): HttpResponse =
            HttpResponse.text(404, "")
    }

    private companion object {
        /** Which built-in shards are on. */
        const val STATE = "glassworks_builtin_shards"

        /** The crash sentinel's preferences file, as the GitHub builds name it. */
        const val SENTINEL = "glassworks_shard_sentinel"

        /** The most of a native crash's tombstone read to find the shard it names. */
        const val TOMBSTONE_MAX = 512 * 1024

        fun app(context: Context): Context = context.applicationContext ?: context

        /** Shard [id]'s data folder, where the GitHub builds keep it too. */
        fun dataDir(app: Context, id: String) = File(File(File(app.filesDir, ShardFiles.ROOT), id), "data")

        /** Deletes preferences file [name]: emptied first, then the file, as the GitHub builds' store does. */
        fun deletePrefs(app: Context, name: String): Boolean {
            val cleared = ShardFiles.open(app, name).edit().clear().commit()
            val file = File(File(app.applicationInfo.dataDir, "shared_prefs"), "$name.xml")
            return cleared && (file.delete() || !file.exists())
        }
    }
}
