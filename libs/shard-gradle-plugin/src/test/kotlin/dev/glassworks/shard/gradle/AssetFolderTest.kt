/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import dev.glassworks.shard.format.ShardPackage
import org.gradle.api.GradleException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

/** The assets folder becomes `assets/<path>` files, or the build says which rule a file breaks. */
class AssetFolderTest {
    private val root: File = Files.createTempDirectory("assets").toFile().apply { deleteOnExit() }

    private fun file(path: String, bytes: Int = 1) = File(root, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(bytes)) }

    private fun refused(contains: String) {
        try {
            AssetFolder.collect(root)
            fail("not refused; expected '$contains'")
        } catch (e: GradleException) {
            assertTrue("'${e.message}' should say '$contains'", e.message!!.contains(contains))
        }
    }

    @Test fun `no folder, no assets`() {
        assertEquals(emptyMap<String, File>(), AssetFolder.collect(File(root, "missing")))
    }

    @Test fun `each file becomes assets and its path, sorted`() {
        val wave = file("wave.png")
        val chime = file("sounds/chime-1.ogg")
        File(root, "empty").mkdirs()
        assertEquals(mapOf("assets/sounds/chime-1.ogg" to chime, "assets/wave.png" to wave), AssetFolder.collect(root))
        assertTrue(AssetFolder.collect(root).keys.all { ShardPackage.allowedPath(it) })
    }

    @Test fun `a name the panel would refuse fails the build`() {
        file(".DS_Store")
        refused("assets/.DS_Store: an asset's folders and name are letters, digits")
    }

    @Test fun `a path too deep fails the build`() {
        file("a/b/c/d/e/f/g/h/i.png")
        refused("at most 8 deep")
    }

    @Test fun `a link fails the build`() {
        val outside = Files.createTempFile("outside", ".txt").toFile()
        Files.createSymbolicLink(File(root, "secret.txt").toPath(), outside.toPath())
        refused("assets/secret.txt is a link")
    }

    @Test fun `names that differ only in case fail the build`() {
        file("Wave.png")
        file("wave.png")
        // A file system that ignores case keeps one: nothing to refuse there.
        if (root.list()!!.size == 2) refused("assets/Wave.png and assets/wave.png differ only in case")
    }

    @Test fun `more than 16 MB fails the build`() {
        RandomAccessFile(File(root, "big.bin"), "rw").use { it.setLength(ShardPackage.MAX_ASSETS) }
        assertEquals(1, AssetFolder.collect(root).size)
        file("one-more.bin")
        refused("more than the 16 MB a shard may carry")
    }
}
