// SPDX-License-Identifier: MIT
// The hello shard (#940): one entity, one setting, one overlay, words in English and German. `./gradlew assemble`
// writes build/outputs/shard/hello-1.0.0.gwp, signed with your key (docs/shards-authoring.md).
plugins {
    // A shard is an Android library module. AGP 9 compiles its Kotlin itself.
    id("com.android.library") version "9.3.3"
    id("dev.glassworks.shard") version "0.1.0"
}

android {
    namespace = "dev.glassworks.shard.hello"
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
    id = "hello"
    name = "Hello"
    version = "1.0.0"
    publisher = "Glassworks"
    main = "dev.glassworks.shard.hello.HelloShard"
    // The oldest shard SDK it needs, so panels on Glassworks 1.2 can install it too.
    apiVersion = 1
    // Its icon is src/main/shard/icon.svg and its words src/main/shard/words/<lang>.json, the defaults.
}

dependencies {
    // The panel provides the SDK (and Kotlin's standard library) at run time, so the shard only compiles against it.
    compileOnly("dev.glassworks:shard-sdk:0.1.0")

    testImplementation("junit:junit:4.13.2")
    // A FakeShardContext and the hosts, in memory, kept in step with the SDK (libs/shard-sdk-testing).
    testImplementation("dev.glassworks:shard-sdk-testing:0.1.0")
    // HelloShardTest runs the shard's views and main-thread posts on the JVM.
    testImplementation("org.robolectric:robolectric:4.17")
    // HelloPackageTest opens the package the build made and checks it, as a panel will.
    testImplementation("dev.glassworks:shard-format:0.1.0")
}

// The package test reads the .gwp this build made, so the package comes first. Its path, id, version and main class
// come from shard { } above: a copy with a new id tests its own package, not one left over from the template.
tasks.withType<Test>().configureEach {
    // Robolectric's Android jars, from Google's mirror of Maven Central (Central answers bursts with 429s).
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
    dependsOn("packageShard")
    val gwp = layout.buildDirectory.file(shard.id.zip(shard.version) { id, version -> "outputs/shard/$id-$version.gwp" })
    inputs.file(gwp).withPropertyName("shardPackage").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("shard.package", gwp.get().asFile.path)
    systemProperty("shard.id", shard.id.get())
    systemProperty("shard.version", shard.version.get())
    systemProperty("shard.main", shard.main.get())
}
