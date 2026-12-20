/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import dev.glassworks.shard.format.ShardPackage
import org.gradle.api.GradleException
import java.io.File
import java.nio.file.Files

/** The module's assets folder (`src/main/shard/assets`) as package paths, `assets/<path>`, checked as a panel checks them. */
internal object AssetFolder {
    /** Every file under [root] by its package path, sorted; none when there's no [root]. Throws [GradleException]. */
    fun collect(root: File): Map<String, File> {
        if (!root.exists()) return emptyMap()
        if (!root.isDirectory || Files.isSymbolicLink(root.toPath())) throw GradleException("shard { assets }: ${root.path} isn't a folder")
        val out = sortedMapOf<String, File>()
        fun walk(dir: File, prefix: String) {
            for (f in dir.listFiles().orEmpty().sortedBy { it.name }) {
                val rel = prefix + f.name
                if (Files.isSymbolicLink(f.toPath())) throw GradleException("assets/$rel is a link: a shard's assets are plain files and folders")
                if (f.isDirectory) { walk(f, "$rel/"); continue }
                if (!ShardPackage.isAssetPath(rel)) {
                    throw GradleException(
                        "assets/$rel: an asset's folders and name are letters, digits, '.', '_' and '-', none starting with " +
                            "'.' or '-', at most ${ShardPackage.MAX_ASSET_DEPTH} deep and ${ShardPackage.MAX_ASSET_PATH} characters",
                    )
                }
                out[ShardPackage.ASSETS + rel] = f
            }
        }
        walk(root, "")
        val seen = HashMap<String, String>()
        for (path in out.keys) {
            seen.put(path.lowercase(), path)?.let { throw GradleException("$it and $path differ only in case: a panel may not tell them apart") }
        }
        val total = out.values.sumOf { it.length() }
        if (total > ShardPackage.MAX_ASSETS) {
            throw GradleException(
                "the assets add up to ${total / 1024} KB, more than the ${ShardPackage.MAX_ASSETS / (1024 * 1024)} MB a shard may " +
                    "carry: fetch the rest at run time",
            )
        }
        return out
    }
}
