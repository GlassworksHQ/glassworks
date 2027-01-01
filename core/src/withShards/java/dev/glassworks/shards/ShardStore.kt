/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.shard.format.ShardKey
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardPanel
import dev.glassworks.shard.format.ShardRefusal
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom

/**
 * The installed shards (#940, docs/design/shards/README.md, "Loading"): each in its own app-private folder under
 * [root], with what the panel knows of it in [state].
 *
 * Installing goes one way only: the incoming `.gwp` is copied into [root] first; that copy is opened and verified
 * ([ShardPackage.open], against the key pinned at the first install); the same copy is extracted, each file hashed again
 * as it's written ([ShardPackage.extract]); and the dex files are made read-only, which Android 14 requires before it
 * loads them. Nothing is ever checked in one place and read from another.
 *
 * An update keeps the version before it until the new one has started once ([markStarted]), so a new version that
 * doesn't start can go back ([rollBack]). [remove] deletes the files, the shard's preferences and the pinned key.
 *
 * By default, shards install turned off. [state] is written with `commit()`, so a crash a moment later still finds what was
 * decided. One call at a time: the device's thread and the Shards pages' share it.
 */
class ShardStore(
    /** The shards' folder, in app-private storage. */
    private val root: File,
    /** What the store records: installed ids, versions, pinned keys, on or off. */
    private val state: SharedPreferences,
    /** What this panel offers a shard: its SDK and Android versions and its process's ABI. */
    private val panel: ShardPanel,
    /**
     * Deletes shard [id]'s own preferences and secrets files ([ShardContext.prefs], [ShardContext.secrets]), on [remove]
     * and before a first install. Returns whether they're gone.
     */
    private val deletePrefs: (id: String) -> Boolean,
    /** Whether shard [id]'s code is loaded in this process (its class loader exists): then it's removed only at a start. */
    private val isLoaded: (id: String) -> Boolean = { false },
) {
    /**
     * Shard [id] is waiting to be removed ([removeAtNextStart]) and its code is still loaded: it can't be installed again
     * until the app restarts and the removal is done.
     */
    class RemovalPending(val id: String) : IOException("$id is still being removed: restart the app first")

    /** One installed shard: its [manifest] and the [dir] its current version is extracted in. */
    class Installed(val manifest: ShardManifest, val dir: File, val enabled: Boolean, val publisher: ShardKey)

    /** Called when a shard was installed, updated or removed, under the store's lock: take the answer elsewhere. */
    @Volatile var onChanged: () -> Unit = {}

    /** The ids of the installed shards. Reads [state] only. */
    @Synchronized fun ids(): Set<String> = allIds().filterTo(sortedSetOf()) { !state.getBoolean("$it.$REMOVING", false) }

    /** Every id [state] lists, the ones waiting for [removing] among them. */
    private fun allIds(): Set<String> = state.getStringSet(INSTALLED, emptySet()).orEmpty().toSortedSet()

    /**
     * The shards a person removed while they ran ([removeAtNextStart]): gone from [ids], removed when the app starts
     * again, before any shard loads ([ShardHost.panes]). Reads [state] only.
     */
    @Synchronized fun removing(): Set<String> = allIds().filterTo(sortedSetOf()) { state.getBoolean("$it.$REMOVING", false) }

    /**
     * Turns shard [id] off and marks it for removal when the app starts again: a running shard's files and preferences
     * aren't deleted under it. Returns whether that was saved.
     */
    @Synchronized fun removeAtNextStart(id: String): Boolean {
        if (id !in allIds()) return false
        return commitOrRestore(id) { it.putBoolean("$id.$ENABLED", false).putBoolean("$id.$REMOVING", true) }.also { if (it) onChanged() }
    }

    /** The ids of the shards turned on. Reads [state] only, so a panel with none on does nothing more at start. */
    @Synchronized fun enabledIds(): Set<String> = ids().filterTo(sortedSetOf()) { state.getBoolean("$it.$ENABLED", false) }

    /** Shard [id] as installed, or null. Reads its extracted manifest. */
    @Synchronized fun installed(id: String): Installed? {
        val folder = state.getString("$id.$CURRENT", null) ?: return null
        val key = state.getString("$id.$KEY", null)?.let(ShardKey::parse) ?: return null
        val dir = File(File(root, id), folder)
        val manifest = runCatching { ShardManifest.parse(File(dir, ShardPackage.MANIFEST).readText()) }.getOrNull() ?: return null
        return Installed(manifest, dir, state.getBoolean("$id.$ENABLED", false), key)
    }

    /**
     * A `.gwp` copied into the store's own folder and verified there ([stage]), waiting for someone to say yes on the
     * install screen; [install] extracts this same [file]. [current]: the version installed now, for an update.
     */
    class Staged internal constructor(
        internal val file: File,
        val pkg: ShardPackage,
        /** The copy's SHA-256, lowercase hex: what the Manage page's code is bound to. */
        val sha256: String,
        val current: Installed?,
    ) {
        val manifest: ShardManifest get() = pkg.manifest
        val publisher: ShardKey get() = pkg.publisher

        /** What it uses that the installed version doesn't: for an update, what the install screen asks about again. */
        val newUses: List<String> get() = current?.let { c -> manifest.uses.filter { it !in c.manifest.uses } } ?: manifest.uses
    }

    /**
     * Copies the `.gwp` in [source] into the store's own folder, at most [ShardPackage.MAX_ZIP] bytes, and verifies that
     * copy: its signatures, this [panel], the key the shard was first installed with, and, for an update, a newer
     * version. Nothing is installed: [install] does that from the same copy, or [discard] drops it. Throws
     * [ShardRefusal] for a package that can't install, or [IOException]; either way the copy is gone. The copy, which
     * can take minutes over a link, is made outside the store's lock, in a file of its own.
     */
    fun stage(source: InputStream): Staged {
        val incoming = File(root, INCOMING)
        synchronized(this) { mkdirsPrivate(incoming) }
        // Copies an install screen left behind, an app restart ago or more: nothing waits for them now.
        val stale = System.currentTimeMillis() - STALE_MS
        incoming.listFiles { f -> f.isFile && f.lastModified() < stale }.orEmpty().forEach { it.delete() }
        val copy = File(incoming, "${token()}.gwp")
        try {
            val sha = copyCapped(source, copy)
            // Opened first without a key: the id it names says which pinned key, if any, must match.
            val pkg = ShardPackage.open(copy)
            return Staged(copy, pkg, sha, synchronized(this) { check(pkg) })
        } catch (e: IOException) {
            copy.delete()
            throw e
        } catch (e: ShardRefusal) {
            copy.delete()
            throw e
        }
    }

    /** Drops [staged]'s copy, when nobody installs it. */
    @Synchronized fun discard(staged: Staged) {
        staged.file.delete()
    }

    /**
     * Whether [pkg] may install now: its key is the one pinned for its id, if any, it suits this [panel], and it's newer
     * than the installed version. Returns the installed version, or null. Throws [ShardRefusal].
     */
    private fun check(pkg: ShardPackage): Installed? {
        val id = pkg.manifest.id
        // A removal still waiting: finished first, so the new install never inherits the old one's data, or refused
        // while the old code is loaded.
        if (state.getBoolean("$id.$REMOVING", false)) {
            if (isLoaded(id)) throw RemovalPending(id)
            if (!remove(id)) throw IOException("cannot finish removing $id")
        }
        val pinned = state.getString("$id.$KEY", null)?.let(ShardKey::parse)
        if (pinned != null && pkg.publisher != pinned) {
            throw refusalError("signed by key ${pkg.publisher.fingerprint}, not ${pinned.fingerprint}, the key ${id} was installed with", ShardRefusal.Kind.WRONG_KEY)
        }
        pkg.installableOn(panel)?.let { throw it }
        val current = installed(id)
        if (current != null && ShardManifest.compareVersions(pkg.manifest.version, current.manifest.version) <= 0) {
            throw refusalError("${pkg.manifest.version} isn't newer than the installed ${current.manifest.version}", ShardRefusal.Kind.NOT_NEWER)
        }
        return current
    }

    /** Installs the `.gwp` in [source] at once: [stage], then [install]. The debug hook's way, and the tests'. */
    fun install(source: InputStream): Installed = install(stage(source))

    /**
     * Installs [staged], or updates the shard it is, from the copy [stage] verified: checked again first, since another
     * install may have come between. Only an explicit catalog install sets [enableNew]. Updates keep their state. [link]:
     * where it came from, to check for updates; null keeps the one the shard has. Returns the installed shard. Throws
     * [ShardRefusal] or [IOException]. The copy is gone after, either way.
     */
    @Synchronized fun install(staged: Staged, link: String? = null, enableNew: Boolean = false): Installed {
        val copy = staged.file
        try {
            if (!copy.isFile) throw IOException("the package's copy is gone")
            val pkg = staged.pkg
            val id = pkg.manifest.id
            // Checked first: it may finish a removal that was waiting, and with it the pinned key.
            check(pkg)
            val pinned = state.getString("$id.$KEY", null)?.let(ShardKey::parse)
            // A first install starts clean: no settings or secrets an earlier install, maybe under another key, left.
            if (pinned == null && !deletePrefs(id)) throw IOException("cannot clear what an earlier $id left")

            val shardDir = File(root, id).apply { mkdirsPrivate(this) }
            val folder = "${pkg.manifest.version}-${token()}"
            val part = File(shardDir, "$folder.part")
            part.deleteRecursively()
            pkg.extract(copy, part)
            // Android 14 refuses to load a dex file the app can write.
            part.listFiles { f -> f.name.endsWith(".dex") }.orEmpty().forEach { dex ->
                if (!dex.setWritable(false, false) || dex.canWrite()) throw IOException("cannot make ${dex.name} read-only")
            }
            val final = File(shardDir, folder)
            if (!part.renameTo(final)) { part.deleteRecursively(); throw IOException("cannot move ${id}'s files into place") }

            val previous = state.getString("$id.$CURRENT", null)
            val older = state.getString("$id.$PREVIOUS", null)
            val before = snapshot(id)
            val e = state.edit()
            e.putStringSet(INSTALLED, allIds() + id)
            e.remove("$id.$REMOVING")
            e.putString("$id.$CURRENT", folder)
            e.putBoolean("$id.$STARTED", false)
            if (previous != null && state.getBoolean("$id.$STARTED", false)) {
                // The version that ran stays until this one has started once.
                e.putString("$id.$PREVIOUS", previous)
            } else if (previous == null) {
                e.remove("$id.$PREVIOUS")
            }
            // A replacement from the pinned publisher keeps the switch even if the old manifest was unreadable.
            if (pinned == null) {
                e.putString("$id.$KEY", pkg.publisher.toString())
                e.putBoolean("$id.$ENABLED", enableNew)
            }
            if (link != null) e.putString("$id.$LINK", link)
            if (!e.commit()) {
                // SharedPreferences changed in memory even though the disk write failed: put it back before the new
                // files go, so the state never names a folder that's gone, and the version that ran stays the one kept.
                restore(id, before)
                final.deleteRecursively()
                throw IOException("cannot record ${id}'s install")
            }
            // What's no longer the current or kept version goes: a version that never started, an older kept one.
            val keep = setOfNotNull(folder, state.getString("$id.$PREVIOUS", null))
            if (older != null && older !in keep) File(shardDir, older).deleteRecursively()
            if (previous != null && previous !in keep) File(shardDir, previous).deleteRecursively()
            return (installed(id) ?: throw IOException("$id's files are gone")).also { onChanged() }
        } finally {
            copy.delete()
        }
    }

    /** Where shard [id] was installed from, when that was a link: what its update checks fetch. */
    @Synchronized fun link(id: String): String? = state.getString("$id.$LINK", null)

    /** Shard [id]'s current version started: the version before it, kept for a [rollBack], goes. */
    @Synchronized fun markStarted(id: String) {
        if (state.getBoolean("$id.$STARTED", false)) return
        val before = snapshot(id)
        val previous = state.getString("$id.$PREVIOUS", null)
        if (!state.edit().putBoolean("$id.$STARTED", true).remove("$id.$PREVIOUS").commit()) {
            // Not recorded: the kept version stays, on disk and in the state, for the next try.
            restore(id, before)
            return
        }
        if (previous != null) File(File(root, id), previous).deleteRecursively()
    }

    /**
     * Shard [id]'s current version never started: back to the one before it, if one is kept. Returns whether it went
     * back. The failed version's files go.
     */
    @Synchronized fun rollBack(id: String): Boolean {
        if (state.getBoolean("$id.$STARTED", false)) return false
        val previous = state.getString("$id.$PREVIOUS", null) ?: return false
        val failed = state.getString("$id.$CURRENT", null)
        val before = snapshot(id)
        if (!state.edit().putString("$id.$CURRENT", previous).putBoolean("$id.$STARTED", true).remove("$id.$PREVIOUS").commit()) {
            restore(id, before)
            return false
        }
        if (failed != null) File(File(root, id), failed).deleteRecursively()
        return true
    }

    /** Turns shard [id] on or off. A shard that isn't installed stays so. */
    @Synchronized fun setEnabled(id: String, on: Boolean): Boolean {
        if (id !in ids()) return false
        return commitOrRestore(id) { it.putBoolean("$id.$ENABLED", on) }
    }

    /**
     * Removes shard [id]: its files, its preferences and secrets, then its pinned key and everything [state] knows of it.
     * The state forgets the shard last, once nothing of it is left: when a file won't go, the shard stays listed, off and
     * marked for removal, so the next start tries again ([removing]) and no secrets file outlives the shard's record.
     * Returns whether it's all gone. Never called for a shard whose code is loaded ([isLoaded]).
     */
    @Synchronized fun remove(id: String): Boolean {
        val dir = File(root, id)
        val filesGone = dir.deleteRecursively() || !dir.exists()
        val prefsGone = deletePrefs(id)
        if (filesGone && prefsGone && commitOrRestore(id) { e ->
                e.putStringSet(INSTALLED, allIds() - id)
                for (k in listOf(CURRENT, PREVIOUS, STARTED, ENABLED, KEY, LINK, REMOVING)) e.remove("$id.$k")
                e
            }) return true.also { onChanged() }
        if (id in allIds()) commitOrRestore(id) { it.putBoolean("$id.$ENABLED", false).putBoolean("$id.$REMOVING", true) }.also { if (it) onChanged() }
        return false
    }

    /**
     * Commits [change] to [state], or puts back what [state] said of shard [id] before it: a failed `commit()` still
     * changed SharedPreferences in memory, and the next commit would write that out. Returns whether it was saved.
     */
    private fun commitOrRestore(id: String, change: (SharedPreferences.Editor) -> SharedPreferences.Editor): Boolean {
        val before = snapshot(id)
        if (change(state.edit()).commit()) return true
        restore(id, before)
        return false
    }

    /** What [state] says of shard [id] now, to put back if a commit fails. */
    private class Snapshot(val installed: Set<String>, val values: Map<String, Any?>)

    private fun snapshot(id: String) = Snapshot(allIds(), listOf(CURRENT, PREVIOUS, STARTED, ENABLED, KEY, LINK, REMOVING).associate { k -> "$id.$k" to state.all["$id.$k"] })

    /**
     * Puts [s] back. A failed `commit()` still changed SharedPreferences in memory, and the next commit would write
     * that out; this one writes back what was there.
     */
    private fun restore(id: String, s: Snapshot) {
        val e = state.edit().putStringSet(INSTALLED, s.installed)
        for ((k, v) in s.values) when (v) {
            null -> e.remove(k)
            is String -> e.putString(k, v)
            is Boolean -> e.putBoolean(k, v)
            else -> e.remove(k)
        }
        e.commit()
    }

    /** Copies [source] into [to], at most [ShardPackage.MAX_ZIP] bytes. Returns the copy's SHA-256, lowercase hex. */
    private fun copyCapped(source: InputStream, to: File): String {
        var total = 0L
        val md = java.security.MessageDigest.getInstance("SHA-256")
        to.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = source.read(buf)
                if (n < 0) break
                total += n
                if (total > ShardPackage.MAX_ZIP) throw refusalError("the package is larger than a shard may be", ShardRefusal.Kind.TOO_LARGE)
                md.update(buf, 0, n)
                out.write(buf, 0, n)
            }
            out.fd.sync()
        }
        to.setReadable(false, false); to.setReadable(true, true)
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun mkdirsPrivate(d: File) {
        if (!d.isDirectory && !d.mkdirs() && !d.isDirectory) throw IOException("cannot create ${d.name}")
        d.setReadable(false, false); d.setReadable(true, true)
        d.setWritable(false, false); d.setWritable(true, true)
        d.setExecutable(false, false); d.setExecutable(true, true)
    }

    private fun token(): String = ByteArray(6).also(random::nextBytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    companion object {
        /** A refusal, message first: the store's reasons are exception text, not UI (the i18n ratchet reads them so). */
        private fun refusalError(message: String, kind: ShardRefusal.Kind) = ShardRefusal(kind, message)

        private val random = SecureRandom()
        private const val INCOMING = ".incoming"
        private const val INSTALLED = "installed"
        private const val CURRENT = "current"
        private const val PREVIOUS = "previous"
        private const val STARTED = "started"
        private const val ENABLED = "enabled"
        private const val KEY = "key"
        private const val LINK = "link"
        private const val REMOVING = "removing"

        /** How old a copy in [INCOMING] may be before [stage] drops it: well past an install screen's wait. */
        private const val STALE_MS = 60 * 60 * 1000L
    }
}
