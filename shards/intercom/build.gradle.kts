// SPDX-License-Identifier: MIT
// The SIP intercom shard (#940): baresip for the calls, the panel's overlay, claims, settings and Home Assistant
// entities around it. Its native libraries come from native/build.sh (run it first, or point -Pintercom.native at
// its output); `./gradlew assemble` then writes build/outputs/shard/intercom-<version>.gwp, signed with your key.
plugins {
    id("com.android.library") version "9.3.3"
    id("dev.glassworks.shard") version "0.1.0"
}

val shardVersion = "1.2.0"

// native/build.sh's output for API 26: <abi>/libre.so, libbaresip.so, libintercom.so (and the test CLI, left out).
val nativeOut = layout.projectDirectory.dir(providers.gradleProperty("intercom.native").orElse("native/build/api26"))
val jniDir = layout.buildDirectory.dir("intercom-jni")
val nativeLibraries = tasks.register<Sync>("nativeLibraries") {
    description = "Copies native/build.sh's shared libraries, and only those, into the shard's jniLibs."
    from(nativeOut) { include("*/lib*.so") }
    into(jniDir)
    doFirst {
        val abis = nativeOut.get().asFile.listFiles { f -> File(f, "libintercom.so").isFile }.orEmpty()
        if (abis.isEmpty()) throw GradleException("no native libraries in ${nativeOut.get().asFile}: run shards/intercom/native/build.sh first")
    }
}

android {
    namespace = "dev.glassworks.shard.intercom"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig.minSdk = 26
    defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // The JVM tests drive the shard over fakes; Android's own classes there (a Handler, Log) do nothing.
    testOptions.unitTests.isReturnDefaultValues = true
}

// The copied libraries are each variant's native libraries; merging them waits for the copy.
androidComponents.onVariants { variant ->
    jniDir.get().asFile.mkdirs()
    variant.sources.jniLibs?.addStaticSourceDirectory(jniDir.get().asFile.path)
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach { dependsOn(nativeLibraries) }

shard {
    id = "intercom"
    apiVersion = 2  // uses ShardContext.diagnostics (#4812)
    name = "Intercom"
    version = shardVersion
    publisher = "Glassworks"
    main = "dev.glassworks.shard.intercom.IntercomShard"
    uses = listOf("network", "microphone", "speaker", "camera")
}

dependencies {
    compileOnly("dev.glassworks:shard-sdk:0.1.0")

    testImplementation("dev.glassworks:shard-sdk:0.1.0")
    testImplementation("junit:junit:4.13.2")
    // CallScreenTest measures the real card.
    testImplementation("org.robolectric:robolectric:4.17")
    // A FakeShardContext and the hosts, in memory, kept in step with the SDK (libs/shard-sdk-testing).
    testImplementation("dev.glassworks:shard-sdk-testing:0.1.0")
    // Android's org.json is stubbed in JVM tests: the real one for pairing's messages, as Core's tests use.
    testImplementation("org.json:json:20250517")
    testImplementation("dev.glassworks:shard-format:0.1.0")

    // VideoOnDeviceTest, run by hand.
    androidTestImplementation("dev.glassworks:shard-sdk:0.1.0")
    androidTestImplementation("dev.glassworks:shard-sdk-testing:0.1.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

// The package test reads the .gwp, so the package comes first.
tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    dependsOn("packageShard")
    val gwp = layout.buildDirectory.file("outputs/shard/intercom-$shardVersion.gwp")
    inputs.file(gwp).withPropertyName("shardPackage").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("intercom.package", gwp.get().asFile.path)
}
