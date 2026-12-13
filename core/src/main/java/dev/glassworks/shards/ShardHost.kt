/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.platform.AppBuild
import dev.glassworks.platform.Platform
import dev.glassworks.shard.ShardSdk
import dev.glassworks.shard.format.ShardPanel
import java.io.File

/**
 * The panel's shards (#940): the [store] of installed ones, and the running ones a device builds ([panes]).
 *
 * A panel with no shard turned on pays nothing for them: [panes] reads one preferences file and returns, with no
 * class loading, no thread and no other file touched.
 */
class ShardHost(
    private val context: Context,
    private val build: AppBuild,
    /** Makes the loader: only when a shard is on. A test counts the calls. */
    private val makeLoader: () -> ShardLoader = {
        ShardLoader(ShardParentLoader(ShardHost::class.java.classLoader!!, Context::class.java.classLoader), Platform.processAbi)
    },
) {
    /** The installed shards. Made on first use; making it reads nothing. */
    val store: ShardStore by lazy {
        ShardStore(
            File(context.filesDir, ROOT),
            context.getSharedPreferences(STATE, Context.MODE_PRIVATE),
            ShardPanel(ShardSdk.API_VERSION, build.versionName, Platform.apiLevel, Platform.processAbi),
            deletePrefs = { id -> deletePrefs(prefsName(id)) },
        )
    }

    /**
     * The shards that are turned on, loaded and ready to start, after the device's panes. One that doesn't load is
     * logged and left out; the others and the panel carry on.
     */
    fun panes(services: ShardServices): List<ShardPane> {
        val on = store.enabledIds()
        if (on.isEmpty()) return emptyList()
        val loader = makeLoader()
        return on.mapNotNull { id ->
            try {
                val installed = store.installed(id) ?: run { EspHomeLog.w("Shard $id is on but its files are gone"); return@mapNotNull null }
                val loaded = loader.load(installed)
                ShardPane(
                    loaded,
                    ShardCatalog.load(id, File(installed.dir, "words")),
                    context.getSharedPreferences(prefsName(id), Context.MODE_PRIVATE),
                    dataDir(id),
                    services,
                )
            } catch (e: Exception) {
                EspHomeLog.w("Shard $id didn't load: ${e.message}", e)
                null
            } catch (e: LinkageError) {
                EspHomeLog.w("Shard $id didn't load: ${e.message}", e)
                null
            }
        }
    }

    /**
     * Deletes preferences file [name]: emptied first (so a copy Android keeps in memory forgets it too), then the file.
     * `Context.deleteSharedPreferences` would do both, but it's API 24 and the legacy build runs on 23.
     */
    private fun deletePrefs(name: String) {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        File(File(context.applicationInfo.dataDir, "shared_prefs"), "$name.xml").delete()
    }

    /** Shard [id]'s own folder for its files ([dev.glassworks.shard.ShardContext.files]), removed with it. */
    fun dataDir(id: String): File = File(File(context.filesDir, ROOT), "$id/$DATA")

    companion object {
        /** The shards' folder in the app's files. */
        const val ROOT = "shards"

        /** The store's own preferences file. */
        const val STATE = "glassworks_shards"

        /** Each shard's data folder, beside its version folders (which start with a digit). */
        private const val DATA = "data"

        /** Shard [id]'s own preferences file. */
        fun prefsName(id: String) = "shard_$id"
    }
}
