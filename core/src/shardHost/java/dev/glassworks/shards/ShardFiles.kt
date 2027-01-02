/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import android.content.SharedPreferences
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
    /** The files it ships: its package's extracted `assets/`, or a built-in's resources ([ShardAssetFiles]). */
    val assets: dev.glassworks.shard.ShardAssets = ShardAssetFiles.NONE,
    /** The shard's own settings that turn one of [uses] on, by what they turn on. Known for the ones built into the app. */
    val switches: Map<String, String> = emptyMap(),
    /** Whether the owner agreed to one of [uses], asked each time. A package was only installed with a yes to all of them. */
    private val agreed: (String) -> Boolean = { true },
) {
    /** It says it uses [use], and may. */
    fun may(use: String): Boolean = use in uses && agreed(use)
}

/** Names the host and the store share: where shards live, and their preferences files. */
object ShardFiles {
    /**
     * Opens preferences file [name]: the one way the shards' code opens one (KeystoreSecretsTest), in the GitHub builds
     * and the Google Play build alike. None is a file with the panel's own secrets (SecretFiles.SECRETS): the store's
     * state, the crash sentinel, the update checks, which built-in shards are on, each shard's settings, and its secrets
     * file, whose every value [ShardSecrets] seals with the Keystore.
     */
    fun open(context: Context, name: String): SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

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
