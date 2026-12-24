// Plays 16-bit PCM on Android at the time each sample is due, on a clock the source gives. Split out
// of the sendspin library so other sources play through the same scheduler. See README.md.
plugins {
    id("com.android.library")
    id("glassworks.android")
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:synced-audio, set up in the root build.gradle.kts
}

android {
    namespace = "dev.glassworks.syncedaudio"
    defaultConfig {
        minSdk = 23
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
