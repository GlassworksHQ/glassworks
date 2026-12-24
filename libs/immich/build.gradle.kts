// SPDX-License-Identifier: MIT
// An Immich client (#940): server version, albums, an album's images and their preview renditions, over HTTPS with an
// API key. Pure Kotlin/JVM with no dependencies, so a shard (the Photos screensaver) packs it into its dex and runs it on
// Android 8 and later. See README.md in this directory.
plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
    id("glassworks.jvm")
    id("com.toasttab.expediter") version "0.2.0"
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:immich, set up in the root build.gradle.kts
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

// A shard runs it on Android 8 (API 26), and lint can't check a JVM module: `expedite` checks our classes against API
// 26's, as shard-format does.
expediter {
    platform { android { sdk = 26 } }
    ignore { callerStartsWith("kotlin/internal/jdk8/", "kotlin/time/jdk8/") }
    failOnIssues = true
}
tasks.named("test") { dependsOn("expedite") }
// ImmichContractTest runs against a real server only when CI's immich-contract job gives it one.
tasks.named<Test>("test") {
    for (name in listOf("IMMICH_URL", "IMMICH_API_KEY", "IMMICH_ALBUM", "IMMICH_VERSION")) {
        System.getenv(name)?.let { environment(name, it) }
    }
}
