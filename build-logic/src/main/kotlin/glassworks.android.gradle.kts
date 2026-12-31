// What every Android module builds with (#282). Each one applies this beside com.android.library or
// com.android.application, and its own build file keeps only its namespace, its dependencies and what differs
// (minSdk 23 for the libraries, the apps' testing/gecko). Its android {} block runs after this, so it wins.
import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.gradle.tasks.PackageAndroidArtifact

// The libraries in libs/ test on their own: no RepoFiles, no repo inputs (RepoFiles.libraries: a module in libs/).
val library = projectDir.parentFile == rootProject.file("libs")

for (agp in listOf("com.android.library", "com.android.application")) {
    pluginManager.withPlugin(agp) {
        extensions.getByType(CommonExtension::class.java).apply {
            // GeckoView 159 requires compileSdk 37.2. It only affects compilation: the apps still run on API 26 up.
            compileSdk {
                version = release(37) { minorApiLevel = 2 }
            }
            // Android 8.0. The libraries and the legacy build set 23.
            defaultConfig.minSdk = 26
            compileOptions.sourceCompatibility = JavaVersion.VERSION_17
            compileOptions.targetCompatibility = JavaVersion.VERSION_17
            // RepoFiles, the tests' way to find files across every module from the repo root (#21), for a module
            // with tests of its own (the legacy test APK has none).
            if (!library && file("src/test").isDirectory) {
                sourceSets.getByName("test").kotlin.srcDir(rootProject.file("testing/kotlin"))
            }
        }
    }
}

// Interface default methods without Kotlin's compatibility bridges, in every module that isn't published to Maven
// (the core, the pane API, the engines, the panes, the apps; docs/research/art-start-path.md). Kotlin's default mode
// also gives each interface with a default body a static `access$<name>$jd` bridge that invoke-supers the interface
// itself. Android 10's verifier soft-fails that ("Cannot invoke-super on self as interface"), so the interface, and
// every class that implements it, was verified again at run time on every start: 136 classes on the S1, MainActivity
// and VitroPage among them. StartPathVerifyTest fails on a `$jd` bridge in the APK.
// A library published to Maven builds in DISABLE mode instead (DefaultImpls, no bridges either), which its users
// compiled against: set in the root build.gradle.kts, and here too. The mode is read when the task runs, after every
// plugin is applied, so it doesn't depend on when the publishing plugin comes in.
// shard-sdk, published, builds in NO_COMPATIBILITY mode all the same (its gradle.properties: glassworks.jvmDefault=
// no-compatibility), as the root build.gradle.kts explains.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>().configureEach {
    compilerOptions.jvmDefault.set(provider {
        if (findProperty("glassworks.jvmDefault") == "no-compatibility") org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY
        else if (pluginManager.hasPlugin("com.vanniktech.maven.publish")) org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.DISABLE
        else org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY
    })
}

// A full garbage collection before an APK is packaged (#3623, docs/ci.md). Packaging compresses the app's files on several
// threads in native code, and JDK 21's G1 can't start a full collection while any of them does. Lint, which ends just
// before, leaves gigabytes of old garbage in the daemon. Only a full collection frees that, so packaging ran out of heap
// ("Java heap space") with most of it garbage. It takes about half a second. No longer needed from JDK 22 on (JEP 423).
tasks.withType<PackageAndroidArtifact>().configureEach { doFirst { System.gc() } }

// Robolectric fetches its Android jars (android-all-instrumented) itself while the tests run, from Maven Central by
// default, and Central's 429s (too many requests) failed whole test classes in CI. This sends it to Google's mirror
// of Central, the repository settings.gradle.kts asks first. Robolectric 4.17 takes one repository only, so there's
// no fallback to Central here; the jars it already has in ~/.m2 (CI's robolectric cache) need no fetch at all.
// docs/ci.md, Caches.
tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
}

// Run test classes in parallel across CPU cores (tests share no ports or files; pr.yml). Capped at 2 by default
// so multi-module `--parallel` runs (app-tests-others) don't oversubscribe a 4-core runner; single-module shards
// (:engine-vitro, :kiosk) override this in their own build files.
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 2)
}

// Bake the checked-out Git commit SHA into application assets (`glassworks-build-commit.txt`) so Manage
// API clients can audit Vitro against the panel's exact commit, without placing a per-commit file on
// library/engine unit-test classpaths or weakening Gradle classpath normalization.
pluginManager.withPlugin("com.android.application") {
    val resolvedGitCommit = providers.gradleProperty("glassworks.gitCommit")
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
    val buildCommitAsset = tasks.register<BuildCommitAsset>("buildCommitAsset") {
        commit.set(resolvedGitCommit)
    }
    extensions.getByType(ApplicationAndroidComponentsExtension::class.java).onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(buildCommitAsset, BuildCommitAsset::output)
    }
}

// These panes use only their test classpath, Android resources and local fixtures. Keep new modules
// conservative until reviewed. TheUnitTestsRepoInputs checks for new uses of the shared repo readers.
val selfContainedPanes = setOf(
    ":pane-assist", ":pane-bluetooth-proxy", ":pane-diagnostics", ":pane-notifications",
    ":pane-sendspin", ":pane-timers", ":pane-video",
)

if (!library) {
    tasks.withType<Test>().configureEach {
        // -Ps1MockupDir writes the *Mockups PNGs (a module without mockups then runs none, not fails), and
        // -Ps1RegenGolden=true rewrites the pin tests' goldens.
        (project.findProperty("s1MockupDir") as String?)?.let {
            systemProperty("s1.mockupDir", it)
            filter.isFailOnNoMatchingTests = false
        }
        // All *Mockups suites are screenshot generators gated behind assumeTrue on -Ps1MockupDir or -PvitroMockupDir.
        // Exclude them when neither is set so CI never boots Robolectric or runs unguarded @Before hooks for suites
        // that always skip, while still compiling them so UI refactors cannot let them drift.
        if (project.findProperty("s1MockupDir") == null && project.findProperty("vitroMockupDir") == null) {
            exclude("**/*Mockups.class", "**/*Mockups\$*.class")
        }
        (project.findProperty("s1RegenGolden") as String?)?.let { systemProperty("s1.regenGolden", it) }
        // -Ps1MockupLang=<tag> and -Ps1MockupFontScale=<scale> draw the mock-ups in that language and font size (#2130).
        (project.findProperty("s1MockupLang") as String?)?.let { systemProperty("s1.mockupLang", it) }
        (project.findProperty("s1MockupFontScale") as String?)?.let { systemProperty("s1.mockupFontScale", it) }
        // :engine-vitro declares its exact external test inputs in engines/engine-vitro/build.gradle.kts so
        // unrelated docs, changelog, frame, or pane changes never bust its Gradle build cache.
        if (project.path != ":engine-vitro" && project.path !in selfContainedPanes) {
            readsRepoFiles(rootProject.projectDir)
        }
    }
}

/**
 * What tests read from the repo beyond their own module (RepoFiles, testing/kotlin), declared as inputs so a change
 * to any of them re-runs the tests instead of taking them UP-TO-DATE or FROM-CACHE: every module's src/main and
 * build file under RepoFiles' search roots (a pane.json or icon.svg, which no compile task takes in, #231, and
 * another module's sources that a confinement scan reads), and the repo files tests open. Relative paths keep the
 * build cache relocatable.
 */
fun Test.readsRepoFiles(repo: File) {
    val readsDocs = project.path in setOf(":glassworks-core", ":pane-camera")
    // ApkAbiListsTest and TestBuildLabelTest in :glassworks-core read these three workflows; scoping them there
    // keeps unrelated workflow edits from invalidating test caches across every other module.
    if (project.path == ":glassworks-core") {
        inputs.files(
            File(repo, ".github/workflows/release.yml"),
            File(repo, ".github/workflows/test-build.yml"),
            File(repo, ".github/workflows/pr.yml"),
        ).withPropertyName("workflows").withPathSensitivity(PathSensitivity.RELATIVE)
    }
    inputs.files(fileTree(File(repo, "frames")) { include("*/design/frame.json") }, File(repo, "tools/release/frame-abis.sh"))
        .withPropertyName("frameAbis").withPathSensitivity(PathSensitivity.RELATIVE)
    // CaptivePortalTest: the app's portal ports are the S1 radio helper's (#197).
    if (project.path == ":glassworks-core") {
        inputs.file(File(repo, "frames/aqara-s1-plus/tools/radio/s1kiosk_radio.sh")).withPropertyName("radioHelper")
            .withPathSensitivity(PathSensitivity.NONE)
    }
    // DashboardStepTest and the setup mockups draw core's made-up home.
    if (project.path == ":kiosk") {
        inputs.file(File(repo, "core/src/test/resources/dev/glassworks/dashboard/made-up.json")).withPropertyName("madeUpHome")
            .withPathSensitivity(PathSensitivity.NONE)
    }
    val roots = listOf("libs", "core", "pane-api", "engines", "panes", "frames") // RepoFiles.SEARCH, by top folder
    inputs.files(roots.map { dir ->
        fileTree(File(repo, dir)) {
            // The panes' blueprints (BlueprintCatalogTest); the generic app's legacy manifest (LegacyBuildTest).
            include("**/src/main/**", "**/src/legacy/**", "**/build.gradle.kts", "**/blueprints/*.yaml")
            exclude("**/build/**", "**/node_modules/**", "**/.gradle/**")
        }
    }).withPropertyName("repoModules").withPathSensitivity(PathSensitivity.RELATIVE)
    if (project.path == ":glassworks-core") {
        // OldPackageGuardTest (#22): a new file under any sh/edm folder re-runs it.
        inputs.files(fileTree(repo) {
            include("**/sh/edm/**")
            exclude("**/build/**", "**/node_modules/**", "**/.gradle/**", "**/.git/**", "**/.next/**", "dumps/**")
        }).withPropertyName("oldPackage").withPathSensitivity(PathSensitivity.RELATIVE)
        // DeviceNamesTest reads a frame app's own tests and mockups, and the shots they save (#502): a new Mirror shot,
        // or a shot drawn from another frame, re-runs it instead of taking it UP-TO-DATE.
        inputs.files(fileTree(File(repo, "frames")) { include("*/android/src/test/**/*.kt") })
            .withPropertyName("frameAppTests").withPathSensitivity(PathSensitivity.RELATIVE)
    }
    val files = listOf(
        "CHANGELOG.md", "README.md", "THIRD-PARTY-NOTICES.md", "kiln/packages/brand/src/tokens.css",
        "kiln/packages/setup-channel/test/aqara-s1-plus-transcript.json", "branding/glass-tile/bootanimation.zip",
        "frames/aqara-s1-plus/tools/bracket/base_emulator.py", "build.gradle.kts",
        "build-logic/src/main/kotlin/glassworks.android.gradle.kts", // LegacyTestAppManifestTest: the default minSdk
        "frames/generic-android/installer/src/devices.ts", // GenericAndroidKnownTest: Kiln's models with a frame
        "tools/i18n/message-vectors.json", // MessageTest (pane-api): the cases the web's formatter passes too
    )
    // Only :glassworks-core and :pane-camera read Markdown/docs/changelog; keeping them off :kiosk and other
    // modules lets docs-only PRs hit the Gradle build cache for every unaffected module.
    val docFiles = setOf("CHANGELOG.md", "README.md")
    val moduleFiles = if (readsDocs) files else files.filterNot { it in docFiles }
    inputs.files(moduleFiles.map { File(repo, it) }, fileTree(File(repo, "LICENSES")))
        .withPropertyName("repoFiles").withPathSensitivity(PathSensitivity.RELATIVE)
    if (readsDocs) {
        inputs.files(fileTree(File(repo, "docs")) { include("**/*.md") }, fileTree(File(repo, "frames")) { include("*/README.md") })
            .withPropertyName("repoDocs").withPathSensitivity(PathSensitivity.RELATIVE)
    }
}
