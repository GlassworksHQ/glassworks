/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The debug-only shard hook (ShardDebugReceiver) never reaches a release build. AGP compiles a library's `src/debug`
 * only into its debug variant, which a release APK doesn't use, so the hook must live there, entirely: its class and
 * its receiver. Nothing a release build compiles may name it.
 */
class ShardDebugHookTest {
    private val name = "ShardDebugReceiver"

    @Test fun `the hook and its receiver are in the core's debug source set only`() {
        val core = RepoFiles.file("core")
        assertTrue(File(core, "src/debug/java/dev/glassworks/shards/$name.kt").isFile)
        assertTrue(File(core, "src/debug/AndroidManifest.xml").readText().contains("dev.glassworks.shards.$name"))
        // Its receiver needs DUMP, which only the shell holds.
        assertTrue(File(core, "src/debug/AndroidManifest.xml").readText().contains("android.permission.DUMP"))
    }

    @Test fun `a release build's catalog is only the one it ships, and nothing it compiles names the test catalog`() {
        val core = RepoFiles.file("core")
        val debug = File(core, "src/debug/java/dev/glassworks/shards/DebugCatalog.kt").readText()
        val release = File(core, "src/release/java/dev/glassworks/shards/DebugCatalog.kt").readText()
        assertTrue("the debug build reads the test catalog", debug.contains("\"catalog-override.json\""))
        assertTrue("the release build's debugCatalog has nothing to read", release.contains("OfficialCatalog? = null") && !release.contains("File("))
        val found = RepoFiles.modules.flatMap { module ->
            File(module, "src").listFiles().orEmpty()
                .filter { it.isDirectory && it.name !in setOf("debug", "test", "androidTest") && !it.name.startsWith("test") }
                .flatMap { set -> set.walkTopDown().filter { it.isFile && (it.extension in setOf("kt", "java", "xml")) }.toList() }
                .filter { it.readText().contains("catalog-override") || it.readText().contains("shards-test/") }
                .map { RepoFiles.rel(it) }
        }
        assertEquals("a release build could read a test catalog", emptyList<String>(), found)
    }

    @Test fun `nothing a release build compiles names it`() {
        val found = RepoFiles.modules.flatMap { module ->
            File(module, "src").listFiles().orEmpty()
                .filter { it.isDirectory && it.name !in setOf("debug", "test", "androidTest") && !it.name.startsWith("test") }
                .flatMap { set -> set.walkTopDown().filter { it.isFile && (it.extension in setOf("kt", "java", "xml")) }.toList() }
                .filter { it.readText().contains(name) }
                .map { RepoFiles.rel(it) }
        }
        assertEquals("a release build would carry the debug shard hook", emptyList<String>(), found)
    }
}
