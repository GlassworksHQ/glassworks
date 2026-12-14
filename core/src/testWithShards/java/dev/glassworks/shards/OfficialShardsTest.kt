/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.shard.format.ShardKey
import dev.glassworks.shard.format.ShardSigningKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Glassworks' own shard keys, as panels carry them (docs/design/shards/README.md, "Publishing official shards"). */
class OfficialShardsTest {
    @Test fun `every listed key parses, once`() {
        for (line in OfficialShards.KEYS) assertNotNull("not a key line: $line", ShardKey.parse(line))
        assertEquals("no line twice", OfficialShards.KEYS.size, OfficialShards.keys.size)
    }

    @Test fun `a key panels don't list isn't Glassworks'`() {
        val throwaway = ShardSigningKey.generate().publicKey
        assertFalse(OfficialShards.isOfficial(throwaway))
        // A line as the workflow greps for it, the same text SIGNATURE's key line holds.
        assertEquals(throwaway, ShardKey.parse(throwaway.toString()))
    }

    @Test fun `naming Glassworks is a claim, whatever its case`() {
        for (p in listOf("Glassworks", "glassworks labs", "The GLASSWORKS team")) assertTrue(p, OfficialShards.claimsGlassworks(p))
        for (p in listOf("Example Labs", "Glass Works")) assertFalse(p, OfficialShards.claimsGlassworks(p))
    }
}
