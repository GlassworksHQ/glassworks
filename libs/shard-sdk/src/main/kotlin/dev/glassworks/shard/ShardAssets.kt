/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import java.io.FileNotFoundException
import java.io.InputStream

/**
 * The files a shard ships to read at run time: images, sounds, data ([ShardContext.assets]). They're the package's
 * `assets/` folder, which the build fills from the module's `src/main/shard/assets`, up to 16 MB in all. The panel and
 * shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 *
 * A path is relative to that folder, like `images/wave.png`: folders and a name of letters, digits, `.`, `_` and `-`,
 * none starting with `.` or `-`, joined by `/`, at most 8 deep and 200 characters. They're read-only, and the same for
 * every panel: keep what changes in [ShardContext.files]. Any thread.
 */
public interface ShardAssets {
    /**
     * The names of the files and folders directly in folder [dir], sorted; `""` is the top. Empty when there's no
     * such folder.
     */
    public fun list(dir: String): List<String>

    /**
     * The file at [path], to read and close. Throws [FileNotFoundException] when there's none, or when [path] isn't one
     * an asset can have.
     */
    @Throws(FileNotFoundException::class)
    public fun open(path: String): InputStream
}
