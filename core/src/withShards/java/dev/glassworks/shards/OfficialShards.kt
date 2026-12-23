/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.shard.format.ShardKey

/**
 * The shards Glassworks publishes itself (#940, docs/design/shards/README.md, "Publishing official shards"): signed in
 * the `shard-sign.yml` workflow with Glassworks' own shard key, whose public half every panel carries here. A shard
 * signed with one of these keys is marked "From Glassworks" on the install screen and on the Shards page, and, like
 * any shard, is pinned to its key from its first install.
 *
 * What counts is the key alone. A manifest's `publisher` is whatever its author typed, so a shard that names
 * Glassworks without one of these keys is said not to be from Glassworks ([claimsGlassworks]).
 */
object OfficialShards {
    /**
     * Glassworks' shard keys' public halves, each as a package's SIGNATURE gives it (`<ed25519 hex> <slh-dsa hex>`,
     * [ShardKey.toString]). Made as docs/releasing.md, "3d. The shard signing key" says; a rotated key's line stays,
     * so shards it signed keep their mark.
     */
    val KEYS: List<String> = listOf(
        // Glassworks shard key 1, made 2026-12-13. Fingerprint 2b37 faca 3f59 de7d 2f8f f2d7 f2c8 568f.
        key(
            ed25519 = "3b6d692b6a7921ccc1706b8db5ce55a561b618cc7c9ee015556410c4fc567787",
            slhDsa = "dcee7cc20c18e3bb7bc488b2a3606d7794579206f4c31b2744ca2f933bebffb7",
        ),
    )

    /** One key's line from its two public halves, in hex: what a package's SIGNATURE gives as its `key`. */
    private fun key(ed25519: String, slhDsa: String): String = "$ed25519 $slhDsa"

    /** [KEYS], parsed. A line that doesn't parse is left out (OfficialShardsTest fails on one). */
    val keys: Set<ShardKey> by lazy { KEYS.mapNotNull(ShardKey::parse).toSet() }

    /** Whether [key] is one of Glassworks' own. */
    fun isOfficial(key: ShardKey): Boolean = key in keys

    /** Whether a manifest's [publisher] names Glassworks: a claim only one of [keys] backs. */
    fun claimsGlassworks(publisher: String): Boolean = publisher.contains("glassworks", ignoreCase = true)
}
