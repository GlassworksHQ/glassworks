// A receiver for the FCast protocol (versions 2 and 3) on Android: senders hand the device a URL to play and control
// it. No Pane API and no player: the app's video pane wraps it. See README.md here.
plugins {
    id("com.android.library")
    id("glassworks.android")
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:urlcast, set up in the root build.gradle.kts
}

android {
    namespace = "dev.glassworks.urlcast"
    defaultConfig {
        minSdk = 23
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // org.json is Android's; the unit tests run on the JVM
}
