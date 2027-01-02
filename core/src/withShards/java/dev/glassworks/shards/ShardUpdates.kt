/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardRefusal
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Update checks for the shards installed from a link (#940, docs/design/shards/README.md, "Installing, updating,
 * removing"): when the Manage page opens ([check]), each such shard's link is fetched in the background, at most once
 * an hour per shard, and conditionally (`If-None-Match`, `If-Modified-Since`), so an unchanged package isn't downloaded
 * again. A changed one is staged and verified like an install ([ShardStore.stage]): only a newer version signed with
 * the shard's own key counts, and the copy is dropped at once. What it found stays in [prefs] ([available]).
 *
 * A failed check is quiet: logged, never shown; the page keeps the last result.
 */
class ShardUpdates(
    private val store: ShardStore,
    private val links: ShardLinks,
    /** Where the checks keep what they found: opened on the first check, never at start. */
    openPrefs: () -> SharedPreferences,
    /** Runs a check off the request's thread. */
    private val background: (() -> Unit) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    /** The free bytes where the shards go: a check downloads nothing when a package wouldn't fit with room to spare. */
    private val freeSpace: () -> Long = { Long.MAX_VALUE },
) {
    private val running = AtomicBoolean(false)
    private val prefs by lazy(openPrefs)

    /**
     * Starts a check of every shard with a link that wasn't checked in the last [INTERVAL_MS], in the background, and
     * returns at once. A check already running is left to finish.
     */
    @Suppress("TooGenericExceptionCaught") // only to clear the running flag when the executor refuses the work; rethrown
    fun check() {
        val due = store.ids().filter { id ->
            store.link(id) != null && (now() - prefs.getLong("$id.$CHECKED", 0L)).let { it < 0L || it >= INTERVAL_MS }
        }
        if (due.isEmpty() || !running.compareAndSet(false, true)) return
        try {
            background {
                try {
                    for (id in due) checkOne(id)
                } finally {
                    running.set(false)
                }
            }
        } catch (e: RuntimeException) {
            running.set(false)
            throw e
        }
    }

    /** The newer version shard [id]'s link has, when the last check found one; null otherwise. */
    fun available(id: String): String? {
        val link = store.link(id) ?: return null
        // What a check found belongs to the link it fetched: a shard installed again from another link starts afresh.
        if (prefs.getString("$id.$URL", null) != link) return null
        val newer = prefs.getString("$id.$NEWER", null) ?: return null
        val installed = store.installed(id)?.manifest?.version ?: return null
        return newer.takeIf { ShardManifest.compareVersions(it, installed) > 0 }
    }

    /** One check: a quiet one, whatever happens. */
    @Suppress("TooGenericExceptionCaught") // a check in the background: whatever fails, the page keeps its last result
    private fun checkOne(id: String) {
        val link = store.link(id) ?: return
        val start = prefs.edit().putLong("$id.$CHECKED", now())
        // Validators and a result from another link (the shard was removed and installed again from elsewhere) don't
        // carry over: a new source never gets an old ETag.
        if (prefs.getString("$id.$URL", null) != link) {
            start.putString("$id.$URL", link).remove("$id.$ETAG").remove("$id.$MODIFIED").remove("$id.$NEWER")
        }
        start.commit()
        if (freeSpace() < ShardPackage.MAX_ZIP + SPACE_MARGIN) {
            EspHomeLog.w("Shard $id's update check skipped: not enough free space for a package")
            return
        }
        try {
            links.fetch(link, prefs.getString("$id.$ETAG", null), prefs.getString("$id.$MODIFIED", null)).use { f ->
                val body = f.body ?: return
                val e = prefs.edit()
                try {
                    val staged = store.stage(body)
                    store.discard(staged)
                    if (staged.manifest.id == id) e.putString("$id.$NEWER", staged.manifest.version)
                    else EspHomeLog.w("Shard $id's link now has another shard, ${staged.manifest.id}")
                } catch (r: ShardRefusal) {
                    // Not newer is the usual answer; another key or a package this panel can't take is the link's problem.
                    if (r.kind != ShardRefusal.Kind.NOT_NEWER) EspHomeLog.w("Shard $id's link has a package that can't install: ${r.message}")
                    e.remove("$id.$NEWER")
                }
                f.etag?.let { e.putString("$id.$ETAG", it) } ?: e.remove("$id.$ETAG")
                f.lastModified?.let { e.putString("$id.$MODIFIED", it) } ?: e.remove("$id.$MODIFIED")
                e.apply()
            }
        } catch (e: IOException) {
            EspHomeLog.w("Shard $id's update check failed: ${e.message}")
        } catch (e: RuntimeException) {
            EspHomeLog.w("Shard $id's update check failed: $e")
        }
    }

    companion object {
        /** The fewest milliseconds between two checks of one shard. */
        const val INTERVAL_MS = 60 * 60 * 1000L

        /** The checks' own preferences file. */
        const val PREFS = "glassworks_shard_updates"

        private const val CHECKED = "checked"
        private const val ETAG = "etag"
        private const val MODIFIED = "modified"
        private const val NEWER = "newer"
        private const val URL = "url"

        /** Free space kept beyond a package, as the Manage page's installs keep. */
        private const val SPACE_MARGIN = 64L * 1024 * 1024
    }
}
