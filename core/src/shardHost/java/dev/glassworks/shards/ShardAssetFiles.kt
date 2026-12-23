/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.shard.ShardAssets
import dev.glassworks.shard.format.ShardPackage
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * Where a shard's [ShardAssets] come from: an installed package's extracted, verified `assets/` folder ([Folder]), or,
 * for a shard compiled into the app, its packed resources ([Resources]). Both refuse a path a package can't hold
 * ([ShardPackage.isAssetPath]), so a shard never reads outside its own assets.
 */
object ShardAssetFiles {
    /** A shard with no assets. */
    val NONE: ShardAssets = object : ShardAssets {
        override fun list(dir: String): List<String> = emptyList()
        override fun open(path: String): InputStream = throw FileNotFoundException("no asset $path")
    }

    /**
     * The `assets/` folder [root] of an installed package. [ShardPackage.extract] wrote it, owner-only, from files whose
     * hashes it checked; a path that resolves anywhere else (a link put there since) is refused.
     */
    class Folder(private val root: File) : ShardAssets {
        private val top: File? by lazy { runCatching { root.canonicalFile }.getOrNull()?.takeIf { it.isDirectory } }

        override fun list(dir: String): List<String> {
            val folder = (if (dir.isEmpty()) top else resolve(dir)) ?: return emptyList()
            if (!folder.isDirectory) return emptyList()
            val prefix = if (dir.isEmpty()) "" else "$dir/"
            return folder.list().orEmpty().filter { resolve(prefix + it) != null }.sorted()
        }

        override fun open(path: String): InputStream {
            val file = resolve(path)?.takeIf { it.isFile } ?: throw FileNotFoundException("no asset $path")
            return file.inputStream()
        }

        /** [path] under the folder, or null when it's not an asset's path, or isn't where it says (a link). */
        private fun resolve(path: String): File? {
            val top = top ?: return null
            if (!ShardPackage.isAssetPath(path)) return null
            val file = File(top, path)
            val real = try { file.canonicalFile } catch (e: IOException) { return null }
            return file.takeIf { real.path == file.path && it.exists() }
        }
    }

    /**
     * A built-in shard's assets among the app's resources under [base]: `<base>.txt`, beside the folder rather than in
     * it (an asset may be called `index.txt`), lists every file's path, one per line, and each file is at
     * `<base>/<path>`. Only the paths the index lists are read.
     */
    class Resources(private val base: String, private val loader: ClassLoader = ShardAssetFiles::class.java.classLoader!!) : ShardAssets {
        private val paths: List<String> by lazy {
            loader.getResourceAsStream("$base.txt")?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?.lines()?.map { it.trim() }?.filter { ShardPackage.isAssetPath(it) }?.sorted().orEmpty()
        }

        override fun list(dir: String): List<String> {
            val prefix = if (dir.isEmpty()) "" else if (ShardPackage.isAssetPath(dir)) "$dir/" else return emptyList()
            return paths.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix).substringBefore('/') }.distinct().sorted()
        }

        override fun open(path: String): InputStream {
            if (path !in paths) throw FileNotFoundException("no asset $path")
            return loader.getResourceAsStream("$base/$path") ?: throw FileNotFoundException("no asset $path")
        }
    }
}
