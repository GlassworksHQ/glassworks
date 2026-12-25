/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shards CI's vitro-parity-generated draws the generated cases in (ParityShards.kt): each case lands in exactly one,
 * by its id alone, they come out about even, and each has its two test classes.
 */
class ParityShardTest {
    private val shards = ParityFiles.SHARDS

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
            val holders = (0 until shards).filter { ParityFiles.inShard(id, it) }
            assertEquals(id, listOf(ParityFiles.shardOf(id, shards)), holders)
        }
        val union = (0 until shards).flatMap { i -> generated.filter { ParityFiles.inShard(it, i) } }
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
    }

    /** A shard without its class would leave its cases out of CI without a word; one class twice, draw them twice. */
    @Test
    fun everyShardHasItsClasses() {
        for (base in listOf(VitroParityHarnessTest::class.java, VitroA11yCorpusTest::class.java)) {
            val name = base.name.removeSuffix("Test")
            val drawn = (0 until shards).map { i ->
                val c = Class.forName("${name}Shard${i}Test")
                assertEquals(c.name, base, c.superclass)
                c.getDeclaredMethod("getShard").invoke(c.getConstructor().newInstance())
            }
            assertEquals(name, (0 until shards).toList(), drawn)
            assertThrows("${name}Shard${shards}Test", ClassNotFoundException::class.java) { Class.forName("${name}Shard${shards}Test") }
        }
    }
}
