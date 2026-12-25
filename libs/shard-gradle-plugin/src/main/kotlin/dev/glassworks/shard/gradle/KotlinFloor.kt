/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

/**
 * Holds a shard's Kotlin to what the panel's SDK is built with. Every Kotlin compile task's `apiVersion` is
 * [ShardPlugin.KOTLIN_API_VERSION], the stdlib this SDK release is built against: the panel provides Kotlin's standard
 * library, and it only grows, so a shard can't call an API newer than a panel on its `apiVersion` has. And its
 * `jvmDefault` is the SDK's own, `no-compatibility`: a shard calls `Shard`'s defaulted members as the interface's JVM
 * default methods, never through `DefaultImpls`, which the SDK doesn't have. A build that forces `disable` is refused
 * with a clear error instead of a shard that fails on a panel.
 *
 * Kept apart from [ShardPlugin] so the Kotlin Gradle plugin's classes load only when the build has them.
 */
internal object KotlinFloor {
    fun apply(project: Project) {
        val floor = KotlinVersion.fromVersion(ShardPlugin.KOTLIN_API_VERSION)
        project.tasks.withType(KotlinJvmCompile::class.java).configureEach { task ->
            task.compilerOptions.apiVersion.set(floor)
            task.compilerOptions.jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)
            task.doFirst { check(task) }
        }
    }

    /** Refuses [task] when its build forced another `jvmDefault` mode than the SDK's, by option or compiler argument. */
    fun check(task: KotlinJvmCompile) {
        val forced = task.compilerOptions.freeCompilerArgs.get()
            .any { it.replace("-X", "-").startsWith("-jvm-default=") && !it.endsWith("=no-compatibility") }
        if (task.compilerOptions.jvmDefault.get() != JvmDefaultMode.NO_COMPATIBILITY || forced) {
            throw GradleException(
                "${task.path}: a shard compiles with -jvm-default=no-compatibility, as the shard SDK does: its defaulted " +
                    "members are JVM default methods, and the SDK has no DefaultImpls. Remove the jvmDefault setting.",
            )
        }
    }

    /** The version of the build's Kotlin, or null when it has none or doesn't say. */
    fun version(): String? = if (!available()) null else runCatching {
        KotlinVersion::class.java.classLoader.getResourceAsStream("project.properties")?.use { s -> java.util.Properties().apply { load(s) }.getProperty("project.version") }
    }.getOrNull()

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
