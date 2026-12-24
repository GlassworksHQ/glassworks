// SPDX-License-Identifier: MIT
// Shard Studio (#941): runs a shard on a simulated panel, on the author's computer, in the browser. Android's own views
// come from Robolectric, and the panel's side of the SDK from shard-sdk-testing. The dev.glassworks.shard plugin starts it
// (`./gradlew shardStudio`); nothing of it goes in a shard or on a panel. See README.md in this directory.
plugins {
    id("com.android.library")
    id("glassworks.android")
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish") // dev.glassworks:shard-studio, set up in the root build.gradle.kts
}

android {
    namespace = "dev.glassworks.shard.studio"
    defaultConfig.minSdk = 26
}

// The panel's typeface, from Core, with its licence: Studio draws a shard in the letters a panel does.
abstract class InterFont : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val files: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val to = outputDir.dir("dev/glassworks/shard/studio").get().asFile.apply { deleteRecursively(); mkdirs() }
        for (f in files) f.copyTo(File(to, if (f.extension == "ttf") f.name else "inter-OFL.txt"))
    }
}
val inter = tasks.register<InterFont>("interFont") {
    files.from(rootProject.file("core/src/main/res/font/inter.ttf"), rootProject.file("LICENSES/OFL-1.1.txt"))
}
androidComponents.onVariants { it.sources.resources?.addGeneratedSourceDirectory(inter, InterFont::outputDir) }

dependencies {
    api(project(":shard-sdk-testing"))
    implementation(project(":shard-format"))
    implementation("junit:junit:4.13.2")
    implementation("org.robolectric:robolectric:4.17")
}

// StudioTest runs Studio on a small shard of its own, compiler and all.
val studioCompiler = configurations.create("studioCompiler") { isCanBeConsumed = false }
dependencies { studioCompiler("org.jetbrains.kotlin:kotlin-compiler-embeddable:${org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion(logger)}") }
tasks.withType<Test>().configureEach {
    val compiler: FileCollection = studioCompiler
    val android: Provider<List<RegularFile>> = androidComponents.sdkComponents.bootClasspath
    inputs.files(compiler).withPropertyName("studioCompiler").withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders += CommandLineArgumentProvider {
        listOf("-Dstudio.compiler=${compiler.asPath}", "-Dstudio.android=${android.get().joinToString(File.pathSeparator) { it.asFile.path }}")
    }
}
