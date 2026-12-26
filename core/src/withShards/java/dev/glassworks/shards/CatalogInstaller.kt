/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.i18n.Catalog
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardRefusal
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

private val T = Catalog("shards")

/**
 * Installs an official shard from the catalog ([OfficialCatalog], #2483), for "Add a shard" on the panel and on Manage.
 * The panel downloads the entry's `.gwp` itself, as the app's own update does ([dev.glassworks.update.UpdateManager]):
 * over HTTPS from its GitHub release ([ShardLinks]), into a file of its own, refusing more bytes than the catalog says.
 * Only bytes whose size and SHA-256 are the catalog's go on to the store, which then checks them as it checks any
 * package ([ShardStore.stage]: the signature, the key the shard was first installed with, this panel, a newer
 * version) and installs them ([ShardStore.install]). Only a new install enables a shard.
 *
 * One install at a time, on [background]; [working] says which, for the page.
 */
class CatalogInstaller(
    private val store: ShardStore,
    private val links: ShardLinks,
    /** Where a download goes before it's checked: the app's cache. */
    private val downloads: File,
    /** The free bytes where the shards go. */
    private val freeSpace: () -> Long,
    /** Runs an install off the caller's thread. */
    private val background: (() -> Unit) -> Unit,
) {
    private val current = AtomicReference<String?>(null)

    /** The id of the shard installing now, or null. */
    val working: String? get() = current.get()

    /** Reserve the installer for the whole selection. Only a settings action supplies [restart]. */
    fun install(entries: List<OfficialCatalog.Entry>, update: Boolean, restart: () -> Unit, done: (String?) -> Unit) {
        val first = entries.firstOrNull() ?: return done(null)
        if (!current.compareAndSet(null, first.id)) return done(T("shards.add.busy"))
        runCatching {
            background {
                val why = try {
                    entries.firstNotNullOfOrNull { entry ->
                        current.set(entry.id)
                        run(entry, update, restart)
                    }
                } finally {
                    current.set(null)
                }
                done(why)
            }
        }.onFailure {
            // Also when the system has no thread left, which is an Error.
            current.set(null)
            throw it
        }
    }

    /** The install itself: null when it installed, else why not. */
    @Suppress("TooGenericExceptionCaught") // the boundary of a background install: whatever fails, the page hears why
    private fun run(entry: OfficialCatalog.Entry, update: Boolean, restart: () -> Unit): String? {
        val file = File(downloads, "catalog-" + entry.id + ".gwp.part")
        try {
            val gwp = entry.gwp ?: return T("shards.add.notReleased")
            if (entry.id in store.removing()) return T("shards.add.restartFirst")
            if (freeSpace() < gwp.size * 2 + SPACE_MARGIN) return T("shards.add.space")
            if (!downloads.isDirectory && !downloads.mkdirs()) throw IOException("cannot make ${downloads.path}")
            download(gwp, file)?.let { return it }
            val staged = try {
                file.inputStream().use { store.stage(it) }
            } catch (e: ShardRefusal) {
                EspHomeLog.w("Catalog shard ${entry.id} refused: ${e.message}")
                return refusal(e)
            }
            val m = staged.manifest
            // Its own bytes, checked above: so the catalog itself says something else. Never installed.
            if (m.id != entry.id || ShardManifest.compareVersions(m.version, entry.version) != 0 ||
                staged.publisher.fingerprint != entry.key || m.uses.toSet() != entry.uses.toSet()
            ) {
                store.discard(staged)
                EspHomeLog.w("Catalog shard ${entry.id} ${entry.version} is ${m.id} ${m.version}: not installed")
                return T("shards.add.mismatch")
            }
            val installed = synchronized(store) {
                if (entry.id in store.removing()) {
                    store.discard(staged)
                    return T("shards.add.restartFirst")
                }
                if ((entry.id in store.ids()) != update) {
                    store.discard(staged)
                    return T("shards.add.unavailable")
                }
                store.install(staged, enableNew = !update)
            }
            EspHomeLog.i("Installed catalog shard ${m.id} ${m.version}")
            if (installed.enabled) restart()
            return null
        } catch (e: ShardRefusal) {
            EspHomeLog.w("Catalog shard ${entry.id} refused: ${e.message}")
            return refusal(e)
        } catch (e: ShardStore.RemovalPending) {
            return T("shards.add.restartFirst")
        } catch (e: IOException) {
            EspHomeLog.w("Catalog shard ${entry.id} didn't install: ${e.message}")
            return T("shards.add.fetch")
        } catch (e: RuntimeException) {
            EspHomeLog.w("Catalog shard ${entry.id} didn't install: $e")
            return T("shards.add.failed")
        } finally {
            file.delete()
        }
    }

    /**
     * Fetches [gwp] into [file]: at most its size, and then its SHA-256 must be the catalog's. Null when it is, else why
     * not. Throws [IOException] when the download fails.
     */
    private fun download(gwp: OfficialCatalog.Gwp, file: File): String? {
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        links.fetch(gwp.url, null, null).use { f ->
            val body = f.body ?: throw IOException("nothing to fetch")
            file.outputStream().use { out ->
                val buf = ByteArray(BUFFER)
                while (true) {
                    val n = body.read(buf)
                    if (n < 0) break
                    total += n
                    // More than the catalog's size is already wrong: stop reading there.
                    if (total > gwp.size) return T("shards.add.mismatch").also { EspHomeLog.w("Catalog download of ${gwp.url} is larger than ${gwp.size} bytes") }
                    md.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
        }
        if (total != gwp.size || !MessageDigest.isEqual(md.digest(), gwp.sha256)) {
            EspHomeLog.w("Catalog download of ${gwp.url} isn't the catalog's ($total bytes)")
            return T("shards.add.mismatch")
        }
        return null
    }

    private companion object {
        const val BUFFER = 64 * 1024

        /** Free space kept beyond the download and its staged copy, as Manage's installs keep. */
        const val SPACE_MARGIN = 64L * 1024 * 1024

        /** Why a package can't install, in the panel's words. */
        fun refusal(e: ShardRefusal): String = when (e.kind) {
            ShardRefusal.Kind.WRONG_KEY -> T("shards.add.otherKeyDetail")
            ShardRefusal.Kind.NOT_NEWER -> T("shards.add.notNewer")
            ShardRefusal.Kind.API_VERSION, ShardRefusal.Kind.APP_VERSION -> T("shards.add.newerApp")
            ShardRefusal.Kind.ANDROID_VERSION -> T("shards.add.newerAndroid")
            ShardRefusal.Kind.ABI -> T("shards.add.abi")
            else -> T("shards.add.mismatch")
        }
    }
}
