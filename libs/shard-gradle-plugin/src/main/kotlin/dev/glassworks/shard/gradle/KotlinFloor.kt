/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

/**
 * Holds a shard's Kotlin to the standard library the panel is guaranteed to have: every Kotlin compile task's
 * `apiVersion` is [ShardPlugin.KOTLIN_API_VERSION], the stdlib this SDK release is built against. The panel provides
 * Kotlin's standard library, and it only grows, so a shard can't call an API newer than a panel on its `apiVersion`
 * has.
 *
 * Kept apart from [ShardPlugin] so the Kotlin Gradle plugin's classes load only when the build has them.
 */
internal object KotlinFloor {
    fun apply(project: Project) {
        val floor = KotlinVersion.fromVersion(ShardPlugin.KOTLIN_API_VERSION)
        project.tasks.withType(KotlinJvmCompile::class.java).configureEach { task ->
            task.compilerOptions.apiVersion.set(floor)
        }
    }

    /** Whether the Kotlin Gradle plugin is on the plugin's class path (the shard's build compiles Kotlin). */
    fun available(): Boolean = try {
        Class.forName("org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile", false, KotlinFloor::class.java.classLoader)
        true
    } catch (_: ClassNotFoundException) {
        false
    } catch (_: LinkageError) {
        false
    }
}
