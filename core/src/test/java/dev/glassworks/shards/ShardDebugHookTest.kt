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
