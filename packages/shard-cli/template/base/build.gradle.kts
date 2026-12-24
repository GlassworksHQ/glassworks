// @@NAME@@, a Glassworks shard. Every task: ./gradlew tasks --group shard
plugins {
    id("com.android.library") version "9.3.3"
    id("dev.glassworks.shard") version "0.1.0"
}

android {
    namespace = "@@PACKAGE@@"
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
    id = "@@ID@@"                  // never change it: it's how panels know this shard
    name = "@@NAME@@"
    version = "0.1.0"              // each release must be higher
    publisher = "@@PUBLISHER@@"
    main = "@@PACKAGE@@.@@CLASS@@"
    // The SDK it needs. 1 runs on every panel that has shards, from Glassworks 1.2 on. The SDK reference says what needs a newer one.
    apiVersion = 1
    // What it uses, which owners read before they install it: "network", "microphone", "speaker", "camera".
    uses = listOf()
}

dependencies {
    // The panel brings the SDK and Kotlin's standard library. Anything else you use goes in with implementation().
    compileOnly("dev.glassworks:shard-sdk:0.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("dev.glassworks:shard-sdk-testing:0.1.0")
    testImplementation("org.robolectric:robolectric:4.17")
}

tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
}
