// SPDX-License-Identifier: MIT
// The shard SDK (#940): the interfaces a shard implements and the ones the panel hands it. A shard compiles against it
// (compileOnly) and the panel provides it at run time. See README.md in this directory, and
// docs/design/shards/README.md.
plugins {
    id("com.android.library")
    id("glassworks.android")
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:shard-sdk, set up in the root build.gradle.kts
}

android {
    namespace = "dev.glassworks.shard"
    // Shards run on Android 8 and later only (the design's decision, 2026-12-12); the legacy Android 6-7 build has none.
    defaultConfig.minSdk = 26
    // Shards reach the SDK by name: a host that shrinks keeps its API (consumer-rules.pro).
    defaultConfig.consumerProguardFiles("consumer-rules.pro")
}

dependencies {
    // ApiEntity, EventEntity and DeviceIdentity are part of the SDK's API: a shard's entities are esphome-api's.
    api(project(":esphome-api"))

    testImplementation("junit:junit:4.13.2")
    // ShardSdk.API_VERSION and the package format's newest apiVersion move together.
    testImplementation(project(":shard-format"))
}

// ConstructorsTest reads the public API dump, so a changed dump runs it again.
tasks.withType<Test>().configureEach {
    inputs.file("api/shard-sdk.api").withPropertyName("apiDump").withPathSensitivity(PathSensitivity.RELATIVE)
}
