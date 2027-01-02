/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.shard.Shard
import dev.glassworks.shard.gestures.GesturesShard
import dev.glassworks.shard.intercom.IntercomShard
import dev.glassworks.shard.mcp.McpShard
import dev.glassworks.shard.nowplaying.NowPlayingShard
import dev.glassworks.shard.photos.PhotosShard

/**
 * The official shards compiled into the Google Play build (#2483). Play's policy lets an app run only code that came
 * with it from Play, so this build never loads a package: Photos, Intercom, Gestures and Now Playing are built from `shards/<id>` as the
 * app's own code, made here by their constructors, and arrive with each Play update. The owner turns each one on or
 * off on the Shards page; nothing is downloaded or uploaded. tools/release/check_shard_dex.py requires this class in
 * the Play dex and forbids any class loader in it.
 *
 * Each entry says what its manifest would: BuiltInShardsTest checks the id, name, version and uses against the
 * shard's `shard { }` block in its build.gradle.kts, and its classes' package and native libraries against its sources.
 */
object BuiltInShards {
    /** One built-in shard: what the host needs to run it without a package. */
    class BuiltIn(
        val id: String,
        val name: String,
        val version: String,
        val uses: List<String>,
        /** Its classes' package, with the dot: how the crash sentinel tells its code from the app's. */
        val packagePrefix: String,
        /** Its native libraries in the app's own folder, by file name: how the sentinel names it in a native crash. */
        val libraries: List<String>,
        /** What of [uses] a switch of its own turns on, by that setting's key: turning it on is a yes too. */
        val switches: Map<String, String> = emptyMap(),
        /** What it used in 1.2.0, the last version that didn't write down what the owner agreed to. Null: it wasn't there. */
        val usedBefore: List<String>? = null,
        /** Makes it, as the loader would with its `main`'s no-argument constructor. */
        val make: () -> Shard,
    ) {
        /** Where its words are among the app's resources ([ShardCatalog.resources]). */
        val words: String get() = "dev/glassworks/shards/builtin/" + id + "/words"

        /** Where its assets are among the app's resources ([ShardAssetFiles.Resources]). */
        val assets: String get() = "dev/glassworks/shards/builtin/" + id + "/assets"
    }

    val ALL: List<BuiltIn> = listOf(
        BuiltIn(
            id = "photos",
            name = "Photos",
            version = "1.2.1",
            uses = listOf("network"),
            packagePrefix = "dev.glassworks.shard.photos.",
            libraries = emptyList(),
            usedBefore = listOf("network"),
        ) { PhotosShard() },
        BuiltIn(
            id = "intercom",
            name = "Intercom",
            version = "1.2.0",
            uses = listOf("network", "microphone", "speaker", "camera"),
            packagePrefix = "dev.glassworks.shard.intercom.",
            libraries = listOf("libintercom.so", "libbaresip.so", "libre.so"),
            switches = mapOf("camera" to "camera"),
            usedBefore = listOf("network", "microphone", "speaker"),
        ) { IntercomShard() },
        BuiltIn(
            id = "gestures",
            name = "Gestures",
            version = "1.0.1",
            uses = emptyList(),
            packagePrefix = "dev.glassworks.shard.gestures.",
            libraries = emptyList(),
        ) { GesturesShard() },
        BuiltIn(
            id = "nowplaying",
            name = "Now Playing",
            version = "1.0.1",
            uses = listOf("network"),
            packagePrefix = "dev.glassworks.shard.nowplaying.",
            libraries = emptyList(),
        ) { NowPlayingShard() },
        BuiltIn(
            id = "mcp",
            name = "MCP Server",
            version = "1.1.1",
            uses = listOf("network"),
            packagePrefix = "dev.glassworks.shard.mcp.",
            libraries = emptyList(),
        ) { McpShard() },
    )

    /** The built-in shard [id], or null. */
    fun named(id: String): BuiltIn? = ALL.firstOrNull { it.id == id }
}
