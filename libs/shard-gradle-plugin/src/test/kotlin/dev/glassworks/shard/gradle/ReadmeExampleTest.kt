/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Test

/** The README's Kotlin example, compiled and run. Keep it in sync with README.md (the readmeSnippets task checks). */
class ReadmeExampleTest {
    fun configure(project: Project) {
        project.pluginManager.apply("dev.glassworks.shard")
        project.extensions.configure(ShardExtension::class.java) { shard ->
            shard.id.set("hello")
            shard.name.set("Hello")
            shard.version.set("1.0.0")
            shard.publisher.set("Example")
            shard.main.set("com.example.hello.HelloShard")
        }
    }

    @Test fun `the example configures the shard block`() {
        val project = ProjectBuilder.builder().build()
        configure(project)
        val shard = project.extensions.getByType(ShardExtension::class.java)
        assertEquals("hello", shard.id.get())
        assertEquals("com.example.hello.HelloShard", shard.main.get())
    }
}
