// An AirPlay 1 (RAOP) audio receiver for Android: the RTSP session, the RSA and AES keys, Apple Lossless and the
// RTP audio, control and timing channels, plus AirPlay 2 groundwork (binary plists, transient pairing, the encrypted
// RTSP channel) that isn't switched on yet. No Pane API: the app's music pane wraps it. See README.md here.
plugins {
    id("com.android.library")
    id("glassworks.android")
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:raop, set up in the root build.gradle.kts
}

android {
    namespace = "dev.glassworks.raop"
    defaultConfig {
        minSdk = 23
    }
}

dependencies {
    // ChaCha20-Poly1305 and HKDF for AirPlay 2's encrypted RTSP channel: Android has neither at minSdk 23. The same
    // artifact and version libs/esphome-api uses (THIRD-PARTY-NOTICES.md), so the apps carry it already.
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    testImplementation("junit:junit:4.13.2")
    testImplementation(project(":synced-audio")) // the README's example plays through it (ReadmeExamples)
}
