// SPDX-License-Identifier: MIT
// The photos shard (#940): a full-screen clock over photos from Home Assistant or an Immich album. `./gradlew assemble`
// writes build/outputs/shard/photos-1.2.0.gwp, signed with your key (docs/shards-authoring.md).
plugins {
    // A shard is an Android library module. AGP 9 compiles its Kotlin itself.
    id("com.android.library") version "9.3.3"
    id("dev.glassworks.shard") version "0.1.0"
}

android {
    namespace = "dev.glassworks.shard.photos"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    // Shards run on Android 8 (API 26) and later.
    defaultConfig.minSdk = 26
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

shard {
    id = "photos"
    apiVersion = 1  // RoomLight looks up the optional API 2 reading at run time.
    name = "Photos"
    uses = listOf("network")
    version = "1.2.0"
    publisher = "Glassworks"
    main = "dev.glassworks.shard.photos.PhotosShard"
    // An album's videos always play muted (VideoSlide.kt), so they never use the speaker their MediaPlayer could.
    accept = listOf("undeclared-speaker", "unclaimed-speaker")
    // Its icon is src/main/shard/icon.svg and its words src/main/shard/words/<lang>.json, the defaults.
}

dependencies {
    // The panel provides the SDK (and Kotlin's standard library) at run time, so the shard only compiles against it.
    compileOnly("dev.glassworks:shard-sdk:0.1.0")
    // The Immich source: packed into the shard's dex (the panel provides only the SDK, esphome-api and Kotlin).
    implementation("dev.glassworks:immich:0.1.0")

    testImplementation("junit:junit:4.13.2")
    // A FakeShardContext and the hosts, in memory, kept in step with the SDK (libs/shard-sdk-testing).
    testImplementation("dev.glassworks:shard-sdk-testing:0.1.0")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("dev.glassworks:shard-sdk:0.1.0")
    // PhotosPackageTest opens the package the build made and checks it, as a panel will.
    testImplementation("dev.glassworks:shard-format:0.1.0")
}

// The package test reads the .gwp, so the package comes first.
tasks.withType<Test>().configureEach {
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
    dependsOn("packageShard")
    val gwp = layout.buildDirectory.file("outputs/shard/photos-1.2.0.gwp")
    inputs.file(gwp).withPropertyName("shardPackage").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("photos.package", gwp.get().asFile.path)
    // -Pphotos.pictures=<dir>: PhotoViewTest draws the screensaver there, for a pull request.
    providers.gradleProperty("photos.pictures").orNull?.let { systemProperty("photos.pictures", it) }
}
