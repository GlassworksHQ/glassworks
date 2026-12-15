/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import dev.glassworks.archive.ZipListing
import dev.glassworks.shard.format.ShardRefusal.Kind
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * One file in a package, as SIGNATURE lists it.
 *
 * @property path Its path in the package, like `words/de.json`.
 * @property size Its size in bytes.
 * @property sha256 Its SHA-256, lowercase hex.
 */
public class ShardFile(public val path: String, public val size: Long, public val sha256: String) {
    /** Whether [other] is the same value. */
    override fun equals(other: Any?): Boolean = other is ShardFile && other.path == path && other.size == size && other.sha256 == sha256
    /** A hash consistent with [equals]. */
    override fun hashCode(): Int = path.hashCode()
    /** A short description, for logs. */
    override fun toString(): String = "$path ($size bytes)"
}

/**
 * What a panel offers a shard: [ShardPackage.installableOn] checks a package against it.
 *
 * @property apiVersion The SDK `apiVersion` the panel implements.
 * @property appVersion The Glassworks version it runs, `MAJOR.MINOR.PATCH` (a `-beta.N` suffix counts as the release).
 * @property sdkInt Its Android API level.
 * @property abi The ABI the app runs as (its process's, not every ABI the device supports): native libraries must
 *   match it.
 */
public class ShardPanel(
    public val apiVersion: Int,
    public val appVersion: String,
    public val sdkInt: Int,
    public val abi: String,
)

/**
 * A `.gwp` shard package, opened and checked. [open] refuses anything that breaks a rule, so a [ShardPackage] is a
 * package whose layout, sizes, signatures, file hashes, manifest, words and icon are all good.
 *
 * The layout, every file signed by SIGNATURE:
 *
 * ```
 * manifest.json          ShardManifest
 * classes.dex            the shard's code (d8 output); classes2.dex, classes3.dex... when it needs more
 * lib/<abi>/lib*.so      native libraries, one folder per ABI in manifest.json's abis (optional)
 * words/<lang>.json      its words, words/en.json required (ShardWords)
 * icon.svg               its icon on the Shards list
 * assets/<path>          files the shard reads at run time (optional): images, sounds, data; [isAssetPath] rules,
 *                        [MAX_ASSETS] in all
 * SIGNATURE              the publisher's key, every other file's SHA-256, Ed25519 + SLH-DSA signatures
 * ```
 *
 * @property manifest The shard's manifest.
 * @property publisher The key that signed it. A panel pins a shard to the key of its first install.
 * @property files Every file but SIGNATURE, in path order, with its size and SHA-256.
 * @property languages The languages it has words in, `en` among them.
 */
public class ShardPackage private constructor(
    public val manifest: ShardManifest,
    public val publisher: ShardKey,
    public val files: List<ShardFile>,
    public val languages: List<String>,
) {
    /**
     * Extracts every file of this package from [file] into [into], a folder that mustn't exist yet: [file] must be the
     * one [open] checked, the panel's own private copy. Each file is hashed again as it's written, against the SHA-256
     * SIGNATURE signed, so a copy changed since [open] is refused rather than extracted: never check one file and
     * extract another. Files are owner-only. On a refusal [into] is removed. Throws [ShardRefusal] or [IOException].
     */
    public fun extract(file: File, into: File) {
        if (into.exists()) throw IOException("${into.path} already exists")
        into.parentFile?.let { if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) throw IOException("cannot create ${it.path}") }
        try {
            ZipFile(file).use { z ->
                for (f in files) {
                    val entry = z.getEntry(f.path) ?: refuse(Kind.SIGNATURE, "${f.path} is signed but missing")
                    val target = File(into, f.path)
                    if (!target.canonicalPath.startsWith(into.canonicalFile.path + File.separator)) {
                        refuse(Kind.LAYOUT, "${f.path} points outside the package")
                    }
                    mkdirsPrivate(target.parentFile, into)
                    target.outputStream().use { out -> z.getInputStream(entry).use { hashChecked(it, f, null, out) } }
                    ownerOnly(target)
                }
            }
        } catch (e: Exception) {
            into.deleteRecursively()
            throw if (e is IOException) e else ShardRefusal(Kind.ZIP, "the zip can't be read (${e.javaClass.simpleName})")
        }
    }

    /** Its assets, the files under `assets/`, or none. */
    public val assets: List<ShardFile> get() = files.filter { it.path.startsWith(ASSETS) }

    /** The files under `lib/` for [abi], or none. */
    public fun nativeLibraries(abi: String): List<ShardFile> = files.filter { it.path.startsWith("lib/$abi/") }

    /**
     * Why this package can't run on [panel], or null when it can: it needs a newer SDK, Glassworks or Android, or ships
     * native libraries but none for the panel's ABI. A shard without native libraries runs on every ABI.
     */
    public fun installableOn(panel: ShardPanel): ShardRefusal? = when {
        manifest.apiVersion > panel.apiVersion ->
            ShardRefusal(Kind.API_VERSION, "needs shard SDK apiVersion ${manifest.apiVersion}; this panel has ${panel.apiVersion}")
        ShardManifest.compareVersions(manifest.minApp, panel.appVersion) > 0 ->
            ShardRefusal(Kind.APP_VERSION, "needs Glassworks ${manifest.minApp} or later; this panel runs ${panel.appVersion}")
        manifest.minSdk > panel.sdkInt ->
            ShardRefusal(Kind.ANDROID_VERSION, "needs Android API ${manifest.minSdk} or later; this panel has API ${panel.sdkInt}")
        manifest.abis.isNotEmpty() && panel.abi !in manifest.abis ->
            ShardRefusal(Kind.ABI, "has native libraries for ${manifest.abis.joinToString()}, not for this panel's ${panel.abi}")
        else -> null
    }

    /** A short description, for logs. */
    override fun toString(): String = "ShardPackage(${manifest.id} ${manifest.version}, key ${publisher.fingerprint})"

    /** The limits, and [open]. */
    public companion object {
        /** The most files a package may hold, SIGNATURE included. */
        public const val MAX_FILES: Int = 512

        /** The most its files may add up to, uncompressed. */
        public const val MAX_TOTAL: Long = 96L * 1024 * 1024

        /** The largest one file may be. */
        public const val MAX_FILE: Long = 64L * 1024 * 1024

        /** The largest `.gwp` file: [MAX_TOTAL] stored, plus the zip's own headers. */
        public const val MAX_ZIP: Long = MAX_TOTAL + 8L * 1024 * 1024

        /** The largest manifest.json. */
        public const val MAX_MANIFEST: Int = 16 * 1024

        /** The largest words file. */
        public const val MAX_WORDS: Int = 256 * 1024

        /** The largest icon.svg. */
        public const val MAX_ICON: Int = 64 * 1024

        /** The largest SIGNATURE: the two signatures and a line for each of [MAX_FILES] files. */
        public const val MAX_SIGNATURE: Int = 128 * 1024

        /** The path of the manifest in a package. */
        public const val MANIFEST: String = "manifest.json"

        /** The path of the signature file in a package. */
        public const val SIGNATURE: String = SignatureFile.NAME

        /** The most a package's assets may add up to, uncompressed. */
        public const val MAX_ASSETS: Long = 16L * 1024 * 1024

        /** The most folders deep an asset may be, its own name included: `a/b/c.png` is 3. */
        public const val MAX_ASSET_DEPTH: Int = 8

        /** The longest an asset's path may be, under `assets/`. */
        public const val MAX_ASSET_PATH: Int = 200

        /** The folder of a package's assets. */
        public const val ASSETS: String = "assets/"

        /** The path of the icon in a package. */
        public const val ICON: String = "icon.svg"

        private val DEX = Regex("^classes([2-9]|[1-9][0-9])?\\.dex$")
        private val SO = Regex("^lib[A-Za-z0-9._+-]{1,100}\\.so$")
        private val ASSET_NAME = Regex("^[A-Za-z0-9_][A-Za-z0-9._-]*$")

        /**
         * Whether [path], a path under `assets/` (`images/wave.png`, no `assets/` in front), is one an asset may have:
         * folders and a name of letters, digits, `.`, `_` and `-`, none starting with `.` or `-` (so no `..`), joined by
         * `/` with no leading one; at most [MAX_ASSET_DEPTH] deep and [MAX_ASSET_PATH] characters. A package also may
         * not hold two that differ only in case, or a file where another's folder is ([open] checks those).
         */
        public fun isAssetPath(path: String): Boolean {
            if (path.isEmpty() || path.length > MAX_ASSET_PATH) return false
            val parts = path.split('/')
            return parts.size <= MAX_ASSET_DEPTH && parts.all { ASSET_NAME.matches(it) }
        }

        /** Whether [path] is a path the layout allows (SIGNATURE included). */
        public fun allowedPath(path: String): Boolean {
            if (path == MANIFEST || path == SIGNATURE || path == ICON || DEX.matches(path)) return true
            val parts = path.split('/')
            return when (parts[0]) {
                "words" -> parts.size == 2 && parts[1].endsWith(".json") && ShardWords.isLanguage(parts[1].removeSuffix(".json"))
                "lib" -> parts.size == 3 && parts[1] in ShardManifest.ABIS && SO.matches(parts[2])
                "assets" -> isAssetPath(path.removePrefix(ASSETS))
                else -> false
            }
        }

        /**
         * [file] opened and checked: its zip structure, every path and size, SIGNATURE's two signatures with the key it
         * names, every file's SHA-256, the manifest (`abis` must name exactly the `lib/` folders), the words and the
         * icon. With [expectedKey] (the key a shard was first installed with), a package signed by another key is
         * refused too. Throws [ShardRefusal], or another [IOException] for the disk.
         */
        public fun open(file: File, expectedKey: ShardKey? = null): ShardPackage {
            val entries = try {
                ZipListing.read(file, MAX_ZIP, MAX_FILES)
            } catch (e: ZipListing.Refused) {
                when (e.reason) {
                    ZipListing.Reason.TOO_LARGE -> refuse(Kind.TOO_LARGE, "the package is larger than ${MAX_ZIP / (1024 * 1024)} MB")
                    ZipListing.Reason.TOO_MANY_ENTRIES -> refuse(Kind.TOO_LARGE, "more than $MAX_FILES files")
                    else -> refuse(Kind.ZIP, e.message ?: "not a zip")
                }
            }
            val names = LinkedHashMap<String, ZipListing.Entry>()
            var total = 0L
            for (e in entries) {
                val path = e.name
                if (names.put(path, e) != null) refuse(Kind.ZIP, "$path is in the zip twice")
                if (e.isLink) refuse(Kind.ZIP, "$path is a link")
                if (e.isDirectory) continue // checked below, once we know it's not a traversal
                if (!e.isRegularFile) refuse(Kind.ZIP, "$path isn't a regular file")
                if (e.isEncrypted) refuse(Kind.ZIP, "$path is encrypted")
                if (!e.isStoredOrDeflated) refuse(Kind.ZIP, "$path is compressed in a way packages never are")
            }
            for ((path, e) in names) {
                if (path.startsWith("/") || path.contains('\\') || path.split('/').any { it == ".." || it == "." || it.isEmpty() && !path.endsWith("/") }) {
                    refuse(Kind.LAYOUT, "$path points outside the package")
                }
                if (e.isDirectory) refuse(Kind.ZIP, "a directory entry ($path)")
                if (!allowedPath(path)) refuse(Kind.LAYOUT, "$path isn't part of a shard's layout")
                if (e.size > MAX_FILE) refuse(Kind.TOO_LARGE, "$path is larger than ${MAX_FILE / (1024 * 1024)} MB")
                total += e.size
            }
            if (total > MAX_TOTAL) refuse(Kind.TOO_LARGE, "the files add up to more than ${MAX_TOTAL / (1024 * 1024)} MB")
            checkAssets(names.filterKeys { it.startsWith(ASSETS) }.mapValues { it.value.size })
            for (required in listOf(SIGNATURE, MANIFEST, "classes.dex", ICON, "words/${ShardWords.SOURCE}.json")) {
                if (required !in names) refuse(Kind.LAYOUT, "no $required")
            }
            try {
                ZipFile(file).use { z ->
                    if (z.size() != entries.size) refuse(Kind.ZIP, "the zip's directory doesn't add up")
                    fun stream(name: String): InputStream = z.getEntry(name)?.let(z::getInputStream) ?: refuse(Kind.ZIP, "the zip's directory doesn't add up")

                    val sig = stream(SIGNATURE).use { readCapped(it, MAX_SIGNATURE) } ?: refuse(Kind.TOO_LARGE, "SIGNATURE is too large")
                    val parsed = SignatureFile.parse(sig)
                    if (!parsed.key.verify(parsed.signed, parsed.ed25519, parsed.slhDsa)) {
                        refuse(Kind.SIGNATURE, "the signatures don't verify: SIGNATURE was changed after signing")
                    }
                    if (expectedKey != null && parsed.key != expectedKey) {
                        refuse(Kind.WRONG_KEY, "signed by key ${parsed.key.fingerprint}, not ${expectedKey.fingerprint}")
                    }
                    val listed = parsed.files.associateBy { it.path }
                    for (n in names.keys) if (n != SIGNATURE && n !in listed) refuse(Kind.SIGNATURE, "$n isn't signed")
                    for (l in parsed.files) {
                        val e = names[l.path] ?: refuse(Kind.SIGNATURE, "${l.path} is signed but missing")
                        if (e.size != l.size) refuse(Kind.SIGNATURE, "${l.path} isn't the size SIGNATURE says")
                    }

                    // Every file's hash, keeping the small ones checked below.
                    val small = HashMap<String, ByteArray>()
                    for (l in parsed.files) {
                        val keep = l.path == MANIFEST || l.path == ICON || l.path.startsWith("words/")
                        val cap = when {
                            l.path == MANIFEST -> MAX_MANIFEST.toLong()
                            l.path == ICON -> MAX_ICON.toLong()
                            l.path.startsWith("words/") -> MAX_WORDS.toLong()
                            else -> MAX_FILE
                        }
                        if (l.size > cap) refuse(Kind.TOO_LARGE, "${l.path} is larger than ${cap / 1024} KB")
                        val bytes = stream(l.path).use { hashChecked(it, l, if (keep) ByteArrayOutputStream(l.size.toInt()) else null) }
                        if (bytes != null) small[l.path] = bytes
                    }

                    val manifest = ShardManifest.parse(utf8(small.getValue(MANIFEST), MANIFEST, Kind.MANIFEST))
                    val libAbis = names.keys.filter { it.startsWith("lib/") }.map { it.split('/')[1] }.toSet()
                    if (libAbis != manifest.abis.toSet()) {
                        val missing = manifest.abis.filter { it !in libAbis }
                        refuse(
                            Kind.ABI,
                            if (missing.isNotEmpty()) "manifest.json's abis name ${missing.joinToString()}, but lib/ has no folder for it"
                            else "lib/ has ${(libAbis - manifest.abis.toSet()).joinToString()}, which manifest.json's abis don't name",
                        )
                    }
                    val catalogs = small.filterKeys { it.startsWith("words/") }.entries.associate { (path, bytes) ->
                        val lang = path.removePrefix("words/").removeSuffix(".json")
                        lang to ShardWords.parse(lang, utf8(bytes, path, Kind.WORDS))
                    }
                    ShardWords.checkAll(catalogs)
                    checkIcon(utf8(small.getValue(ICON), ICON, Kind.ICON))
                    return ShardPackage(manifest, parsed.key, parsed.files, catalogs.keys.sorted())
                }
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                // ZipFile's own errors (a bad local header, a corrupt stream) arrive as other exceptions.
                refuse(Kind.ZIP, "the zip can't be read (${e.javaClass.simpleName})")
            }
        }

        /**
         * The assets, by path with their sizes, as a whole: no more than [MAX_ASSETS], no two paths that differ only in
         * case (a panel's storage may not tell them apart), and no file where another one's folder is.
         */
        internal fun checkAssets(assets: Map<String, Long>) {
            if (assets.values.sum() > MAX_ASSETS) {
                refuse(Kind.TOO_LARGE, "the assets add up to more than ${MAX_ASSETS / (1024 * 1024)} MB")
            }
            val seen = HashMap<String, String>()
            for (path in assets.keys) {
                seen.put(path.lowercase(), path)?.let { refuse(Kind.LAYOUT, "$it and $path differ only in case") }
            }
            for (path in assets.keys) {
                var folder = path.substringBeforeLast('/', "")
                while (folder.length > ASSETS.length - 1) {
                    seen[folder.lowercase()]?.let { refuse(Kind.LAYOUT, "$it is a file, but $path puts a folder there") }
                    folder = folder.substringBeforeLast('/', "")
                }
            }
        }

        /**
         * Streams one listed file: no more than its size, and its SHA-256 must match. Returns its bytes into [keep], and
         * copies them to [sink].
         */
        private fun hashChecked(input: InputStream, l: ShardFile, keep: ByteArrayOutputStream?, sink: java.io.OutputStream? = null): ByteArray? {
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                done += n
                if (done > l.size) refuse(Kind.SIGNATURE, "${l.path} is larger than SIGNATURE says")
                md.update(buf, 0, n)
                keep?.write(buf, 0, n)
                sink?.write(buf, 0, n)
            }
            if (done != l.size) refuse(Kind.SIGNATURE, "${l.path} isn't the size SIGNATURE says")
            if (hex(md.digest()) != l.sha256) refuse(Kind.SIGNATURE, "${l.path} doesn't match its signed SHA-256: it was changed after signing")
            return keep?.toByteArray()
        }

        /** [dir] and each folder between it and [root], made and owner-only. */
        private fun mkdirsPrivate(dir: File, root: File) {
            val chain = ArrayList<File>()
            var d: File? = dir
            while (d != null && d != root.parentFile) { chain += d; if (d == root) break; d = d.parentFile }
            for (f in chain.asReversed()) {
                if (!f.isDirectory && !f.mkdir() && !f.isDirectory) throw IOException("cannot create ${f.path}")
                ownerOnly(f)
                f.setExecutable(false, false); f.setExecutable(true, true)
            }
        }

        private fun ownerOnly(f: File) {
            f.setReadable(false, false); f.setReadable(true, true)
            f.setWritable(false, false); f.setWritable(true, true)
        }

        /** At most [max] bytes of [input], or null when it holds more. */
        private fun readCapped(input: InputStream, max: Int): ByteArray? {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) return out.toByteArray()
                if (out.size() + n > max) return null
                out.write(buf, 0, n)
            }
        }

        private fun utf8(bytes: ByteArray, path: String, kind: Kind): String {
            val decoder = Charsets.UTF_8.newDecoder()
            val text = try {
                decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } catch (e: java.nio.charset.CharacterCodingException) {
                refuse(kind, "$path isn't UTF-8 text")
            }
            return text.removePrefix("﻿")
        }

        /**
         * An SVG image: an `<svg` root, nothing that runs (scripts, event handlers, foreign objects), and nothing that
         * reaches outside the file (a DOCTYPE or entity, a link that isn't `#local`). The panel draws it later with its
         * own renderer; this keeps what a renderer could be tricked into out of the package to begin with.
         */
        private fun checkIcon(text: String) {
            val lower = text.lowercase()
            if ("<!doctype" in lower || "<!entity" in lower) {
                refuse(Kind.ICON, "icon.svg reaches outside itself (a DOCTYPE or an entity): an icon is only a picture")
            }
            val start = text.trimStart().let { t -> if (t.startsWith("<?xml")) t.substringAfter("?>").trimStart() else t }
            if (!start.startsWith("<svg")) refuse(Kind.ICON, "icon.svg isn't an SVG image (it must start with <svg)")
            // Namespace-prefixed elements too (<svg:script>).
            if (Regex("<([a-z0-9_.-]+:)?(script|foreignobject)\\b").containsMatchIn(lower) || Regex("\\son[a-z]+\\s*=").containsMatchIn(lower) || "javascript:" in lower) {
                refuse(Kind.ICON, "icon.svg has a script in it: an icon is only a picture")
            }
            if (Regex("href\\s*=\\s*[\"'](?!#)").containsMatchIn(lower)) {
                refuse(Kind.ICON, "icon.svg reaches outside itself (a link to another file): an icon is only a picture")
            }
        }
    }
}
