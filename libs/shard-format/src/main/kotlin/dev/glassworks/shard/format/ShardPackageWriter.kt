/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import dev.glassworks.shard.format.ShardRefusal.Kind
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes a signed `.gwp` ([ShardPackage]'s layout). The `dev.glassworks.shard` Gradle plugin calls it; a build of your
 * own can too.
 *
 * The output is reproducible: the same files and key give the same bytes (sorted entries, a fixed timestamp, both
 * signatures deterministic). Before it replaces [write]'s `out`, the package is opened again with [ShardPackage.open],
 * so a package this writes is one a panel reads.
 */
public object ShardPackageWriter {
    /** Every entry's timestamp: 1981-01-01 01:01, the DOS epoch's first safe date, as Android's own builds use. */
    private val FIXED_TIME = LocalDateTime.of(1981, 1, 1, 1, 1)

    /**
     * Writes [manifest] and [files] (path in the package to the file on disk; not manifest.json or SIGNATURE) to [out],
     * signed with [key]. Returns the package as [ShardPackage.open] reads it. Throws [ShardRefusal] when the package
     * would break a rule (a missing icon, words outside the subset, `abis` that don't match `lib/`), or [IOException].
     */
    public fun write(out: File, manifest: ShardManifest, files: Map<String, File>, key: ShardSigningKey): ShardPackage {
        for (p in files.keys) {
            if (p == ShardPackage.MANIFEST || p == ShardPackage.SIGNATURE) throw IllegalArgumentException("$p is written by the writer")
            if (!ShardPackage.allowedPath(p)) refuse(Kind.LAYOUT, "$p isn't part of a shard's layout")
        }
        val manifestBytes = manifest.toJson().toByteArray(Charsets.UTF_8)
        val listed = ArrayList<ShardFile>()
        listed += ShardFile(ShardPackage.MANIFEST, manifestBytes.size.toLong(), hex(MessageDigest.getInstance("SHA-256").digest(manifestBytes)))
        for ((path, f) in files) {
            if (!f.isFile) throw IOException("${f.path} isn't a file")
            listed += ShardFile(path, f.length(), sha256(f))
        }
        val signature = SignatureFile.build(key, listed)

        out.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("cannot create ${it.path}") }
        val tmp = File(out.parentFile, out.name + ".part")
        tmp.delete()
        try {
            ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
                zip.setLevel(Deflater.BEST_COMPRESSION)
                fun put(path: String, write: () -> Unit) {
                    // ZipEntry keeps a local (DOS) time, converted in this JVM's zone: this gives every zone the same bytes.
                    zip.putNextEntry(ZipEntry(path).apply { time = FIXED_TIME.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() })
                    write()
                    zip.closeEntry()
                }
                // The manifest first, so a reader that streams the zip meets it before the code; SIGNATURE last.
                put(ShardPackage.MANIFEST) { zip.write(manifestBytes) }
                for (path in files.keys.sorted()) put(path) { files.getValue(path).inputStream().use { it.copyTo(zip) } }
                put(ShardPackage.SIGNATURE) { zip.write(signature) }
            }
            val opened = ShardPackage.open(tmp, key.publicKey)
            if (out.exists() && !out.delete()) throw IOException("cannot replace ${out.path}")
            if (!tmp.renameTo(out)) throw IOException("cannot move the package to ${out.path}")
            return opened
        } finally {
            tmp.delete()
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return hex(md.digest())
    }
}
