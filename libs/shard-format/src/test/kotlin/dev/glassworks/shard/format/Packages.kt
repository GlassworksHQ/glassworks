/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Test helpers: a small valid shard's files, and ways to build zips a writer never would. Keys are made here, per test
 * run, and never written to the repo.
 */
internal object Packages {
    /** One key pair for every test that only needs a signer (SLH-DSA signing takes a moment). */
    val key: ShardSigningKey by lazy { ShardSigningKey.generate() }
    val otherKey: ShardSigningKey by lazy { ShardSigningKey.generate() }

    fun manifest(abis: List<String> = emptyList(), id: String = "hello", version: String = "1.0.0") = ShardManifest(
        id = id, name = "Hello", version = version, publisher = "Example", main = "com.example.hello.HelloShard",
        apiVersion = 1, minApp = "1.2.0", minSdk = 26, abis = abis, uses = listOf("speaker"),
    )

    const val ICON = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><circle cx="12" cy="12" r="10"/></svg>"""

    /** A dex file's magic and some bytes: the format module never reads dex, it only signs and hashes it. */
    val DEX = "dex\n035\u0000".toByteArray(Charsets.ISO_8859_1) + ByteArray(120) { it.toByte() }

    /** The files of a small valid shard (manifest.json and SIGNATURE aside), written under [dir]. */
    fun files(dir: File, extra: Map<String, ByteArray> = emptyMap()): Map<String, File> {
        val content = linkedMapOf(
            "classes.dex" to DEX,
            "icon.svg" to ICON.toByteArray(),
            "words/en.json" to """{ "hello.title": "Hello", "hello.waves": "{count, plural, one {# wave} other {# waves}}" }""".toByteArray(),
            "words/de.json" to """{ "hello.title": "Hallo", "hello.waves": "{count, plural, one {# Winken} other {# Winken}}" }""".toByteArray(),
        ) + extra
        return content.mapValues { (path, bytes) -> File(dir, "src/$path").apply { parentFile.mkdirs(); writeBytes(bytes) } }
    }

    fun tempDir(): File = Files.createTempDirectory("shard-format-test").toFile().apply { deleteOnExit() }

    /** A valid package in [dir]. */
    fun write(dir: File, manifest: ShardManifest = manifest(), extra: Map<String, ByteArray> = emptyMap(), key: ShardSigningKey = this.key): File =
        File(dir, "${manifest.id}-${manifest.version}.gwp").also { ShardPackageWriter.write(it, manifest, files(dir, extra), key) }

    /** Every entry of [zip], in order, as bytes. */
    fun read(zip: File): List<Pair<String, ByteArray>> = ZipFile(zip).use { z -> z.entries().toList().map { it.name to z.getInputStream(it).readBytes() } }

    /** A zip of [entries], in that order, names as given (a writer that doesn't check them). */
    fun zip(out: File, entries: List<Pair<String, ByteArray>>): File {
        ZipOutputStream(out.outputStream()).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out
    }

    /** [zip] rewritten with each entry passed through [change] (drop it with null). */
    fun rewrite(zip: File, out: File, change: (String, ByteArray) -> Pair<String, ByteArray>?): File =
        zip(out, read(zip).mapNotNull { (n, b) -> change(n, b) })

    /**
     * Patches [zip]'s central directory record for [name]: [patch] gets the whole file's bytes and the record's offset.
     * For what ZipOutputStream can't write: a Unix mode, a link.
     */
    fun patchCentral(zip: File, name: String, patch: (ByteArray, Int) -> Unit) {
        val bytes = zip.readBytes()
        val raw = name.toByteArray(Charsets.US_ASCII)
        var at = -1
        for (i in 0 until bytes.size - 46) {
            if (bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4b.toByte() && bytes[i + 2] == 0x01.toByte() && bytes[i + 3] == 0x02.toByte()) {
                val len = (bytes[i + 28].toInt() and 0xFF) or ((bytes[i + 29].toInt() and 0xFF) shl 8)
                if (len == raw.size && bytes.copyOfRange(i + 46, i + 46 + len).contentEquals(raw)) { at = i; break }
            }
        }
        check(at >= 0) { "no central record for $name" }
        patch(bytes, at)
        RandomAccessFile(zip, "rw").use { it.write(bytes) }
    }

    /** Marks [name] in [zip] as made on Unix with [mode] (`st_mode`). */
    fun setUnixMode(zip: File, name: String, mode: Int) = patchCentral(zip, name) { b, at ->
        b[at + 5] = 3 // version made by: host 3, Unix
        val external = mode shl 16
        for (k in 0 until 4) b[at + 38 + k] = (external ushr (8 * k)).toByte()
    }

    /** Replaces every occurrence of [from] with [to] (same length) in [zip]'s bytes: names in both headers. */
    fun renameRaw(zip: File, from: String, to: String) {
        require(from.length == to.length)
        val bytes = zip.readBytes()
        val a = from.toByteArray(Charsets.US_ASCII)
        val b = to.toByteArray(Charsets.US_ASCII)
        var i = 0
        while (i <= bytes.size - a.size) {
            if (bytes.copyOfRange(i, i + a.size).contentEquals(a)) { b.copyInto(bytes, i); i += a.size } else i++
        }
        zip.writeBytes(bytes)
    }
}
