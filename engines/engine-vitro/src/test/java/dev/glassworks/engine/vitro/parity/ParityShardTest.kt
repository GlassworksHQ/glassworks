/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * -PvitroParityShard=i/n, which CI's vitro-parity-generated matrix runs the generated cases with: each case lands in
 * exactly one shard, by its id alone, and the shards come out about even.
 */
class ParityShardTest {
    /** CI's shard count: pr.yml's VITRO_GENERATED_SHARDS, which vitro-parity-generated's matrix lists 0 .. n-1 of. */
    private val shards: Int by lazy {
        val yml = File(RepoFiles.root, ".github/workflows/pr.yml").readText().substringBefore("\njobs:\n")
        val n = Regex("""(?m)^ {2}VITRO_GENERATED_SHARDS: (\d+)$""").find(yml)?.groupValues?.get(1)
        assertTrue("pr.yml sets no VITRO_GENERATED_SHARDS", n != null)
        n!!.toInt()
    }

    private val generated: List<String> by lazy {
        File(ParityFiles.committed, "corpus").listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .map { it.name.removeSuffix(".json") }
            .filter { id -> listOf("s-*", "x-*", "t-*").any { ParityFiles.matches(it, id) } }
            .sorted()
    }

    @Test
    fun everyGeneratedCaseIsInExactlyOneShard() {
        assertTrue("no generated case in the corpus", generated.size > 100)
        for (id in generated) {
            val holders = (0 until shards).filter { ParityFiles.inShard(id, it to shards) }
            assertEquals(id, listOf(ParityFiles.shardOf(id, shards)), holders)
        }
        val union = (0 until shards).flatMap { i -> generated.filter { ParityFiles.inShard(it, i to shards) } }
        assertEquals(generated, union.sorted())
    }

    @Test
    fun theShardsComeOutAboutEven() {
        val sizes = generated.groupingBy { ParityFiles.shardOf(it, shards) }.eachCount()
        assertEquals((0 until shards).toSet(), sizes.keys)
        val even = generated.size.toDouble() / shards
        for ((i, n) in sizes) assertTrue("shard $i of $shards has $n of ${generated.size} cases", n in (even * 0.8).toInt()..(even * 1.2).toInt())
    }

    @Test
    fun aCasesShardDependsOnItsIdAlone() {
        // CRC-32 of the id's UTF-8 bytes, mod n: Python's zlib.crc32(id.encode()) % n gives the same.
        assertEquals(411129479L % 4, ParityFiles.shardOf("s-tile-base", 4).toLong())
        assertEquals(2501844394L % 4, ParityFiles.shardOf("x-tile-a", 4).toLong())
        assertEquals(3195780754L % 3, ParityFiles.shardOf("clock", 3).toLong())
        // Another case beside it doesn't move it.
        val before = generated.associateWith { ParityFiles.shardOf(it, shards) }
        val after = (generated + "s-a-new-case").associateWith { ParityFiles.shardOf(it, shards) }
        for (id in generated) assertEquals(id, before[id], after[id])
    }

    @Test
    fun withoutAShardEveryCaseIsIn() {
        assertTrue(generated.all { ParityFiles.inShard(it, null) })
        assertTrue(generated.all { ParityFiles.inShard(it, 0 to 1) })
    }

    @Test
    fun aShardIsIOfN() {
        assertEquals(0 to 4, ParityFiles.parseShard("0/4"))
        assertEquals(3 to 4, ParityFiles.parseShard(" 3 / 4 "))
        for (bad in listOf("4/4", "-1/4", "1/0", "1", "a/b", "1/2/3", ""))
            assertThrows(bad, IllegalArgumentException::class.java) { ParityFiles.parseShard(bad) }
    }
}
