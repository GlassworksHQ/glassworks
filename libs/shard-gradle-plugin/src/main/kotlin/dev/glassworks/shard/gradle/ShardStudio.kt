/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.util.Properties
import javax.inject.Inject

/**
 * Runs Shard Studio (shard-studio) until it's stopped: the shard on a simulated panel in the browser, compiled and
 * reloaded by Studio itself when a file is saved. It needs no Android device and signs nothing.
 */
@DisableCachingByDefault(because = "It runs until you stop it")
public abstract class ShardStudio : DefaultTask() {
    /** manifest.json's `id`. */
    @get:Input public abstract val shardId: Property<String>

    /** manifest.json's `name`. */
    @get:Input public abstract val shardName: Property<String>

    /** manifest.json's `version`. */
    @get:Input public abstract val shardVersion: Property<String>

    /** manifest.json's `main`. */
    @get:Input public abstract val mainClass: Property<String>

    /** manifest.json's `uses`. */
    @get:Input public abstract val uses: ListProperty<String>

    /** The Kotlin and Java source folders Studio watches. */
    @get:Internal public abstract val sources: ConfigurableFileCollection

    /** The words folder. */
    @get:Internal public abstract val words: DirectoryProperty

    /** The assets folder. */
    @get:Internal public abstract val assetsDir: DirectoryProperty

    /** The icon. */
    @get:Internal public abstract val icon: RegularFileProperty

    /** The shard's own libraries, as its package carries them. */
    @get:Classpath public abstract val libraries: ConfigurableFileCollection

    /** What the shard compiles against. */
    @get:Classpath public abstract val compileClasspath: ConfigurableFileCollection

    /** Studio and what it runs on. */
    @get:Classpath public abstract val studio: ConfigurableFileCollection

    /** `android.jar`, which Robolectric's runner looks up before its own Android is there. */
    @get:Classpath public abstract val androidJar: ConfigurableFileCollection

    /** The Kotlin compiler. */
    @get:Classpath public abstract val compiler: ConfigurableFileCollection

    /** The module's folder. */
    @get:Internal public abstract val projectDir: DirectoryProperty

    /** Studio's folder, under the build folder. */
    @get:Internal public abstract val workDir: DirectoryProperty

    /** The port of its page. */
    @get:Input public abstract val port: Property<Int>

    /** Runs Studio. */
    @get:Inject public abstract val exec: ExecOperations

    /** Runs it until it's stopped. */
    @TaskAction
    public fun run() {
        val work = workDir.get().asFile.apply { mkdirs() }
        val config = File(work, "studio.properties")
        val properties = Properties()
        fun files(c: Iterable<File>) = c.joinToString(File.pathSeparator) { it.path }
        properties.putAll(
            mapOf(
                "id" to shardId.get(), "name" to shardName.get(), "version" to shardVersion.get(), "main" to mainClass.get(),
                "uses" to uses.get().joinToString(","), "project" to projectDir.get().asFile.path, "sources" to files(sources.files.distinct()),
                "words" to words.get().asFile.path, "assets" to assetsDir.get().asFile.path, "icon" to icon.get().asFile.path,
                "libraries" to files(libraries), "classpath" to files(compileClasspath), "compiler" to files(compiler),
                "work" to work.path, "port" to port.get().toString(),
            ),
        )
        config.outputStream().use { properties.store(it, null) }
        exec.javaexec { spec ->
            spec.classpath(studio, androidJar)
            spec.mainClass.set("dev.glassworks.shard.studio.MainKt")
            spec.workingDir(projectDir)
            spec.systemProperty("shard.studio.config", config.path)
            // Robolectric's Android, from Google's mirror of Maven Central: Central answers bursts with 429s.
            spec.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
            // What Gradle opens for tests, which Robolectric counts on.
            for (p in listOf("java.lang", "java.lang.reflect", "java.util", "java.io", "java.net", "java.text", "sun.nio.ch")) spec.jvmArgs("--add-opens=java.base/$p=ALL-UNNAMED")
            spec.jvmArgs("-Xmx1g", "-Dfile.encoding=UTF-8")
        }
    }
}
