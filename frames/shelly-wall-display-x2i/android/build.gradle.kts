// Glassworks for the Shelly Wall Display X2i (frames/shelly-wall-display-x2i): core, panes supported by the X2i's
// hardware (Assist, Timers, Sendspin, Notifications, Video, Bluetooth proxy, Diagnostics, and the shared Shelly relay
// pane configured for active-high dual relays + wired SW input with no bezel buttons).
plugins {
    id("com.android.application")
    id("glassworks.android")
}

val shellyX2iVersion: String? = (
    (findProperty("genericVersion") as String?)
        ?: (findProperty("shellyX2iVersion") as String?)
        ?: System.getenv("GENERIC_VERSION")
        ?: System.getenv("SHELLY_X2I_VERSION")
)?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() }
val shellyX2iVersionCode: Int? = shellyX2iVersion?.let { appVersionCode(it, "Release version") }

val testBuild: String = ((findProperty("s1TestBuild") as String?) ?: System.getenv("S1_TEST_BUILD")).orEmpty().trim()
    .also { if (!Regex("^[0-9a-f]{0,40}$").matches(it)) throw GradleException("S1_TEST_BUILD '$it' must be a commit hash") }

val s1Abi: String by rootProject.extra
val design = groovy.json.JsonSlurper().parse(file("../design/frame.json")) as Map<*, *>
val bootScaleFloor = ((design["boot"] as? Map<*, *>)?.get("scaleFloor") as? Number)?.toFloat() ?: 1f

val signingEnv = listOf("GENERIC_KEYSTORE_FILE", "GENERIC_KEYSTORE_PASSWORD", "GENERIC_KEY_ALIAS", "GENERIC_KEY_PASSWORD")
    .associateWith { System.getenv(it)?.takeIf(String::isNotEmpty) }
val haveReleaseKey = signingEnv.values.all { it != null }

android {
    namespace = "dev.glassworks.shelly_x2i"
    defaultConfig {
        applicationId = "dev.glassworks.shelly_x2i"
        targetSdk = 35
        versionCode = shellyX2iVersionCode ?: 1
        versionName = shellyX2iVersion ?: "0.1.0"
        buildConfigField("String", "TEST_BUILD", "\"$testBuild\"")
        buildConfigField("float", "BOOT_SCALE_FLOOR", "${bootScaleFloor}f")
        ndk { abiFilters += listOf(s1Abi) }
    }

    buildFeatures { buildConfig = true }

    signingConfigs {
        if (haveReleaseKey) {
            create("release") {
                storeFile = file(signingEnv.getValue("GENERIC_KEYSTORE_FILE")!!)
                storePassword = signingEnv.getValue("GENERIC_KEYSTORE_PASSWORD")
                keyAlias = signingEnv.getValue("GENERIC_KEY_ALIAS")
                keyPassword = signingEnv.getValue("GENERIC_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (haveReleaseKey) signingConfigs.getByName("release") else null
        }
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }

    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation(project(":panel-app"))
    implementation(project(":glassworks-pane-api"))
    implementation(project(":glassworks-core"))
    implementation(project(":engine-gecko"))
    implementation(project(":engine-vitro"))
    implementation(project(":engine-vitro-webrtc"))
    implementation(project(":pane-assist"))
    implementation(project(":pane-timers"))
    implementation(project(":pane-sendspin"))
    implementation(project(":pane-notifications"))
    implementation(project(":pane-video"))
    implementation(project(":pane-bluetooth-proxy"))
    implementation(project(":pane-diagnostics"))
    implementation(project(":pane-xl-relay"))
    implementation(project(":esphome-api-android"))
    implementation(project(":improv"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.17")
}

abstract class LicenceAssets : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val notices: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val projectLicence: RegularFileProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val texts: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:javax.inject.Inject abstract val fs: FileSystemOperations

    @TaskAction fun copy() {
        fs.sync {
            into(outputDir.dir("licenses"))
            from(notices)
            from(projectLicence)
            from(texts) { include("*.txt"); into("texts") }
        }
    }
}
val repoRoot = rootProject.layout.projectDirectory
val thirdPartyNotices = repoRoot.file("THIRD-PARTY-NOTICES.md")
val licenceAssets = tasks.register<LicenceAssets>("licenceAssets") {
    notices.set(thirdPartyNotices)
    projectLicence.set(repoRoot.file("LICENSE"))
    texts.set(repoRoot.dir("LICENSES"))
    outputDir.set(layout.buildDirectory.dir("generated/licence-assets"))
}
androidComponents {
    onVariants { v -> v.sources.assets?.addGeneratedSourceDirectory(licenceAssets, LicenceAssets::outputDir) }
}

val checkThirdPartyNotices by tasks.registering {
    val modules = apkModules(configurations.named("releaseRuntimeClasspath"))
    val noticesFile = thirdPartyNotices
    inputs.file(noticesFile)
    inputs.property("modules", modules)
    doLast {
        val text = noticesFile.asFile.readText()
        val missing = modules.get().filter { "`$it`" !in text }
        if (missing.isNotEmpty()) throw GradleException(
            "THIRD-PARTY-NOTICES.md does not list these APK libraries (add them, with licence and source):\n  " +
                missing.joinToString("\n  "))
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkThirdPartyNotices) }

val checkReleaseSigning by tasks.registering {
    val partial = signingEnv.filterValues { it == null }.keys.takeIf { it.size in 1..3 }
    val required = System.getenv("GENERIC_REQUIRE_RELEASE_SIGNING") == "true"
    val keyFile = signingEnv["GENERIC_KEYSTORE_FILE"]
    val keyFileMissing = keyFile != null && !file(keyFile).isFile
    doLast {
        if (partial != null) throw GradleException("release signing: missing ${partial.joinToString()} (see docs/releasing.md)")
        if (keyFileMissing) throw GradleException("release signing: GENERIC_KEYSTORE_FILE does not exist")
        if (required && keyFile == null) throw GradleException("release signing required (GENERIC_REQUIRE_RELEASE_SIGNING) but no GENERIC_KEYSTORE_* set")
        if (keyFile == null) logger.warn("release APK is UNSIGNED: set GENERIC_KEYSTORE_FILE, GENERIC_KEYSTORE_PASSWORD, GENERIC_KEY_ALIAS, GENERIC_KEY_PASSWORD to sign it")
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkReleaseSigning) }

// BootRestTest compares the launch window and connecting screen with the boot animation's last frame.
tasks.withType<Test>().configureEach {
    inputs.file(repoRoot.file("branding/shelly-wall-display-x2i/bootanimation.zip")).withPathSensitivity(PathSensitivity.NONE)
}
