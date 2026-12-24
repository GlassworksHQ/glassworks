// SPDX-License-Identifier: MIT
// Checks a built .gwp (#941): reads its dex and native libraries and compares what the code does with what the manifest
// says, and with the frames Glassworks runs on. The dev.glassworks.shard plugin runs it as `checkShard`, and the
// marketplace runs the same code on a submission (docs/shards/marketplace.md). Never runs the shard. See README.md.
import java.util.zip.ZipFile

plugins {
    `java-library`
    application
    id("org.jetbrains.kotlin.jvm")
    id("glassworks.jvm")
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:shard-check, set up in the root build.gradle.kts
}

dependencies {
    api(project(":shard-format"))

    testImplementation("junit:junit:4.13.2")
    // The tests dex their own fixtures, with the D8 the shard plugin runs.
    testImplementation("com.android.tools:r8:9.3.28")
}

// Kotlin's standard library as a panel has it (the root build.gradle.kts's coreLibrariesVersion): the classes a shard may
// name without packing them.
val panelStdlib = configurations.create("panelStdlib") { isCanBeConsumed = false; isTransitive = false }
dependencies {
    val version = Regex("""coreLibrariesVersion = "([^"]+)"""").find(rootProject.file("build.gradle.kts").readText())?.groupValues?.get(1)
        ?: throw GradleException("no coreLibrariesVersion in the root build.gradle.kts")
    panelStdlib("org.jetbrains.kotlin:kotlin-stdlib:$version")
}

application { mainClass.set("dev.glassworks.shard.check.MainKt") }

// What the checks compare with comes from the repo, so it can't drift: the SDK's and esphome-api's public API dumps, and
// each frame's own data (frames/<id>/design/frame.json).
val facts = tasks.register<CheckFacts>("checkFacts") {
    sdkApi.set(rootProject.file("libs/shard-sdk/api/shard-sdk.api"))
    esphomeApi.set(rootProject.file("libs/esphome-api/api/esphome-api.api"))
    stdlib.from(panelStdlib)
    frames.from(rootProject.fileTree("frames") { include("*/design/frame.json") })
    outputDir.set(layout.buildDirectory.dir("generated/facts"))
}
sourceSets.main { resources.srcDir(facts) }

abstract class CheckFacts : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val sdkApi: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val esphomeApi: RegularFileProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val stdlib: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val frames: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun write() {
        val dir = outputDir.dir("dev/glassworks/shard/check").get().asFile.apply { deleteRecursively(); mkdirs() }
        // The newest apiVersion, still open. The released ones are frozen as they shipped, in src/main/resources (sdk-1.api is
        // Glassworks 1.2.0's): when 2 is released and 3 begins, its dump goes there too.
        sdkApi.get().asFile.copyTo(File(dir, "sdk-2.api"))
        esphomeApi.get().asFile.copyTo(File(dir, "esphome.api"))
        val kotlin = ZipFile(stdlib.singleFile).use { z ->
            z.entries().asSequence().map { it.name }.filter { it.startsWith("kotlin/") && it.endsWith(".class") }.map { it.removeSuffix(".class") }.sorted().toList()
        }
        File(dir, "kotlin.txt").writeText(kotlin.joinToString("\n", postfix = "\n"))
        val rows = frames.files.sortedBy { it.parentFile.parentFile.name }.map { f ->
            @Suppress("UNCHECKED_CAST")
            val o = groovy.json.JsonSlurper().parse(f) as Map<String, Any?>
            val api = (o["boot"] as? Map<*, *>)?.get("androidApi")
            fun list(k: String) = (o[k] as? List<*>)?.joinToString(",")
            listOf(o["id"], o["name"], api ?: "?", list("abis") ?: "?", list("provides") ?: "?").joinToString("\t")
        }
        if (rows.isEmpty()) throw GradleException("no frames/*/design/frame.json")
        File(dir, "frames.tsv").writeText(rows.joinToString("\n", postfix = "\n"))
    }
}

// The released hello shard, which must stay clean.
tasks.named<Test>("test") {
    val released = rootProject.file("libs/shard-format/src/test/resources/dev/glassworks/shard/format/released-sdk")
    inputs.dir(released).withPropertyName("releasedShards").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("glassworks.releasedShards", released.path)
}
