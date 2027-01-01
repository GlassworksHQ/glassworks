plugins {
    id("com.android.application") version "9.3.3" apply false
    id("com.android.library") version "9.3.3" apply false
    // AGP 9 has built-in Kotlin (it bundles KGP 2.2.x). GeckoView 159 is built
    // against kotlin-stdlib 2.4.x, so pin a newer KGP on the classpath; AGP's
    // built-in Kotlin support then uses it.
    id("org.jetbrains.kotlin.android") version "2.4.20" apply false
    // The pure-JVM libraries under libs/ (esphome-api).
    id("org.jetbrains.kotlin.jvm") version "2.4.20" apply false
    // Maven Central publishing of the libraries (#153), and their KDoc jars. Both Apache-2.0, build time only.
    id("com.vanniktech.maven.publish") version "0.37.0" apply false
    id("org.jetbrains.dokka") version "2.2.0" apply false
    // The libraries' public API check (apiCheck, apiDump). Apache-2.0, build time only; its tasks are wired below.
    id("org.jetbrains.kotlinx.binary-compatibility-validator") version "0.18.2" apply false
}

// The ABI this APK is built for: -Ps1Abi=arm64-v8a or S1_ABI. Unset: the S1's. One APK per ABI, because
// each per-ABI GeckoView AAR carries its own classes.jar and omni.ja, so two cannot share a classpath
// (docs/releasing.md "ABIs"). Every ABI's APK has the same versionCode. Each frame declares the ABIs its
// device runs (`abis` in frames/<id>/design/frame.json), and the release builds them all (#98).
val frameAbis: Map<String, List<String>> = layout.projectDirectory.dir("frames").asFile.listFiles().orEmpty()
    .map { File(it, "design/frame.json") }.filter { it.isFile }.sortedBy { it.parentFile.parentFile.name }
    .associate { f ->
        val abis = ((groovy.json.JsonSlurper().parse(f) as? Map<*, *>)?.get("abis") as? List<*>)
            ?.takeIf { it.isNotEmpty() && it.all { a -> a is String } }
            ?: throw GradleException("$f: abis must be a non-empty list of ABI names, e.g. [\"armeabi-v7a\"]")
        f.parentFile.parentFile.name to abis.map { it as String }
    }
val releaseAbis = frameAbis.values.flatten().distinct()
    .ifEmpty { throw GradleException("no frame declares abis (frames/*/design/frame.json)") }
val s1Abi: String = ((findProperty("s1Abi") as String?) ?: System.getenv("S1_ABI"))
    ?.trim()?.takeIf { it.isNotEmpty() }
    ?: frameAbis["aqara-s1-plus"]?.first() ?: throw GradleException("frames/aqara-s1-plus/design/frame.json is missing")
if (s1Abi !in releaseAbis) throw GradleException("s1Abi '$s1Abi' must be one of ${releaseAbis.joinToString()}")
extra["s1Abi"] = s1Abi
// The legacy engine's test APK (engines/engine-gecko-legacy, #198): -PlegacyAbi or LEGACY_ABI. Unset: the lululemon
// Mirror's first ABI (arm64-v8a: a 64-bit zygote on its MSM8916, frames/lululemon-mirror/research/mirror-abis.md),
// else the S1's. Lazy: only the two legacy modules read it, so no other build depends on the Mirror's frame.
extra["legacyAbi"] = lazy {
    val abi = (providers.gradleProperty("legacyAbi").orNull ?: System.getenv("LEGACY_ABI"))?.trim()?.takeIf { it.isNotEmpty() }
        ?: frameAbis["lululemon-mirror"]?.first() ?: s1Abi
    if (abi !in releaseAbis) throw GradleException("legacyAbi '$abi' must be one of ${releaseAbis.joinToString()}")
    abi
}

// Every test task, a shard's and a tool's too: red when one of its processes ends early (TestProcessGuard), and it says how
// many tests ran.
allprojects {
    tasks.withType<Test>().configureEach {
        val guard = TestProcessGuard()
        addTestListener(guard)
        doFirst { guard.reset() }
        doLast { logger.lifecycle("$path: ${guard.finish(path)}") }
        // Only on CI: a debugger's breakpoint is silent too.
        if (providers.environmentVariable("CI").isPresent) {
            fun seconds(name: String, default: Long) = providers.gradleProperty(name).map(String::toLong).getOrElse(default)
            val lastClassFile = project.layout.buildDirectory.file("test-hang-watch/$name-last-class.txt")
            val watch = TestHangWatch(path, logger, seconds("testSilenceSeconds", 300), seconds("testLimitSeconds", 1200), lastClassFile)
            addTestListener(watch)
            doFirst { watch.start() }
        }
    }
}

// The libraries published to Maven Central as dev.glassworks:<module name> (#153, docs/releasing.md
// "Libraries"). A library opts in by applying com.vanniktech.maven.publish and org.jetbrains.dokka, and
// keeps its own `version` and `description` in its gradle.properties. Only the release workflow has the
// signing key, so publishToMavenLocal runs unsigned without it.
subprojects {
    pluginManager.withPlugin("com.vanniktech.maven.publish") {
        val repo = "https://github.com/GlassworksHQ/glassworks"
        // Code ported from elsewhere keeps its licence: `extraLicenses` in the library's gradle.properties,
        // `<SPDX id>|<upstream copyright line>` entries split by `;` (libs/voice: MicroFrontend.kt). Each is
        // listed in the POM and shipped as META-INF/dev.glassworks/<name>/LICENSE-<ID>, beside libs/<name>/NOTICE
        // (a folder of the library's own, so two libraries' files never share a path in an app).
        val extraLicenses = (findProperty("extraLicenses") as String?).orEmpty().split(';').filter { it.isNotBlank() }.map { entry ->
            val (id, copyright) = entry.split('|', limit = 2).map { it.trim() }.also {
                if (it.size != 2 || it[1].isEmpty()) throw GradleException("$path: extraLicenses entry '$entry' is not '<SPDX id>|<copyright line>'")
            }
            val url = licenceUrls[id] ?: throw GradleException("$path: extraLicenses names $id, which licenceUrls doesn't know")
            Triple(id, copyright, url)
        }
        extensions.configure<com.vanniktech.maven.publish.MavenPublishBaseExtension> {
            coordinates("dev.glassworks", project.name, project.version.toString())
            publishToMavenCentral(automaticRelease = false)
            if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()
            pom {
                name.set(project.name)
                description.set(provider { project.description ?: throw GradleException("${project.path}: set description in gradle.properties") })
                url.set("$repo/tree/main/libs/${project.name}")
                inceptionYear.set("2026")
                licenses {
                    license {
                        name.set("MIT")
                        url.set("https://opensource.org/license/mit")
                        distribution.set("repo")
                    }
                    for ((id, _, licenceUrl) in extraLicenses) license {
                        name.set(id)
                        url.set(licenceUrl)
                        distribution.set("repo")
                        comments.set("Ported code in this library; see META-INF/dev.glassworks/${project.name}/NOTICE")
                    }
                }
                developers {
                    developer {
                        id.set("GlassworksHQ")
                        name.set("Glassworks")
                        url.set("https://github.com/GlassworksHQ")
                    }
                }
                scm {
                    url.set(repo)
                    connection.set("scm:git:$repo.git")
                    developerConnection.set("scm:git:ssh://git@github.com/GlassworksHQ/glassworks.git")
                }
            }
        }
        // Kotlin 2.1 metadata and kotlin-stdlib 2.1, so apps on Kotlin 2.0 or newer can compile against them. A
        // compiler reads metadata up to one minor version ahead, and AGP 9's built-in Kotlin is 2.2: built at the
        // repo's 2.4, a fresh minSdk 23 app fails (tools/release/lib-consumer-check.sh).
        // Strict explicit API mode: every public declaration says so, with KDoc. A release can't be changed,
        // so nothing becomes public API by default.
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension> {
            coreLibrariesVersion = "2.1.21"
            explicitApi()
        }
        // The public API, dumped in libs/<name>/api/<name>.api: `apiCheck` (part of `check`, and run by pr.yml's
        // libs-publish) fails when it changes and the dump doesn't; `apiDump` rewrites the dump. Neither KGP's
        // abiValidation nor BCV's own plugin sees an Android library on AGP 9's built-in Kotlin (KT-78025: no
        // classes, an empty dump), so BCV's tasks are wired here, on the classes of the compilation that ships.
        // What BCV's worker runs on, as its own plugin sets it up: ASM (BSD-3-Clause) and kotlin-metadata-jvm
        // (Apache-2.0), build time only.
        val abiRuntime = configurations.create("abiValidationRuntime") {
            isCanBeConsumed = false
            isCanBeResolved = true
        }
        dependencies {
            abiRuntime("org.ow2.asm:asm:9.6")
            abiRuntime("org.ow2.asm:asm-tree:9.6")
            abiRuntime("org.jetbrains.kotlin:kotlin-metadata-jvm:${org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion(logger)}")
        }
        val apiBuild = tasks.register<kotlinx.validation.KotlinApiBuildTask>("apiBuild") {
            val kotlin = project.extensions.getByName("kotlin") as org.jetbrains.kotlin.gradle.dsl.KotlinSingleTargetExtension<*>
            val shipped = if (project.pluginManager.hasPlugin("com.android.library")) "release" else "main"
            // The compile task's output, not output.classesDirs: that is empty on AGP 9's built-in Kotlin. The
            // libraries are all Kotlin.
            inputClassesDirs.from(kotlin.target.compilations.named(shipped).flatMap { it.compileTaskProvider }
                .flatMap { (it as org.jetbrains.kotlin.gradle.tasks.KotlinCompileTool).destinationDirectory })
            outputApiFile.set(layout.buildDirectory.file("api/${project.name}.api"))
            runtimeClasspath.from(abiRuntime)
        }
        val apiCheck = tasks.register<kotlinx.validation.KotlinApiCompareTask>("apiCheck") {
            group = "verification"
            description = "Fails if the public API differs from api/${project.name}.api (update it with apiDump)."
            projectApiFile.set(layout.projectDirectory.file("api/${project.name}.api"))
            generatedApiFile.set(apiBuild.flatMap { it.outputApiFile })
        }
        tasks.register<Copy>("apiDump") {
            description = "Writes the public API to api/${project.name}.api."
            from(apiBuild.flatMap { it.outputApiFile })
            into(layout.projectDirectory.dir("api"))
        }
        tasks.matching { it.name == "check" }.configureEach { dependsOn(apiCheck) }
        // The README's Kotlin examples are compiled, and run, by the library's ReadmeExample* tests.
        val readmeSnippets = tasks.register<ReadmeSnippets>("readmeSnippets") {
            readme.set(layout.projectDirectory.file("README.md"))
            examples.from(fileTree("src/test") { include("**/ReadmeExample*.kt") })
        }
        tasks.matching { it.name == "test" }.configureEach { dependsOn(readmeSnippets) }
        // Every public declaration has KDoc: the KDoc jar is the libraries' reference, and an undocumented
        // declaration fails it (publishToMavenLocal builds it, so pr.yml's libs-publish runs this).
        pluginManager.withPlugin("org.jetbrains.dokka") {
            extensions.configure<org.jetbrains.dokka.gradle.DokkaExtension> {
                dokkaSourceSets.configureEach { reportUndocumented.set(true) }
                dokkaPublications.configureEach { failOnWarning.set(true) }
            }
        }
        tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
            compilerOptions {
                languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_1)
                apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_1)
            }
        }
        // Interfaces as Kotlin 2.1 compiles them, whatever languageVersion says: default bodies in DefaultImpls, no
        // interface default methods and no `$jd` bridges. Apps on Kotlin 2.1 and older that implement a library's
        // interface call those DefaultImpls, so a library never drops them (no @JvmDefaultWithoutCompatibility, no
        // other mode). The app's own modules build without them (build-logic/glassworks.android).
        // One exception, set in its gradle.properties (glassworks.jvmDefault=no-compatibility): shard-sdk compiles with
        // -jvm-default=no-compatibility, real interface default methods and no DefaultImpls. A shard is built against one
        // SDK and loaded by a panel with a newer one: a member the SDK adds to Shard later, with a body, must reach the
        // old shard's class as a JVM default method, or the panel's call fails with AbstractMethodError
        // (docs/design/shards/README.md, "The SDK"). Not `enable`: its `$jd` compatibility bridges would put classes
        // Android 10 verifies again at every start on the panel's start path (docs/research/art-start-path.md,
        // StartPathVerifyTest). Every shard is built by dev.glassworks.shard in the same mode, so none needs DefaultImpls.
        val jvmDefault = if (findProperty("glassworks.jvmDefault") == "no-compatibility") org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY
            else org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.DISABLE
        tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>().configureEach {
            compilerOptions.jvmDefault.set(jvmDefault)
        }
        // The licence in the jar, and in the AAR's classes.jar, as META-INF/LICENSE (which apps drop when they
        // package: one of AGP's default excludes), with any extraLicenses and the NOTICE in the library's own
        // folder, META-INF/dev.glassworks/<name>/. An app that depends on two libraries with the same extra
        // licence (voice's and ha-webrtc's BSD-3-Clause) gets both files, at two paths, instead of a merge error.
        val licence = tasks.register<LicenceResources>("licenceResources") {
            licence.set(rootProject.file("LICENSE"))
            artifact.set(project.name)
            extras.set(extraLicenses.map { (id, copyright, _) -> "$id|$copyright" })
            licenceTexts.set(rootProject.layout.projectDirectory.dir("LICENSES"))
            layout.projectDirectory.file("NOTICE").asFile.takeIf { it.isFile }?.let { notice.set(it) }
            outputDir.set(layout.buildDirectory.dir("generated/licence"))
        }
        pluginManager.withPlugin("java-library") {
            extensions.getByType<SourceSetContainer>()["main"].resources.srcDir(licence)
        }

        pluginManager.withPlugin("com.android.library") {
            extensions.configure<com.android.build.api.dsl.LibraryExtension> {
                // AGP writes the library's own compileSdk (37.2) here by default, which stops any app below
                // it. The libraries need nothing above API 23 to compile against (lib-consumer-check.sh).
                defaultConfig.aarMetadata.minCompileSdk = 23
                // A default exclude, in libraries too. The androidTest APK gets two (this library's and
                // esphome-api's): the same text, so keep one.
                packaging.resources.excludes.remove("/META-INF/LICENSE")
                packaging.resources.pickFirsts.add("/META-INF/LICENSE")
            }
            extensions.configure<com.android.build.api.variant.LibraryAndroidComponentsExtension> {
                onVariants { it.sources.resources?.addGeneratedSourceDirectory(licence, LicenceResources::outputDir) }
            }
        }
    }
}

// An app built from these modules (the S1 app) gets its licence texts from its own licence pages (assets/
// licenses, THIRD-PARTY-NOTICES), not from the libraries' META-INF: drop their extraLicenses files and NOTICEs as
// AGP drops META-INF/LICENSE by default.
subprojects {
    pluginManager.withPlugin("com.android.application") {
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            packaging.resources.excludes += "/META-INF/dev.glassworks/**"
            // As before: any other dependency's META-INF/LICENSE-* stays out of the APK too.
            packaging.resources.excludes += "/META-INF/LICENSE-*"
            // Bouncy Castle's bcprov JAR bundles unused post-quantum Picnic lookup tables (~1.21 MB) and X.509
            // CertPathReviewer message bundles (~13 kB) as Java resources; R8 strips the unused classes from DEX,
            // but AGP copies JAR resources into every app unless excluded here.
            packaging.resources.excludes += "/org/bouncycastle/pqc/crypto/picnic/**"
            packaging.resources.excludes += "/org/bouncycastle/x509/CertPathReviewerMessages*.properties"
            // Kotlin compiler metadata (.kotlin_builtins) is only read by kotlin-reflect, which no app ships.
            packaging.resources.excludes += "/kotlin/*.kotlin_builtins"
            packaging.resources.excludes += "/kotlin/**/*.kotlin_builtins"
            // Duplicate AndroidX Apache-2.0 text (already shipped in assets/licenses/texts/Apache-2.0.txt).
            packaging.resources.excludes += "/META-INF/androidx/**/LICENSE.txt"
        }
    }
}

// `./gradlew test` (CI's app job) runs build-logic's tests too: an included build's tasks aren't part of it otherwise.
tasks.register("test") { dependsOn(gradle.includedBuild("build-logic").task(":test")) }

/**
 * Fails when a ```kotlin block of a library's README.md isn't in its ReadmeExample* test sources, line for line
 * (indentation and blank lines aside), so the README can't drift from code that compiles. Gradle blocks (they
 * declare a dev.glassworks dependency or plugin) are skipped. Where a test must differ, it says what the README shows
 * instead: `0 /* README: ApiServer.DEFAULT_PORT */` reads as `ApiServer.DEFAULT_PORT`.
 */
abstract class ReadmeSnippets : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val readme: RegularFileProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val examples: ConfigurableFileCollection

    private val gradleBlock = Regex("""\b(implementation|api|compileOnly)\("dev\.glassworks:|\bid\("dev\.glassworks\.""")

    @TaskAction
    fun check() {
        fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val source = lines(examples.files.sorted().joinToString("\n") { it.readText() }
            .replace(Regex("""\S+ /\* README: (.+?) \*/"""), "$1"))
        val blocks = Regex("```kotlin\r?\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(readme.get().asFile.readText())
            .map { it.groupValues[1] }.filter { !gradleBlock.containsMatchIn(it) }.toList()
        if (blocks.isEmpty()) throw GradleException("${readme.get().asFile}: no Kotlin examples")
        val missing = blocks.filter { block -> lines(block).let { want -> source.windowed(want.size).none { it == want } } }
        if (missing.isNotEmpty()) throw GradleException(
            "${readme.get().asFile}: ${missing.size} Kotlin example(s) aren't in ${examples.files.map { it.name }} " +
                "line for line. Copy each into the test so it compiles:\n\n" + missing.joinToString("\n---\n"),
        )
    }
}

/**
 * Fails a test task whose test process ended before its work was done. A test that ends the process with exit code 0
 * (`exitProcess(0)`, `Runtime.halt(0)`, an app restarting itself) takes every class still waiting in that process with it, and Gradle can call
 * the task green: it only looks at the exit code (docs/ci.md, "A test process that ends early").
 *
 * Gradle reports each process as a suite of its own ("Gradle Test Executor 3"). The process closes it once every class it
 * was given is done. For one that's gone, Gradle closes it itself, as skipped, with the class and the test that ran. A
 * process that finishes is never skipped, not even when all its tests are ignored.
 */
class TestProcessGuard : TestListener {
    private val open = LinkedHashMap<TestDescriptor, String>()
    private val cut = ArrayList<String>()
    private var tests = 0L
    private var skipped = 0L

    /** The tests Gradle closed as skipped, and the last one of each process: what ran when the process went, if anything did. */
    private val lastSkipped = HashMap<TestDescriptor, String>()

    @Synchronized
    fun reset() {
        open.clear(); cut.clear(); lastSkipped.clear()
        tests = 0; skipped = 0
    }

    @Synchronized
    override fun beforeSuite(suite: TestDescriptor) {
        if (isProcess(suite)) open[suite] = suite.name
    }

    @Synchronized
    override fun afterSuite(suite: TestDescriptor, result: TestResult) {
        if (suite.parent == null) { tests = result.testCount; skipped = result.skippedTestCount }
        if (open.remove(suite) != null && result.resultType == TestResult.ResultType.SKIPPED) cut += described(suite)
    }

    override fun beforeTest(test: TestDescriptor) = Unit

    @Synchronized
    override fun afterTest(test: TestDescriptor, result: TestResult) {
        val process = generateSequence(test.parent) { it.parent }.firstOrNull(::isProcess) ?: return
        if (result.resultType == TestResult.ResultType.SKIPPED) lastSkipped[process] = "${test.className}.${test.name}" else lastSkipped.remove(process)
    }

    /** What ran, for the log. Throws when a process ended early. */
    @Synchronized
    fun finish(task: String): String {
        val gone = cut + open.keys.map(::described)
        if (gone.isNotEmpty()) throw GradleException(
            "$task: a test process ended before its tests were done, so classes it still had never ran:\n" + gone.joinToString("\n") { "  $it" } +
                "\nSomething in it ended the process: exitProcess, System.exit, Runtime.halt or Process.killProcess.",
        )
        return "$tests tests, $skipped skipped"
    }

    private fun isProcess(d: TestDescriptor) = d.isComposite && d.className == null && d.parent != null && d.parent?.parent == null && d.name.startsWith("Gradle Test Executor")

    private fun described(process: TestDescriptor) = process.name + (lastSkipped[process]?.let { ", during $it" } ?: ", between two tests")
}

/**
 * Names each test class as it starts, and ends a test process that hangs (#4577, docs/ci.md, "A test process that hangs"):
 * no test of it has started or ended for [silence] seconds, and it hardly computes, so its tests wait for something that
 * won't come. One that computes may be a long test, so it gets until [limit]. The log then has the test that ran and all
 * the process's threads, and the task fails. A process whose tests are all done is watched until it's gone, too.
 * On failure, also logs and records the last test class started (and each executor's when forked) for CI crash reports (#5708).
 */
class TestHangWatch(
    private val task: String,
    private val logger: Logger,
    private val silence: Long,
    private val limit: Long,
    private val lastStartedFile: Provider<RegularFile>,
) : TestListener {
    /** What a test process last said it did, and when. [cpu], its processor time in ms, and [at] are from the last look at a silent one. */
    private class Process(val since: Long, val doing: String, var cpu: Long = -1, var at: Long = 0)

    private val running = HashMap<String, Process>()
    private var lastClass: String? = null
    private val lastClassByExecutor = LinkedHashMap<String, String>()
    private var timer: java.util.Timer? = null

    @Synchronized
    fun start() {
        running.clear()
        lastClass = null
        lastClassByExecutor.clear()
        lastStartedFile.orNull?.asFile?.delete()
        timer?.cancel()
        // It wakes five times in [silence], and is a daemon thread, so it can't hold Gradle.
        timer = java.util.Timer("test-hang-watch", true).also { t ->
            t.schedule(object : java.util.TimerTask() {
                override fun run() { runCatching { look() }.onFailure { logger.warn("$task: the hang watch failed: $it") } }
            }, silence * 200, silence * 200)
        }
    }

    override fun beforeSuite(suite: TestDescriptor) {
        suite.className?.let { cls ->
            logger.lifecycle("$task: $cls")
            recordClass(suite, cls)
        }
        event(suite, "at the start of ${suite.className ?: suite.name}")
    }

    override fun beforeTest(test: TestDescriptor) = event(test, "in ${test.className}.${test.name}")

    override fun afterTest(test: TestDescriptor, result: TestResult) = event(test, "after ${test.className}.${test.name}")

    override fun afterSuite(suite: TestDescriptor, result: TestResult) {
        if (suite.parent == null) finished(result) else event(suite, suite.className?.let { "after $it" } ?: DONE)
    }

    /** Gradle ends the whole run once its processes are gone. */
    @Synchronized
    private fun finished(result: TestResult) {
        timer?.cancel()
        if (result.resultType == TestResult.ResultType.FAILURE) {
            lastClass?.let { last ->
                val executors = if (lastClassByExecutor.size > 1) {
                    lastClassByExecutor.entries.joinToString(", ", " (", ")") { (exec, cls) -> "$exec: $cls" }
                } else ""
                val line = "$task: last test class started: $last$executors"
                logger.lifecycle(line)
                lastStartedFile.orNull?.asFile?.let { f ->
                    runCatching {
                        f.parentFile?.mkdirs()
                        f.writeText("$line\n")
                    }
                }
            }
        }
        running.clear()
    }

    private fun executor(d: TestDescriptor): String? =
        generateSequence(d) { it.parent }.map { it.name }.firstOrNull { it.startsWith("Gradle Test Executor") }

    @Synchronized
    private fun recordClass(suite: TestDescriptor, cls: String) {
        lastClass = cls
        executor(suite)?.let { lastClassByExecutor[it] = cls }
    }

    @Synchronized
    private fun event(d: TestDescriptor, doing: String) {
        val name = executor(d) ?: return
        running[name] = Process(System.nanoTime(), doing)
    }

    @Synchronized
    private fun look() {
        for ((name, p) in running.toMap()) {
            val now = System.nanoTime()
            val quiet = (now - p.since) / 1_000_000_000
            if (quiet < silence) continue
            // Gradle gives the process its name as the last argument.
            val process = ProcessHandle.current().descendants().filter { it.info().arguments().orElse(emptyArray()).lastOrNull()?.trim('\'') == name }.findFirst().orElse(null)
            // Done with its tests, and gone: others still run.
            if (process == null) {
                if (p.doing != DONE) logger.warn("$task: $name, ${p.doing}, has been silent for $quiet s, and isn't among Gradle's processes")
                running.remove(name)
                continue
            }
            val cpu = process.info().totalCpuDuration().map { it.toMillis() }.orElse(0)
            // Less than a twentieth of one processor since the last look is waiting. The first look only takes the time.
            val waits = p.cpu >= 0 && cpu - p.cpu < (now - p.at) / 1_000_000 / 20
            p.cpu = cpu
            p.at = now
            if (!waits && quiet < limit) continue
            logger.error("$task: $name, ${p.doing}, has been silent for $quiet s. " +
                (if (waits) "It hardly computes, so it waits for something that won't come." else "It computes, but no test may take that long.") +
                " It's ended here, with $cpu ms of processor time. Its threads:\n${threads(process.pid())}")
            process.destroyForcibly()
            running.remove(name)
        }
    }

    private fun threads(pid: Long): String {
        val out = File.createTempFile("threads", ".txt")
        val jcmd = ProcessBuilder("${System.getProperty("java.home")}/bin/jcmd", "$pid", "Thread.print", "-l").redirectErrorStream(true).redirectOutput(out).start()
        val answered = jcmd.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)
        if (!answered) jcmd.destroyForcibly()
        return (out.readText() + if (answered) "" else "\njcmd got no answer in 30 s: the process can't stop its own threads.").also { out.delete() }
    }

    private companion object {
        const val DONE = "with all its tests done"
    }
}

/** The licence URLs a library's POM may name in `extraLicenses`, by SPDX id. */
val licenceUrls = mapOf(
    "Apache-2.0" to "https://www.apache.org/licenses/LICENSE-2.0",
    "BSD-3-Clause" to "https://opensource.org/license/bsd-3-clause",
    "OFL-1.1" to "https://openfontlicense.org/open-font-license-official-text/",
)

/**
 * META-INF/LICENSE (the repo's MIT licence), and in the library's own folder, META-INF/dev.glassworks/[artifact]/:
 * for each of [extras] (`<SPDX id>|<copyright line>`) LICENSE-<ID> from LICENSES/<id>.txt under that copyright line
 * (in place of a template's `Copyright (c) <year> <owner>.` line), and NOTICE from [notice].
 */
abstract class LicenceResources : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val licence: RegularFileProperty
    @get:Input abstract val artifact: Property<String>
    @get:Input abstract val extras: ListProperty<String>
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val licenceTexts: DirectoryProperty
    @get:Optional @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val notice: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val metaInf = outputDir.dir("META-INF").get().asFile
        metaInf.deleteRecursively()
        licence.get().asFile.copyTo(File(metaInf, "LICENSE"))
        // Made only when a file goes in it: a library without extraLicenses or a NOTICE ships no empty folder.
        val own = File(metaInf, "dev.glassworks/${artifact.get()}")
        if (extras.get().isNotEmpty() || notice.isPresent) own.mkdirs()
        for (entry in extras.get()) {
            val (id, copyright) = entry.split('|', limit = 2)
            val text = licenceTexts.file("$id.txt").get().asFile.readText()
            val template = Regex("""^Copyright \(c\) <year> <owner>\.\s*\n""")
            val body = if (template.containsMatchIn(text)) text.replaceFirst(template, "$copyright\n") else "$copyright\n\n$text"
            File(own, "LICENSE-${id.uppercase()}").writeText(body)
        }
        if (notice.isPresent) notice.get().asFile.copyTo(File(own, "NOTICE"))
    }
}
