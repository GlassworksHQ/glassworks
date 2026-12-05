// A DLNA-compatible media renderer (UPnP AV MediaRenderer) on Android: control points find the device over SSDP
// and tell it what to play. No Pane API and no player: the app's video pane wraps it. See README.md here.
plugins {
    id("com.android.library")
    id("glassworks.android")
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:avtransport, set up in the root build.gradle.kts
}

android {
    namespace = "dev.glassworks.avtransport"
    defaultConfig {
        minSdk = 23
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
