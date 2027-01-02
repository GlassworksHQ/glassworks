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
 * A panel with no shard installed pays nothing for them: [panes] reads one preferences file and returns, with no
 * class loading, no thread and no other file touched.
 */
class ShardHost(
    private val context: Context,
    private val build: AppBuild,
    /** Makes the crash sentinel: on first use, when a shard is installed or the Shards page asks why one is off. */
    private val makeSentinel: (ShardStore) -> ShardSentinel = { store ->
        val app = context.applicationContext ?: context
        ShardSentinel(
            ShardFiles.open(app, SENTINEL),
            turnOff = { id -> store.setEnabled(id, false) },
            clock = android.os.SystemClock::elapsedRealtime,
            wallClock = System::currentTimeMillis,
            boot = { dev.glassworks.VitroSentinel.bootId(app) },
            pid = android.os.Process::myPid,
            exitOf = { pid -> Platform.processExit(app, pid) },
            tombstoneOf = { pid -> Platform.nativeCrashTrace(app, pid, TOMBSTONE_MAX) },
            updatedAt = {
                @Suppress("DEPRECATION")
                runCatching { app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime }.getOrDefault(0L)
            },
        )
    },
    /** Seals the shards' secrets: the panel's Keystore key, as its own secrets are. Made only when a shard is on. */
    private val makeSealer: () -> dev.glassworks.secrets.SecretStore = { dev.glassworks.secrets.SecretStore.keystore() },
    /** Makes the loader: only when a shard is on. A test counts the calls. */
    private val makeLoader: () -> ShardLoader = {
        ShardLoader(ShardParentLoader(ShardHost::class.java.classLoader!!, Context::class.java.classLoader), Platform.processAbi)
    },
) {
    /** What this panel offers a shard: what a package is checked against, and the catalog's entries ([CatalogPage]). */
    val panel: ShardPanel get() = ShardPanel(ShardSdk.API_VERSION, Platform.apiLevel, Platform.processAbi)

    /** The installed shards. Made on first use; making it reads nothing. */
    val store: ShardStore by lazy {
        ShardStore(
            File(context.filesDir, ROOT),
            ShardFiles.open(context, STATE),
            panel,
            deletePrefs = { id ->
                // Both, whatever the first gives: a secrets file is never left for want of trying.
                val settings = deletePrefs(prefsName(id))
                val secrets = deletePrefs(secretsName(id))
                val prefs = dev.glassworks.KioskPrefs(context)
                if (prefs.screensaver == id) prefs.screensaver = ""
                settings && secrets
            },
            isLoaded = { id -> id in loaded },
        )
    }

    /** The shards whose code this process has loaded (or tried to): their class loaders may live until the app ends. */
    internal val loaded: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The crash sentinel: made when a shard is installed, or when the Shards page asks it why one is off. */
    private val sentinel: ShardSentinel by lazy { makeSentinel(store) }

    /** Why the sentinel paused every shard that was on, as its code ([ShardSentinel.paused]), or null. */
    val paused: String? get() = sentinel.paused

    /** Why the sentinel turned shard [id] off, as its code ([ShardSentinel.offBecause]), or null. */
    fun offBecause(id: String): String? = sentinel.offBecause(id)

    /** Turns shard [id] on, from the next start: the sentinel's reason for turning it off goes. */
    fun turnOn(id: String): Boolean {
        if (!store.setEnabled(id, true)) return false
        sentinel.forget(id)
        return true
    }

    /** Turns shard [id] off, from the next start. Returns whether that was saved. */
    fun turnOff(id: String): Boolean = store.setEnabled(id, false)

    /**
     * Removes shard [id] ([ShardStore.remove]), and what the sentinel knew of it. One whose code is loaded in this
     * process, or that's on, is turned off and removed when the app starts again ([ShardStore.removeAtNextStart]),
     * before any shard loads, so nothing of it is deleted under its code. Returns whether the app must restart for that,
     * or null when it wasn't saved or a file wouldn't go (then the next start tries again).
     */
    fun remove(id: String): Boolean? {
        if (id in loaded || id in store.enabledIds()) return if (store.removeAtNextStart(id)) true else null
        if (!store.remove(id)) return null
        sentinel.forget(id)
        return false
    }

    /**
     * Every shard, for a factory reset, those already waiting for removal too: the ones whose code isn't loaded go now,
     * the others when the app starts again (it restarts after a reset). What the sentinel and the update checks kept goes
     * too. Returns false when any of it wasn't saved or deleted; what's left stays marked, so the next start, or the reset
     * run again, finishes it.
     */
    fun removeAll(): Boolean {
        var done = true
        for (id in store.ids() + store.removing()) {
            val removed = if (id in loaded) store.removeAtNextStart(id) else store.remove(id).also { if (it) sentinel.forget(id) }
            if (!removed) done = false
        }
        if (!ShardFiles.open(context, SENTINEL).edit().clear().commit()) done = false
        for (kept in listOf(ShardUpdates.PREFS, OfficialUpdates.PREFS, HostedCatalog.PREFS, CommunityCatalogs.PREFS)) if (!ShardFiles.open(context, kept).edit().clear().commit()) done = false
        File(context.cacheDir, HostedCatalog.ART_DIR).deleteRecursively()
        return done
    }

    /**
     * The shards that are turned on, loaded and ready to start, after the device's panes. One that doesn't load is
     * logged and left out; the others and the panel carry on.
     */
    @Suppress("TooGenericExceptionCaught") // the boundary around loading a shard: whatever its package does, the panel carries on
    fun panes(services: ShardServices): List<ShardPane> {
        // Shards removed while they ran go first, while nothing of theirs is loaded. Same preferences file: no extra read.
        for (id in store.removing()) {
            // One that won't go stays marked, off, for the next start.
            if (store.remove(id)) sentinel.forget(id) else EspHomeLog.w("Shard $id couldn't be removed yet; the next start tries again")
        }
        store.sweepOrphans() // also without a shard installed: the first install may be what was cut off
        val ids = store.ids()
        if (ids.isEmpty()) return emptyList()
        sentinel.recoverOnce(ids) { store.setEnabled(it, true) }
        val enabled = store.enabledIds()
        if (enabled.isEmpty()) return emptyList()
        // The last start's crash, if a shard caused it, turns that shard off before anything of this one loads.
        val on = sentinel.start(enabled)
        if (on.isEmpty()) return emptyList()
        // Watching before any shard code runs: a crash in a shard's constructor is traced to it.
        sentinel.install(android.os.Handler(android.os.Looper.getMainLooper()))
        val loader = makeLoader()
        val sealer by lazy(makeSealer)
        val panes = on.mapNotNull { id ->
            try {
                val installed = store.installed(id) ?: run { EspHomeLog.w("Shard $id is on but its files are gone"); return@mapNotNull null }
                // An older Glassworks than the one that installed it: its code may call what this one doesn't have.
                if (installed.manifest.apiVersion > panel.apiVersion) {
                    EspHomeLog.w("Shard $id didn't load: it needs shard SDK apiVersion ${installed.manifest.apiVersion}, and this Glassworks has ${panel.apiVersion}")
                    return@mapNotNull null
                }
                // From here its class loader may exist until the app ends: removal waits for a start.
                this.loaded += id
                val loaded = loader.load(installed) { classLoader -> sentinel.track(classLoader, id) }
                ShardPane(
                    loaded,
                    ShardCatalog.load(id, File(installed.dir, "words")),
                    ShardFiles.open(context, prefsName(id)),
                    dataDir(id),
                    ShardSecrets(id, ShardFiles.open(context, secretsName(id)), sealer),
                    services,
                )
            } catch (e: java.io.IOException) {
                // ShardLoader.LoadError among them: a dex, a main class or a constructor that failed.
                EspHomeLog.w("Shard $id didn't load: ${e.message}", e)
                null
            } catch (e: RuntimeException) {
                // What Android's class loading throws for a package it can't take (an NPE in DexClassLoader on 8.0,
                // a SecurityException for a writable dex): one shard that doesn't load never stops the panel.
                EspHomeLog.w("Shard $id didn't load: $e", e)
                null
            }
        }
        return panes
    }

    /**
     * Deletes preferences file [name]: emptied first (so a copy Android keeps in memory forgets it too), then the file.
     * `Context.deleteSharedPreferences` would do both, but it's API 24 and the legacy build runs on 23.
     */
    private fun deletePrefs(name: String): Boolean {
        val cleared = ShardFiles.open(context, name).edit().clear().commit()
        val file = File(File(context.applicationInfo.dataDir, "shared_prefs"), "$name.xml")
        return cleared && (file.delete() || !file.exists())
    }

    /** Shards' links over HTTPS, saying who asks: the app ([app], its releases' id) and its version. */
    fun links(app: String): ShardLinks = ShardLinks.https("$app/${build.versionName}")

    /**
     * Update checks of the shards installed from a link ([ShardUpdates]), running each in [background]. Their
     * preferences file opens on the first check, never at start.
     */
    fun updates(links: ShardLinks, background: (() -> Unit) -> Unit): ShardUpdates =
        ShardUpdates(store, links, { ShardFiles.open(context, ShardUpdates.PREFS) }, background,
            freeSpace = { File(context.filesDir, ROOT).let { if (it.exists()) it.usableSpace else context.filesDir.usableSpace } })

    /** Shard [id]'s own folder for its files ([dev.glassworks.shard.ShardContext.files]), removed with it. */
    fun dataDir(id: String): File = File(File(context.filesDir, ROOT), "$id/$DATA")

    companion object {
        /** The shards' folder in the app's files. */
        const val ROOT = ShardFiles.ROOT

        /** The store's own preferences file. */
        const val STATE = "glassworks_shards"

        /** The crash sentinel's preferences file. */
        const val SENTINEL = "glassworks_shard_sentinel"

        /** The most of a native crash's tombstone read to find the shard it names. */
        private const val TOMBSTONE_MAX = 512 * 1024

        /** Each shard's data folder, beside its version folders (which start with a digit). */
        private const val DATA = "data"

        /** Shard [id]'s own preferences file ([ShardFiles.prefsName]). */
        fun prefsName(id: String) = ShardFiles.prefsName(id)

        /** Shard [id]'s secrets file ([ShardFiles.secretsName]). */
        fun secretsName(id: String) = ShardFiles.secretsName(id)
    }
}
