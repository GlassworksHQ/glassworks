/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// JavaScript from people's dashboards, in a process of its own: QuickJS (quickjs-ng) with a thin layer of ours. See README.md.
// Its own module because of the native library, about 0.35 MB in an APK: an app opts in by depending on it.
plugins {
    id("com.android.library")
    id("glassworks.android")
}

android {
    namespace = "dev.glassworks.scripts"
    defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    defaultConfig.consumerProguardFiles("consumer-rules.pro")
}

// The space and the home both test sets use.
extensions.getByType(com.android.build.api.dsl.CommonExtension::class.java).sourceSets.apply {
    for (set in listOf("androidTest", "test")) getByName(set).kotlin.srcDir("src/testShared/java")
}

/** Runs native/build.sh. What it makes follows from its inputs alone, so Gradle's build cache spares most builds the NDK. */
@CacheableTask
abstract class NativeBuild @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection
    @get:Input abstract val what: ListProperty<String>
    @get:Internal abstract val script: RegularFileProperty
    @get:Internal abstract val ndk: Property<String>
    @get:Input abstract val ndkVersion: Property<String>
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun build() {
        val android = what.get().first() == "android"
        if (android && !File(ndk.get(), "source.properties").isFile) throw GradleException(
            "The script engine (engines/engine-vitro-scripts) needs NDK r27c, which isn't in ${ndk.get()}: " +
                "run sdkmanager --install \"ndk;${ndkVersion.get()}\"")
        output.get().asFile.deleteRecursively()
        exec.exec {
            environment("ANDROID_NDK_HOME", ndk.get())
            environment("JAVA_HOME", System.getProperty("java.home"))
            commandLine(listOf("bash", script.get().asFile.path, what.get().first(), output.get().asFile.path) + what.get().drop(1))
        }
    }
}

fun NativeBuild.from(vararg what: String) {
    script.set(file("native/build.sh"))
    sources.from("native/build.sh", fileTree("native/src"))
    this.what.set(what.toList())
    output.set(layout.buildDirectory.dir("scripts-native/${what.first()}"))
    // Always this one: ANDROID_NDK_HOME may name another (GitHub's runners set it), and the library would differ from release to release.
    ndkVersion.set("27.2.12479018")
    ndk.set(androidComponents.sdkComponents.sdkDirectory.zip(ndkVersion) { sdk, version -> "$sdk/ndk/$version" })
}

// Every ABI an app of ours is built for, and the emulators'. The app keeps its own (abiFilters).
val androidLibraries = tasks.register<NativeBuild>("androidLibraries") { from("android", "armeabi-v7a", "arm64-v8a", "x86_64") }
androidComponents.onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(androidLibraries, NativeBuild::output) }

// The unit tests run the real engine, built for this computer.
val hostLibrary = tasks.register<NativeBuild>("hostLibrary") {
    from("host")
    what.add(provider { System.getProperty("os.name") + "-" + System.getProperty("os.arch") })
}
tasks.withType<Test>().configureEach {
    // A process takes the library into one class loader only, and Robolectric's classes have one of their own. So each test class gets a process.
    forkEvery = 1
    inputs.files(hostLibrary).withPropertyName("hostLibrary").withPathSensitivity(PathSensitivity.RELATIVE)
    val library = hostLibrary.flatMap { it.output.file("libscripts.so") }
    doFirst { systemProperty("glassworks.scripts.library", library.get().asFile.path) }
}

dependencies {
    // Only engine/vitro/scripts/engine, Vitro's side, uses it: dev.glassworks.scripts knows nothing of Vitro (ScriptsBoundaryTest).
    implementation(project(":engine-vitro"))

    // The shared test sources every module with unit tests compiles (testing/kotlin) read the frame API.
    testImplementation(project(":glassworks-pane-api"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.17")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("junit:junit:4.13.2")
}
