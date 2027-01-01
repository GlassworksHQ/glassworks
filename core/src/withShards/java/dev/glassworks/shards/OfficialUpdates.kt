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
import java.util.Collections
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
 *   A version this panel can't take is remembered too, until its shard SDK or Android version changes.
 * - **Installing** from Home Assistant needs nobody at the panel, as the app's update doesn't. A version that uses more
 *   than the installed one is shown there, and installs only from the Shards page.
 *
 * Shards with another key are never looked at. Nothing here runs at start but reading the installed manifests.
 */
class OfficialUpdates(
    /** The app's own, read once a shard is installed. */
    shipped: () -> OfficialCatalog,
    private val store: ShardStore,
    private val links: ShardLinks,
    makeInstaller: () -> CatalogInstaller,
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
    /** Called when the app's release list is refreshed, to refresh the hosted shard catalog alongside it. */
    private val onListed: () -> Unit = {},
    /** Current catalog for interactive/background reads (e.g. merged with hosted catalog); defaults to [shipped]. */
    private val liveCatalog: () -> OfficialCatalog = shipped,
) {
    private val shippedCatalog by lazy(shipped)
    private val installer by lazy(makeInstaller)
    private val prefs by lazy(openPrefs)
    private val verifying = AtomicBoolean(false)
    @Volatile private var link: PanelExtensions.UpdatesLink? = null
    @Volatile private var releases: List<GithubRelease> = emptyList()

    /** Why the last install of a shard didn't work, while [version] is still the installed one. */
    private class Message(val version: String, val text: String)
    private val messages = ConcurrentHashMap<String, Message>()
    private val installing: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    /** Each shard's name and state for Home Assistant, made on a change: entities are read far more often. */
    @Volatile private var shown: Map<String, UpdateStateData> = emptyMap()

    /** For the device that starts now. An older one's [PanelExtensions.Updates.stop] leaves a newer one connected. */
    fun connect(to: PanelExtensions.UpdatesLink): PanelExtensions.Updates {
        store.onChanged = { runCatching { background(::refresh) }.onFailure { EspHomeLog.w("The shards' states weren't refreshed: $it") } }
        synchronized(this) {
            // Boot path stays strictly on shipped + already-verified offers, and reads nothing if no official shard is installed.
            shown = states { shippedCatalog }
            link = to
        }
        return object : PanelExtensions.Updates {
            override fun entities() = this@OfficialUpdates.entities()
            override fun listed(releases: List<GithubRelease>) = this@OfficialUpdates.listed(releases)
            override fun stop() = synchronized(this@OfficialUpdates) { if (link === to) link = null }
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
        runCatching(onListed).onFailure { EspHomeLog.w("The hosted shard catalog refresh failed: $it") }
        refresh()
        val ids = installedOfficial().map { it.manifest.id }
        if (ids.isEmpty() || !verifying.compareAndSet(false, true)) return
        runCatching {
            background {
                // Whatever a package or a server does, a check never takes the app down with its thread.
                for (id in ids) runCatching { look(id) }.onFailure { EspHomeLog.w("Shard $id's update check failed: $it") }
                verifying.set(false)
                refresh()
            }
        }.onFailure {
            // No thread for it: the next check tries again.
            verifying.set(false)
            EspHomeLog.w("The shards' update check didn't start: $it")
        }
    }

    /** The app's catalog, with each installed shard's newer verified version in place of its entry. */
    fun merged(): OfficialCatalog {
        val current = liveCatalog()
        val listed = current.entries.map { e -> newest(e.id, current) ?: e }
        // One that came after this app, installed from its link: only what was found since can update it.
        return OfficialCatalog(listed + installedOfficial().filter { current.entry(it.manifest.id) == null }.mapNotNull { found(it.manifest.id) })
    }

    private fun installedOfficial() = store.ids().mapNotNull(store::installed).filter { official(it.publisher) }

    /** The newest version of installed shard [id] known here, from [current] or verified since. */
    private fun newest(id: String, current: OfficialCatalog = liveCatalog()): OfficialCatalog.Entry? {
        if (id !in store.ids()) return null
        return listOfNotNull(current.entry(id)?.takeIf { it.gwp != null && CatalogPage.cantRun(it, panel, has) == null }, found(id)).reduceOrNull { a, b -> if (newer(b.version, a.version)) b else a }
    }

    /** What [installed] can be updated to on this panel, or null. */
    private fun updateOf(installed: ShardStore.Installed, current: OfficialCatalog = liveCatalog()): OfficialCatalog.Entry? = newest(installed.manifest.id, current)?.takeIf {
        newer(it.version, installed.manifest.version) && it.key == installed.publisher.fingerprint && CatalogPage.cantRun(it, panel, has) == null
    }

    private fun newUses(e: OfficialCatalog.Entry, installed: ShardStore.Installed) = e.uses - installed.manifest.uses.toSet()

    // ------------------------------------------------------------------ finding and verifying

    /** Verifies shard [id]'s newest release this panel can take, unless that's known already. */
    private fun look(id: String) {
        if (id !in store.ids()) return
        val installed = store.installed(id) ?: return
        val copies = releases.mapNotNull { copy(it, id) }.toMap()
        val versions = copies.keys.sortedWith { a, b -> ShardManifest.compareVersions(b, a) }
        // A verified release that's gone from the list, while an older one is still there, was withdrawn.
        found(id)?.let { f -> if (versions.isNotEmpty() && newer(f.version, versions.first())) forget(id) }
        val known = listOfNotNull(installed.manifest.version, newest(id)?.version).reduce { a, b -> if (newer(b, a)) b else a }
        fun key(v: String) = "$v#${copies[v]}$PANEL_SEPARATOR$panelKey"
        val refused = refused(id)
        for (v in versions.filter { newer(it, known) && key(it) !in refused }.take(MAX_TRIES)) {
            try {
                val offer = verify(id, v)
                if (CatalogPage.cantRun(offer, panel, has) != null) throw refusal("it needs hardware this panel doesn't have")
                if (!keep(installed) { save(offer) }) return
                EspHomeLog.i("Shard $id $v can be installed; $known is known here")
                return
            } catch (e: ShardRefusal) {
                // Someone updated it to this one meanwhile.
                if (e.kind == ShardRefusal.Kind.NOT_NEWER) return
                EspHomeLog.w("Shard $id $v isn't for this panel: ${e.message}")
                if (!keep(installed) { prefs.edit().putStringSet("$id.$REFUSED", refused(id) + key(v)).apply() }) return
            } catch (e: IOException) {
                EspHomeLog.w("Shard $id $v couldn't be checked: ${e.message}")
                return
            }
        }
    }

    /**
     * The version of [id] that [r] publishes, with GitHub's digest of its package (a file put right later is another copy),
     * or null: drafts, betas and releases without its package don't count.
     */
    private fun copy(r: GithubRelease, id: String): Pair<String, String>? {
        val v = r.tag.removePrefix(OfficialCatalog.tag(id, "")).takeIf { it != r.tag && SEMVER.matches(it) } ?: return null
        val name = "$id-$v.gwp"
        if (r.draft || r.prerelease) return null
        val asset = r.assets.firstOrNull { it.name == name && Releases.isReleaseDownload(it.url, r.tag, name) } ?: return null
        return v to asset.digest?.let(Releases::hex).orEmpty()
    }

    /** Downloads [id] [version], checks it as an install would, and drops it: what the catalog would say of it. */
    private fun verify(id: String, version: String): OfficialCatalog.Entry {
        if (freeSpace() < ShardPackage.MAX_ZIP + SPACE_MARGIN) throw IOException("not enough free space for a package")
        val url = OfficialCatalog.url(id, version)
        val staged = links.fetch(url, null, null).use { store.stage(it.body ?: throw IOException("nothing to fetch")) }
        try {
            val m = staged.manifest
            if (m.id != id || m.version != version) throw refusal("the release has ${m.id} ${m.version}")
            if (staged.current == null) throw IOException("it was removed meanwhile")
            if (!official(staged.publisher)) throw refusal("it isn't signed by Glassworks")
            val size = staged.file.length()
            val listed = liveCatalog().entry(id)
            return OfficialCatalog.Entry(
                id, m.name, listed?.description ?: m.name, version, m.publisher, m.apiVersion, m.minSdk, m.abis, m.uses,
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
            OfficialCatalog.parse(
                text,
                official = { fp -> store.installed(id)?.publisher?.let { official(it) && it.fingerprint == fp } == true },
                allowRetired = true,
            ).entry(id)
        } catch (e: OfficialCatalog.Refused) {
            EspHomeLog.w("Shard $id's kept update left out: ${e.message}")
            null
        }
    }

    /**
     * Runs [write] unless the shard that was [checked] was removed meanwhile, or replaced by another author's: what's
     * kept would outlive a factory reset, or count against the wrong shard. Under the store's lock, so a removal comes
     * either before it or after. Returns whether it ran.
     */
    private fun keep(checked: ShardStore.Installed, write: () -> Unit): Boolean = synchronized(store) {
        val id = checked.manifest.id
        val same = id in store.ids() && store.installed(id)?.publisher?.fingerprint == checked.publisher.fingerprint
        if (same) write()
        same
    }

    private fun save(e: OfficialCatalog.Entry) {
        val gwp = e.gwp!!
        val o = JSONObject().put("id", e.id).put("name", e.name).put("description", e.description).put("version", e.version)
            .put("publisher", e.publisher).put("apiVersion", e.apiVersion).put("minSdk", e.minSdk)
            .put("abis", JSONArray(e.abis)).put("uses", JSONArray(e.uses)).put("requires", JSONArray(e.requires)).put("key", e.key)
            .put("license", e.license).put("source", e.source)
            .put("gwp", JSONObject().put("url", gwp.url).put("sha256", Releases.hex(gwp.sha256)).put("size", gwp.size))
        val text = JSONObject().put("format", OfficialCatalog.FORMAT).put("shards", JSONArray(listOf(o))).toString()
        prefs.edit().putString("${e.id}.$ENTRY", text).apply()
    }

    private fun forget(id: String) = prefs.edit().remove("$id.$ENTRY").remove("$id.$NOTES").apply()

    /** The kept release notes of [id], as the version they belong to and their text; null for none. */
    private fun notes(id: String): Pair<String, String>? =
        prefs.getString("$id.$NOTES", null)?.let { runCatching { JSONObject(it).run { getString("version") to getString("notes") } }.getOrNull() }

    /**
     * Keeps the notes of each offer in [now] whose release is listed: the list is gone after a restart, and the next
     * check can be a day away. They go once their version is installed or a newer one is offered.
     */
    private fun keepNotes(now: Map<String, UpdateStateData>) {
        for (i in installedOfficial()) {
            val id = i.manifest.id
            val s = now[id] ?: continue
            val kept = notes(id)
            val body = releases.firstOrNull { it.tag == OfficialCatalog.tag(id, s.latestVersion) }?.body?.take(MAX_NOTES)
            if (newer(s.latestVersion, s.currentVersion) && body != null) {
                if (kept != s.latestVersion to body) {
                    val text = JSONObject().put("version", s.latestVersion).put("notes", body).toString()
                    keep(i) { prefs.edit().putString("$id.$NOTES", text).apply() }
                }
            } else if (kept != null && (!newer(kept.first, s.currentVersion) || newer(s.latestVersion, kept.first))) {
                prefs.edit().remove("$id.$NOTES").apply()
            }
        }
    }

    /** Copies of [id] refused by this shard SDK on this Android; another one may take them. */
    private fun refused(id: String): Set<String> =
        prefs.getStringSet("$id.$REFUSED", null).orEmpty().filterTo(HashSet()) { it.endsWith(PANEL_SEPARATOR + panelKey) }

    private val panelKey = "${panel.apiVersion}/${panel.sdkInt}"

    // ------------------------------------------------------------------ Home Assistant

    private fun install(id: String) {
        val installed = store.installed(id) ?: return
        val e = updateOf(installed) ?: return EspHomeLog.i("Shard $id: nothing newer to install")
        val to = link ?: return
        when {
            newUses(e, installed).isNotEmpty() -> return EspHomeLog.i("Shard $id ${e.version} uses more than ${installed.manifest.version}: someone has to install it")
            to.busy() -> messages[id] = Message(installed.manifest.version, T("shards.update.appBusy"))
            !installing.add(id) -> return
            else -> {
                messages.remove(id)
                refresh()
                fun done(why: String?) {
                    installing.remove(id)
                    if (why != null) messages[id] = Message(installed.manifest.version, why)
                    refresh()
                }
                // An update of the app or the frame that began meanwhile restarts it itself.
                runCatching { installer.install(listOf(e), update = true, restart = { if (!to.busy()) to.restart() }, done = ::done) }
                    .onFailure { EspHomeLog.w("Shard $id ${e.version} didn't install: $it"); done(T("shards.add.failed")) }
                return
            }
        }
        refresh()
    }

    /** What Home Assistant sees changed: the states, or which shards there are. */
    private fun refresh() {
        val changed = synchronized(this) {
            messages.keys.retainAll(store.ids())
            val now = states()
            keepNotes(now)
            (now.mapValues { it.value.title } != shown.mapValues { it.value.title }).also { shown = now }
        }
        link?.let { if (changed) it.entitiesChanged() else it.publish() }
    }

    private fun states(current: () -> OfficialCatalog = liveCatalog): Map<String, UpdateStateData> {
        val installed = installedOfficial()
        if (installed.isEmpty()) return emptyMap()
        val snap = current()
        return installed.associate { i ->
            val m = i.manifest
            val e = updateOf(i, snap)
            val more = e?.let { newUses(it, i) }.orEmpty()
            val status = messages[m.id]?.takeIf { it.version == m.version }?.text ?: if (more.isEmpty()) "" else T("shards.update.moreAccess", "uses" to ShardLines.uses(more))
            val notes = e?.let { offer -> releases.firstOrNull { it.tag == offer.tag }?.body ?: notes(m.id)?.takeIf { it.first == offer.version }?.second }
            m.id to UpdateStateData(
                missingState = false,
                inProgress = m.id in installing,
                hasProgress = false,
                progress = 0f,
                currentVersion = m.version,
                // Home Assistant reads a missing latest version as an update.
                latestVersion = e?.version ?: m.version,
                title = m.name,
                releaseSummary = Releases.summary(notes.orEmpty(), status),
                releaseUrl = "https://github.com/" + Releases.REPO + "/releases/tag/" + OfficialCatalog.tag(m.id, e?.version ?: m.version),
            )
        }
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
        private const val NOTES = "notes"

        /** How much of a release's notes is kept: far more than the summary Home Assistant gets is made from. */
        private const val MAX_NOTES = 2048
        private const val PANEL_SEPARATOR = "@"
        private const val SPACE_MARGIN = 64L * 1024 * 1024
        private val SEMVER = Regex("^(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})$")

        private fun newer(a: String, b: String) = ShardManifest.compareVersions(a, b) > 0
    }
}
