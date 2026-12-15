/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.shard.Shard
import java.io.File

/**
 * What the shard host knows of a shard it runs, wherever its code came from: a package the loader opened (the GitHub
 * builds' [ShardLoader]) or a shard compiled into the app (the Google Play build's built-ins, #2483). The host
 * ([ShardPane], the sentinel, the hosts) needs only this, never the loader, so it builds into every variant.
 */
class RunningShard(
    val id: String,
    val shard: Shard,
    /** The class loader its code runs in: its own for a package, the app's for a built-in. Crash reports trace to it. */
    val loader: ClassLoader,
    /** Its native libraries' folder, for a package that has some; null for a built-in, whose libraries are the app's. */
    val nativeDir: File?,
    val name: String = id,
    val uses: List<String> = emptyList(),
)

/** Names the host and the store share: where shards live, and their preferences files. */
object ShardFiles {
    /** The shards' folder under the app's files: `files/shards/<id>/`. */
    const val ROOT = "shards"

    /** Shard [id]'s own preferences file. */
    fun prefsName(id: String) = "shard_$id"

    /**
     * Shard [id]'s secrets file ([ShardSecrets]): every value in it sealed. A shard id is lowercase letters and digits
     * only, so a dot keeps this apart from every shard's [prefsName].
     */
    fun secretsName(id: String) = "shard_secrets.$id"
}

/** The panel's classes a shard may use (docs/design/shards/README.md, "Loading"), for the loader and the sentinel. */
object ShardClasses {
    /** The packages a shard sees, exactly; Kotlin's are by prefix. */
    private val PACKAGES = setOf("dev.glassworks.shard", "dev.glassworks.esphome")

    /** Whether a shard may load class [name] from the panel. */
    fun visible(name: String): Boolean = name.startsWith("kotlin.") || name.substringBeforeLast('.', "") in PACKAGES
}
