// SPDX-License-Identifier: MIT
// The gestures shard (#3919): touch gestures that tell Home Assistant, change the view or start Assist. `./gradlew
// assemble` writes build/outputs/shard/gestures-1.0.1.gwp, signed with your key (docs/shards-authoring.md).
plugins {
    // A shard is an Android library module. AGP 9 compiles its Kotlin itself.
    id("com.android.library") version "9.3.3"
    id("dev.glassworks.shard") version "0.1.0"
}

android {
    namespace = "dev.glassworks.shard.gestures"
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
    id = "gestures"
    name = "Gestures"
    uses = listOf()
    version = "1.0.1"
    publisher = "Glassworks"
    main = "dev.glassworks.shard.gestures.GesturesShard"
    // The panel's gestures (PanelEventKind.GESTURES) came with this one.
    apiVersion = 2
    // Its icon is src/main/shard/icon.svg and its words src/main/shard/words/<lang>.json, the defaults.
}

dependencies {
    // The panel provides the SDK (and Kotlin's standard library) at run time, so the shard only compiles against it.
    compileOnly("dev.glassworks:shard-sdk:0.1.0")

    testImplementation("junit:junit:4.13.2")
    // A FakeShardContext and the hosts, in memory, kept in step with the SDK (libs/shard-sdk-testing).
    testImplementation("dev.glassworks:shard-sdk-testing:0.1.0")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("dev.glassworks:shard-sdk:0.1.0")
    // GesturesPackageTest opens the package the build made and checks it, as a panel will.
    testImplementation("dev.glassworks:shard-format:0.1.0")
}

// The package test reads the .gwp, so the package comes first.
tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    dependsOn("packageShard")
    val gwp = layout.buildDirectory.file("outputs/shard/gestures-1.0.1.gwp")
    inputs.file(gwp).withPropertyName("shardPackage").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("gestures.package", gwp.get().asFile.path)
}
