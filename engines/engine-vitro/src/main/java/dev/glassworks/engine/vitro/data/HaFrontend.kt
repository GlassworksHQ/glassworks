/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.island.VitroIslandServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * HA's frontend UI strings, from the signed-in Home Assistant itself, the way HA's page loads them
 * (util/common-translation.ts `getTranslation`):
 *
 * 1. HA's `/` names the frontend build (`/frontend_latest/app.<hash>.js`), and that file holds `translationMetadata`:
 *    the languages the frontend has and each one's file hash.
 * 2. Load the core file `/static/translations/<lang>-<hash>.json` and advertised fragments such as Lovelace at
 *    `/static/translations/lovelace/<lang>-<hash>.json` (a language the frontend lacks is English's, as there). The
 *    frontend's build already fills a language's missing keys with English.
 * 3. Of the `config` fragment (`/static/translations/config/<lang>-<hash>.json`), which HA's page loads for its config
 *    panels and the History panel's filters, keep only the words Vitro draws ([KEPT_CONFIG_KEYS]).
 *
 * 4. The History and Activity panels use the advertised `history` and `logbook` fragments with the same language hash,
 *    and Home its `home` fragment for the welcome.
 *
 * These files are public (HA serves them before sign-in) and cached in [cacheDir] by those hashes, so a cache is per HA
 * frontend version and language, and a panel that can't reach HA starts from the last ones it read. [HaText] serves
 * the strings; [languages] is the frontend's list, for [HaLocale.findAvailableLanguage].
 */
object HaFrontend {
    /** Where fetched files are kept (the engine sets it to the app's cache); null keeps nothing. */
    @Volatile var cacheDir: File? = null

    /** HA's `translationMetadata.translations` names the languages and marks the ones that read right to left. */
    private class Languages(translations: JSONObject) {
        val tags = translations.keys().asSequence().toList()
        val rtl = tags.filterTo(mutableSetOf()) { translations.optJSONObject(it)?.optBoolean("isRTL") == true }
    }

    @Volatile private var knownLanguages: Languages? = null
    val languages: List<String> get() = knownLanguages?.tags.orEmpty()

    /** `computeRTL` uses the exact HA language. Until HA answers, use frontend 20261125.1's flags. */
    private val pinnedRtl = setOf("ar", "fa", "he", "ur")
    internal fun isRtl(language: String): Boolean = language in (knownLanguages?.rtl ?: pinnedRtl)

    /** Fetches one URL; replaced by tests. Null when it fails. */
    @Volatile var fetch: (String) -> ByteArray? = ::httpGet

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-frontend").apply { isDaemon = true } }

    /**
     * One lock for who owns the requests, what is installed, wanted and asked for last, and the install itself: a
     * new client claiming the requests can't come between an old one's check and its install.
     */
    private val lock = Any()

    /** Reconnects can replace a queued request in place, up to the moment the worker takes it under [lock]. */
    private class Read(
        val key: Pair<String, String>,
        var epoch: Long,
        var done: () -> Unit,
        var haVersion: String? = null,
        var firstScreenOnly: Boolean = false,
    ) {
        var started = false

        /** Who waits for this read, told whether Home Assistant gave all the words ([ensure]). Under [lock]. */
        val waiting = ArrayList<(Boolean) -> Unit>()
    }

    /** The (origin, language) last installed into [HaText], the outstanding read, and the key asked for last. */
    private var installed: Pair<String, String>? = null
    private var wanted: Read? = null
    private var latest: Pair<String, String>? = null

    /**
     * The client whose requests may install strings ([claim]): a retired client's download, finishing late, leaves
     * [HaText] alone.
     */
    private var owner: Any? = null

    /** Notified with verified start-page extra module URLs and the caller's read epoch, or null on failure/non-HA page. */
    private var extraModulesListener: ((List<String>?, Long) -> Unit)? = null

    /**
     * What [HaText] holds now as this object put it there: the strings' source ([Loaded.source] with its origin and
     * language) and the [HaText.version] the install left. The same source again is no change: nothing is installed and
     * nobody is told, so a reconnect that reads HA's unchanged files again draws nothing again.
     */
    private var applied: Pair<String, Long>? = null

    // Only the single read executor fills these maps. Keep one unfinished table in memory,
    // with each fragment separate so recovery order never changes which translation wins.
    private class PartialTable(val origin: String, val source: String) {
        val parts = mutableMapOf<String, Map<String, String>>()
    }

    @Volatile private var partial: PartialTable? = null

    /** Test hook: runs inside the install lock, after the ownership check and before the strings go in. */
    @Volatile internal var beforeInstall: (() -> Unit)? = null

    /**
     * [requester] is the client now, for HA at [origin]: only its requests install strings from here on. Strings
     * another HA served are dropped (the built-in words serve until this one's are read or found in the cache).
     */
    fun claim(requester: Any, origin: String, onExtraModules: ((List<String>?, Long) -> Unit)? = null) {
        synchronized(lock) {
            owner = requester
            extraModulesListener = onExtraModules
            if (installed?.first != origin) HaText.reset()
            installed = null
            wanted = null
            latest = null
        }
    }

    /** Drop the page and its bound module callback, keeping the installed words for a restart on the same HA. */
    internal fun release(requester: Any) {
        synchronized(lock) {
            if (owner === requester) clearOwner()
        }
    }

    private fun clearOwner() {
        owner = null
        extraModulesListener = null
        wanted = null
        latest = null
    }

    /**
     * One language's strings as read, with the frontend's metadata, before they are installed. [source] names what they
     * were read from (the frontend build and the language file's hash): the same source holds the same strings.
     */
    internal class Loaded(val meta: JSONObject, val strings: Map<String, String>, val complete: Boolean = true, val source: String? = null)

    /**
     * The strings for [language] from HA at [origin] (`http(s)://host:port`), fetched off the caller's thread;
     * [done] runs after they are installed. Asking again for what is installed or on its way does nothing, unless
     * [revalidate] requests a fresh index after a reconnect. Keep at most one follow-up for the same language
     * behind a slow read. The newest epoch supplies its callback and receives the start-page result.
     *
     * [settled], with [revalidate], runs once Home Assistant's files have been read for it, after the install: true when they were all there, false
     * when they couldn't be read (what [HaText] holds then is from before) or nobody asks for them any more. One read serves all
     * who wait on the same connection.
     */
    fun ensure(
        requester: Any,
        origin: String,
        language: String,
        revalidate: Boolean = false,
        readEpoch: Long = 0L,
        settled: ((Boolean) -> Unit)? = null,
        haVersion: String? = null,
        firstScreenOnly: Boolean = false,
        done: () -> Unit,
    ) {
        val key = origin to language
        synchronized(lock) {
            if (owner !== requester) return@synchronized
            latest = key
            val pending = wanted
            if (settled != null && pending != null && pending.key == key && pending.epoch == readEpoch &&
                (!pending.firstScreenOnly || firstScreenOnly)
            ) {
                pending.waiting += settled
                return
            }
            if (!revalidate && (installed == key || pending?.key == key)) return
            if (pending != null && pending.key == key && !pending.started) {
                // A reconnect replaces the queued read in place, with those who wait for it.
                if (readEpoch >= pending.epoch) {
                    pending.epoch = readEpoch
                    pending.done = done
                }
                if (!haVersion.isNullOrEmpty()) pending.haVersion = haVersion
                if (!firstScreenOnly) pending.firstScreenOnly = false
                settled?.let(pending.waiting::add)
                return
            }
            val mine = Read(key, readEpoch, done, haVersion = haVersion, firstScreenOnly = firstScreenOnly)
            settled?.let(mine.waiting::add)
            wanted = mine
            executor.execute {
                runCatching { run(mine, requester, origin, language) }.getOrDefault(false).let { ok -> mine.settle(ok) }
            }
            return
        }
        settled?.invoke(false)
    }

    private fun cachedModules(origin: String): List<String> =
        cached(currentFile(origin))?.optJSONArray(MODULES)?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()

    private fun currentFile(origin: String) = "current-" + key(origin) + ".json"
    private fun metaFile(app: String) = "meta-" + app + ".json"
    private fun stringsFile(prefix: String, lang: String, hash: String) = prefix + "-" + lang + "-" + hash + ".json"

    /**
     * True when the cache has all of [language]'s strings as [origin] served them with [haVersion], and the modules its start page
     * named then ([cachedModules]). Reads files.
     */
    fun cachedMatchesVersion(origin: String, language: String, haVersion: String?): Boolean {
        if (haVersion.isNullOrEmpty()) return false
        val cur = cached(currentFile(origin)) ?: return false
        if (cur.optString("ha_version", "") != haVersion || !cur.has(MODULES)) return false
        val app = cur.optString("app").takeIf { it.isNotEmpty() } ?: return false
        val meta = cached(metaFile(app)) ?: return false
        val (lang, hash) = fileOf(meta, language) ?: return false
        return cacheDir?.let { File(it, stringsFile(STRINGS, lang, hash)) }?.isFile == true // whoever installs it reads it
    }

    /** Reads and installs [mine]'s words. True when Home Assistant gave them all. */
    private fun run(mine: Read, requester: Any, origin: String, language: String): Boolean {
        val ver: String?
        val firstOnly: Boolean
        synchronized(lock) {
            if (wanted !== mine) return false
            if (owner !== requester || latest != mine.key) {
                wanted = null
                return false
            }
            mine.started = true
            ver = mine.haVersion
            firstOnly = mine.firstScreenOnly
        }
        val fresh = runCatching { read(requester, origin, language, mine.epoch, ver, firstOnly) }.getOrNull()
        val r = fresh ?: runCatching { readCached(origin, language) }.getOrNull()
        synchronized(lock) { if (wanted === mine) wanted = null }
        if (r != null && install(requester, mine.key, r)) mine.done()
        // Words of a language nobody asks for any more weren't installed.
        return fresh?.complete == true && synchronized(lock) { owner === requester && latest == mine.key }
    }

    /** Once it's no longer [wanted], nobody joins it any more. */
    private fun Read.settle(ok: Boolean) = synchronized(lock) { waiting.toList().also { waiting.clear() } }.forEach { it(ok) }

    /**
     * The cached strings for [language] from the last complete read at [origin], without the network. It's the language wanted
     * from now on, as with [ensure]: a start asks in the device's first, then in the one the user's profile says. [missing] runs
     * when the cache doesn't have them.
     */
    fun ensureCached(requester: Any, origin: String, language: String, missing: () -> Unit = {}, done: () -> Unit) =
        fromCache(requester, origin to language) { installCached(requester, origin to language, missing, done) }

    /**
     * [ensureCached] if the cache is of the release [haVersion], and [same] hears that it is, with the modules the start page
     * named then: a sign-out takes the warm start's list and leaves these files. Else [missing]: Home Assistant was
     * updated since. Files are only looked at on this object's thread, so the main thread can ask as the page comes up.
     */
    fun ensureRelease(
        requester: Any, origin: String, language: String, haVersion: String, same: (modules: List<String>) -> Unit, missing: () -> Unit, done: () -> Unit,
    ) = fromCache(requester, origin to language) {
        if (!cachedMatchesVersion(origin, language, haVersion)) return@fromCache missing()
        same(cachedModules(origin))
        installCached(requester, origin to language, missing, done)
    }

    /** Runs [block] in turn, unless another language or client is wanted by then. */
    private fun fromCache(requester: Any, key: Pair<String, String>, block: () -> Unit) {
        synchronized(lock) {
            if (owner !== requester) return
            latest = key
        }
        executor.execute {
            if (synchronized(lock) { owner === requester && latest == key }) runCatching(block)
        }
    }

    private fun installCached(requester: Any, key: Pair<String, String>, missing: () -> Unit, done: () -> Unit) {
        if (synchronized(lock) { installed == key }) return
        val r = runCatching { readCached(key.first, key.second) }.getOrNull()
        if (r == null) missing() else if (install(requester, key, r)) done()
    }

    /**
     * Installs [r] into [HaText] if [requester] still owns the requests and [key] is still what it asked for last (a
     * language the user has left since isn't installed); true when it did.
     */
    private fun install(requester: Any, key: Pair<String, String>, r: Loaded): Boolean = synchronized(lock) {
        if (owner !== requester || latest != key) return false
        // Two partial reads with the same hash can have different missing fragments.
        val id = r.source?.let { "${key.first}|${key.second}|$it|${r.complete}" }
        val same = id != null && applied?.first == id && applied?.second == HaText.version
        installed = if (r.complete) key else null
        // What HaText already holds, from the same files: a start's cached strings and HA's own a moment later, or a
        // reconnect to an unchanged HA. Installing them again would only draw every card again.
        if (same && (r.complete || r.strings == HaText.installed())) return false
        beforeInstall?.invoke()
        apply(r.meta, key.second, r.strings)
        applied = id?.let { it to HaText.version }
        true
    }

    /**
     * Waits until every read asked for before this call has run, installs included (tests: one executor runs them in
     * order, so a no-op queued now runs after them). False when they didn't finish in [timeoutMs].
     */
    internal fun awaitIdle(timeoutMs: Long = 5_000): Boolean {
        val done = java.util.concurrent.CountDownLatch(1)
        executor.execute { done.countDown() }
        return done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /**
     * The frontend build (HA's `app.<hash>.js`) whose strings [HaText] holds as this object installed them, or null:
     * none installed, or [HaText] changed since. The device run waits for the build its HA serves (#2882,
     * FrontendStringsGate): a start installs the build this origin served last.
     */
    internal fun appliedApp(): String? = synchronized(lock) {
        // applied's id: origin|language|<app>/<lang>-<hash>[|older table]|complete
        applied?.takeIf { it.second == HaText.version }?.first?.split('|')?.getOrNull(2)?.substringBefore('/')
    }

    /** Test hook to let the next client install as soon as reset releases the lock. */
    @Volatile internal var afterResetUnlock: (() -> Unit)? = null

    /** Forgets what is installed (a new server, or tests). */
    fun reset() {
        maxCacheBytes = DEFAULT_MAX_CACHE_BYTES
        maxCacheFiles = DEFAULT_MAX_CACHE_FILES
        synchronized(lock) {
            installed = null
            clearOwner()
            applied = null
            partial = null
            knownLanguages = null
        }
        afterResetUnlock?.invoke()
    }

    /** Fetches and installs [language]'s strings from HA; false when HA's files can't be read. Blocking (tests). */
    internal fun load(origin: String, language: String): Boolean =
        read(null, origin, language, 0L)?.also { apply(it.meta, language, it.strings) } != null

    /** Installs [language]'s strings from the cache of the frontend [origin] served last; false without one (tests). */
    internal fun loadCached(origin: String, language: String): Boolean =
        readCached(origin, language)?.also { apply(it.meta, language, it.strings) } != null

    private fun notifyExtraModules(requester: Any?, urls: List<String>?, readEpoch: Long) {
        if (requester == null) return
        val onExtra = synchronized(lock) { if (owner === requester) extraModulesListener else null }
        if (onExtra != null) runCatching { onExtra(urls, readEpoch) }
    }

    /** Reads [language]'s strings from HA (the cache standing in for files it has); null when HA can't be read. */
    private fun read(
        requester: Any?,
        origin: String,
        language: String,
        readEpoch: Long,
        haVersion: String? = null,
        firstScreenOnly: Boolean = false,
    ): Loaded? {
        val index = fetch("$origin/")?.toString(Charsets.UTF_8)
        if (index == null) {
            notifyExtraModules(requester, null, readEpoch)
            return null
        }
        val app = HaStartPage.appHash(index)
        if (app == null) {
            // Not HA's start page (e.g. a reverse proxy's 200 login page): never wipe known modules or load its scripts.
            notifyExtraModules(requester, null, readEpoch)
            return null
        }
        val modules = HaStartPage.extraModules(index, origin)
        notifyExtraModules(requester, modules, readEpoch)
        val meta = cached("meta-$app.json") ?: run {
            val js = fetch("$origin/frontend_latest/app.$app.js")?.toString(Charsets.UTF_8) ?: return null
            val m = metadataOf(js) ?: return null
            store("meta-$app.json", m.toString())
            m
        }
        val source = sourceOf(app, meta, language) ?: return null
        val (strings, complete) = stringsFor(origin, meta, language, source, firstScreenOnly) ?: return null
        // Never point an offline restart at a build whose strings are still only in memory, or that the disk had no room for.
        val files = listOfNotNull(metaFile(app), fileOf(meta, language)?.let { (lang, hash) -> stringsFile(STRINGS, lang, hash) })
        if (complete && files.all { File(cacheDir, it).isFile }) {
            val rec = JSONObject().put("app", app).put(MODULES, JSONArray(modules))
            if (!haVersion.isNullOrEmpty()) rec.put("ha_version", haVersion)
            if (store(currentFile(origin), rec.toString())) pruneCache(keep = files.toSet() + currentFile(origin))
        }
        return Loaded(meta, strings, complete, source)
    }

    /** The cached strings of the last complete frontend read from [origin]; null when there are none. */
    private fun readCached(origin: String, language: String): Loaded? {
        val app = cached("current-${key(origin)}.json")?.optString("app")?.takeIf { it.isNotEmpty() } ?: return null
        val meta = cached("meta-$app.json") ?: return null
        val (lang, hash) = fileOf(meta, language) ?: return null
        cached("$STRINGS-$lang-$hash.json")?.let(::flatMap)?.let { return Loaded(meta, it, source = sourceOf(app, meta, language)) }
        // Older tables still serve offline. Leave them incomplete so the next online read gets the new words.
        for (prefix in OLDER_STRINGS) {
            val old = cached("$prefix-$lang-$hash.json")?.let(::flatMap) ?: continue
            return Loaded(meta, old, complete = false, source = sourceOf(app, meta, language)?.let { "$it|$prefix" })
        }
        return null
    }

    /** Where [language]'s strings come from in frontend build [app]: the build and the language file it names. */
    private fun sourceOf(app: String, meta: JSONObject, language: String): String? =
        fileOf(meta, language)?.let { (lang, hash) -> "$app/$lang-$hash" }

    private fun apply(meta: JSONObject, language: String, strings: Map<String, String>) = synchronized(lock) {
        knownLanguages = meta.optJSONObject("translations")?.let(::Languages)
        HaText.install(language, strings)
        HaLocale.languagesKnown()
    }

    /** The language whose files HA's page loads for [language] (English for one it lacks) and their hash. */
    private fun fileOf(meta: JSONObject, language: String): Pair<String, String>? {
        val t = meta.optJSONObject("translations") ?: return null
        val lang = if (t.has(language)) language else "en"
        val hash = t.optJSONObject(lang)?.optString("hash")?.takeIf { it.isNotEmpty() } ?: return null
        return lang to hash
    }

    /** [language]'s strings, and whether all the requested fragments arrived. */
    private fun stringsFor(
        origin: String,
        meta: JSONObject,
        language: String,
        source: String,
        firstScreenOnly: Boolean = false,
    ): Pair<Map<String, String>, Boolean>? {
        val (lang, hash) = fileOf(meta, language) ?: return null
        val file = "$lang-$hash.json"
        cached("$STRINGS-$file")?.let {
            partial = null
            return flatMap(it) to true
        }
        val table = partial?.takeIf { it.origin == origin && it.source == source }
            ?: PartialTable(origin, source).also { partial = it }
        fun part(name: String): Map<String, String>? {
            table.parts[name]?.let { return it }
            val path = if (name.isEmpty()) file else "$name/$file"
            val bytes = fetch("$origin/static/translations/$path") ?: return null
            val tree = runCatching { JSONObject(bytes.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
            val flat = JSONObject()
            flatten("", tree, flat)
            val words = if (name == "config") {
                KEPT_CONFIG_KEYS.filter { flat.has(it) }.associateWith { flat.getString(it) }
            } else flatMap(flat)
            table.parts[name] = words
            return words
        }
        val out = part("")?.toMutableMap() ?: return null
        val advertised = meta.getJSONArray("fragments")
        var complete = true
        for (name in FRAGMENTS) {
            if ((0 until advertised.length()).none { advertised.optString(it) == name }) continue
            if (firstScreenOnly && name !in FIRST_SCREEN_FRAGMENTS) {
                complete = false
                continue
            }
            val fragment = part(name)
            if (fragment == null) {
                complete = false
                continue
            }
            // translations-mixin.ts _updateResources merges each fragment over existing words.
            out.putAll(fragment)
        }
        if (complete) {
            // The older tables of these words served offline until now.
            if (store("$STRINGS-$file", JSONObject(out).toString())) {
                OLDER_STRINGS.forEach { File(cacheDir, "$it-$file").delete() }
                pruneCache(keep = setOf("$STRINGS-$file", "meta-${source.substringBefore('/')}.json"))
            }
            partial = null
        }
        return out to complete
    }

    /** `translationMetadata` out of the frontend's app bundle: `JSON.parse('{"fragments":[…],"translations":{…}}')`. */
    internal fun metadataOf(js: String): JSONObject? {
        val start = js.indexOf("{\"fragments\":")
        if (start < 0) return null
        val end = js.indexOf("}')", start)
        if (end < 0) return null
        // The JSON sits in a single-quoted JavaScript string: undo its escapes.
        val raw = js.substring(start, end + 1).replace("\\'", "'").replace("\\\\", "\\")
        return runCatching { JSONObject(raw) }.getOrNull()?.takeIf { it.has("translations") }
    }

    private fun flatten(prefix: String, o: JSONObject, out: JSONObject) {
        for (k in o.keys()) {
            when (val v = o.get(k)) {
                is JSONObject -> flatten("$prefix$k.", v, out)
                is String -> out.put("$prefix$k", v)
            }
        }
    }

    private fun flatMap(o: JSONObject): Map<String, String> =
        HashMap<String, String>(o.length() * 2).apply { for (k in o.keys()) put(k, o.optString(k)) }

    private fun key(origin: String): String = Integer.toHexString(origin.hashCode())

    private fun cached(name: String): JSONObject? {
        val f = cacheDir?.let { File(it, name) }?.takeIf { it.isFile } ?: return null
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    private fun store(name: String, text: String): Boolean {
        val dir = cacheDir ?: return false
        return runCatching {
            dir.mkdirs()
            val tmp = File(dir, "$name.tmp")
            tmp.writeText(text)
            tmp.renameTo(File(dir, name))
        }.getOrDefault(false)
    }

    /**
     * Bounds [cacheDir] to [maxCacheFiles] and [maxCacheBytes], deleting oldest unreferenced files first.
     * Never deletes files needed by any running version (`current-*.json`, its `meta-*.json`, any language's
     * strings table referenced by that metadata, or [keep]).
     */
    private fun pruneCache(keep: Set<String> = emptySet()) {
        val dir = cacheDir ?: return
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        var totalBytes = files.sumOf { it.length() }
        var count = files.size
        if (count <= maxCacheFiles && totalBytes <= maxCacheBytes) return
        val protected = HashSet<String>(keep)
        val activeApps = HashSet<String>()
        for (f in files) {
            if (f.name.startsWith("current-") && f.name.endsWith(".json")) {
                protected += f.name
                cached(f.name)?.optString("app")?.takeIf { it.isNotEmpty() }?.let { app ->
                    activeApps += app
                    protected += "meta-$app.json"
                }
            }
        }
        appliedApp()?.let { app ->
            activeApps += app
            protected += "meta-$app.json"
        }
        for (app in activeApps) {
            val translations = cached("meta-$app.json")?.optJSONObject("translations") ?: continue
            for (lang in translations.keys()) {
                val hash = translations.optJSONObject(lang)?.optString("hash")?.takeIf { it.isNotEmpty() } ?: continue
                protected += "$STRINGS-$lang-$hash.json"
                // A language not read since an update of the app is served from these while offline.
                OLDER_STRINGS.forEach { protected += "$it-$lang-$hash.json" }
            }
        }
        val candidates = files.filter { it.name !in protected }.sortedWith(compareBy<File>({ it.lastModified() }, { it.name }))
        for (f in candidates) {
            if (count <= maxCacheFiles && totalBytes <= maxCacheBytes) break
            val len = f.length()
            if (f.delete()) {
                count--
                totalBytes -= len
            }
        }
    }

    internal const val DEFAULT_MAX_CACHE_BYTES = 4L * 1024 * 1024
    internal const val DEFAULT_MAX_CACHE_FILES = 24
    @Volatile internal var maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES
    @Volatile internal var maxCacheFiles: Int = DEFAULT_MAX_CACHE_FILES

    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private val REDIRECTS = setOf(301, 302, 303, 307, 308)

    /** v4 adds the recorder panels, v5 the words to move an item up and down, v6 the Energy panel, v7 Home's welcome. */
    private const val STRINGS = "strings-v7"
    private const val MODULES = "extra_modules"
    private val OLDER_STRINGS = listOf("strings-v6", "strings-v5", "strings-v4", "strings-v3", "strings-v2", "strings")

    /** The host generator checks this same fragment order. */
    private val FRAGMENTS = listOf("lovelace", "config", "history", "logbook", "energy", "home")

    /** Fragments needed by dashboard cards on the first screen; panel-only fragments load after first paint. */
    private val FIRST_SCREEN_FRAGMENTS = setOf("lovelace")

    /** Only the Sources pane's words gate wide History and Activity. */
    val CONFIG_KEYS = listOf("ui.panel.config.integrations.caption")

    private val KEPT_CONFIG_KEYS = CONFIG_KEYS + listOf(
        "ui.panel.config.devices.unnamed_device",
        "ui.panel.config.devices.type.device",
        "ui.panel.config.devices.type.service",
        // The to-do card's reorder mode (TodoReorder).
        "ui.panel.config.automation.editor.move_up",
        "ui.panel.config.automation.editor.move_down",
        "ui.panel.config.areas.dialog.reorder_failed",
    )

    /**
     * Fetches [url] while staying strictly on its initial origin: cross-origin redirects are refused so a reverse
     * proxy or redirect to another host can never supply start-page scripts or frontend metadata.
     */
    internal fun httpGet(url: String): ByteArray? = runCatching {
        var target = URL(url)
        val expectedOrigin = VitroIslandServer.originKey(target) ?: return@runCatching null
        repeat(MAX_REDIRECTS + 1) {
            val conn = (target.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 15_000
                instanceFollowRedirects = false
            }
            try {
                val status = conn.responseCode
                if (status in REDIRECTS) {
                    val loc = conn.getHeaderField("location") ?: return@runCatching null
                    val next = URL(target, loc)
                    if (VitroIslandServer.originKey(next) != expectedOrigin) return@runCatching null
                    target = next
                    return@repeat
                }
                if (status !in 200..299) return@runCatching null
                if (VitroIslandServer.originKey(conn.url) != expectedOrigin) return@runCatching null
                return@runCatching conn.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_BYTES) return@runCatching null
                    }
                    out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        }
        null
    }.getOrNull()
}
