/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackage
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The hosted shard catalog index (`https://www.glassworks.dev/shards/index.json` or a custom catalog, #941): format 1
 * `{format, shards}`, carrying official shards (`official: true`) and community shards (`official: false`).
 *
 * Official entries are held to the same key and GitHub release URL checks as [OfficialCatalog]; a community entry can
 * never enter [official] even if tampered with, and an official key or reserved official ID never enters [community].
 * Individual unrecognized or malformed entries are skipped and logged so a future shard declaring a new `uses` value,
 * ABI, or rotated key never freezes the rest of the catalog on older panels.
 */
class ShardIndex(
    val official: List<Official>,
    val community: List<Community>,
) {
    /** One official shard from the hosted index, with its optional hosted card artwork URL. */
    class Official(
        val entry: OfficialCatalog.Entry,
        /** `https://www.glassworks.dev/shards/<id>/art.webp` when listed and allowlisted, else null. */
        val artworkUrl: String?,
    )

    /** One community shard from the hosted index or a custom catalog. */
    class Community(
        val id: String,
        val name: String,
        val description: String,
        val category: String,
        val version: String,
        val publisher: String,
        val apiVersion: Int,
        val minSdk: Int,
        val abis: List<String>,
        val uses: List<String>,
        val requires: List<String>,
        val key: String,
        val license: String,
        val source: String,
        val homepage: String?,
        /** Stable install link (e.g. `https://www.glassworks.dev/shards/<id>.gwp`), or [gwp]'s URL. */
        val link: String,
        val gwp: OfficialCatalog.Gwp,
    )

    /** Why an index document was refused. */
    class Refused(message: String) : Exception(message)

    companion object {
        const val FORMAT = OfficialCatalog.FORMAT
        const val MAX_ENTRIES = 200
        const val MAX_OFFICIAL = 32

        val CATEGORIES: Set<String> = setOf(
            "screensaver", "doorbell", "notifications", "audio", "camera", "controls", "information", "other",
        )

        private val ID = Regex("^[a-z][a-z0-9]{1,31}$")
        private val SEMVER = Regex("^(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})$")
        private val SHA256 = Regex("^[0-9a-f]{64}$")
        private val FINGERPRINT = Regex("^([0-9a-f]{4} ){7}[0-9a-f]{4}$")
        private val GWP_FIELDS = setOf("url", "sha256", "size")

        /**
         * Parses [text] as a hosted shard index.
         *
         * - Top-level structure (`format == 1`, `shards` list) fails closed with [Refused], including deeply nested
         *   JSON ([StackOverflowError]).
         * - Individual malformed or future-schema entries (official or community) are skipped and logged so one
         *   unfamiliar shard never freezes the rest of the catalog on released panels.
         * - Entries beyond [MAX_ENTRIES] (or [MAX_OFFICIAL] official entries) are truncated instead of failing.
         */
        fun parse(
            text: String,
            allowOfficial: Boolean = true,
            allowCommunity: Boolean = true,
            reservedOfficialIds: Set<String> = emptySet(),
            officialKey: (String) -> Boolean = { fp -> OfficialShards.keys.any { it.fingerprint == fp } },
            packageUrl: (id: String, version: String, url: String) -> Boolean = { id, version, url -> url == OfficialCatalog.url(id, version) },
            artworkUrl: (id: String, url: String) -> Boolean = { id, url -> url == HostedCatalog.artworkUrl(id) },
        ): ShardIndex {
            val root = try {
                JSONObject(text)
            } catch (_: JSONException) {
                throw Refused("not a JSON object")
            } catch (_: StackOverflowError) {
                throw Refused("JSON is too deeply nested")
            }
            val format = root.opt("format")
            if (format != FORMAT) {
                val label = if (format is Number) format.toString() else "unknown"
                throw Refused("format $label, but this panel reads format $FORMAT")
            }
            val list = root.opt("shards") as? JSONArray ?: throw Refused("shards must be a list")

            val official = ArrayList<Official>()
            val officialIds = HashSet<String>()
            val community = ArrayList<Community>()
            val communityIds = HashSet<String>()

            val limit = minOf(list.length(), MAX_ENTRIES)
            if (list.length() > MAX_ENTRIES) {
                EspHomeLog.w("Shard catalog has ${list.length()} entries; keeping first $MAX_ENTRIES")
            }

            for (i in 0 until limit) {
                val o = list.opt(i) as? JSONObject ?: continue
                val flag: Any? = o.opt("official")
                val isOfficial = when (flag) {
                    is Boolean -> flag
                    null, JSONObject.NULL -> allowOfficial && !allowCommunity
                    else -> {
                        EspHomeLog.w("Shard catalog entry $i skipped: official must be true or false")
                        continue
                    }
                }
                if (isOfficial) {
                    if (!allowOfficial || official.size >= MAX_OFFICIAL) continue
                    val parsed = try {
                        parseOfficial(o, officialKey, packageUrl, artworkUrl)
                    } catch (e: Refused) {
                        EspHomeLog.w("Official shard entry skipped: ${e.message}")
                        continue
                    }
                    if (officialIds.add(parsed.entry.id)) official += parsed
                } else {
                    if (!allowCommunity) continue
                    val parsed = try {
                        parseCommunity(o, officialKey)
                    } catch (e: Refused) {
                        EspHomeLog.w("Community shard entry skipped: ${e.message}")
                        continue
                    }
                    if (communityIds.add(parsed.id)) community += parsed
                }
            }
            val cleanCommunity = community.filter { it.id !in officialIds && it.id !in reservedOfficialIds }
            return ShardIndex(official, cleanCommunity)
        }

        private fun parseOfficial(
            o: JSONObject,
            officialKey: (String) -> Boolean,
            packageUrl: (String, String, String) -> Boolean,
            artworkUrl: (String, String) -> Boolean,
        ): Official {
            val where = (o.opt("id") as? String)?.take(40) ?: "entry"
            fun formatError(what: String): Nothing = throw Refused("$where: $what")
            val id = reqStr(o, "id", 32, ::formatError).takeIf(ID::matches) ?: formatError("id must be 2 to 32 lowercase letters and digits")
            val version = reqStr(o, "version", 32, ::formatError).takeIf(SEMVER::matches) ?: formatError("version must be MAJOR.MINOR.PATCH")
            val uses = reqList(o, "uses", ShardManifest.USES, ::formatError)
            val requires = reqList(o, "requires", OfficialCatalog.REQUIRES, ::formatError)
            if (!uses.containsAll(requires)) formatError("requires names hardware it doesn't use")
            val key = reqStr(o, "key", 128, ::formatError)
            if (!officialKey(key)) formatError("key $key isn't one of Glassworks' own")
            val g: Any? = o.opt("gwp")
            val gwp = when (g) {
                null, JSONObject.NULL -> null
                is JSONObject -> parseGwp(g, { u -> packageUrl(id, version, u) }, ::formatError)
                else -> formatError("gwp must be null or {url, sha256, size}")
            }
            val art = (o.opt("artwork") as? String)?.takeIf { artworkUrl(id, it) }
            val entry = OfficialCatalog.Entry(
                id = id,
                name = reqStr(o, "name", 80, ::formatError),
                description = reqStr(o, "description", 300, ::formatError),
                version = version,
                publisher = reqStr(o, "publisher", 80, ::formatError),
                apiVersion = reqInt(o, "apiVersion", ::formatError),
                minSdk = reqInt(o, "minSdk", ::formatError),
                abis = reqList(o, "abis", ShardManifest.ABIS, ::formatError),
                uses = uses,
                requires = requires,
                key = key,
                license = reqStr(o, "license", 80, ::formatError),
                source = reqStr(o, "source", ShardLinks.MAX_LINK, ::formatError),
                gwp = gwp,
            )
            return Official(entry, art)
        }

        private fun parseCommunity(o: JSONObject, officialKey: (String) -> Boolean): Community {
            val where = (o.opt("id") as? String)?.take(40) ?: "entry"
            fun formatError(what: String): Nothing = throw Refused("$where: $what")
            val id = reqStr(o, "id", 32, ::formatError).takeIf(ID::matches) ?: formatError("id must be 2 to 32 lowercase letters and digits")
            val version = reqStr(o, "version", 32, ::formatError).takeIf(SEMVER::matches) ?: formatError("version must be MAJOR.MINOR.PATCH")
            val uses = reqList(o, "uses", ShardManifest.USES, ::formatError)
            val requires = reqList(o, "requires", OfficialCatalog.REQUIRES, ::formatError)
            if (!uses.containsAll(requires)) formatError("requires names hardware it doesn't use")
            val key = reqStr(o, "key", 128, ::formatError).takeIf(FINGERPRINT::matches) ?: formatError("key must be a fingerprint")
            if (officialKey(key)) formatError("community entry uses Glassworks' key")
            val source = ShardLinks.checked(reqStr(o, "source", ShardLinks.MAX_LINK, ::formatError)) ?: formatError("source must be an https:// link")
            val homepage = (o.opt("homepage") as? String)?.takeIf { it.isNotBlank() }?.let { ShardLinks.checked(it) }
            val g = o.opt("gwp") as? JSONObject ?: formatError("gwp must be {url, sha256, size}")
            val gwp = parseGwp(g, { u -> ShardLinks.checked(u) != null }, ::formatError)
            val rawLink = (o.opt("link") as? String)?.takeIf { it.isNotBlank() }
            val link = if (rawLink != null) ShardLinks.checked(rawLink) ?: formatError("link must be an https:// link") else gwp.url
            val rawCategory = (o.opt("category") as? String)?.trim()?.lowercase()
            val category = if (rawCategory in CATEGORIES) rawCategory!! else "other"
            return Community(
                id = id,
                name = reqStr(o, "name", 80, ::formatError),
                description = reqStr(o, "description", 300, ::formatError),
                category = category,
                version = version,
                publisher = reqStr(o, "publisher", 80, ::formatError),
                apiVersion = reqInt(o, "apiVersion", ::formatError),
                minSdk = reqInt(o, "minSdk", ::formatError),
                abis = reqList(o, "abis", ShardManifest.ABIS, ::formatError),
                uses = uses,
                requires = requires,
                key = key,
                license = reqStr(o, "license", 80, ::formatError),
                source = source,
                homepage = homepage,
                link = link,
                gwp = gwp,
            )
        }

        private fun parseGwp(g: JSONObject, urlAllowed: (String) -> Boolean, formatError: (String) -> Nothing): OfficialCatalog.Gwp {
            if (!g.keys().asSequence().toSet().containsAll(GWP_FIELDS)) formatError("gwp must have url, sha256, size")
            val url = (g.opt("url") as? String)?.takeIf(urlAllowed) ?: formatError("gwp.url isn't allowed")
            val sha = (g.opt("sha256") as? String)?.takeIf(SHA256::matches) ?: formatError("gwp.sha256 must be 64 lowercase hex digits")
            val size = (g.opt("size") as? Number)?.takeIf { it is Int || it is Long }?.toLong()
                ?.takeIf { it in 1..ShardPackage.MAX_ZIP } ?: formatError("gwp.size must be a package's size")
            return OfficialCatalog.Gwp(url, ByteArray(32) { sha.substring(2 * it, 2 * it + 2).toInt(16).toByte() }, size)
        }

        private fun reqStr(o: JSONObject, key: String, maxLen: Int, formatError: (String) -> Nothing): String =
            (o.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= maxLen } ?: formatError("$key must be a string")

        private fun reqInt(o: JSONObject, key: String, formatError: (String) -> Nothing): Int =
            (o.opt(key) as? Int)?.takeIf { it > 0 } ?: formatError("$key must be a whole number")

        private fun reqList(o: JSONObject, key: String, allowed: Collection<String>, formatError: (String) -> Nothing): List<String> {
            val a = o.opt(key) as? JSONArray ?: formatError("$key must be a list")
            val l = (0 until a.length()).map { a.opt(it) as? String ?: formatError("$key must be a list of strings") }
            if (l.any { it !in allowed } || l.toSet().size != l.size) formatError("$key may only name ${allowed.joinToString()}, once each")
            return l
        }
    }
}
