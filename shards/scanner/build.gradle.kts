// SPDX-License-Identifier: MIT
// The Scanner shard (#941). See README.md.
plugins {
    id("com.android.library") version "9.3.3"
    id("dev.glassworks.shard") version "0.1.0"
}

android {
    namespace = "dev.glassworks.shard.scanner"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig.minSdk = 26
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

shard {
    id = "scanner"
    name = "Scanner"
    version = "0.1.0"
    publisher = "Glassworks"
    main = "dev.glassworks.shard.scanner.ScannerShard"
    // All it uses is in SDK 1, so Glassworks 1.2 can run it.
    apiVersion = 1
    uses = listOf("camera")
    requires = listOf("camera")
}

dependencies {
    compileOnly("dev.glassworks:shard-sdk:0.1.0")
    // Reads and draws codes. Its core only: no Android parts. Apache-2.0 (THIRD-PARTY-NOTICES.md).
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("dev.glassworks:shard-sdk-testing:0.1.0")
    testImplementation("org.robolectric:robolectric:4.17")
}

tasks.withType<Test>().configureEach {
    // Robolectric's Android jars, from Google's mirror of Maven Central (Central answers bursts with 429s).
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
}
