// SPDX-License-Identifier: MIT
plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
    id("glassworks.jvm")
    id("com.toasttab.expediter") version "0.2.0"
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

expediter {
    platform { android { sdk = 26 } }
    ignore { callerStartsWith("kotlin/internal/jdk8/", "kotlin/time/jdk8/") }
    failOnIssues = true
}
tasks.named("test") { dependsOn("expedite") }
