// SPDX-License-Identifier: MIT
// The dev.glassworks.shard Gradle plugin (#940): turns an Android library module into a signed .gwp shard package. See
// README.md in this directory, and docs/shards-authoring.md.
plugins {
    `java-gradle-plugin`
    id("org.jetbrains.kotlin.jvm")
    id("glassworks.jvm")
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:shard-gradle-plugin and its plugin marker, set up in the root build.gradle.kts
}

// AGP's API, which the plugin compiles against: the shard's build brings the AGP it runs on. The version the repo builds with.
val agpVersion: String = Regex("""id\("com\.android\.library"\) version "([^"]+)"""")
    .find(rootProject.file("build.gradle.kts").readText())?.groupValues?.get(1)
    ?: throw GradleException("no com.android.library version in the root build.gradle.kts")

// The Kotlin Gradle plugin's API, for KotlinFloor: a shard's build brings its own (AGP's built-in Kotlin).
val kgpVersion: String = Regex("""id\("org\.jetbrains\.kotlin\.jvm"\) version "([^"]+)"""")
    .find(rootProject.file("build.gradle.kts").readText())?.groupValues?.get(1)
    ?: throw GradleException("no org.jetbrains.kotlin.jvm version in the root build.gradle.kts")

dependencies {
    implementation(project(":shard-format"))
    implementation(project(":shard-check"))
    compileOnly("com.android.tools.build:gradle-api:$agpVersion")
    compileOnly("org.jetbrains.kotlin:kotlin-gradle-plugin-api:$kgpVersion")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.android.tools.build:gradle-api:$agpVersion")
    testImplementation("org.jetbrains.kotlin:kotlin-gradle-plugin:$kgpVersion")
}

// The version of Shard Studio released with this plugin, which shardStudio runs.
val studioFile = tasks.register("studioVersion") {
    val version = providers.fileContents(rootProject.layout.projectDirectory.file("libs/shard-studio/gradle.properties")).asText
        .map { Regex("""(?m)^version=(\S+)""").find(it)?.groupValues?.get(1) ?: throw GradleException("libs/shard-studio has no version") }
    val out = layout.buildDirectory.dir("generated/studio")
    inputs.property("version", version)
    outputs.dir(out)
    doLast { out.get().file("dev/glassworks/shard/gradle/studio.version").asFile.apply { parentFile.mkdirs() }.writeText(version.get()) }
}
sourceSets.main { resources.srcDir(studioFile) }

gradlePlugin {
    website.set("https://github.com/GlassworksHQ/glassworks/blob/main/docs/shards-authoring.md")
    vcsUrl.set("https://github.com/GlassworksHQ/glassworks")
    plugins {
        create("shard") {
            id = "dev.glassworks.shard"
            implementationClass = "dev.glassworks.shard.gradle.ShardPlugin"
            displayName = "Glassworks shard"
            description = "Builds a Glassworks shard: an Android library module, dexed, signed and packaged as a .gwp."
        }
    }
}

// ShardPluginTest checks KOTLIN_API_VERSION against the stdlib the libraries are built for (coreLibrariesVersion).
tasks.named<Test>("test") {
    systemProperty(
        "glassworks.coreLibrariesVersion",
        Regex("""coreLibrariesVersion = "([^"]+)"""").find(rootProject.file("build.gradle.kts").readText())?.groupValues?.get(1)
            ?: throw GradleException("no coreLibrariesVersion in the root build.gradle.kts"),
    )
}
