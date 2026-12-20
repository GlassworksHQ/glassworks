/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.hello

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
 * Keep a test like this in your own shard. build.gradle.kts passes the package's path and what shard { } says it is.
 */
class HelloPackageTest {
    private fun property(name: String) = requireNotNull(System.getProperty(name)) { "run it with Gradle, which sets $name" }
    private val file = File(property("shard.package"))
    private val main = property("shard.main")

    @Test fun `the package opens and checks out`() {
        val shard = ShardPackage.open(file)
        assertEquals(property("shard.id"), shard.manifest.id)
        assertEquals(property("shard.version"), shard.manifest.version)
        assertEquals(main, shard.manifest.main)
        assertEquals(26, shard.manifest.minSdk)
        assertEquals(listOf("de", "en"), shard.languages)
        // Its one asset, as src/main/shard/assets has it.
        assertEquals(listOf("assets/wave.png"), shard.assets.map { it.path })
        // No native code, so every panel can install it.
        assertEquals(emptyList<String>(), shard.manifest.abis)
        assertNull(shard.installableOn(ShardPanel(apiVersion = 1, appVersion = "1.2.0", sdkInt = 27, abi = "armeabi-v7a")))
        assertNull(shard.installableOn(ShardPanel(apiVersion = 1, appVersion = "1.2.0", sdkInt = 35, abi = "arm64-v8a")))
        // It opens again pinned to the key that signed it.
        assertEquals(shard.publisher, ShardPackage.open(file, expectedKey = shard.publisher).publisher)
    }

    @Test fun `the dex has the shard's classes and none of what the panel provides`() {
        val classes = ZipFile(file).use { z -> Dex.classes(z.getInputStream(z.getEntry("classes.dex")).readBytes()) }
        assertTrue(classes.toString(), "L${main.replace('.', '/')};" in classes)
        // The shard's own package may sit under dev.glassworks.shard, as the template's does; the SDK's classes may not.
        val own = "L" + main.substringBeforeLast('.').replace('.', '/') + "/"
        val provided = classes.filter {
            !it.startsWith(own) && (it.startsWith("Lkotlin/") || it.startsWith("Ldev/glassworks/shard/") || it.startsWith("Ldev/glassworks/esphome/"))
        }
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
