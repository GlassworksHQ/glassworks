/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The README's examples, compiled and run. Keep them in sync with README.md (the readmeSnippets task checks). */
class ReadmeExampleTest {
    fun check(file: File, pinned: ShardKey?): String {
        val shard = ShardPackage.open(file, expectedKey = pinned)
        val panel = ShardPanel(apiVersion = 1, appVersion = "1.2.0", sdkInt = 27, abi = "armeabi-v7a")
        shard.installableOn(panel)?.let { return "Can't install: ${it.message}" }
        return "${shard.manifest.name} ${shard.manifest.version}, key ${shard.publisher.fingerprint}"
    }

    fun build(out: File, classes: File, icon: File, english: File) {
        val key = ShardSigningKey.generate()
        val manifest = ShardManifest(
            id = "hello", name = "Hello", version = "1.0.0", publisher = "Example",
            main = "com.example.hello.HelloShard", apiVersion = 1, minApp = "1.2.0", minSdk = 26,
            abis = emptyList(), uses = emptyList(),
        )
        val files = mapOf("classes.dex" to classes, "icon.svg" to icon, "words/en.json" to english)
        ShardPackageWriter.write(out, manifest, files, key)
    }

    @Test fun `the examples build a package and check it`() {
        val dir = Packages.tempDir()
        val src = Packages.files(dir)
        val out = File(dir, "hello-1.0.0.gwp")
        build(out, src.getValue("classes.dex"), src.getValue("icon.svg"), src.getValue("words/en.json"))
        val said = check(out, pinned = null)
        assertTrue(said, said.startsWith("Hello 1.0.0, key "))
        val publisher = ShardPackage.open(out).publisher
        assertEquals(said, check(out, pinned = publisher))
    }
}
