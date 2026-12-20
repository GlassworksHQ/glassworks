// SPDX-License-Identifier: MIT
// Test fakes for shards (#2405): a FakeShardContext and an in-memory fake for every host the panel gives a shard, so a
// shard's unit tests don't implement the SDK's interfaces themselves, and an SDK update doesn't break them. Released
// with shard-sdk, at the same version. See README.md in this directory.
plugins {
    id("com.android.library")
    id("glassworks.android")
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:shard-sdk-testing, set up in the root build.gradle.kts
}

android {
    namespace = "dev.glassworks.shard.testing"
    defaultConfig.minSdk = 26
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    // The SDK it fakes, at the same version: a shard's tests get it through this, as its code does through compileOnly.
    api(project(":shard-sdk"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
}

// FakesCoverEveryMemberTest reads the SDK's public API dump, so a changed dump runs it again.
tasks.withType<Test>().configureEach {
    val dump = rootProject.file("libs/shard-sdk/api/shard-sdk.api")
    inputs.file(dump).withPropertyName("sdkApiDump").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("glassworks.sdkApiDump", dump.path)
}
