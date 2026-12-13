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

dependencies {
    implementation(project(":shard-format"))
    compileOnly("com.android.tools.build:gradle-api:$agpVersion")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.android.tools.build:gradle-api:$agpVersion")
}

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
