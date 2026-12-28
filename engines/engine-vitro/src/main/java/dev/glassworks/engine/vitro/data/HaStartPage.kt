/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.island.VitroIslandServer
import java.io.Reader
import java.net.URL

/**
 * Shared parser for Home Assistant's start page `/` (`index.html.template` across supported
 * frontend releases 20260930.5, 20261028.8 and 20261125.5).
 *
 * Used by both [HaFrontend] (extra modules for web islands) and
 * [dev.glassworks.engine.vitro.icons.IconSetFiles] (extra-module icon sets).
 */
internal object HaStartPage {
    /** Cap on start-page characters read from a stream. */
    const val MAX_PAGE = 1 shl 20

    private const val MAX_URL_LENGTH = 500

    /** HA's own modern app entrypoint in `/`: `/frontend_latest/app.<hash>.js`. */
    private val APP_JS = Regex("""/frontend_latest/app\.([0-9a-f]+)\.js""")

    /**
     * Dynamic ES module imports on HA's start page (`import("...")` or `import('...')`).
     * Excludes `_ls("...")` calls: HA guards `extra_js_es5` and ES5 entrypoints behind
     * `if (!window.latestJS)` and never loads them in modern browsers (such as GeckoView).
     */
    private val MODULE_IMPORT = Regex("""\bimport\s*\(\s*(["'])([^"'\r\n]{1,$MAX_URL_LENGTH})\1\s*\)""")

    /** HA's own core/app bundle prefixes: never treated as custom card extra modules. */
    private val HA_BUNDLE_SEGMENTS = setOf("frontend_latest", "frontend_es5")

    fun readText(page: Reader): String {
        val text = CharArray(MAX_PAGE)
        var length = 0
        while (length < text.size) {
            val n = page.read(text, length, text.size - length)
            if (n <= 0) break
            length += n
        }
        return String(text, 0, length)
    }

    fun appHash(index: String): String? = APP_JS.find(index)?.groupValues?.get(1)

    /**
     * Extra module URLs from HA's start page [index], in document order, deduplicated by
     * [normalizeUrl]. Applies the same scheme, path, and origin checks as [VitroIslandServer]
     * (rejecting `//`, non-`http(s)` schemes, unsafe paths with `..`/`.`/`\`/`%2f`/`%5c`/`%2e`,
     * `/auth/`, `/__vitro/`, and HA's own `/frontend_latest/` and `/frontend_es5/` bundles).
     */
    fun extraModules(index: String, haOrigin: String? = null): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (m in MODULE_IMPORT.findAll(index)) {
            val raw = m.groupValues[2].trim()
            if (!isAllowedModuleUrl(raw, haOrigin)) continue
            if (seen.add(normalizeUrl(raw, haOrigin))) out += raw
        }
        return out
    }

    /** Convenience for streaming callers ([dev.glassworks.engine.vitro.icons.IconSetFiles]). */
    fun imports(page: Reader, haOrigin: String? = null): List<String> =
        extraModules(readText(page), haOrigin)

    /**
     * Whether [raw] is an allowed extra-module URL on [haOrigin].
     *
     * Same trust boundary as [VitroIslandServer.resourcePaths]:
     * - Relative paths `/...`: no `//`, must pass [VitroIslandServer.safePath], first segment
     *   must not be empty, `auth`, `__vitro`, `frontend_latest`, or `frontend_es5`.
     * - Absolute URLs: `http` or `https` only with non-empty host and safe non-root path; when on
     *   [haOrigin] (or when [haOrigin] is unknown), also excludes `auth`, `__vitro`,
     *   `frontend_latest`, and `frontend_es5`.
     */
    internal fun isAllowedModuleUrl(raw: String, haOrigin: String? = null): Boolean {
        if (raw.length !in 1..MAX_URL_LENGTH || '\r' in raw || '\n' in raw) return false
        if (raw.startsWith("//")) return false
        val home = haOrigin?.let(VitroIslandServer::originKey)
        if (raw.startsWith("/")) {
            val path = raw.substringBefore('#').substringBefore('?')
            return isSafeSameOriginPath(path)
        }
        val parsed = runCatching { URL(raw) }.getOrNull() ?: return false
        val key = VitroIslandServer.originKey(parsed) ?: return false
        val path = parsed.path.ifEmpty { "/" }
        if (!VitroIslandServer.safePath(path) || "//" in path || path == "/") return false
        if (home == null || key == home) {
            return isSafeSameOriginPath(path)
        }
        return true
    }

    private fun isSafeSameOriginPath(path: String): Boolean {
        if (!VitroIslandServer.safePath(path) || "//" in path) return false
        val first = path.removePrefix("/").substringBefore('/').lowercase()
        return first !in VitroIslandServer.NEVER_RESOURCE && first !in HA_BUNDLE_SEGMENTS
    }

    /**
     * Canonical module URL key matching the browser ES module map and HA's `load-resources.ts`
     * (`new URL(resource.url, hass.auth.data.hassUrl).toString()`): resolves relative paths against
     * [haOrigin], normalizes scheme/host case and default ports, and preserves `?query` and
     * `#fragment` (because browsers evaluate `?v=1` and `?v=2` as distinct modules).
     */
    internal fun normalizeUrl(raw: String, haOrigin: String?): String {
        val u = raw.trim()
        val resolved = runCatching {
            if (haOrigin != null) URL(URL(haOrigin.trimEnd('/') + "/"), u) else URL(u)
        }.getOrNull() ?: return u
        val key = VitroIslandServer.originKey(resolved) ?: return resolved.toString()
        val path = resolved.path.ifEmpty { "/" }
        val query = resolved.query?.let { "?$it" }.orEmpty()
        val ref = resolved.ref?.let { "#$it" }.orEmpty()
        return "$key$path$query$ref"
    }
}
