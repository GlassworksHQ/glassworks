// SPDX-License-Identifier: MIT
// The shard package format (#940): reads, checks and writes a .gwp, the signed zip a shard ships in. Pure
// Kotlin/JVM, so the dev.glassworks.shard Gradle plugin and the panel's loader share one implementation.
// See README.md in this directory.
plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
    id("glassworks.jvm")
    id("com.toasttab.expediter") version "0.2.0"
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:shard-format, set up in the root build.gradle.kts
}

dependencies {
    implementation(project(":zip-listing"))
    // Ed25519 and SLH-DSA-SHA2-128s (FIPS 205), the two halves of the hybrid signature frame bundles use (#1430).
    // The same version esphome-api ships, so the panel carries one copy.
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

// The panel reads packages with this module on Android 8 (API 26), and lint can't check a JVM module. `expedite`
// checks our classes, and the dependency classes they reach, against API 26's. As in esphome-api, kotlin-stdlib's
// jdk8 classes are skipped: the stdlib loads them only on a JDK.
expediter {
    platform { android { sdk = 26 } }
    ignore { callerStartsWith("kotlin/internal/jdk8/", "kotlin/time/jdk8/") }
    failOnIssues = true
}
tasks.named("test") { dependsOn("expedite") }
// MessageVectorsTest reads the formatter cases every Glassworks message parser passes.
tasks.named<Test>("test") {
    inputs.file(rootProject.file("tools/i18n/message-vectors.json")).withPropertyName("messageVectors")
        .withPathSensitivity(PathSensitivity.NONE)
    systemProperty("glassworks.messageVectors", rootProject.file("tools/i18n/message-vectors.json").path)
}
