/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import dev.glassworks.shard.format.ShardPackage
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * One thing a check found.
 *
 * @property level How much it matters.
 * @property rule The rule's id, `undeclared-microphone`: stable, so a build can name it.
 * @property message What's wrong, in a sentence.
 * @property fix What to do about it; empty when there's nothing to do.
 */
public class Finding internal constructor(public val level: Level, public val rule: String, public val message: String, public val fix: String = "") {
    /** How much a [Finding] matters. */
    public enum class Level {
        /** It fails on a panel, or the manifest isn't true. The build and a submission stop here. */
        ERROR,

        /** Probably a mistake. */
        WARNING,

        /** Allowed, and worth an owner's or a reviewer's look: the shard runs programs, say. */
        REVIEW,
    }

    /** `ERROR undeclared-microphone: …`, for logs. */
    override fun toString(): String = "$level $rule: $message"
}

/**
 * What [ShardCheck] found in one package.
 *
 * @property shard The package.
 * @property findings What was found, errors first.
 * @property compatibility Each frame Glassworks runs on, and whether the shard runs there.
 */
public class Report internal constructor(public val shard: ShardPackage, public val findings: List<Finding>, public val compatibility: List<Compatibility>) {
    /** Whether nothing stops it: no [Finding.Level.ERROR]. */
    public val passed: Boolean get() = findings.none { it.level == Finding.Level.ERROR }
}

/**
 * Checks a built shard: what its code and native libraries use against what its manifest declares, the SDK it was built
 * for, and the panels it can run on. It reads the package and never runs it.
 *
 * **It finds mistakes, not malice.** A shard isn't sandboxed (docs/design/shards/README.md), and code that means to hide
 * what it does can. A clean report says the manifest matches what the code plainly does. It never says a shard is safe.
 */
public object ShardCheck {
    /**
     * Opens and checks [file]. [requires] is the hardware the shard is useless without, for [Compatibility]. [accept] are
     * rules whose findings its author has looked at ([Finding.rule]): they're reported at [Finding.Level.REVIEW] and stop
     * nothing. Throws `ShardRefusal` for a package a panel would refuse, or an [IOException] for one whose code can't be read.
     */
    public fun check(file: File, requires: List<String> = emptyList(), accept: List<String> = emptyList()): Report {
        val shard = ShardPackage.open(file)
        val code = ZipFile(file).use { Code.read(it, shard) }
        val findings = Rules(shard, code).run(accept).sortedWith(compareBy({ it.level }, { it.rule }))
        return Report(shard, findings, Compatibility.of(shard.manifest, requires))
    }
}

/** Everything the rules look at, read from the package once. */
internal class Code(
    val dexes: List<DexFile>,
    /** Its native libraries, by path in the package. */
    val natives: Map<String, ElfFile>,
    /** The text it ships besides code: words, and assets that are text. */
    val texts: Map<String, String>,
) {
    val defined: Map<String, DexClass> = dexes.flatMap { it.classes }.associateBy { it.name }

    /** Every method its code names that it doesn't define itself. */
    val calls: Set<MethodRef> = dexes.flatMapTo(HashSet()) { d -> d.methods.filter { it.owner !in defined } }

    /** Every field its code names that it doesn't define itself. */
    val fields: Set<FieldRef> = dexes.flatMapTo(HashSet()) { d -> d.fields.filter { it.owner !in defined } }
    val types: Set<String> = dexes.flatMapTo(HashSet()) { d -> d.types.map { it.trimStart('[') }.filter { it.startsWith("L") } }
    val imports: Set<String> = natives.values.flatMapTo(HashSet()) { it.imports }

    companion object {
        private val TEXT = Regex(".*\\.(json|txt|xml|ya?ml|properties|pem|key|csv|html|js|md|env|ini|conf)$", RegexOption.IGNORE_CASE)
        private const val MAX_TEXT = 1L shl 20

        fun read(zip: ZipFile, shard: ShardPackage): Code {
            fun bytes(path: String) = zip.getInputStream(zip.getEntry(path)).use { it.readBytes() }
            fun <T> read(path: String, parse: (ByteArray) -> T): T = try {
                parse(bytes(path))
            } catch (e: IOException) {
                throw IOException("$path: ${e.message}", e)
            }
            val paths = shard.files.map { it.path }
            return Code(
                paths.filter { it.endsWith(".dex") && '/' !in it }.map { read(it, ::DexFile) },
                paths.filter { it.startsWith("lib/") }.associateWith { read(it, ::ElfFile) },
                shard.files.filter { TEXT.matches(it.path) && it.size <= MAX_TEXT }.associate { it.path to bytes(it.path).toString(Charsets.UTF_8) },
            )
        }
    }
}
