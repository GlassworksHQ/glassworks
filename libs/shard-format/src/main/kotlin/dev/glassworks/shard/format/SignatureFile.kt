/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import dev.glassworks.shard.format.ShardRefusal.Kind

/**
 * The package's `SIGNATURE`: the publisher's key, every other file's size and SHA-256, and two signatures of that
 * list, Ed25519 and SLH-DSA-SHA2-128s (FIPS 205, pure, empty context), as frame bundles sign their manifest (#1430).
 * Text, LF line ends, ASCII:
 *
 * ```
 * GLASSWORKS-SHARD-SIGNATURE 1
 * key <ed25519 public key hex> <slh-dsa public key hex>
 * file <size> <sha256 hex> <path>          one per file, sorted by path; every file but SIGNATURE
 * end
 * ed25519 <signature hex>
 * slh-dsa-sha2-128s <signature hex>
 * ```
 *
 * Both signatures cover the bytes from the start through `end` and its line break.
 */
internal object SignatureFile {
    const val NAME = "SIGNATURE"
    private const val HEADER = "GLASSWORKS-SHARD-SIGNATURE 1"
    private val FILE = Regex("^file (0|[1-9][0-9]{0,9}) ([0-9a-f]{64}) (\\S+)$")
    private val ED = Regex("^ed25519 ([0-9a-f]{${ShardKey.ED25519_SIG * 2}})$")
    private val PQ = Regex("^slh-dsa-sha2-128s ([0-9a-f]{${ShardKey.SLH_SIG * 2}})$")

    class Parsed(val key: ShardKey, val files: List<ShardFile>, val signed: ByteArray, val ed25519: ByteArray, val slhDsa: ByteArray)

    /** The signed part for [key] and [files]: the header, the key line, the file lines in path order, `end`. */
    fun signedPart(key: ShardKey, files: List<ShardFile>): ByteArray = buildString {
        append(HEADER).append('\n')
        append("key ").append(key.toString()).append('\n')
        for (f in files.sortedBy { it.path }) append("file ").append(f.size).append(' ').append(f.sha256).append(' ').append(f.path).append('\n')
        append("end\n")
    }.toByteArray(Charsets.US_ASCII)

    /** A whole SIGNATURE for [files], signed with [key]. */
    fun build(key: ShardSigningKey, files: List<ShardFile>): ByteArray {
        val signed = signedPart(key.publicKey, files)
        val (ed, pq) = key.sign(signed)
        return signed + "ed25519 ${hex(ed)}\nslh-dsa-sha2-128s ${hex(pq)}\n".toByteArray(Charsets.US_ASCII)
    }

    /** [bytes] read as a SIGNATURE; it isn't verified yet. Throws [ShardRefusal] ([ShardRefusal.Kind.SIGNATURE]). */
    fun parse(bytes: ByteArray): Parsed {
        fun bad(what: String): Nothing = refuse(Kind.SIGNATURE, "SIGNATURE: $what")
        if (bytes.any { it < 0x0a || it == 0x0d.toByte() || (it in 0x0b..0x1f) || it > 0x7e }) bad("not plain ASCII text with LF line ends")
        val text = String(bytes, Charsets.US_ASCII)
        if (!text.endsWith("\n")) bad("doesn't end with a line break")
        val lines = text.dropLast(1).split('\n')
        if (lines.size < 5 || lines[0] != HEADER) bad("not a Glassworks shard signature (no $HEADER line)")
        val key = lines[1].takeIf { it.startsWith("key ") }?.let { ShardKey.parse(it.removePrefix("key ")) } ?: bad("no key line")
        val end = lines.indexOf("end")
        if (end < 2 || end != lines.size - 3) bad("no end line before the two signatures")
        val files = ArrayList<ShardFile>()
        for (l in lines.subList(2, end)) {
            val m = FILE.matchEntire(l) ?: bad("a bad file line")
            files += ShardFile(m.groupValues[3], m.groupValues[1].toLong(), m.groupValues[2])
        }
        val paths = files.map { it.path }
        if (paths != paths.sorted()) bad("the files aren't in path order")
        if (paths.toSet().size != paths.size) bad("a file is listed twice")
        val ed = ED.matchEntire(lines[end + 1])?.groupValues?.get(1) ?: bad("no ed25519 line")
        val pq = PQ.matchEntire(lines[end + 2])?.groupValues?.get(1) ?: bad("no slh-dsa-sha2-128s line")
        val signedLen = lines.take(end + 1).sumOf { it.length + 1 }
        return Parsed(key, files, bytes.copyOf(signedLen), unhex(ed), unhex(pq))
    }
}
