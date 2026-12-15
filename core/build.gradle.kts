// The Glassworks core: the shell's free parts, the UI kit, setup and settings pieces, the web and Manage servers, the screen policy and the Engine API (#21). The parts that still reach the S1 app stay in it until their seams land.
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test

plugins {
    id("com.android.library")
    id("glassworks.android")
}

android {
    // A Play app must not ship a loader, even one that is never called. Only the other two
    // variants compile the host and resolve the shard SDK and package format.
    buildTypes.create("play") {
        initWith(buildTypes.getByName("release"))
        matchingFallbacks += "release"
    }
    namespace = "dev.glassworks.core"
    defaultConfig {
        // The conformance test (src/androidTest) boots the core with a fake frame; CI runs it on emulators at
        // API 26, 29 and 34 (core-emulators.yml, #23).
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

val coreSources = extensions.getByType(com.android.build.api.dsl.CommonExtension::class.java).sourceSets
for (variant in listOf("debug", "release")) {
    coreSources.getByName(variant).kotlin.srcDir("src/withShards/java")
    coreSources.maybeCreate("test" + variant.replaceFirstChar { it.uppercase() }).kotlin.srcDir("src/testWithShards/java")
}

// ShardOnDeviceTest installs and runs the hello shard as released with SDK 0.1.0, from the format's fixtures (#940): its
// test APK's assets.
// -PintercomMockups draws the intercom shard's call card in Core's overlay frame, which is internal (#940): the shard's
// sources and its IntercomMockups join the unit tests for that run only.
if (providers.gradleProperty("intercomMockups").isPresent) {
    coreSources.getByName("testDebug").kotlin.srcDirs(
        rootProject.file("shards/intercom/src/main/kotlin"),
        rootProject.file("shards/intercom/src/mockup/kotlin"),
    )
}

// The official shard catalog (#2483): shards/catalog.json, as a Java resource of the builds with shards
// (dev.glassworks.shards.OfficialCatalog.RESOURCE). tools/release/check_shard_catalog.py checks the same file.
abstract class ShardCatalogResource : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val catalog: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun copy() {
        val dir = output.get().dir("dev/glassworks/shards").asFile
        dir.deleteRecursively()
        dir.mkdirs()
        catalog.get().asFile.copyTo(File(dir, "catalog.json"))
    }
}

val shardCatalogResource = tasks.register<ShardCatalogResource>("shardCatalogResource") {
    catalog.set(rootProject.layout.projectDirectory.file("shards/catalog.json"))
}

androidComponents {
    onVariants(selector().withBuildType("debug")) { it.sources.resources?.addGeneratedSourceDirectory(shardCatalogResource, ShardCatalogResource::output) }
    onVariants(selector().withBuildType("release")) { it.sources.resources?.addGeneratedSourceDirectory(shardCatalogResource, ShardCatalogResource::output) }
    beforeVariants(selector().withBuildType("play")) { variant ->
        variant.hostTests[com.android.build.api.variant.HostTestBuilder.UNIT_TEST_TYPE]?.enable = true
    }
    onVariants { variant ->
        variant.androidTest?.sources?.assets?.addStaticSourceDirectory(
            rootProject.file("libs/shard-format/src/test/resources/dev/glassworks/shard/format/released-sdk").path,
        )
    }
}

// Opt in to rendering Hello's actual greeting in the panel's internal overlay host.
if (providers.gradleProperty("helloMockups").isPresent) {
    coreSources.getByName("testDebug").kotlin.srcDirs(
        rootProject.file("shards/hello/src/main/kotlin"),
        rootProject.file("shards/hello/src/mockup/kotlin"),
    )
}

// DeviceNamesTest reads a frame app's own tests and mockups and the shots they save (#502), which no compile task takes
// in: a new Mirror shot, or one drawn from another frame, re-runs this module's tests instead of leaving them up to date.
val frameMockups = fileTree(rootProject.file("frames")) { include("*/android/src/test/**/*.kt") }
tasks.withType<Test>().configureEach {
    inputs.files(frameMockups).withPropertyName("frameMockups").withPathSensitivity(PathSensitivity.RELATIVE)
}

dependencies {
    api(project(":glassworks-pane-api"))
    api(project(":esphome-api-android")) // brings :esphome-api
    implementation(project(":improv"))
    // Frame bundles use the same ZIP directory checks, including in builds without the shard store.
    implementation(project(":zip-listing"))
    debugImplementation(project(":shard-format"))
    releaseImplementation(project(":shard-format"))
    // What a shard is written against (#940): Core implements its ShardContext and hosts, and loads shards against it.
    debugImplementation(project(":shard-sdk"))
    releaseImplementation(project(":shard-sdk"))
    implementation(project(":sendspin")) // WsClient, for Home Assistant's websocket API (HaThreadClient)
    // QR code on the sign-in screen (encoder only, pure Java, Apache-2.0).
    implementation("com.google.zxing:core:3.5.3")
    // Audio playback (TTS, announcements, media player): streams over HTTP in-process, avoiding the
    // vendor CedarX HTTP stack. Same version GeckoView already ships.
    implementation("androidx.media3:media3-exoplayer:1.11.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.17")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
