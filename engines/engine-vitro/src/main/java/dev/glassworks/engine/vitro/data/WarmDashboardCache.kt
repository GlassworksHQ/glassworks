/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import android.util.Log
import dev.glassworks.web.HaPageData
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.HomeAccess
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * The warm start: what a restart of the panel draws before Home Assistant has answered. Kept on disk for each Home
 * Assistant and sign-in ([Key]), and written through on every live answer:
 *
 * - the themes (`frontend/get_themes`) with the Home Assistant version they came with, the user's theme and dark mode
 *   (the `theme` user-data key), and the Lovelace resources (`lovelace/resources`, with whether
 *   Bubble Card modules apply), and for Home's one-time welcome whether somebody dismissed it and the version the home
 *   was set up with, in one small file per [Key];
 * - each dashboard's config (`lovelace/config`) as Home Assistant sent it, or Home's finished layout under
 *   a key that also binds the current user, roles and release, in a file of its own, for the
 *   [MAX_DASHBOARDS] dashboards opened last and at most [MAX_DASHBOARD_BYTES] of them together.
 *
 * Nothing else is kept. No entity state (a wall panel must never draw a lock as locked from yesterday, and states are
 * the household's own data), no token, no user, no panels or admin flag (who may open a dashboard is always asked live,
 * [HaDashboardClient.mayOpen]) and no registries. A [Key] is a digest of the origin and the sign-in (the token's
 * issuer), so another account on the same Home Assistant never reads what this one cached, and the files name neither.
 *
 * Every write goes to a `.tmp` file first and is renamed over the old one, so a crash mid-write leaves the old file or
 * none. A file that doesn't read back whole (cut short, edited, of another key) is ignored and removed. All file work
 * runs on one background thread ([io]), in the order it was asked for; [load] answers there too. The factory reset
 * and sign-out remove the folder (`HaPageData.WARM_CACHE`).
 */
internal class WarmDashboardCache(
    private val dir: File,
    private val io: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-warm-cache").apply { isDaemon = true } },
    /** The time files are stamped with, for which dashboards were used last; tests move it themselves. */
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * A Home Assistant and a sign-in to it, as the digest the cache's files are named by, made in removal [epoch]
     * ([HaPageData.warmStartEpoch]): once a sign-out or reset removes the warm start, nothing more is written for it.
     */
    class Key private constructor(val digest: String, internal val epoch: Int) {
        override fun equals(other: Any?) = other is Key && other.digest == digest && other.epoch == epoch
        override fun hashCode() = 31 * digest.hashCode() + epoch
        override fun toString() = "Key(${digest.take(8)}…)"

        fun home(client: HaDashboardClient, account: HomeAccess): Key? {
            if (!account.matches(client.currentUser, client.connection)) return null
            return home(account.userId ?: return null, account.isAdmin ?: return null, account.isOwner ?: return null, client.haVersion)
        }

        /** Home's layout depends on the live user, their role and the HA release, even on the same sign-in. */
        fun home(user: String, admin: Boolean, owner: Boolean, version: String): Key? {
            if (epoch != HaPageData.warmStartEpoch || user.isBlank() || version.isBlank()) return null
            val scope = listOf("vitro-home", digest, admin, owner, version, user).joinToString("\u0000")
            return Key(sha256(scope).take(KEY_HEX), epoch)
        }

        companion object {
            /** The key for [origin] signed in as [signIn] (the token's issuer); null without a sign-in: nothing cached. */
            fun of(origin: String, signIn: String?): Key? {
                if (signIn.isNullOrEmpty()) return null
                return Key(sha256("vitro-warm\u0000${origin.trimEnd('/')}\u0000$signIn").take(KEY_HEX), HaPageData.warmStartEpoch)
            }
        }
    }

    /** What [load] found; a part that isn't cached, or didn't read back whole, is null. */
    class Bundle(
        val themes: ThemeCatalog?,
        val userTheme: ProfileTheme?,
        val resources: LovelaceResourceList?,
        /** The requested dashboard's config, parsed off the main thread. */
        val config: DashboardConfig?,
        val homeWelcome: JSONObject? = null,
    ) {
        val isEmpty: Boolean get() = themes == null && userTheme == null && resources == null && config == null && homeWelcome == null
    }

    /** Each server file's record as last read or written, by file name. [io] thread only. */
    private val servers = HashMap<String, JSONObject>()

    /** Each dashboard file's digest of its config as last read or written, by file name. [io] thread only. */
    private val dashboardDigests = HashMap<String, String>()

    private var tidied = false

    /** Reads what [key] has cached, and [path]'s config (null: the default dashboard), then calls [done] on [io]. */
    fun load(key: Key, path: String?, done: (Bundle) -> Unit) = onIo {
        val server = readServer(key)
        val themes = server?.optJSONObject("themes")?.let { t ->
            runCatching {
                ThemeCatalog.parse(t.optJSONObject("catalog"), t.optString("ha_version", "").ifEmpty { null })
                    .let { c ->
                        // Older versions stored a blank default_dark_theme as the literal text "null".
                        if (c.defaultDarkTheme == "null" && "null" !in c.themes) c.copy(defaultDarkTheme = null) else c
                    }
            }.getOrNull()
        }
        val userTheme = server?.optJSONObject("user_theme")?.let { u ->
            // Earlier cache files called the theme field "name".
            if (u.has("name") && !u.has("theme")) u.put("theme", u.opt("name"))
            ProfileTheme.parse(u)
        }
        val resources = server?.optJSONObject("resources")?.let { r ->
            val arr = r.optJSONArray("items") ?: return@let null
            val items = ArrayList<LovelaceResource>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                items += LovelaceResource(o.optString("url"), o.optString("type", "module"))
            }
            val extraArr = r.optJSONArray("extra_modules")
            val extra = if (extraArr == null) emptyList() else (0 until extraArr.length()).mapNotNull { i ->
                extraArr.optString(i, "").takeIf { it.isNotEmpty() }
            }
            LovelaceResourceList(items, r.optBoolean("bubble_modules", false), extra)
        }
        // Home needs the live user's key. Never use a legacy copy written under the sign-in alone.
        val config = if (path == HomeDashboardStrategy.PANEL) null else config(key, path)
        done(Bundle(themes, userTheme, resources, config, server?.optJSONObject("home_welcome")))
    }

    fun loadHome(key: Key, done: (DashboardConfig?) -> Unit) = onIo {
        done(if (key.epoch == HaPageData.warmStartEpoch) config(key, HomeDashboardStrategy.PANEL) else null)
    }

    private fun config(key: Key, path: String?): DashboardConfig? =
        readDashboard(key, path)?.let { text ->
            // Whole, but not a config Vitro reads (written by an older Vitro, or HA's text it can't parse): it goes.
            runCatching {
                val panel = path?.takeIf { it == HomeDashboardStrategy.PANEL || it in StrategyPanels.ALL }
                val parsed = LovelaceParser.parseDashboard(JSONObject(text), text.takeIf { path == HomeDashboardStrategy.PANEL })
                if (panel != null) parsed.copy(strategyPanel = panel) else parsed
            }.getOrNull()
                ?: run {
                    remove(dashboardFile(key, path))
                    null
                }
        }

    /** Write-through of `frontend/get_themes` as [catalog] parsed it, with the Home Assistant version it carries. */
    fun putThemes(key: Key, catalog: ThemeCatalog) = updateServer(key, "themes") {
        JSONObject().put("catalog", catalogJson(catalog)).put("ha_version", catalog.haVersion ?: "")
    }

    /** Write-through of the user's theme choice. */
    fun putUserTheme(key: Key, theme: ProfileTheme) = updateServer(key, "user_theme") { theme.json() }

    /** Write-through of what Home's welcome goes by ([dev.glassworks.engine.vitro.ui.HomeWelcome.homeSettings]). */
    fun putHomeWelcome(key: Key, known: JSONObject) = updateServer(key, "home_welcome") { known }

    /** Write-through of the Lovelace resources, and whether Bubble Card modules apply. */
    fun putResources(key: Key, resources: List<LovelaceResource>) = updateServer(key, "resources") {
        val items = JSONArray()
        resources.forEach { items.put(JSONObject().put("url", it.url).put("type", it.type)) }
        val extra = (resources as? LovelaceResourceList)?.extraModules.orEmpty()
        JSONObject()
            .put("items", items)
            .put("bubble_modules", (resources as? LovelaceResourceList)?.bubbleModules == true)
            .apply { if (extra.isNotEmpty()) put("extra_modules", JSONArray(extra)) }
    }

    /**
     * Write-through of [path]'s config, as Home Assistant sent it ([text]). The same config again only marks the
     * dashboard as used; one past [MAX_DASHBOARD_BYTES] on its own isn't kept.
     */
    fun putDashboard(key: Key, path: String?, text: String) = writing(key) {
        writeDashboard(key, path, text)
    }

    /** Never save the startup screen, recovery mode or an overview that still holds its strategy inputs. */
    fun putHome(key: Key, config: DashboardConfig) = writing(key) {
        val overview = config.views.firstOrNull()
        val text = config.sentText
        if (text == null || overview?.path != "overview" || overview.strategy || !safeAlerts(overview.raw)) {
            remove(dashboardFile(key, HomeDashboardStrategy.PANEL))
        } else {
            writeDashboard(key, HomeDashboardStrategy.PANEL, text)
        }
    }

    // Home copies the alert list verbatim. Only keep the fields HA declares in SecurityAlertEntityConfig.
    private fun safeAlerts(value: Any?): Boolean = when (value) {
        is JSONArray -> (0 until value.length()).all { safeAlerts(value.opt(it)) }
        is JSONObject -> value.keys().asSequence().all { name ->
            if (name != "alert_entities") return@all safeAlerts(value.opt(name))
            val alerts = value.optJSONArray(name) ?: return@all false
            (0 until alerts.length()).all { index ->
                val item = alerts.optJSONObject(index)
                item != null && (item.opt("entity") as? String)?.let(HaDashboardClient::isValidEntityId) == true &&
                    (item.isNull("severity") || item.opt("severity") == "alert" || item.opt("severity") == "warning") &&
                    item.keys().asSequence().all { it == "entity" || it == "severity" }
            }
        }
        else -> true
    }

    private fun writeDashboard(key: Key, path: String?, text: String) {
        val file = dashboardFile(key, path)
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_DASHBOARD_BYTES) {
            remove(file)
            return
        }
        val digest = sha256(bytes)
        if (dashboardDigests[file.name] == digest && file.exists()) {
            file.setLastModified(clock())
            return
        }
        val header = JSONObject().put("v", VERSION).put("key", key.digest).put("path", path ?: "").put("digest", digest)
        if (writeAtomically(file, header.toString().toByteArray(Charsets.UTF_8) + NEWLINE + bytes)) {
            dashboardDigests[file.name] = digest
            evictDashboards()
        }
    }

    /**
     * The panel Home Assistant's root opened last on [home] ([dev.glassworks.engine.vitro.RootPanel.name]), or null. Read
     * where it's asked, on the main thread: a page's first load can't start without it, and it's a few bytes.
     */
    fun root(home: String): String? = runCatching {
        rootFile(home).takeIf { it.length() in 1..MAX_ROOT_BYTES }?.readText(Charsets.UTF_8)
    }.getOrNull()?.takeIf { DefaultPanel.validPath(it) }

    /** Write-through of [root]. */
    fun putRoot(key: Key, home: String, path: String) = writing(key) {
        val file = rootFile(home)
        if (!DefaultPanel.validPath(path) || root(home) == path) return@writing
        if (writeAtomically(file, path.toByteArray(Charsets.UTF_8))) evict("r-", ".txt")
    }

    /** Forgets [path]'s config: HA refused it to this user, has none, or draws it from a strategy. */
    fun removeDashboard(key: Key, path: String?) = onIo { remove(dashboardFile(key, path)) }

    /** Runs [block] once every write asked for before it is done ([io]'s order). Tests. */
    fun flush(block: () -> Unit) = onIo { block() }

    /**
     * Runs a write for [key] on [io], under [HaPageData.warmStartLock], unless the warm start was removed since [key]
     * was made: then the write is dropped (it was for the sign-in that went).
     */
    private fun writing(key: Key, block: () -> Unit) = onIo {
        synchronized(HaPageData.warmStartLock) {
            if (key.epoch != HaPageData.warmStartEpoch) return@synchronized
            block()
        }
    }

    // ---- io thread ----

    private fun onIo(block: () -> Unit) {
        try {
            io.execute {
                try {
                    tidy()
                    block()
                } catch (e: Exception) {
                    // A full disk or a folder gone: the warm start is a cache, the live answers still come.
                    Log.w(TAG, "Warm start cache: ${e.javaClass.simpleName}")
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }

    /** Once per process: what a crash left mid-write goes. */
    private fun tidy() {
        if (tidied) return
        tidied = true
        dir.listFiles()?.filter { it.name.endsWith(TMP) }?.forEach { it.delete() }
    }

    private fun serverFile(key: Key) = File(dir, "s-${key.digest}.json")

    private fun dashboardFile(key: Key, path: String?) =
        File(dir, "d-${key.digest}-${sha256(path.orEmpty()).take(PATH_HEX)}.cfg")

    private fun rootFile(home: String) = File(dir, "r-" + sha256("vitro-root\u0000$home").take(KEY_HEX) + ".txt")

    private fun readServer(key: Key): JSONObject? {
        val file = serverFile(key)
        // Gone from disk (a sign-out or the factory reset took the folder): what was in memory goes too.
        if (!file.exists()) {
            servers.remove(file.name)
            return null
        }
        servers[file.name]?.let { return it }
        val record = file.takeIf { it.length() <= MAX_SERVER_BYTES }
            ?.let { runCatching { JSONObject(it.readText(Charsets.UTF_8)) }.getOrNull() }
            ?.takeIf { it.optInt("v") == VERSION && it.optString("key") == key.digest }
        if (record == null) {
            remove(file)
            return null
        }
        servers[file.name] = record
        return record
    }

    // JSONObject and JSONArray use identity equality. Resource order matters, object key order doesn't.
    private fun sameValue(a: Any?, b: Any?): Boolean = when {
        a is JSONObject && b is JSONObject -> a.length() == b.length() &&
            a.keys().asSequence().all { b.has(it) && sameValue(a.opt(it), b.opt(it)) }
        a is JSONArray && b is JSONArray -> a.length() == b.length() &&
            (0 until a.length()).all { sameValue(a.opt(it), b.opt(it)) }
        else -> a == b
    }

    private fun updateServer(key: Key, field: String, value: () -> JSONObject) = writing(key) {
        val file = serverFile(key)
        val before = readServer(key)
        val answer = value()
        if (sameValue(before?.opt(field), answer)) return@writing
        // Replace one whole field. Share the others and keep the old record for retries until the rename succeeds.
        val next = JSONObject()
        if (before == null) {
            next.put("v", VERSION).put("key", key.digest)
        } else {
            for (name in before.keys()) next.put(name, before.get(name))
        }
        next.put(field, answer)
        val bytes = next.toString().toByteArray(Charsets.UTF_8)
        // Themes past the cap (hundreds of them): this server starts cold rather than read that much first.
        if (bytes.size > MAX_SERVER_BYTES) {
            remove(file)
            return@writing
        }
        if (writeAtomically(file, bytes)) {
            servers[file.name] = next
            evict("s-", ".json")
        }
    }

    /** [path]'s config text, if its file reads back whole and is this [key]'s; the dashboard counts as used. */
    private fun readDashboard(key: Key, path: String?): String? {
        val file = dashboardFile(key, path)
        if (!file.exists()) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val cut = bytes.indexOf(NEWLINE_BYTE)
        val text = runCatching {
            if (cut < 0) return@runCatching null
            val header = JSONObject(String(bytes, 0, cut, Charsets.UTF_8))
            val body = bytes.copyOfRange(cut + 1, bytes.size)
            val digest = sha256(body)
            if (header.optInt("v") != VERSION || header.optString("key") != key.digest ||
                header.optString("path") != path.orEmpty() || header.optString("digest") != digest
            ) return@runCatching null
            dashboardDigests[file.name] = digest
            String(body, Charsets.UTF_8)
        }.getOrNull()
        if (text == null) {
            remove(file)
            return null
        }
        file.setLastModified(clock())
        return text
    }

    /** Writes [bytes] to a `.tmp` beside [file] and renames it over [file]. */
    private fun writeAtomically(file: File, bytes: ByteArray): Boolean {
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val tmp = File(dir, file.name + TMP)
        var renamed = false
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            // POSIX renames over the old file at once; elsewhere (a desktop test) the old one goes first.
            renamed = tmp.renameTo(file) || (file.delete() && tmp.renameTo(file))
        } finally {
            // A full disk mid-write or a failed rename leaves no `.tmp` behind.
            if (!renamed) tmp.delete()
        }
        if (renamed) file.setLastModified(clock())
        return renamed
    }

    private fun remove(file: File) {
        servers.remove(file.name)
        dashboardDigests.remove(file.name)
        if (file.exists()) file.delete()
    }

    /** Keeps the [MAX_DASHBOARDS] dashboards used last, within [MAX_DASHBOARD_BYTES] together. */
    private fun evictDashboards() {
        val files = dir.listFiles()?.filter { it.name.startsWith("d-") && it.name.endsWith(".cfg") }.orEmpty()
            .sortedByDescending { it.lastModified() }
        var bytes = 0L
        files.forEachIndexed { i, f ->
            // The config alone counts: a 2 MB config with its header line fits as it did when it was put.
            bytes += f.length() - headerLength(f)
            if (i >= MAX_DASHBOARDS || bytes > MAX_DASHBOARD_BYTES) remove(f)
        }
    }

    /** The length of [f]'s header line, its newline included (0 when it has none). */
    private fun headerLength(f: File): Long = runCatching {
        f.inputStream().use { input ->
            val buf = ByteArray(HEADER_MAX)
            val n = input.read(buf)
            (0 until maxOf(n, 0)).firstOrNull { buf[it] == NEWLINE_BYTE }?.let { it + 1L } ?: 0L
        }
    }.getOrDefault(0L)

    /** Keeps the [MAX_SERVERS] Home Assistants and sign-ins used last. */
    private fun evict(prefix: String, suffix: String) {
        dir.listFiles()?.filter { it.name.startsWith(prefix) && it.name.endsWith(suffix) }.orEmpty()
            .sortedByDescending { it.lastModified() }.drop(MAX_SERVERS).forEach(::remove)
    }

    companion object {
        private const val TAG = "Glassworks.Vitro"
        private const val VERSION = 1
        private const val TMP = ".tmp"
        private const val KEY_HEX = 32
        private const val PATH_HEX = 16
        private const val NEWLINE_BYTE = '\n'.code.toByte()
        private val NEWLINE = byteArrayOf(NEWLINE_BYTE)

        /** The dashboards kept, the ones used last. */
        const val MAX_DASHBOARDS = 4

        /** The most their configs take together. */
        const val MAX_DASHBOARD_BYTES = 2L * 1024 * 1024

        /** The Home Assistants and sign-ins whose themes and resources are kept. */
        const val MAX_SERVERS = 4

        /** The most one server's record (themes, theme choice, resources) takes. */
        const val MAX_SERVER_BYTES = 512L * 1024

        /** A panel's path is shorter than this. */
        private const val MAX_ROOT_BYTES = 512L

        /** A dashboard file's header line is shorter than this. */
        private const val HEADER_MAX = 1024

        private val shared = HashMap<String, WarmDashboardCache>()

        /** The process's one cache in [dir]: one thread writes its files, in order. */
        fun of(dir: File): WarmDashboardCache = synchronized(shared) {
            shared.getOrPut(dir.absolutePath) { WarmDashboardCache(dir) }
        }

        /** The process's one cache in the app's cache folder ([HaPageData.WARM_CACHE]). */
        fun of(context: android.content.Context): WarmDashboardCache =
            of(File(context.applicationContext.cacheDir, HaPageData.WARM_CACHE))

        /** Drops the process's caches: the next [of] starts with nothing in memory, as a new process does. Tests. */
        internal fun forgetShared() = synchronized(shared) { shared.clear() }

        /** `frontend/get_themes`'s shape for [catalog]: parsing it gives an equal catalog. */
        internal fun catalogJson(catalog: ThemeCatalog): JSONObject {
            val themes = JSONObject()
            for ((name, def) in catalog.themes) {
                val body = JSONObject()
                def.base.forEach { (k, v) -> body.put(k, v) }
                if (def.hasLight || def.hasDark) {
                    val modes = JSONObject()
                    if (def.hasLight) modes.put("light", JSONObject(def.light as Map<*, *>))
                    if (def.hasDark) modes.put("dark", JSONObject(def.dark as Map<*, *>))
                    body.put("modes", modes)
                }
                themes.put(name, body)
            }
            return JSONObject().put("default_theme", catalog.defaultTheme)
                .put("default_dark_theme", catalog.defaultDarkTheme ?: "")
                .put("themes", themes)
        }

        private fun sha256(text: String): String = sha256(text.toByteArray(Charsets.UTF_8))

        private fun sha256(bytes: ByteArray): String {
            val d = MessageDigest.getInstance("SHA-256").digest(bytes)
            val out = StringBuilder(d.size * 2)
            for (b in d) {
                val v = b.toInt() and 0xff
                out.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
            }
            return out.toString()
        }

        private val HEX = "0123456789abcdef".toCharArray()
    }
}
