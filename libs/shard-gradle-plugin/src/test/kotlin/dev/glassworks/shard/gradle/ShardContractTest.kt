/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The contract between a shard and the panel: only the SDK, esphome-api and Kotlin's standard library come from the
 * panel, and the shard's Kotlin stays within the stdlib this SDK release is built against.
 */
class ShardContractTest {
    @Test fun `the panel provides only the SDK, esphome-api and Kotlin's standard library`() {
        assertTrue("dev.glassworks:shard-sdk" in ShardPlugin.PROVIDED)
        assertTrue("dev.glassworks:esphome-api" in ShardPlugin.PROVIDED)
        assertTrue("org.jetbrains.kotlin:kotlin-stdlib" in ShardPlugin.PROVIDED)
        val others = ShardPlugin.PROVIDED.filterNot { it.startsWith("dev.glassworks:") || it.startsWith("org.jetbrains") }
        assertEquals("Bouncy Castle and the rest stay private to the panel", emptyList<String>(), others)
    }

    @Test fun `Bouncy Castle that only comes through the SDK stays out, and declared Bouncy Castle is packed`() {
        val repo = Files.createTempDirectory("shard-repo").toFile()
        module(repo, "org.bouncycastle", "bcprov-jdk18on", "1.80")
        module(repo, "dev.glassworks", "esphome-api", "0.2.0", "org.bouncycastle:bcprov-jdk18on:1.80")
        module(repo, "dev.glassworks", "shard-sdk", "0.1.0", "dev.glassworks:esphome-api:0.2.0")
        module(repo, "com.example", "parser", "1.0", "org.bouncycastle:bcprov-jdk18on:1.80")

        fun packed(vararg deps: String): Set<String> {
            val project = ProjectBuilder.builder().build()
            project.repositories.maven { it.setUrl(repo.toURI()) }
            val c = project.configurations.create("runtime")
            for (d in deps) project.dependencies.add("runtime", d)
            return ShardPlugin.packedModules(c)
        }

        // The SDK by mistake on the runtime classpath: none of it, nor what it brings, goes in the dex.
        assertEquals(emptySet<String>(), packed("dev.glassworks:shard-sdk:0.1.0"))
        // Declared directly, Bouncy Castle is the shard's own and is packed.
        assertEquals(setOf("org.bouncycastle:bcprov-jdk18on"), packed("dev.glassworks:shard-sdk:0.1.0", "org.bouncycastle:bcprov-jdk18on:1.80"))
        // So is Bouncy Castle that one of the shard's own libraries needs.
        assertEquals(setOf("com.example:parser", "org.bouncycastle:bcprov-jdk18on"), packed("com.example:parser:1.0"))
    }

    @Test fun `the Kotlin floor is the stdlib the SDK is built against`() {
        val core = System.getProperty("glassworks.coreLibrariesVersion") ?: return
        assertEquals(core.split('.').take(2).joinToString("."), ShardPlugin.KOTLIN_API_VERSION)
    }

    @Test fun `a shard's Kotlin compiles at the floor's apiVersion`() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("org.jetbrains.kotlin.jvm")
        project.pluginManager.apply("dev.glassworks.shard")
        val compile = project.tasks.withType(KotlinJvmCompile::class.java).getByName("compileKotlin")
        assertEquals(KotlinVersion.fromVersion(ShardPlugin.KOTLIN_API_VERSION), compile.compilerOptions.apiVersion.get())
    }

    @Test fun `a shard compiles in the SDK's jvm-default mode, and a build that forces disable is refused`() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("org.jetbrains.kotlin.jvm")
        project.pluginManager.apply("dev.glassworks.shard")
        val compile = project.tasks.withType(KotlinJvmCompile::class.java).getByName("compileKotlin")
        assertEquals(JvmDefaultMode.NO_COMPATIBILITY, compile.compilerOptions.jvmDefault.get())
        // An author who sets disable: the check before compiling says why it's refused.
        KotlinFloor.check(compile)
        compile.compilerOptions.jvmDefault.set(JvmDefaultMode.DISABLE)
        try {
            KotlinFloor.check(compile)
            org.junit.Assert.fail("compiled in disable mode")
        } catch (e: org.gradle.api.GradleException) {
            assertTrue(e.message, e.message!!.contains("no-compatibility"))
        }
        compile.compilerOptions.jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)
        compile.compilerOptions.freeCompilerArgs.add("-Xjvm-default=disable")
        try {
            KotlinFloor.check(compile)
            org.junit.Assert.fail("compiled with -Xjvm-default=disable")
        } catch (_: org.gradle.api.GradleException) {
        }
    }

    /** A module with a POM and an empty jar in the file repository [repo]. */
    private fun module(repo: File, group: String, name: String, version: String, vararg deps: String) {
        val dir = File(repo, "${group.replace('.', '/')}/$name/$version").apply { mkdirs() }
        val dependencies = deps.joinToString("") { d ->
            val (g, a, v) = d.split(':')
            "<dependency><groupId>$g</groupId><artifactId>$a</artifactId><version>$v</version></dependency>"
        }
        File(dir, "$name-$version.pom").writeText(
            """<?xml version="1.0"?><project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>""" +
                "<groupId>$group</groupId><artifactId>$name</artifactId><version>$version</version>" +
                "<dependencies>$dependencies</dependencies></project>",
        )
        java.util.zip.ZipOutputStream(File(dir, "$name-$version.jar").outputStream()).use { it.putNextEntry(java.util.zip.ZipEntry("META-INF/MANIFEST.MF")); it.closeEntry() }
    }
}
