/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.shard.ShardAssets
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.net.URLClassLoader
import java.nio.file.Files

/** A shard reads its own assets, and nothing outside them. */
class ShardAssetFilesTest {
    private val dir: File = Files.createTempDirectory("shard-assets").toFile().apply { deleteOnExit() }

    private fun refuses(assets: ShardAssets, vararg paths: String) {
        for (p in paths) {
            try {
                assets.open(p).close()
                fail("$p opened")
            } catch (expected: FileNotFoundException) {
            }
        }
    }

    @Test fun `an installed shard reads its extracted assets folder`() {
        val root = File(dir, "hello/1.0.0/assets").apply { mkdirs() }
        File(root, "images").mkdirs()
        File(root, "images/wave.png").writeBytes(byteArrayOf(1, 2, 3))
        File(root, "notes.txt").writeText("hi")
        File(root.parentFile, "classes.dex").writeText("dex")
        val assets = ShardAssetFiles.Folder(root)
        assertEquals(listOf("images", "notes.txt"), assets.list(""))
        assertEquals(listOf("wave.png"), assets.list("images"))
        assertEquals(emptyList<String>(), assets.list("missing"))
        assertEquals(emptyList<String>(), assets.list(".."))
        assertEquals(listOf<Byte>(1, 2, 3), assets.open("images/wave.png").use { it.readBytes().toList() })
        refuses(assets, "missing.png", "../classes.dex", "/notes.txt", "images", "images/../notes.txt", "")
    }

    @Test fun `a link in the assets folder is never followed`() {
        val root = File(dir, "linked/assets").apply { mkdirs() }
        val outside = File(dir, "secret.txt").apply { writeText("not yours") }
        Files.createSymbolicLink(File(root, "secret.txt").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "up").toPath(), dir.toPath())
        val assets = ShardAssetFiles.Folder(root)
        assertEquals(emptyList<String>(), assets.list(""))
        assertEquals(emptyList<String>(), assets.list("up"))
        refuses(assets, "secret.txt", "up/secret.txt")
    }

    @Test fun `a shard without an assets folder has none`() {
        val assets = ShardAssetFiles.Folder(File(dir, "none/assets"))
        assertEquals(emptyList<String>(), assets.list(""))
        refuses(assets, "x.png")
        assertEquals(emptyList<String>(), ShardAssetFiles.NONE.list(""))
        refuses(ShardAssetFiles.NONE, "x.png")
    }

    @Test fun `a built-in shard reads the assets its index lists`() {
        val base = File(dir, "res/dev/glassworks/shards/builtin/hello/assets").apply { mkdirs() }
        File(base, "images").mkdirs()
        File(base, "images/wave.png").writeBytes(byteArrayOf(4))
        File(base, "notes.txt").writeText("hi")
        File(base, "unlisted.txt").writeText("no")
        // The shard's own index.txt is an asset like any other: the build's index sits beside the folder.
        File(base, "index.txt").writeText("the shard's own")
        File(base.parentFile, "assets.txt").writeText("images/wave.png\nindex.txt\nnotes.txt\n../escape\n")
        URLClassLoader(arrayOf(File(dir, "res").toURI().toURL()), null).use { loader ->
            val assets = ShardAssetFiles.Resources("dev/glassworks/shards/builtin/hello/assets", loader)
            assertEquals(listOf("images", "index.txt", "notes.txt"), assets.list(""))
            assertEquals(listOf("wave.png"), assets.list("images"))
            assertEquals(emptyList<String>(), assets.list("../"))
            assertEquals(listOf<Byte>(4), assets.open("images/wave.png").use { it.readBytes().toList() })
            assertEquals("the shard's own", assets.open("index.txt").use { it.readBytes().toString(Charsets.UTF_8) })
            refuses(assets, "unlisted.txt", "../escape", "images")
            assertEquals(emptyList<String>(), ShardAssetFiles.Resources("dev/glassworks/shards/builtin/none/assets", loader).list(""))
        }
    }
}
