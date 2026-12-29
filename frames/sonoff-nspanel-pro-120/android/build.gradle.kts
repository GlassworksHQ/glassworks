// Glassworks for the SONOFF NSPanel Pro 120 (frames/sonoff-nspanel-pro-120): its own applicationId, signed with
// Glassworks' shared generic release key (GENERIC_KEYSTORE_* / generic-release-cert.sha256), as the Wall Display XL's.
plugins {
    id("com.android.application")
    id("glassworks.android")
}

// Release version: -PgenericVersion=1.2.3 / GENERIC_VERSION (release.yml build-apps) or -PnspanelVersion / NSPANEL_VERSION.
// versionCode = major*10000 + minor*100 + patch, a beta X.Y.0-beta.N just below X.Y.0 (build-logic AppVersionCode.kt).
val nspanelVersion: String? = (
    (findProperty("genericVersion") as String?)
        ?: (findProperty("nspanelVersion") as String?)
        ?: System.getenv("GENERIC_VERSION")
        ?: System.getenv("NSPANEL_VERSION")
)?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() }
val nspanelVersionCode: Int? = nspanelVersion?.let { appVersionCode(it, "Release version") }

// Release signing, from the environment only, with Glassworks' generic release key (release.yml build-apps: GENERIC_*).
// Nothing set: an unsigned release APK. Partly set, or GENERIC_REQUIRE_RELEASE_SIGNING=true without a key: fails.
val signingEnv = listOf("GENERIC_KEYSTORE_FILE", "GENERIC_KEYSTORE_PASSWORD", "GENERIC_KEY_ALIAS", "GENERIC_KEY_PASSWORD")
    .associateWith { System.getenv(it)?.takeIf(String::isNotEmpty) }
val haveReleaseKey = signingEnv.values.all { it != null }

// A test build's commit (-Ps1TestBuild or S1_TEST_BUILD, as the other apps'), shown next to the version.
val testBuild: String = ((findProperty("s1TestBuild") as String?) ?: System.getenv("S1_TEST_BUILD")).orEmpty().trim()
    .also { if (!Regex("^[0-9a-f]{0,40}$").matches(it)) throw GradleException("S1_TEST_BUILD '$it' must be a commit hash") }

val s1Abi: String by rootProject.extra
val design = groovy.json.JsonSlurper().parse(file("../design/frame.json")) as Map<*, *>
val bootScaleFloor = (design["boot"] as Map<*, *>)["scaleFloor"] as Number

android {
    namespace = "dev.glassworks.nspanel_pro_120"
    defaultConfig {
        applicationId = "dev.glassworks.nspanel_pro_120"
        targetSdk = 35
        versionCode = nspanelVersionCode ?: 1
        versionName = nspanelVersion ?: "0.1.0"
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
    implementation(project(":pane-zigbee-thread"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.17")
    // The wake word and the timers as PanelParts wires them (NsPanelAppTest).
    testImplementation(project(":pane-assist"))
    testImplementation(project(":pane-timers"))
}

// The licences screen and the notices check, as the generic app's (frames/generic-android/android/build.gradle.kts).
// Open source licences screen: the repo's THIRD-PARTY-NOTICES.md, LICENSE and LICENSES/*.txt, copied into the APK as
// assets/licenses/ at build time. Local files only: no network, no plugin.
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

// Every library in the release APK must be listed, with its version, in THIRD-PARTY-NOTICES.md (`group:name:version`).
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
    inputs.file(repoRoot.file("branding/sonoff-nspanel-pro-120/bootanimation.zip")).withPathSensitivity(PathSensitivity.NONE)
}
