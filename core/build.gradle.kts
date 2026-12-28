// The Glassworks core: the shell's free parts, the UI kit, setup and settings pieces, the web and Manage servers, the screen policy and the Engine API (#21). The parts that still reach the S1 app stay in it until their seams land.
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test

plugins {
    id("com.android.library")
    id("glassworks.android")
}

android {
    // A Play app must not ship a loader, even one that is never called (#2286): only the other two variants compile it
    // (src/withShards). The host that runs a shard (src/shardHost) is in every variant: the Play build runs the
    // official shards compiled into it (#2483), and tools/release/check_shard_dex.py checks its dex has no loader.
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
for (variant in listOf("debug", "release", "play")) coreSources.getByName(variant).kotlin.srcDir("src/shardHost/java")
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

// The Git commit SHA this build came from, exposed on Manage's authenticated API so tools (like the Vitro
// dashboard skill) can audit against the exact Vitro rules running on this panel even for dev builds from main.
abstract class BuildCommitResource : DefaultTask() {
    @get:Input
    abstract val commit: Property<String>

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun write() {
        val dir = output.get().dir("dev/glassworks").asFile
        dir.mkdirs()
        File(dir, "build-commit.txt").writeText(commit.get())
    }
}

val gitCommitHex = Regex("^[0-9a-f]{7,40}$")
fun normalizeGitCommit(raw: String?): String = raw?.trim()?.lowercase()?.takeIf(gitCommitHex::matches).orEmpty()

/** Reads the checked-out Git HEAD commit directly from `.git` (handling worktrees and packed-refs, no `git` binary needed). */
abstract class GitHeadValueSource : org.gradle.api.provider.ValueSource<String, GitHeadValueSource.Params> {
    interface Params : org.gradle.api.provider.ValueSourceParameters {
        val repoDir: DirectoryProperty
    }

    override fun obtain(): String {
        val root = parameters.repoDir.get().asFile
        val dotGit = File(root, ".git")
        val gitDir = when {
            dotGit.isDirectory -> dotGit
            dotGit.isFile -> {
                val line = runCatching { dotGit.readText().trim() }.getOrNull().orEmpty()
                if (!line.startsWith("gitdir:")) return ""
                val target = line.removePrefix("gitdir:").trim()
                File(target).let { if (it.isAbsolute) it else File(root, target) }
            }
            else -> return ""
        }
        val head = runCatching { File(gitDir, "HEAD").readText().trim() }.getOrNull().orEmpty()
        if (!head.startsWith("ref:")) return head
        val ref = head.removePrefix("ref:").trim()
        val commonDir = runCatching { File(gitDir, "commondir").readText().trim() }.getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?.let { rel -> File(rel).let { if (it.isAbsolute) it else File(gitDir, rel) } }
            ?: gitDir
        for (dir in listOf(gitDir, commonDir)) {
            val loose = File(dir, ref)
            if (loose.isFile) return runCatching { loose.readText().trim() }.getOrNull().orEmpty()
        }
        val packed = File(commonDir, "packed-refs")
        if (packed.isFile) {
            runCatching { packed.readLines() }.getOrNull().orEmpty().forEach { line ->
                if (!line.startsWith("#") && !line.startsWith("^")) {
                    val parts = line.trim().split(Regex("\\s+"), limit = 2)
                    if (parts.size == 2 && parts[1] == ref) return parts[0]
                }
            }
        }
        return ""
    }
}

val resolvedGitCommit: Provider<String> = providers.gradleProperty("glassworks.gitCommit")
    .map(::normalizeGitCommit)
    .orElse(
        providers.of(GitHeadValueSource::class.java) {
            parameters.repoDir.set(rootProject.layout.projectDirectory)
        }.map(::normalizeGitCommit).zip(
            providers.environmentVariable("GITHUB_SHA")
                .orElse(providers.environmentVariable("S1_TEST_BUILD"))
                .orElse("")
                .map(::normalizeGitCommit),
        ) { head, env -> head.ifEmpty { env } },
    )

val buildCommitResource = tasks.register<BuildCommitResource>("buildCommitResource") {
    commit.set(resolvedGitCommit)
}

// The official shards compiled into the Google Play build (#2483): Photos, Intercom, Gestures, Now Playing and MCP Server from their own folders, built as
// the app's own code (src/play/.../BuiltInShards.kt names them). Their words and assets go in as resources, with an
// index of the languages and asset paths each has; Intercom's native libraries (shards/intercom/native/build.sh's
// output, 16 KB-aligned) go in as the app's. The GitHub builds install the same shards as signed packages instead.
val builtInShards = listOf("photos", "intercom", "gestures", "nowplaying", "mcp")
coreSources.getByName("play").kotlin.srcDirs(builtInShards.map { rootProject.file("shards/$it/src/main/kotlin") })

abstract class BuiltInShardFiles : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val words: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val assets: ConfigurableFileCollection

    @get:Input
    abstract val ids: ListProperty<String>

    @get:Internal
    abstract val shardsDir: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun copy() {
        val root = output.get().dir("dev/glassworks/shards/builtin").asFile
        root.deleteRecursively()
        for (id in ids.get()) {
            val from = shardsDir.get().dir("$id/src/main/shard/words").asFile
            val files = from.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
            if (files.none { it.name == "en.json" }) throw GradleException("shards/$id has no words/en.json")
            val to = File(root, "$id/words").apply { mkdirs() }
            files.forEach { it.copyTo(File(to, it.name)) }
            File(to, "index.txt").writeText(files.joinToString("") { it.name.removeSuffix(".json") + "\n" })

            // Its assets, as the package would carry them (the plugin's rules, shard-format's ShardPackage.isAssetPath),
            // with an index of their paths beside the folder (assets.txt), never in it: the app can't list its own resources,
            // and a shard may have an asset of any allowed name, index.txt too.
            val assetsDir = shardsDir.get().dir("$id/src/main/shard/assets").asFile
            val assetFiles = assetsDir.walkTopDown().filter { it.isFile }.sortedBy { it.path }.toList()
            val paths = assetFiles.map { it.relativeTo(assetsDir).invariantSeparatorsPath }
            val name = Regex("^[A-Za-z0-9_][A-Za-z0-9._-]*$")
            paths.firstOrNull { p -> p.length > 200 || p.split('/').let { it.size > 8 || !it.all(name::matches) } }
                ?.let { throw GradleException("shards/$id: assets/$it isn't a path an asset can have") }
            if (assetFiles.sumOf { it.length() } > 16L * 1024 * 1024) throw GradleException("shards/$id: the assets add up to more than 16 MB")
            val assetsTo = File(root, "$id/assets").apply { mkdirs() }
            assetFiles.zip(paths).forEach { (f, p) -> f.copyTo(File(assetsTo, p)) }
            File(root, "$id/assets.txt").writeText(paths.joinToString("") { it + "\n" })
        }
    }
}

val builtInShardFiles = tasks.register<BuiltInShardFiles>("builtInShardFiles") {
    ids.set(builtInShards)
    shardsDir.set(rootProject.layout.projectDirectory.dir("shards"))
    words.from(builtInShards.map { rootProject.file("shards/$it/src/main/shard/words") })
    assets.from(builtInShards.map { rootProject.file("shards/$it/src/main/shard/assets") })
}

// Intercom's three libraries per ABI, and only those (not the test CLI). Run shards/intercom/native/build.sh first, or
// point -Pintercom.native at its output, as the shard's own build asks.
val intercomNative = rootProject.layout.projectDirectory.dir(providers.gradleProperty("intercom.native").orElse("shards/intercom/native/build/api26"))

abstract class BuiltInShardJni : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libraries: ConfigurableFileCollection

    @get:Internal
    abstract val from: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun copy() {
        val src = from.get().asFile
        val abis = src.listFiles { f -> File(f, "libintercom.so").isFile }.orEmpty()
        if (abis.isEmpty()) throw GradleException("no Intercom native libraries in $src: run shards/intercom/native/build.sh first (the Play build carries them)")
        val out = output.get().asFile
        out.deleteRecursively()
        for (abi in abis) for (name in listOf("libre.so", "libbaresip.so", "libintercom.so")) {
            val lib = File(abi, name)
            if (!lib.isFile) throw GradleException("${abi.name} has no $name in $src")
            lib.copyTo(File(out, "${abi.name}/$name"))
        }
    }
}

val builtInShardJni = tasks.register<BuiltInShardJni>("builtInShardJni") {
    description = "Copies the Intercom shard's native libraries into the Play build's jniLibs."
    from.set(intercomNative)
    libraries.from(intercomNative.map { d -> d.asFileTree.matching { include("*/libre.so", "*/libbaresip.so", "*/libintercom.so") } })
}

androidComponents {
    onVariants {
        it.sources.resources?.addGeneratedSourceDirectory(buildCommitResource, BuildCommitResource::output)
    }
    onVariants(selector().withBuildType("play")) {
        it.sources.resources?.addGeneratedSourceDirectory(builtInShardFiles, BuiltInShardFiles::output)
        it.sources.jniLibs?.addGeneratedSourceDirectory(builtInShardJni, BuiltInShardJni::output)
    }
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
    // The Play build reads no packages, but its host names a shard's entities as the format does (ShardManifest).
    "playImplementation"(project(":shard-format"))
    // What a shard is written against (#940): Core implements its ShardContext and hosts, and loads shards against it.
    debugImplementation(project(":shard-sdk"))
    releaseImplementation(project(":shard-sdk"))
    "playImplementation"(project(":shard-sdk"))
    // The Photos shard's Immich client, compiled into the Play build with the shard (#2483).
    "playImplementation"(project(":immich"))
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
