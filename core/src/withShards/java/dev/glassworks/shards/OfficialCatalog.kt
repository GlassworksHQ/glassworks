/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.update.Releases
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The official shard catalog (#2483, the official slice of #941): each shard Glassworks publishes, with what it needs to
 * run and, once it's released, the SHA-256 of its signed `.gwp` on the shard's GitHub release. It's `shards/catalog.json`
 * in the repo, built into the app ([shipped]), so a shard update comes with an app release. The panel downloads a
 * listed `.gwp` itself, refuses any other bytes, and then installs it as any package: signature, key pin, install code.
 *
 * Format 1. Every field is required and no other is allowed by default, as in a shard's manifest (`allowRetired` lets
 * persisted update offers written by older app versions ignore retired fields like `minApp`); a later format (1.3's
 * community catalogs, #941) is refused instead of half-read. tools/release/check_shard_catalog.py checks the same file
 * in CI, and checks each released `.gwp` against it before an app is built (docs/releasing.md, "3e. Official shards").
 */
class OfficialCatalog(val entries: List<Entry>) {
    /** A released shard's signed package: where it is, and the only bytes the panel takes from there. */
    class Gwp(
        /** `https://github.com/<repo>/releases/download/shards/<id>/v<version>/<id>-<version>.gwp`. */
        val url: String,
        /** Its SHA-256, 32 bytes. */
        val sha256: ByteArray,
        /** Its size in bytes, at most [dev.glassworks.shard.format.ShardPackage.MAX_ZIP]. */
        val size: Long,
    )

    /** One official shard. The fields it shares with a shard's manifest mean what they mean there. */
    class Entry(
        val id: String,
        val name: String,
        /** One sentence, in English: the panel shows its translation where it has one. */
        val description: String,
        val version: String,
        val publisher: String,
        val apiVersion: Int,
        val minSdk: Int,
        /** The ABIs it has native code for; empty when it has none and runs on any. */
        val abis: List<String>,
        val uses: List<String>,
        /** The hardware it can't run without, from its [uses]: `microphone`, `speaker`, `camera`. */
        val requires: List<String>,
        /** The fingerprint of the key it's signed with, one of [OfficialShards.keys]. */
        val key: String,
        val license: String,
        /** Its source folder on GitHub. */
        val source: String,
        /** Its package, or null until it's released: then GitHub builds don't offer it. */
        val gwp: Gwp?,
    ) {
        /** Its release's tag. */
        val tag: String get() = tag(id, version)
    }

    /** The entry for shard [id], if the catalog lists it. */
    fun entry(id: String): Entry? = entries.firstOrNull { it.id == id }

    /** Why a catalog was refused. */
    class Refused(message: String) : Exception(message)

    companion object {
        /** The only format this panel reads. */
        const val FORMAT = 1

        /** Where the app carries the catalog: core's build copies shards/catalog.json there. */
        const val RESOURCE = "/dev/glassworks/shards/catalog.json"

        /** What a panel may need of the hardware to run a shard. */
        val REQUIRES: List<String> = listOf("microphone", "speaker", "camera")

        private val FIELDS = listOf(
            "id", "name", "description", "version", "publisher", "apiVersion", "minSdk", "abis", "uses",
            "requires", "key", "license", "source", "gwp",
        )
        /** Retired fields that persisted offers written by older app versions may still carry. */
        private val RETIRED_FIELDS = setOf("minApp")
        private val GWP_FIELDS = setOf("url", "sha256", "size")
        private val ID = Regex("^[a-z][a-z0-9]{1,31}$")
        private val SEMVER = Regex("^(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})$")
        private val SHA256 = Regex("^[0-9a-f]{64}$")

        /** Shard [id] version [version]'s release tag. */
        fun tag(id: String, version: String): String = "shards/" + id + "/v" + version

        /** Where that release's package is. */
        fun url(id: String, version: String): String =
            "https://github.com/" + Releases.REPO + "/releases/download/" + tag(id, version) + "/" + id + "-" + version + ".gwp"

        /** The catalog this app was built with; empty, and logged, if it's missing or doesn't read (a test fails then). */
        val shipped: OfficialCatalog by lazy {
            load(OfficialCatalog::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) })
        }

        /**
         * [text], the app's catalog, read as [parse] reads it; fails closed: a missing ([text] null) or malformed catalog
         * is an empty one, logged, so the panel offers nothing to install rather than something unchecked, or crashes.
         */
        @Suppress("TooGenericExceptionCaught") // whatever a bad catalog throws, the panel carries on without one
        internal fun load(text: String?): OfficialCatalog = try {
            parse(text ?: throw Refused("not in the app"))
        } catch (e: Refused) {
            EspHomeLog.w("The official shard catalog left out: ${e.message}")
            OfficialCatalog(emptyList())
        } catch (e: RuntimeException) {
            EspHomeLog.w("The official shard catalog left out: $e")
            OfficialCatalog(emptyList())
        }

        /**
         * [text] read as a catalog. [official] says whether a key fingerprint is Glassworks' own: an entry signed with
         * any other key is refused. [packageUrl] says whether an entry's package may be at a URL: its own release's,
         * [url], unless a debug build's test catalog says otherwise ([debugCatalog]). With [allowRetired], retired
         * entry fields (currently `minApp`) are accepted and ignored for persisted offers written before an upgrade.
         * Throws [Refused].
         */
        fun parse(
            text: String,
            official: (String) -> Boolean = { fp -> OfficialShards.keys.any { it.fingerprint == fp } },
            packageUrl: (id: String, version: String, url: String) -> Boolean = { id, version, url -> url == url(id, version) },
            allowRetired: Boolean = false,
        ): OfficialCatalog {
            val o = try {
                JSONObject(text)
            } catch (e: JSONException) {
                throw Refused("not a JSON object (${e.message})")
            }
            if (o.keys().asSequence().toSet() != setOf("format", "shards")) throw Refused("a catalog is {format, shards}")
            val format = o.opt("format")
            if (format != FORMAT) throw Refused("format $format, but this panel reads format $FORMAT")
            val list = o.opt("shards") as? JSONArray ?: throw Refused("shards must be a list")
            val entries = (0 until list.length()).map { i ->
                entry(list.opt(i) as? JSONObject ?: throw Refused("entry $i isn't an object"), official, packageUrl, allowRetired)
            }
            if (entries.map { it.id }.toSet().size != entries.size) throw Refused("an id is listed twice")
            return OfficialCatalog(entries)
        }

        private fun entry(
            o: JSONObject,
            official: (String) -> Boolean,
            packageUrl: (String, String, String) -> Boolean,
            allowRetired: Boolean,
        ): Entry {
            val where = (o.opt("id") as? String)?.take(40) ?: "entry"
            fun formatError(what: String): Nothing = throw Refused("$where: $what")
            val allowed = if (allowRetired) FIELDS + RETIRED_FIELDS else FIELDS
            o.keys().asSequence().firstOrNull { it !in allowed }?.let { formatError("an unknown field \"${it.take(40)}\"") }
            FIELDS.firstOrNull { !o.has(it) }?.let { formatError("no $it") }
            fun str(k: String) = (o.opt(k) as? String)?.takeIf { it.isNotBlank() } ?: formatError("$k must be a string")
            fun int(k: String) = (o.opt(k) as? Int)?.takeIf { it > 0 } ?: formatError("$k must be a whole number")
            fun list(k: String, allowed: Collection<String>): List<String> {
                val a = o.opt(k) as? JSONArray ?: formatError("$k must be a list")
                val l = (0 until a.length()).map { a.opt(it) as? String ?: formatError("$k must be a list of strings") }
                if (l.any { it !in allowed } || l.toSet().size != l.size) formatError("$k may only name ${allowed.joinToString()}, once each")
                return l
            }

            val id = str("id").takeIf(ID::matches) ?: formatError("id must be 2 to 32 lowercase letters and digits")
            val version = str("version").takeIf(SEMVER::matches) ?: formatError("version must be MAJOR.MINOR.PATCH")
            val uses = list("uses", ShardManifest.USES)
            val requires = list("requires", REQUIRES)
            if (!uses.containsAll(requires)) formatError("requires names hardware it doesn't use")
            val key = str("key")
            if (!official(key)) formatError("key $key isn't one of Glassworks' own")
            val gwp = when (val g = o.opt("gwp")) {
                JSONObject.NULL -> null
                is JSONObject -> {
                    if (g.keys().asSequence().toSet() != GWP_FIELDS) formatError("gwp must be null or {url, sha256, size}")
                    val url = (g.opt("url") as? String)?.takeIf { packageUrl(id, version, it) } ?: formatError("gwp.url must be ${url(id, version)}")
                    val sha = (g.opt("sha256") as? String)?.takeIf(SHA256::matches) ?: formatError("gwp.sha256 must be 64 lowercase hex digits")
                    val size = (g.opt("size") as? Number)?.takeIf { it is Int || it is Long }?.toLong()
                        ?.takeIf { it in 1..dev.glassworks.shard.format.ShardPackage.MAX_ZIP } ?: formatError("gwp.size must be a package's size")
                    Gwp(url, ByteArray(32) { sha.substring(2 * it, 2 * it + 2).toInt(16).toByte() }, size)
                }
                else -> formatError("gwp must be null or {url, sha256, size}")
            }
            return Entry(
                id = id, name = str("name"), description = str("description"), version = version,
                publisher = str("publisher"), apiVersion = int("apiVersion"), minSdk = int("minSdk"),
                abis = list("abis", ShardManifest.ABIS), uses = uses, requires = requires, key = key,
                license = str("license"), source = str("source"), gwp = gwp,
            )
        }
    }
}
