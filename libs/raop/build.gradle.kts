// An AirPlay 1 (RAOP) audio receiver for Android: the RTSP session, the RSA and AES keys, Apple Lossless and the
// RTP audio, control and timing channels. No Pane API: the app's music pane wraps it. See README.md here.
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
    testImplementation("junit:junit:4.13.2")
    testImplementation(project(":synced-audio")) // the README's example plays through it (ReadmeExamples)
}
