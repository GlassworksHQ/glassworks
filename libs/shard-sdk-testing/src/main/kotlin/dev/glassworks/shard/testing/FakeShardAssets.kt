/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import dev.glassworks.shard.ShardAssets
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * [ShardAssets] read from a folder, for [FakeShardContext.assets]: by default the module's own `src/main/shard/assets`,
 * the folder the build packs, so a test reads what the panel will. Gradle runs unit tests in the module's folder, which
 * is where that relative path starts.
 *
 * Paths follow the panel's rules ([ShardAssets]): one the panel would refuse is refused here too, with
 * [FileNotFoundException], and so is a link anywhere along a path, as the panel never follows one.
 *
 * @param root The folder that stands for the package's `assets/`. One that doesn't exist has no assets.
 */
public class FakeShardAssets(public val root: File = File("src/main/shard/assets")) : ShardAssets {
    /** Every path the shard opened, in order, found or not. Safe to read while the shard opens another. */
    public val opened: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    /** The names in [dir] under [root], sorted; none for a folder that isn't there or a path the panel would refuse. */
    override fun list(dir: String): List<String> {
        if (dir.isNotEmpty() && (!isPath(dir) || linked(dir))) return emptyList()
        val folder = if (dir.isEmpty()) root else File(root, dir)
        if (isLink(root)) return emptyList()
        return folder.listFiles().orEmpty().filter { isPath(it.name) && !isLink(it) }.map { it.name }.sorted()
    }

    /** The file at [path] under [root] ([opened] records it). */
    override fun open(path: String): InputStream {
        opened += path
        if (!isPath(path)) throw FileNotFoundException("$path isn't a path an asset can have")
        val file = File(root, path)
        if (linked(path) || !file.isFile) throw FileNotFoundException("no asset $path")
        return file.inputStream()
    }

    private fun isLink(file: File): Boolean = java.nio.file.Files.isSymbolicLink(file.toPath())

    /** Whether [root], or anything along [path] under it, is a link. */
    private fun linked(path: String): Boolean {
        if (isLink(root)) return true
        var f = root
        for (part in path.split('/')) {
            f = File(f, part)
            if (isLink(f)) return true
        }
        return false
    }

    private companion object {
        val NAME = Regex("^[A-Za-z0-9_][A-Za-z0-9._-]*$")

        /** The panel's rule (shard-format's `ShardPackage.isAssetPath`), which this library doesn't depend on. */
        fun isPath(path: String): Boolean =
            path.isNotEmpty() && path.length <= 200 && path.split('/').let { parts -> parts.size <= 8 && parts.all { NAME.matches(it) } }
    }
}
