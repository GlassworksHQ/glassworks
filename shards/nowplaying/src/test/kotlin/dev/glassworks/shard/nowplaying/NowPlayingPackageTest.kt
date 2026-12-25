/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Opens the package this build made, as a panel will: its signature, layout, manifest and words must all check out.
 * Keep a test like this in your own shard.
 */
class NowPlayingPackageTest {
    private val file = File(System.getProperty("nowplaying.package") ?: "build/outputs/shard/nowplaying-1.0.0.gwp")

    @Test fun `the package opens and checks out`() {
        val shard = ShardPackage.open(file)
        assertEquals("nowplaying", shard.manifest.id)
        assertEquals("1.0.0", shard.manifest.version)
        assertEquals("dev.glassworks.shard.nowplaying.NowPlayingShard", shard.manifest.main)
        assertEquals(26, shard.manifest.minSdk)
        assertEquals("it says it uses the network", listOf("network"), shard.manifest.uses)
        assertEquals(listOf("de", "en", "es", "fr", "it", "nl", "pl", "pt-BR", "sv"), shard.languages.sorted())
        // No native code, so every panel can install it.
        assertEquals(emptyList<String>(), shard.manifest.abis)
        assertNull(shard.installableOn(ShardPanel(apiVersion = 2, appVersion = "1.2.0", sdkInt = 27, abi = "armeabi-v7a")))
        assertNull(shard.installableOn(ShardPanel(apiVersion = 2, appVersion = "1.2.0", sdkInt = 35, abi = "arm64-v8a")))
        // A panel whose SDK lacks the full screen and the media players says so when installing, and doesn't crash.
        assertEquals(dev.glassworks.shard.format.ShardRefusal.Kind.API_VERSION,
            shard.installableOn(ShardPanel(apiVersion = 1, appVersion = "1.2.0", sdkInt = 35, abi = "arm64-v8a"))?.kind)
        // It opens again pinned to the key that signed it.
        assertEquals(shard.publisher, ShardPackage.open(file, expectedKey = shard.publisher).publisher)
    }

    @Test fun `the dex has the shard's classes and none of what the panel provides`() {
        val classes = ZipFile(file).use { z -> Dex.classes(z.getInputStream(z.getEntry("classes.dex")).readBytes()) }
        assertTrue(classes.toString(), "Ldev/glassworks/shard/nowplaying/NowPlayingShard;" in classes)
        val provided = classes.filter { it.startsWith("Lkotlin/") || it.startsWith("Ldev/glassworks/shard/") && !it.startsWith("Ldev/glassworks/shard/nowplaying/") || it.startsWith("Ldev/glassworks/esphome/") }
        assertEquals("the panel provides these", emptyList<String>(), provided)
    }
}

/** Just enough of the dex format to list the classes a dex file defines. */
private object Dex {
    fun classes(dex: ByteArray): List<String> {
        fun u32(at: Int) = (dex[at].toInt() and 0xFF) or ((dex[at + 1].toInt() and 0xFF) shl 8) or
            ((dex[at + 2].toInt() and 0xFF) shl 16) or ((dex[at + 3].toInt() and 0xFF) shl 24)
        require(String(dex, 0, 4, Charsets.ISO_8859_1) == "dex\n") { "not a dex file" }
        val stringIds = u32(0x3C)
        val typeIds = u32(0x44)
        val classDefsSize = u32(0x60)
        val classDefs = u32(0x64)
        fun string(index: Int): String {
            var at = u32(stringIds + 4 * index)
            while (dex[at].toInt() and 0x80 != 0) at++ // the uleb128 length
            at++
            val end = generateSequence(at) { it + 1 }.first { dex[it].toInt() == 0 }
            return String(dex, at, end - at, Charsets.UTF_8)
        }
        return List(classDefsSize) { n -> string(u32(typeIds + 4 * u32(classDefs + 32 * n))) }
    }
}
