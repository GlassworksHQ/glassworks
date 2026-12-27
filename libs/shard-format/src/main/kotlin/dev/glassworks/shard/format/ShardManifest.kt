/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import dev.glassworks.shard.format.ShardRefusal.Kind

/**
 * A shard's `manifest.json`: who it is, what it needs from the panel, and what it uses. The constructor checks every
 * rule and throws [ShardRefusal] ([ShardRefusal.Kind.MANIFEST]) on the first one broken, so a [ShardManifest] is
 * always valid. [toJson] writes it, [parse] reads it back.
 *
 * ```json
 * {
 *   "format": 2,
 *   "id": "hello",
 *   "name": "Hello",
 *   "version": "1.0.0",
 *   "publisher": "Glassworks",
 *   "main": "dev.glassworks.shard.hello.HelloShard",
 *   "apiVersion": 1,
 *   "minSdk": 26,
 *   "abis": [],
 *   "uses": ["speaker"]
 * }
 * ```
 *
 * @property id The shard's id: 2 to 32 lowercase letters and digits, starting with a letter. Its entities' object ids
 *   start with `shard_<id>_` ([entityPrefix]), so an underscore isn't allowed: `a` + `b_c` and `a_b` + `c` would meet.
 * @property name The name on the Shards list, 1 to 40 characters.
 * @property version The shard's own version, `MAJOR.MINOR.PATCH` (each 0 to 9999). An update must be higher.
 * @property publisher Who publishes it, 1 to 60 characters, as the install screen shows it beside their key.
 * @property main The class that implements `dev.glassworks.shard.Shard`, with a public no-argument constructor.
 * @property apiVersion The SDK `apiVersion` the shard needs, 1 or more. A newer one than [API_VERSION] still reads, so a
 *   panel can say "needs a newer Glassworks" ([ShardPackage.installableOn]). A panel with an older SDK
 *   refuses it.
 * @property minSdk The oldest Android API level it runs on, 26 (Android 8) or later.
 * @property abis The ABIs its native libraries are built for, one `lib/<abi>/` folder each, from [ABIS]; empty when
 *   it has none (then it installs on every ABI).
 * @property uses What it uses, from [USES]: the install screen lists them.
 */
public class ShardManifest(
    public val id: String,
    public val name: String,
    public val version: String,
    public val publisher: String,
    public val main: String,
    public val apiVersion: Int,
    public val minSdk: Int,
    public val abis: List<String>,
    public val uses: List<String>,
) {
    init {
        fun bad(what: String): Nothing = refuse(Kind.MANIFEST, "manifest.json: $what")
        if (!ID.matches(id)) bad("id must be 2 to 32 lowercase letters and digits, starting with a letter")
        text(name, 40) ?.let { bad("name $it") }
        if (!SEMVER.matches(version)) bad("version must be MAJOR.MINOR.PATCH")
        text(publisher, 60)?.let { bad("publisher $it") }
        if (!CLASS.matches(main) || main.length > 200) bad("main must be a class name, like com.example.MyShard")
        if (apiVersion < 1 || apiVersion > 9999) bad("apiVersion must be 1 or more")
        if (minSdk < MIN_SDK || minSdk > 99) bad("minSdk must be $MIN_SDK (Android 8) or later")
        if (abis.any { it !in ABIS }) bad("abis may only name ${ABIS.joinToString()}")
        if (abis.toSet().size != abis.size) bad("abis names an ABI twice")
        if (uses.any { it !in USES }) bad("uses may only name ${USES.joinToString()}")
        if (uses.toSet().size != uses.size) bad("uses names something twice")
    }

    /** The prefix of every entity object id this shard adds: `shard_<id>_`. */
    public val entityPrefix: String get() = entityPrefix(id)

    /** The manifest as `manifest.json` holds it: the fields in a fixed order, two-space indented, a final newline. */
    public fun toJson(): String = Json.write(
        linkedMapOf(
            "format" to FORMAT, "id" to id, "name" to name, "version" to version, "publisher" to publisher,
            "main" to main, "apiVersion" to apiVersion, "minSdk" to minSdk,
            "abis" to abis, "uses" to uses,
        ),
        indent = "  ",
    ).append('\n').toString()

    /** Whether [other] is the same value. */
    override fun equals(other: Any?): Boolean = other is ShardManifest && other.toJson() == toJson()

    /** A hash consistent with [equals]. */
    override fun hashCode(): Int = toJson().hashCode()

    /** A short description, for logs. */
    override fun toString(): String = "ShardManifest($id $version by $publisher, apiVersion $apiVersion)"

    /** The layout version, the ABI and use names, and [parse]. */
    public companion object {
        /** The package layout this module writes: `format` in manifest.json. [parse] also reads format 1 (ignoring its retired `minApp`). */
        public const val FORMAT: Int = 2

        /** The newest SDK `apiVersion` this module knows. It moves with `dev.glassworks:shard-sdk`'s `ShardSdk.API_VERSION`. */
        public const val API_VERSION: Int = 2

        /** The oldest Android a shard may run on: 26, Android 8. The legacy Android 6–7 build doesn't load shards. */
        public const val MIN_SDK: Int = 26

        /** The ABIs a shard may ship native libraries for. */
        public val ABIS: List<String> = listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")

        /** What a shard may say it uses. Each one is listed on the install screen. */
        public val USES: List<String> = listOf("network", "microphone", "speaker", "camera")

        private val ID = Regex("^[a-z][a-z0-9]{1,31}$")
        private val SEMVER = Regex("^(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,3})$")
        private val CLASS = Regex("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*(\\$[A-Za-z0-9_]+)*$")
        private val FIELDS = listOf("format", "id", "name", "version", "publisher", "main", "apiVersion", "minSdk", "abis", "uses")
        private val FORMAT_1_FIELDS = FIELDS + "minApp"

        /** The prefix of the entity object ids shard [id] may add: `shard_<id>_`. */
        public fun entityPrefix(id: String): String = "shard_${id}_"

        /**
         * [text] read as a manifest. Every field is required and no other is allowed: a newer layout has a newer
         * [FORMAT], which this panel refuses instead of half-reading. Format 1 packages (which carried a `minApp` field,
         * now ignored in favor of `apiVersion`) still read. Throws [ShardRefusal] ([ShardRefusal.Kind.MANIFEST]).
         */
        public fun parse(text: String): ShardManifest {
            fun bad(what: String): Nothing = refuse(Kind.MANIFEST, "manifest.json: $what")
            val o = try {
                Json.parse(text)
            } catch (e: Json.Error) {
                bad("not valid JSON (${e.message})")
            } as? Map<*, *> ?: bad("not a JSON object")
            val format = o["format"] as? Long ?: bad("no format")
            val allowed = when (format) {
                FORMAT.toLong() -> FIELDS
                1L -> FORMAT_1_FIELDS
                else -> bad("format $format, but this panel reads format $FORMAT: it needs a newer Glassworks")
            }
            o.keys.firstOrNull { it !in allowed }?.let { bad("an unknown field \"${(it as String).take(40)}\"") }
            fun str(k: String) = o[k] as? String ?: bad("$k must be a string")
            fun int(k: String) = (o[k] as? Long)?.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: bad("$k must be a whole number")
            fun list(k: String) = (o[k] as? List<*>)?.map { it as? String ?: bad("$k must be a list of strings") } ?: bad("$k must be a list")
            if (format == 1L && !SEMVER.matches(str("minApp"))) bad("minApp must be MAJOR.MINOR.PATCH")
            return ShardManifest(
                id = str("id"), name = str("name"), version = str("version"), publisher = str("publisher"),
                main = str("main"), apiVersion = int("apiVersion"), minSdk = int("minSdk"),
                abis = list("abis"), uses = list("uses"),
            )
        }

        /**
         * `MAJOR.MINOR.PATCH` versions compared: negative when [a] is older than [b], 0 when equal, positive when newer.
         * Any prerelease suffix (`-beta.3`) is ignored so prereleases compare equal to their base version.
         */
        public fun compareVersions(a: String, b: String): Int {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: -1 }
            val x = parts(a)
            val y = parts(b)
            for (n in 0 until maxOf(x.size, y.size)) {
                val c = (x.getOrNull(n) ?: 0).compareTo(y.getOrNull(n) ?: 0)
                if (c != 0) return c
            }
            return 0
        }

        /** Why [s] isn't a good display text of at most [max] characters, or null when it is. */
        private fun text(s: String, max: Int): String? = when {
            s.isBlank() -> "must not be empty"
            s.codePointCount(0, s.length) > max -> "must be at most $max characters"
            s != s.trim() -> "must not start or end with a space"
            s.any { Character.isISOControl(it) || it == ' ' || it == ' ' } -> "must be one line of text"
            s.any { it.isSurrogate() } && s.codePoints().anyMatch { !Character.isValidCodePoint(it) || it in 0xD800..0xDFFF } -> "has a broken character"
            else -> null
        }
    }
}
