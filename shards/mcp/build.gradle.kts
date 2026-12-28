// SPDX-License-Identifier: MIT
// The MCP Server shard: local Streamable HTTP MCP server for panel diagnostics and management (#4813).
// `./gradlew assemble` writes build/outputs/shard/mcp-1.0.0.gwp, signed with your key (docs/shards-authoring.md).
plugins {
    // A shard is an Android library module. AGP 9 compiles its Kotlin itself.
    id("com.android.library") version "9.3.3"
    id("dev.glassworks.shard") version "0.1.0"
}

android {
    namespace = "dev.glassworks.shard.mcp"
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
    id = "mcp"
    apiVersion = 2  // structured shard diagnostics (ShardContext.diagnostics)
    name = "MCP Server"
    uses = listOf("network")
    version = "1.0.0"
    publisher = "Glassworks"
    main = "dev.glassworks.shard.mcp.McpShard"
    // Its icon is src/main/shard/icon.svg, words src/main/shard/words/<lang>.json, assets src/main/shard/assets/.
}

dependencies {
    // The panel provides the SDK (and Kotlin's standard library) at run time, so the shard only compiles against it.
    compileOnly("dev.glassworks:shard-sdk:0.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("dev.glassworks:shard-sdk-testing:0.1.0")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("dev.glassworks:shard-sdk:0.1.0")
    testImplementation("dev.glassworks:shard-format:0.1.0")
}

// The package test reads the .gwp, so the package comes first.
tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
    dependsOn("packageShard")
    val gwp = layout.buildDirectory.file("outputs/shard/mcp-1.0.0.gwp")
    inputs.file(gwp).withPropertyName("shardPackage").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("mcp.package", gwp.get().asFile.path)
}
