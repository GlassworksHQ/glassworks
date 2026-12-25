/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.PanelExtensions
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.esphome.UpdateEntity
import dev.glassworks.esphome.UpdateStateData
import dev.glassworks.i18n.Catalog
import dev.glassworks.shard.format.ShardKey
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardPanel
import dev.glassworks.shard.format.ShardRefusal
import dev.glassworks.update.GithubRelease
import dev.glassworks.update.Releases
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private val T = Catalog("shards")

/**
 * Updates of the installed shards Glassworks publishes, without waiting for an app release (#4415): an update entity in
 * Home Assistant for each, and the same offer on the Shards page ([merged]).
 *
 * - **Finding one** asks GitHub nothing new: the app's own update check reads the repo's releases, and shard releases
 *   (`shards/<id>/v<version>`) are among them ([listed]).
 * - **Checking it:** the list is only a hint. The package is downloaded once and verified as an install does
 *   ([ShardStore.stage]: signed, by the key the shard is pinned to, for this panel, newer), then dropped. What's kept is
 *   a catalog entry with that copy's SHA-256, so an install takes those bytes and no others ([CatalogInstaller]).
 *   A version this panel can't take is remembered too, until Glassworks or Android changes.
 * - **Installing** from Home Assistant needs nobody at the panel, as the app's update doesn't. A version that uses more
 *   than the installed one is shown there, and installs only from the Shards page.
 *
 * Shards with another key are never looked at. Nothing here runs at start but reading the installed manifests.
 */
class OfficialUpdates(
    private val catalog: OfficialCatalog,
    private val store: ShardStore,
    private val links: ShardLinks,
    private val installer: CatalogInstaller,
    private val panel: ShardPanel,
    /** Whether this panel has a piece of hardware a shard may need ([OfficialCatalog.REQUIRES]). */
    private val has: (String) -> Boolean,
    /** Where verified versions are kept, opened on first use. */
    openPrefs: () -> SharedPreferences,
    /** Runs downloads, and what follows a change of the store, off the caller's thread. */
    private val background: (() -> Unit) -> Unit,
    private val freeSpace: () -> Long,
    /** Whether a key is one of Glassworks' own ([OfficialShards]); a test passes its own. */
    private val official: (ShardKey) -> Boolean = OfficialShards::isOfficial,
) {
    private val prefs by lazy(openPrefs)
    private val verifying = AtomicBoolean(false)
    @Volatile private var link: PanelExtensions.UpdatesLink? = null
    @Volatile private var releases: List<GithubRelease> = emptyList()

    /** What each shard's card says beyond its versions: why the last install didn't work. */
    private val messages = ConcurrentHashMap<String, String>()
    private val installing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Each shard's name and state for Home Assistant, made on a change: entities are read far more often. */
    @Volatile private var shown: Map<String, UpdateStateData> = emptyMap()

    /** For the device that starts now. An older one's [PanelExtensions.Updates.stop] leaves a newer one connected. */
    fun connect(to: PanelExtensions.UpdatesLink): PanelExtensions.Updates {
        store.onChanged = { background(::refresh) }
        shown = states()
        link = to
        return object : PanelExtensions.Updates {
            override fun entities() = this@OfficialUpdates.entities()
            override fun listed(releases: List<GithubRelease>) = this@OfficialUpdates.listed(releases)
            override fun stop() { if (link === to) link = null }
        }
    }

    private fun entities(): List<ApiEntity> = shown.map { (id, s) ->
        UpdateEntity("update_shard_$id", "${s.title} update", "mdi:puzzle-outline", get = { shown[id] }, onCommand = { command ->
            when (command) {
                INSTALL -> install(id)
                else -> link?.check?.invoke()
            }
        })
    }

    /** The app's update check read the repo's releases: look for newer ones of the installed shards. Any thread. */
    fun listed(releases: List<GithubRelease>) {
        this.releases = releases
        messages.clear()
        refresh()
        val ids = installedOfficial().map { it.manifest.id }
        if (ids.isEmpty() || !verifying.compareAndSet(false, true)) return
        try {
            background {
                try {
                    ids.forEach(::look)
                } finally {
                    verifying.set(false)
                    refresh()
                }
            }
        } catch (e: RuntimeException) {
            verifying.set(false)
            throw e
        }
    }

    /** The app's catalog, with each installed shard's newer verified version in place of its entry. */
    fun merged(): OfficialCatalog = OfficialCatalog(catalog.entries.map { e -> newest(e.id) ?: e })

    private fun installedOfficial() = store.ids().mapNotNull(store::installed).filter { official(it.publisher) }

    /** The newest version of installed shard [id] known here, from the app's catalog or verified since. */
    private fun newest(id: String): OfficialCatalog.Entry? {
        if (id !in store.ids()) return null
        return listOfNotNull(catalog.entry(id)?.takeIf { it.gwp != null }, found(id)).reduceOrNull { a, b -> if (newer(b.version, a.version)) b else a }
    }

    /** What [installed] can be updated to on this panel, or null. */
    private fun updateOf(installed: ShardStore.Installed): OfficialCatalog.Entry? = newest(installed.manifest.id)?.takeIf {
        newer(it.version, installed.manifest.version) && it.key == installed.publisher.fingerprint && CatalogPage.cantRun(it, panel, has) == null
    }

    private fun newUses(e: OfficialCatalog.Entry, installed: ShardStore.Installed) = e.uses - installed.manifest.uses.toSet()

    // ------------------------------------------------------------------ finding and verifying

    /** Verifies shard [id]'s newest release this panel can take, unless that's known already. */
    private fun look(id: String) {
        val installed = store.installed(id) ?: return
        val versions = releases.mapNotNull { version(it, id) }.sortedWith { a, b -> ShardManifest.compareVersions(b, a) }
        // A verified release that's gone from the list, while an older one is still there, was withdrawn.
        found(id)?.let { f -> if (versions.isNotEmpty() && newer(f.version, versions.first())) forget(id) }
        val known = listOfNotNull(installed.manifest.version, newest(id)?.version).reduce { a, b -> if (newer(b, a)) b else a }
        for (v in versions.filter { newer(it, known) }.take(MAX_TRIES)) {
            if (refusedKey(v) in refused(id)) continue
            try {
                save(verify(id, v))
                EspHomeLog.i("Shard $id $v can be installed; $known is known here")
                return
            } catch (e: ShardRefusal) {
                EspHomeLog.w("Shard $id $v isn't for this panel: ${e.message}")
                prefs.edit().putStringSet("$id.$REFUSED", refused(id) + refusedKey(v)).apply()
            } catch (e: IOException) {
                EspHomeLog.w("Shard $id $v couldn't be checked: ${e.message}")
                return
            }
        }
    }

    /** The version of [id] that [r] publishes, or null: drafts, betas and releases without its package don't count. */
    private fun version(r: GithubRelease, id: String): String? {
        val v = r.tag.removePrefix("shards/$id/v").takeIf { it != r.tag && SEMVER.matches(it) } ?: return null
        val name = "$id-$v.gwp"
        return v.takeIf { !r.draft && !r.prerelease && r.assets.any { a -> a.name == name && Releases.isReleaseDownload(a.url, r.tag, name) } }
    }

    /** Downloads [id] [version], checks it as an install would, and drops it: what the catalog would say of it. */
    private fun verify(id: String, version: String): OfficialCatalog.Entry {
        if (freeSpace() < ShardPackage.MAX_ZIP + SPACE_MARGIN) throw IOException("not enough free space for a package")
        val url = OfficialCatalog.url(id, version)
        val staged = links.fetch(url, null, null).use { store.stage(it.body ?: throw IOException("nothing to fetch")) }
        try {
            val m = staged.manifest
            if (m.id != id || m.version != version) throw refusal("the release has ${m.id} ${m.version}")
            if (staged.current == null || !official(staged.publisher)) throw refusal("it isn't an update of Glassworks' own")
            val size = staged.file.length()
            val listed = catalog.entry(id)
            return OfficialCatalog.Entry(
                id, m.name, listed?.description ?: m.name, version, m.publisher, m.apiVersion, m.minApp, m.minSdk, m.abis, m.uses,
                listed?.requires.orEmpty().filter { it in m.uses }, staged.publisher.fingerprint, listed?.license ?: "MIT",
                listed?.source ?: "https://github.com/${Releases.REPO}",
                OfficialCatalog.Gwp(url, ByteArray(32) { i -> staged.sha256.substring(2 * i, 2 * i + 2).toInt(16).toByte() }, size),
            )
        } finally {
            store.discard(staged)
        }
    }

    private fun refusal(why: String) = ShardRefusal(ShardRefusal.Kind.MANIFEST, why)

    // ------------------------------------------------------------------ what's kept

    /** The version [look] verified for [id], read as strictly as the app's own catalog; null for none. */
    private fun found(id: String): OfficialCatalog.Entry? {
        val text = prefs.getString("$id.$ENTRY", null) ?: return null
        return try {
            OfficialCatalog.parse(text, official = { fp -> store.installed(id)?.publisher?.let { official(it) && it.fingerprint == fp } == true }).entry(id)
        } catch (e: OfficialCatalog.Refused) {
            EspHomeLog.w("Shard $id's kept update left out: ${e.message}")
            null
        }
    }

    private fun save(e: OfficialCatalog.Entry) {
        val gwp = e.gwp!!
        val o = JSONObject().put("id", e.id).put("name", e.name).put("description", e.description).put("version", e.version)
            .put("publisher", e.publisher).put("apiVersion", e.apiVersion).put("minApp", e.minApp).put("minSdk", e.minSdk)
            .put("abis", JSONArray(e.abis)).put("uses", JSONArray(e.uses)).put("requires", JSONArray(e.requires)).put("key", e.key)
            .put("license", e.license).put("source", e.source)
            .put("gwp", JSONObject().put("url", gwp.url).put("sha256", Releases.hex(gwp.sha256)).put("size", gwp.size))
        val text = JSONObject().put("format", OfficialCatalog.FORMAT).put("shards", JSONArray(listOf(o))).toString()
        prefs.edit().putString("${e.id}.$ENTRY", text).remove("${e.id}.$REFUSED").apply()
    }

    private fun forget(id: String) = prefs.edit().remove("$id.$ENTRY").apply()

    /** Versions of [id] refused by this Glassworks on this Android; another one may take them. */
    private fun refused(id: String): Set<String> =
        prefs.getStringSet("$id.$REFUSED", null).orEmpty().filterTo(HashSet()) { it.endsWith(PANEL_SEPARATOR + panelKey) }

    private val panelKey = "${panel.appVersion}/${panel.sdkInt}"
    private fun refusedKey(version: String) = version + PANEL_SEPARATOR + panelKey

    // ------------------------------------------------------------------ Home Assistant

    private fun install(id: String) {
        val installed = store.installed(id) ?: return
        val e = updateOf(installed) ?: return EspHomeLog.i("Shard $id: nothing newer to install")
        val to = link ?: return
        when {
            newUses(e, installed).isNotEmpty() -> return EspHomeLog.i("Shard $id ${e.version} uses more than ${installed.manifest.version}: someone has to install it")
            to.busy() -> messages[id] = T("shards.update.appBusy")
            !installing.add(id) -> return
            else -> {
                messages.remove(id)
                refresh()
                installer.install(listOf(e), update = true, restart = to.restart) { why ->
                    installing.remove(id)
                    if (why != null) messages[id] = why
                    refresh()
                }
                return
            }
        }
        refresh()
    }

    /** What Home Assistant sees changed: the states, or which shards there are. */
    private fun refresh() {
        val changed = synchronized(this) {
            val now = states()
            (now.mapValues { it.value.title } != shown.mapValues { it.value.title }).also { shown = now }
        }
        link?.let { if (changed) it.entitiesChanged() else it.publish() }
    }

    private fun states(): Map<String, UpdateStateData> = installedOfficial().associate { i ->
        val m = i.manifest
        val e = updateOf(i)
        val more = e?.let { newUses(it, i) }.orEmpty()
        val status = messages[m.id] ?: if (more.isEmpty()) "" else T("shards.update.moreAccess", "uses" to ShardLines.uses(more))
        val release = e?.let { offer -> releases.firstOrNull { it.tag == offer.tag } }
        m.id to UpdateStateData(
            missingState = false,
            inProgress = m.id in installing,
            hasProgress = false,
            progress = 0f,
            currentVersion = m.version,
            // Home Assistant reads a missing latest version as an update.
            latestVersion = e?.version ?: m.version,
            title = m.name,
            releaseSummary = Releases.summary(release?.body.orEmpty(), status),
            releaseUrl = "https://github.com/${Releases.REPO}/releases/tag/${OfficialCatalog.tag(m.id, e?.version ?: m.version)}",
        )
    }

    companion object {
        /** The preferences file of what was found. */
        const val PREFS = "glassworks_shard_offers"

        /** `UpdateCommand`: install. Anything else asks for a check. */
        private const val INSTALL = 1

        /** How many of a shard's releases one check downloads at most, the newest first, to find one this panel can take. */
        private const val MAX_TRIES = 3

        private const val ENTRY = "entry"
        private const val REFUSED = "refused"
        private const val PANEL_SEPARATOR = "@"
        private const val SPACE_MARGIN = 64L * 1024 * 1024
        private val SEMVER = Regex("^(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})$")

        private fun newer(a: String, b: String) = ShardManifest.compareVersions(a, b) > 0
    }
}
