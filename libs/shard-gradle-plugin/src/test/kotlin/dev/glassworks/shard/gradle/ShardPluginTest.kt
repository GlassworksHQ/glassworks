/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import dev.glassworks.shard.format.ShardManifest
import org.gradle.api.internal.project.ProjectInternal
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * The plugin's set-up, without Android. The whole build (D8, signing, the package) runs on the hello shard in CI
 * (pr.yml, libs-publish), against these libraries from mavenLocal.
 */
class ShardPluginTest {
    @Test fun `the shard block's defaults`() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("dev.glassworks.shard")
        val shard = project.extensions.getByType(ShardExtension::class.java)
        assertEquals(ShardManifest.API_VERSION, shard.apiVersion.get())
        assertEquals("1.2.0", shard.minApp.get())
        assertEquals(emptyList<String>(), shard.uses.get())
        assertEquals(File(project.projectDir, "src/main/shard/icon.svg"), shard.icon.get().asFile)
        assertEquals(File(project.projectDir, "src/main/shard/words"), shard.words.get().asFile)
        assertEquals(File(project.projectDir, "src/main/shard/assets"), shard.assets.get().asFile)
        // The signing key lives in the Gradle user home, not the project (ProjectBuilder keeps its own home in a temp dir).
        assertEquals(File(project.gradle.gradleUserHomeDir, "glassworks/shard-signing.key"), shard.signingKey.get().asFile)
    }

    @Test fun `D8 is resolved from its own configuration, at AGP's version`() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("dev.glassworks.shard")
        val d8 = project.configurations.getByName(ShardPlugin.D8_CONFIGURATION)
        assertTrue(d8.isCanBeResolved && !d8.isCanBeConsumed)
        // The default dependency appears when the configuration is resolved; its version is the one AGP 9.3 carries.
        assertEquals("9.3.28", ShardPlugin.D8_VERSION)
    }

    @Test fun `a module without the Android library plugin is refused, saying so`() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("dev.glassworks.shard")
        try {
            (project as ProjectInternal).evaluate()
            fail("evaluated without com.android.library")
        } catch (e: Exception) {
            val messages = generateSequence<Throwable>(e) { it.cause }.mapNotNull { it.message }.joinToString(" / ")
            assertTrue(messages, messages.contains("apply com.android.library"))
        }
    }

    @Test fun `what the panel provides stays out of the dex`() {
        for (m in listOf("dev.glassworks:shard-sdk", "dev.glassworks:esphome-api", "org.jetbrains.kotlin:kotlin-stdlib")) {
            assertTrue(m, m in ShardPlugin.PROVIDED)
        }
    }
}
